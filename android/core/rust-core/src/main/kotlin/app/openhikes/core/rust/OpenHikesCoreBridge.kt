package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate

/**
 * Geographic calculations backed by the Rust core (`libopenhikes_ffi.so`), loaded through the
 * UniFFI-generated [app.openhikes.core.rust.ffi] API via [RustGeoEngine], with the pure-Kotlin
 * implementation as the fallback where the native library cannot be loaded (host-JVM unit tests).
 */
object OpenHikesCoreBridge {

    private val engine: GeoEngine = RustGeoEngine()

    val isUsingNative: Boolean get() = engine.isNativeAvailable

    /** Great-circle distance in metres. */
    fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Double =
        engine.calculateDistance(from, to)

    /** Web Mercator (EPSG:3857) x, y in metres. */
    fun projectToMercator(coordinate: GeoCoordinate): Pair<Double, Double> =
        engine.projectToMercator(coordinate)

    /** Ramer-Douglas-Peucker simplification; the first and last coordinate always remain. */
    fun simplifyCoordinates(coordinates: List<GeoCoordinate>, epsilonMeters: Double): List<GeoCoordinate> =
        engine.simplifyCoordinates(coordinates, epsilonMeters)
}
