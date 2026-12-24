package app.openhikes.core.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Single coordinate point along a recorded or planned hike route.
 */
@Serializable
data class RouteCoordinate(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val timestampSeconds: Double? = null,
    val horizontalAccuracyMeters: Float? = null,
    val speedMps: Float? = null,
    val isPauseBoundary: Boolean = false
) {
    val geoCoordinate: GeoCoordinate get() = GeoCoordinate(latitude, longitude, altitudeMeters)
}

/**
 * Spatial and statistical index over a hike's polyline geometry.
 */
@Serializable
data class RouteProfile(
    val coordinates: List<RouteCoordinate>,
    val cumulativeDistancesMeters: List<Double>,
    val totalDistanceMeters: Double,
    val elevationGainMeters: Double,
    val elevationLossMeters: Double,
    val minAltitudeMeters: Double?,
    val maxAltitudeMeters: Double?,
    val durationSeconds: Double
) {
    companion object {
        private const val ELEVATION_DEADBAND_METERS = 2.5

        /**
         * Builds an index profile from a list of coordinates.
         */
        fun fromCoordinates(coordinates: List<RouteCoordinate>): RouteProfile {
            if (coordinates.isEmpty()) {
                return RouteProfile(
                    coordinates = emptyList(),
                    cumulativeDistancesMeters = emptyList(),
                    totalDistanceMeters = 0.0,
                    elevationGainMeters = 0.0,
                    elevationLossMeters = 0.0,
                    minAltitudeMeters = null,
                    maxAltitudeMeters = null,
                    durationSeconds = 0.0
                )
            }

            val distances = ArrayList<Double>(coordinates.size)
            distances.add(0.0)

            var runningDist = 0.0
            var gain = 0.0
            var loss = 0.0
            var minAlt: Double? = coordinates.first().altitudeMeters
            var maxAlt: Double? = coordinates.first().altitudeMeters
            var lastAlt = coordinates.first().altitudeMeters

            for (i in 1 until coordinates.size) {
                val prev = coordinates[i - 1]
                val curr = coordinates[i]

                // Pauses do not add distance
                if (!curr.isPauseBoundary && !prev.isPauseBoundary) {
                    val leg = Geodesy.distanceMeters(prev.geoCoordinate, curr.geoCoordinate)
                    runningDist += leg
                }
                distances.add(runningDist)

                val alt = curr.altitudeMeters
                if (alt != null) {
                    if (minAlt == null || alt < minAlt) minAlt = alt
                    if (maxAlt == null || alt > maxAlt) maxAlt = alt

                    if (lastAlt != null) {
                        val dAlt = alt - lastAlt
                        if (abs(dAlt) >= ELEVATION_DEADBAND_METERS) {
                            if (dAlt > 0) gain += dAlt else loss += abs(dAlt)
                            lastAlt = alt
                        }
                    } else {
                        lastAlt = alt
                    }
                }
            }

            val startTs = coordinates.firstOrNull { it.timestampSeconds != null }?.timestampSeconds
            val endTs = coordinates.lastOrNull { it.timestampSeconds != null }?.timestampSeconds
            val duration = if (startTs != null && endTs != null && endTs >= startTs) endTs - startTs else 0.0

            return RouteProfile(
                coordinates = coordinates,
                cumulativeDistancesMeters = distances,
                totalDistanceMeters = runningDist,
                elevationGainMeters = gain,
                elevationLossMeters = loss,
                minAltitudeMeters = minAlt,
                maxAltitudeMeters = maxAlt,
                durationSeconds = duration
            )
        }
    }

    /**
     * Finds the nearest coordinate index on the route for a given GPS fix.
     */
    fun findNearestIndex(target: GeoCoordinate): Int {
        if (coordinates.isEmpty()) return -1
        var minDistance = Double.MAX_VALUE
        var bestIndex = 0

        for (i in coordinates.indices) {
            val dist = Geodesy.distanceMeters(target, coordinates[i].geoCoordinate)
            if (dist < minDistance) {
                minDistance = dist
                bestIndex = i
            }
        }
        return bestIndex
    }
}
