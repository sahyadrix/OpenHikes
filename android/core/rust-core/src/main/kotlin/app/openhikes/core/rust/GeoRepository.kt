package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Domain repository managing geographic calculations and state backed by [GeoEngine].
 *
 * Dispatches all CPU-intensive geometric operations to background coroutines and surfaces
 * state via [StateFlow] so UI layers never block the main thread or invoke native JNI/FFI directly.
 */
class GeoRepository(
    private val geoEngine: GeoEngine = RustGeoEngine(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val _lastCalculatedDistance = MutableStateFlow<Double?>(null)

    /**
     * Last successfully calculated distance in meters, observable as application state.
     */
    val lastCalculatedDistance: StateFlow<Double?> = _lastCalculatedDistance.asStateFlow()

    /**
     * Diagnostic flag indicating whether the active engine uses native Rust.
     */
    val isNativeEngine: Boolean get() = geoEngine.isNativeAvailable

    /**
     * Core version string for diagnostics.
     */
    fun getCoreVersion(): String = geoEngine.coreVersion()

    /**
     * Calculates great-circle distance between two coordinates asynchronously and updates [lastCalculatedDistance].
     */
    suspend fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Result<Double> =
        withContext(dispatcher) {
            runCatching {
                val dist = geoEngine.calculateDistance(from, to)
                _lastCalculatedDistance.value = dist
                dist
            }
        }

    /**
     * Calculates the distance of one leg of a live recording through the same engine as
     * [calculateDistance], without touching [lastCalculatedDistance] (which is the diagnostic
     * reference measurement, not a recording statistic).
     */
    suspend fun calculateLegDistance(from: GeoCoordinate, to: GeoCoordinate): Result<Double> =
        withContext(dispatcher) {
            runCatching { geoEngine.calculateDistance(from, to) }
        }

    /**
     * Calculates total path length in meters along a coordinate sequence.
     */
    suspend fun calculatePathLength(coordinates: List<GeoCoordinate>): Result<Double> =
        withContext(dispatcher) {
            runCatching {
                geoEngine.pathLength(coordinates)
            }
        }

    /**
     * Validates that all coordinates are finite and within valid geographic bounds.
     */
    suspend fun validateCoordinates(coordinates: List<GeoCoordinate>): Result<Unit> =
        withContext(dispatcher) {
            runCatching {
                geoEngine.validateCoordinates(coordinates)
            }
        }

    /**
     * Simplifies a polyline of coordinates with [epsilonMeters] tolerance.
     */
    suspend fun simplifyRoute(
        coordinates: List<GeoCoordinate>,
        epsilonMeters: Double
    ): Result<List<GeoCoordinate>> =
        withContext(dispatcher) {
            runCatching {
                geoEngine.simplifyCoordinates(coordinates, epsilonMeters)
            }
        }
}
