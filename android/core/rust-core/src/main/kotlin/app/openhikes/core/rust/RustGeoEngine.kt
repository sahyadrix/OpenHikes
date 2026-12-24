package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.model.Mercator
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.coreVersion as ffiCoreVersion
import app.openhikes.core.rust.ffi.legDistances as ffiLegDistances
import app.openhikes.core.rust.ffi.pathLength as ffiPathLength
import app.openhikes.core.rust.ffi.projectMercator as ffiProjectMercator
import app.openhikes.core.rust.ffi.simplifyRdp as ffiSimplifyRdp
import app.openhikes.core.rust.ffi.validateCoordinates as ffiValidateCoordinates

/**
 * [GeoEngine] implementation backed by the high-performance native Rust core (`libopenhikes_ffi.so`)
 * loaded through UniFFI bindings.
 *
 * Preserves Rust error semantics, handles native initialization safely, and falls back to pure Kotlin
 * implementations in environments where the native shared object is not present (such as host-JVM unit tests).
 */
class RustGeoEngine : GeoEngine {

    override val isNativeAvailable: Boolean = try {
        ffiCoreVersion()
        true
    } catch (_: LinkageError) {
        // UnsatisfiedLinkError, NoClassDefFoundError, ExceptionInInitializerError
        false
    } catch (_: Exception) {
        false
    }

    override fun coreVersion(): String {
        return if (isNativeAvailable) {
            ffiCoreVersion()
        } else {
            "kotlin-fallback-1.0.0"
        }
    }

    override fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Double {
        if (!isNativeAvailable) {
            return Geodesy.distanceMeters(from, to)
        }
        val flatCoords = listOf(from.latitude, from.longitude, to.latitude, to.longitude)
        return ffiLegDistances(flatCoords).single()
    }

    override fun pathLength(coordinates: List<GeoCoordinate>): Double {
        if (coordinates.size < 2) return 0.0
        if (!isNativeAvailable) {
            var total = 0.0
            for (i in 1 until coordinates.size) {
                total += Geodesy.distanceMeters(coordinates[i - 1], coordinates[i])
            }
            return total
        }
        val flat = ArrayList<Double>(coordinates.size * 2)
        for (c in coordinates) {
            flat.add(c.latitude)
            flat.add(c.longitude)
        }
        return ffiPathLength(flat)
    }

    override fun validateCoordinates(coordinates: List<GeoCoordinate>) {
        if (coordinates.isEmpty()) return
        if (isNativeAvailable) {
            val flat = ArrayList<Double>(coordinates.size * 2)
            for (c in coordinates) {
                flat.add(c.latitude)
                flat.add(c.longitude)
            }
            ffiValidateCoordinates(flat)
        } else {
            for (c in coordinates) {
                if (!c.latitude.isFinite() || c.latitude !in -90.0..90.0) {
                    throw CoreException.InvalidParameter("latitude")
                }
                if (!c.longitude.isFinite() || c.longitude !in -180.0..180.0) {
                    throw CoreException.InvalidParameter("longitude")
                }
            }
        }
    }

    override fun projectToMercator(coordinate: GeoCoordinate): Pair<Double, Double> {
        if (!isNativeAvailable) {
            return Pair(
                Mercator.toMercatorX(coordinate.longitude),
                Mercator.toMercatorY(coordinate.latitude)
            )
        }
        // Rust core projects onto the unit square (x east, y south, origin top-left [0, 1]).
        val (unitX, unitY) = ffiProjectMercator(listOf(coordinate.latitude, coordinate.longitude))
        return Pair((unitX - 0.5) * WORLD_METERS, (0.5 - unitY) * WORLD_METERS)
    }

    override fun simplifyCoordinates(
        coordinates: List<GeoCoordinate>,
        epsilonMeters: Double
    ): List<GeoCoordinate> {
        if (coordinates.size < 3) return coordinates
        if (!isNativeAvailable) {
            return simplifyInKotlin(coordinates, epsilonMeters)
        }
        val flat = ArrayList<Double>(coordinates.size * 2)
        for (c in coordinates) {
            flat.add(c.latitude)
            flat.add(c.longitude)
        }
        val indices = ffiSimplifyRdp(flat, epsilonMeters)
        return indices.map { coordinates[it.toInt()] }
    }

    private fun simplifyInKotlin(
        coordinates: List<GeoCoordinate>,
        epsilonMeters: Double
    ): List<GeoCoordinate> {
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

    private fun perpendicularDistance(
        point: GeoCoordinate,
        start: GeoCoordinate,
        end: GeoCoordinate
    ): Double {
        val l = Geodesy.distanceMeters(start, end)
        if (l == 0.0) return Geodesy.distanceMeters(point, start)

        val d1 = Geodesy.distanceMeters(point, start)
        val d2 = Geodesy.distanceMeters(point, end)
        val d3 = l

        val s = (d1 + d2 + d3) / 2.0
        val area = Math.sqrt(Math.max(0.0, s * (s - d1) * (s - d2) * (s - d3)))
        return (2.0 * area) / d3
    }

    private companion object {
        const val WORLD_METERS = 2 * 20037508.342789244
    }
}
