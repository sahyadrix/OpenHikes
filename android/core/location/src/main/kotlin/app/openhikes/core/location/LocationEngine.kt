package app.openhikes.core.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

/** What the GPS receiver reported. */
sealed interface LocationEvent {
    data class Fix(val coordinate: RouteCoordinate) : LocationEvent

    /** The GPS provider was switched on or off in system settings. */
    data class ProviderEnabledChanged(val enabled: Boolean) : LocationEvent
}

/**
 * Pure Android LocationManager engine without mandatory Google Play Services.
 * Guarantees offline-first and AOSP / de-Googled device compatibility.
 */
class LocationEngine(private val context: Context) {

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    /**
     * GPS fixes and provider on/off changes, in arrival order and without dropping any.
     *
     * Updates are requested for as long as the flow is collected and removed when it is cancelled,
     * so a paused or stopped recording draws no GPS power. Throws [SecurityException] if the
     * location permission is missing or has been withdrawn.
     */
    @SuppressLint("MissingPermission")
    fun locationEvents(minTimeMs: Long = 1000L, minDistanceMeters: Float = 0f): Flow<LocationEvent> = callbackFlow {
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                trySend(LocationEvent.Fix(location.toRouteCoordinate()))
            }

            override fun onProviderEnabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) trySend(LocationEvent.ProviderEnabledChanged(true))
            }

            override fun onProviderDisabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) trySend(LocationEvent.ProviderEnabledChanged(false))
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        trySend(LocationEvent.ProviderEnabledChanged(locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)))
        // Callbacks arrive on the main looper (this coroutine has none); they only enqueue.
        locationManager.requestLocationUpdates(
            LocationManager.GPS_PROVIDER,
            minTimeMs,
            minDistanceMeters,
            listener,
            Looper.getMainLooper(),
        )

        awaitClose {
            locationManager.removeUpdates(listener)
        }
    }.buffer(Channel.UNLIMITED)
}

internal fun Location.toRouteCoordinate() = RouteCoordinate(
    latitude = latitude,
    longitude = longitude,
    altitudeMeters = if (hasAltitude()) altitude else null,
    timestampSeconds = time / 1000.0,
    horizontalAccuracyMeters = if (hasAccuracy()) accuracy else null,
    speedMps = if (hasSpeed()) speed else null,
)
