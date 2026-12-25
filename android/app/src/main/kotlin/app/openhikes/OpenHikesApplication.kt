package app.openhikes

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RoomGpxImportStore
import app.openhikes.core.database.RoomRecordingStore
import app.openhikes.core.gpx.GpxImportController
import app.openhikes.core.gpx.GpxImporter
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingRuntime
import app.openhikes.core.rust.GeoEngine
import app.openhikes.core.rust.GeoRepository
import app.openhikes.core.rust.RustGeoEngine
import app.openhikes.core.rust.RustGpxParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre

class OpenHikesApplication : Application() {

    lateinit var database: OpenHikesDatabase
        private set

    lateinit var geoEngine: GeoEngine
        private set

    lateinit var geoRepository: GeoRepository
        private set

    lateinit var recordingController: RecordingController
        private set

    /** Process-wide, so an import survives an Activity recreation and is never started twice. */
    lateinit var gpxImportController: GpxImportController
        private set

    var isMapLibreInitialized: Boolean = false
        private set

    var mapLibreInitError: Throwable? = null
        private set

    override fun onCreate() {
        super.onCreate()
        initializeMapLibre()
        initializeRustCore()
        database = Room.databaseBuilder(
            applicationContext,
            OpenHikesDatabase::class.java,
            "openhikes.db"
        ).addMigrations(*OpenHikesDatabase.ALL_MIGRATIONS).build()
        initializeRecording()
        initializeGpxImport()
    }

    private fun initializeGpxImport() {
        gpxImportController = GpxImportController(
            importer = GpxImporter(parser = RustGpxParser(), store = RoomGpxImportStore(database)),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    private fun initializeRecording() {
        recordingController = RecordingController(
            store = RoomRecordingStore(database),
            geo = geoRepository,
            elapsedRealtimeMs = SystemClock::elapsedRealtime,
        )
        // Installed before any Activity or service of this process runs.
        RecordingRuntime.controller = recordingController
        // A recording the previous process left behind comes back as PAUSED.
        RecordingRuntime.scope.launch { recordingController.restore() }
    }

    private fun initializeRustCore() {
        try {
            geoEngine = RustGeoEngine()
            geoRepository = GeoRepository(geoEngine)
            Log.i(TAG, "RustGeoEngine initialized successfully (native=${geoEngine.isNativeAvailable})")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize RustGeoEngine", t)
            geoEngine = RustGeoEngine()
            geoRepository = GeoRepository(geoEngine)
        }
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
