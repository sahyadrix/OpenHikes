package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.model.Mercator
import app.openhikes.core.rust.ffi.legDistances
import app.openhikes.core.rust.ffi.projectMercator
import app.openhikes.core.rust.ffi.simplifyRdp

/**
 * Geographic calculations backed by the Rust core (`libopenhikes_ffi.so`, loaded through the
 * UniFFI-generated [app.openhikes.core.rust.ffi] API), with the pure-Kotlin implementation as
 * the fallback where the native library cannot be loaded (host-JVM unit tests).
 */
object OpenHikesCoreBridge {

    /** The native library loaded and answered a call. Evaluated once. */
    private val nativeLoaded: Boolean = try {
        app.openhikes.core.rust.ffi.coreVersion()
        true
    } catch (_: LinkageError) {
        // UnsatisfiedLinkError (no libopenhikes_ffi / libjnidispatch), NoClassDefFoundError
        // (no JNA) and ExceptionInInitializerError all derive from LinkageError.
        false
    }

    val isUsingNative: Boolean get() = nativeLoaded

    /** Great-circle distance in metres. */
    fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Double {
        if (!nativeLoaded) return Geodesy.distanceMeters(from, to)
        return legDistances(listOf(from.latitude, from.longitude, to.latitude, to.longitude)).single()
    }

    /** Web Mercator (EPSG:3857) x, y in metres. */
    fun projectToMercator(coordinate: GeoCoordinate): Pair<Double, Double> {
        if (!nativeLoaded) {
            return Pair(Mercator.toMercatorX(coordinate.longitude), Mercator.toMercatorY(coordinate.latitude))
        }
        // The core projects onto the unit square (x east, y south, origin top left).
        val (unitX, unitY) = projectMercator(listOf(coordinate.latitude, coordinate.longitude))
        return Pair((unitX - 0.5) * WORLD_METERS, (0.5 - unitY) * WORLD_METERS)
    }

    /** Ramer-Douglas-Peucker simplification; the first and last coordinate always remain. */
    fun simplifyCoordinates(coordinates: List<GeoCoordinate>, epsilonMeters: Double): List<GeoCoordinate> {
        if (coordinates.size < 3) return coordinates
        if (!nativeLoaded) return simplifyInKotlin(coordinates, epsilonMeters)
        val flat = ArrayList<Double>(coordinates.size * 2)
        for (c in coordinates) {
            flat.add(c.latitude)
            flat.add(c.longitude)
        }
        return simplifyRdp(flat, epsilonMeters).map { coordinates[it.toInt()] }
    }

    /** Circumference of the Web Mercator world in metres. */
    private const val WORLD_METERS = 2 * 20037508.342789244

    private fun simplifyInKotlin(coordinates: List<GeoCoordinate>, epsilonMeters: Double): List<GeoCoordinate> {
        if (coordinates.size < 3) return coordinates

        var maxDist = 0.0
        var index = 0
        val start = coordinates.first()
        val end = coordinates.last()

        for (i in 1 until coordinates.size - 1) {
            val dist = perpendicularDistance(coordinates[i], start, end)
            if (dist > maxDist) {
                maxDist = dist
                index = i
            }
        }

        return if (maxDist > epsilonMeters) {
            val left = simplifyInKotlin(coordinates.subList(0, index + 1), epsilonMeters)
            val right = simplifyInKotlin(coordinates.subList(index, coordinates.size), epsilonMeters)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun perpendicularDistance(point: GeoCoordinate, start: GeoCoordinate, end: GeoCoordinate): Double {
        val l = Geodesy.distanceMeters(start, end)
        if (l == 0.0) return Geodesy.distanceMeters(point, start)

        val d1 = Geodesy.distanceMeters(point, start)
        val d2 = Geodesy.distanceMeters(point, end)
        val d3 = l

        val s = (d1 + d2 + d3) / 2.0
        val area = Math.sqrt(Math.max(0.0, s * (s - d1) * (s - d2) * (s - d3)))
        return (2.0 * area) / d3
    }
}
