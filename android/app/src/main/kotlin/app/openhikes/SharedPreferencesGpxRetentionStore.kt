package app.openhikes

import android.content.Context
import android.content.SharedPreferences
import app.openhikes.core.gpx.GpxRetention
import app.openhikes.core.gpx.GpxRetentionStore

/**
 * The temporary-sharing retention, kept in the app's private SharedPreferences: local only, no
 * account, no network and no Google Play Services, and no new database for one number.
 *
 * Stored as plain hours. A missing, wrong-typed, unsupported or out-of-range value reads as a supported
 * option ([GpxRetention.coerce]), and the corrected value is written back, so a damaged preference
 * heals itself instead of being re-interpreted on every read.
 */
class SharedPreferencesGpxRetentionStore(private val preferences: SharedPreferences) : GpxRetentionStore {

    constructor(context: Context, fileName: String = FILE_NAME) :
        this(context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE))

    override fun read(): GpxRetention {
        var wrongType = false
        val stored: Int? = try {
            if (preferences.contains(KEY_HOURS)) preferences.getInt(KEY_HOURS, DEFAULT_HOURS) else null
        } catch (_: ClassCastException) {
            // Another type under our key: not ours to interpret.
            wrongType = true
            DEFAULT_HOURS
        }
        val retention = GpxRetention.coerce(stored)
        if (wrongType || (stored != null && stored != retention.hours)) write(retention)
        return retention
    }

    override fun write(retention: GpxRetention) {
        preferences.edit().putInt(KEY_HOURS, retention.hours).apply()
    }

    companion object {
        const val FILE_NAME = "gpx_sharing"
        const val KEY_HOURS = "temporary_share_retention_hours"
        private val DEFAULT_HOURS = GpxRetention.DEFAULT.hours
    }
}
