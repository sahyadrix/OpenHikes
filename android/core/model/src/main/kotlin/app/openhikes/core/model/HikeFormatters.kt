package app.openhikes.core.model

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Text and unit formatters adhering strictly to American spelling and OpenHikes conventions.
 */
object HikeFormatters {

    /**
     * Formats distance in kilometers or miles.
     */
    fun formatDistance(meters: Double, imperial: Boolean = false): String {
        return if (imperial) {
            val miles = meters * 0.000621371
            if (miles < 0.1) {
                val feet = (meters * 3.28084).roundToInt()
                "$feet ft"
            } else {
                String.format(Locale.US, "%.1f mi", miles)
            }
        } else {
            val km = meters / 1000.0
            if (km < 1.0) {
                val m = meters.roundToInt()
                "$m m"
            } else {
                String.format(Locale.US, "%.1f km", km)
            }
        }
    }

    /**
     * Formats elevation in meters or feet (with American spelling: "meter").
     */
    fun formatElevation(meters: Double, imperial: Boolean = false): String {
        return if (imperial) {
            val feet = (meters * 3.28084).roundToInt()
            "$feet ft"
        } else {
            val m = meters.roundToInt()
            "$m m"
        }
    }

    /**
     * Formats duration in "Xh Ym" or "M:SS".
     */
    fun formatDuration(seconds: Double): String {
        val totalSecs = seconds.roundToInt()
        val hours = totalSecs / 3600
        val mins = (totalSecs % 3600) / 60
        val secs = totalSecs % 60

        return if (hours > 0) {
            String.format(Locale.US, "%dh %02dm", hours, mins)
        } else {
            String.format(Locale.US, "%d:%02d", mins, secs)
        }
    }
}
