package app.openhikes.core.gpx

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How long a temporary GPX file made for the Sharesheet is kept, counted from the moment the file
 * was created. Only these four values exist; there is no free-form duration, and eight hours is the
 * maximum.
 *
 * The choice is applied to files staged **after** it was made. A file already staged keeps the
 * retention it was created with (it is recorded in its directory name), so changing the setting
 * never silently extends or shortens a share that is already out.
 */
enum class GpxRetention(val hours: Int) {
    ONE_HOUR(1),
    TWO_HOURS(2),
    FOUR_HOURS(4),
    EIGHT_HOURS(8),
    ;

    val ttlMs: Long get() = hours * MILLIS_PER_HOUR

    companion object {
        /** What a fresh install, an unreadable preference and an unsupported value all mean. */
        val DEFAULT: GpxRetention = ONE_HOUR

        val MAXIMUM: GpxRetention = EIGHT_HOURS

        private const val MILLIS_PER_HOUR = 60L * 60L * 1000L

        /** The supported option with exactly this many hours, or `null`: unsupported values are rejected. */
        fun fromHours(hours: Int): GpxRetention? = entries.firstOrNull { it.hours == hours }

        /**
         * Safe reading of a value that came from storage and may be missing, from an older build or
         * damaged. Never throws and never returns something longer than what was stored, except that a
         * value above the maximum becomes the maximum:
         * - `null` or less than one hour: [DEFAULT]
         * - 8 hours or more: [MAXIMUM] (clamped)
         * - anything between two options (3, 5, 6, 7): the next shorter option, so a damaged value can
         *   never keep a file longer than was asked for
         */
        fun coerce(storedHours: Int?): GpxRetention = when {
            storedHours == null || storedHours < 1 -> DEFAULT
            storedHours >= MAXIMUM.hours -> MAXIMUM
            else -> entries.last { it.hours <= storedHours }
        }
    }
}

/** Where the preference lives. The Android implementation is private app storage, no account or network. */
interface GpxRetentionStore {
    /** The stored choice, already coerced; never throws. */
    fun read(): GpxRetention

    /** Persists [retention]. */
    fun write(retention: GpxRetention)
}

/**
 * The temporary-sharing preference: what to keep, observable, and persisted through [store]. Reading
 * [current] is cheap and thread-safe, so the staging code can ask for it at the moment a file is created.
 */
class GpxShareSettings(private val store: GpxRetentionStore) {
    private val _retention = MutableStateFlow(store.read())

    val retention: StateFlow<GpxRetention> = _retention.asStateFlow()

    val current: GpxRetention get() = _retention.value

    /** Applies to files staged from now on; files already staged keep their own expiry. */
    fun select(retention: GpxRetention) {
        store.write(retention)
        _retention.value = retention
    }
}
