package app.openhikes

import android.app.Application
import android.util.Log
import androidx.room.Room
import app.openhikes.core.database.OpenHikesDatabase
import org.maplibre.android.MapLibre

class OpenHikesApplication : Application() {

    lateinit var database: OpenHikesDatabase
        private set

    var isMapLibreInitialized: Boolean = false
        private set

    var mapLibreInitError: Throwable? = null
        private set

    override fun onCreate() {
        super.onCreate()
        initializeMapLibre()
        database = Room.databaseBuilder(
            applicationContext,
            OpenHikesDatabase::class.java,
            "openhikes.db"
        ).build()
    }

    private fun initializeMapLibre() {
        if (MapLibre.hasInstance()) {
            isMapLibreInitialized = true
            mapLibreInitError = null
            return
        }

        try {
            MapLibre.getInstance(applicationContext)
            isMapLibreInitialized = MapLibre.hasInstance()
            mapLibreInitError = null
            Log.i(TAG, "MapLibre initialized successfully")
        } catch (t: Throwable) {
            isMapLibreInitialized = false
            mapLibreInitError = t
            Log.e(TAG, "Failed to initialize MapLibre", t)
        }
    }

    private companion object {
        const val TAG = "OpenHikesApplication"
    }
}
