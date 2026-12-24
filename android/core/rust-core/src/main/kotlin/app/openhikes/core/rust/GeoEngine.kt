package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate

/**
 * Clean domain abstraction over high-performance geographic and geometric calculations.
 *
 * Exposes core geographic capabilities (distance calculation, path length, coordinate validation,
 * Web Mercator projection, and Ramer-Douglas-Peucker simplification) without leaking native FFI or
 * UniFFI implementation details to UI/presentation components.
 */
interface GeoEngine {

    /**
     * Whether the native Rust core library is successfully loaded and ready for operations.
     */
    val isNativeAvailable: Boolean

    /**
     * Diagnostic version string from the core engine.
     */
    fun coreVersion(): String

    /**
     * Calculates the great-circle distance in meters between two coordinates.
     */
    fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Double

    /**
     * Calculates the total path length in meters along a sequential polyline of coordinates.
     */
    fun pathLength(coordinates: List<GeoCoordinate>): Double

    /**
     * Validates that all coordinates are finite and within valid geographic bounds
     * (latitude in -90..90, longitude in -180..180).
     *
     * @throws Exception if any coordinate is invalid or non-finite.
     */
    fun validateCoordinates(coordinates: List<GeoCoordinate>)

    /**
     * Projects a WGS84 coordinate into EPSG:3857 Web Mercator meters (x, y).
     */
    fun projectToMercator(coordinate: GeoCoordinate): Pair<Double, Double>

    /**
     * Simplifies a polyline using the Ramer-Douglas-Peucker algorithm with [epsilonMeters] tolerance.
     * The first and last coordinates are always preserved.
     */
    fun simplifyCoordinates(coordinates: List<GeoCoordinate>, epsilonMeters: Double): List<GeoCoordinate>
}
