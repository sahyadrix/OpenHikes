package app.openhikes.core.model

import kotlinx.serialization.Serializable
import kotlin.math.*

/**
 * Standard WGS84 Geographic Coordinate.
 */
@Serializable
data class GeoCoordinate(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null
) {
    init {
        require(latitude in -90.0..90.0) { "Latitude must be between -90 and 90, got: $latitude" }
        require(longitude in -180.0..180.0) { "Longitude must be between -180 and 180, got: $longitude" }
    }
}

/**
 * High-precision Geodesy calculations matching OpenHikes Swift algorithms.
 */
object Geodesy {
    private const val EARTH_RADIUS_METERS = 6371008.8

    /**
     * Great-circle distance between two coordinates in meters (Haversine formula).
     */
    fun distanceMeters(from: GeoCoordinate, to: GeoCoordinate): Double {
        val lat1Rad = Math.toRadians(from.latitude)
        val lat2Rad = Math.toRadians(to.latitude)
        val dLat = Math.toRadians(to.latitude - from.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)

        val a = sin(dLat / 2.0).pow(2.0) +
                cos(lat1Rad) * cos(lat2Rad) * sin(dLon / 2.0).pow(2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))

        return EARTH_RADIUS_METERS * c
    }

    /**
     * Initial bearing (forward azimuth) from coordinate A to B in degrees [0, 360).
     */
    fun bearingDegrees(from: GeoCoordinate, to: GeoCoordinate): Double {
        val lat1Rad = Math.toRadians(from.latitude)
        val lat2Rad = Math.toRadians(to.latitude)
        val dLonRad = Math.toRadians(to.longitude - from.longitude)

        val y = sin(dLonRad) * cos(lat2Rad)
        val x = cos(lat1Rad) * sin(lat2Rad) - sin(lat1Rad) * cos(lat2Rad) * cos(dLonRad)
        val radians = atan2(y, x)
        val degrees = Math.toDegrees(radians)

        return (degrees + 360.0) % 360.0
    }
}

/**
 * Web Mercator EPSG:3857 projection calculations.
 */
object Mercator {
    private const val HALF_CIRCUMFERENCE = 20037508.342789244

    fun toMercatorX(longitude: Double): Double {
        return longitude * HALF_CIRCUMFERENCE / 180.0
    }

    fun toMercatorY(latitude: Double): Double {
        val clampedLat = latitude.coerceIn(-85.05112878, 85.05112878)
        val rad = Math.toRadians(clampedLat)
        return ln(tan(Math.PI / 4.0 + rad / 2.0)) * HALF_CIRCUMFERENCE / Math.PI
    }

    fun toLongitude(x: Double): Double {
        return x * 180.0 / HALF_CIRCUMFERENCE
    }

    fun toLatitude(y: Double): Double {
        val rad = atan(sinh(y * Math.PI / HALF_CIRCUMFERENCE))
        return Math.toDegrees(rad)
    }
}
