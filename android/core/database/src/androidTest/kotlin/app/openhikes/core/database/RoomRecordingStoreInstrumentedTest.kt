package app.openhikes.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Room persistence of GPS recordings, on a real SQLite database on the device. */
@RunWith(AndroidJUnit4::class)
class RoomRecordingStoreInstrumentedTest {

    private lateinit var context: Context
    private val fileName = "recording-store-test.db"
    private var database: OpenHikesDatabase? = null

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(fileName)
    }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(fileName)
        context.deleteDatabase("migration-test.db")
    }

    private fun open(): OpenHikesDatabase =
        Room.databaseBuilder(context, OpenHikesDatabase::class.java, fileName)
            .addMigrations(*OpenHikesDatabase.ALL_MIGRATIONS)
            .build()
            .also { database = it }

    private fun point(seq: Int, boundary: Boolean = false) = SessionPoint(
        sequence = seq,
        coordinate = RouteCoordinate(
            latitude = 47.0 + seq * 1e-4,
            longitude = 11.0,
            altitudeMeters = 1000.0 + seq,
            timestampSeconds = 1_700_000_000.0 + seq * 5 + 0.25,
            horizontalAccuracyMeters = 4.5f,
            speedMps = 1.25f,
            isPauseBoundary = boundary,
        ),
    )

    @Test
    fun appendedPointsComeBackInOrderWithTimestampsAndFieldsIntact() = runBlocking {
        val store = RoomRecordingStore(open())
        store.createSession("s1", 1_700_000_000_000L)
        // Appended out of insertion order across two batches; sequence decides the order.
        store.appendPoints("s1", RecordingStatus.RECORDING, listOf(point(0), point(1)), 5_000L, 11.1, 2)
        store.appendPoints("s1", RecordingStatus.RECORDING, listOf(point(2, boundary = true)), 10_000L, 11.1, 3)

        val points = store.loadPoints("s1")
        assertThat(points).hasSize(3)
        assertThat(points.map { it.timestampSeconds })
            .containsExactly(1_700_000_000.25, 1_700_000_005.25, 1_700_000_010.25).inOrder()
        assertThat(points[1].latitude).isEqualTo(47.0001)
        assertThat(points[1].altitudeMeters).isEqualTo(1001.0)
        assertThat(points[1].horizontalAccuracyMeters).isEqualTo(4.5f)
        assertThat(points[1].speedMps).isEqualTo(1.25f)
        assertThat(points.map { it.isPauseBoundary }).containsExactly(false, false, true).inOrder()
    }

    @Test
    fun aSessionTheProcessNeverFinalizedIsRestorableAfterTheDatabaseIsReopened() = runBlocking {
        var store = RoomRecordingStore(open())
        store.createSession("s1", 1_700_000_000_000L)
        store.appendPoints("s1", RecordingStatus.RECORDING, listOf(point(0), point(1)), 7_000L, 11.1, 2)
        // The process ends here: no pause, no stop.
        database!!.close()

        store = RoomRecordingStore(open())
        val restored = store.loadUnfinalizedSession()
        assertThat(restored).isNotNull()
        assertThat(restored!!.id).isEqualTo("s1")
        assertThat(restored.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(restored.elapsedMs).isEqualTo(7_000L)
        assertThat(restored.distanceMeters).isEqualTo(11.1)
        assertThat(restored.pointCount).isEqualTo(2)
        assertThat(restored.lastPoint!!.latitude).isEqualTo(47.0001)
        assertThat(store.loadPoints("s1")).hasSize(2)
    }

    @Test
    fun pauseAndResumeStateIsPersisted() = runBlocking {
        val store = RoomRecordingStore(open())
        store.createSession("s1", 1L)
        store.appendPoints("s1", RecordingStatus.RECORDING, listOf(point(0)), 1_000L, 0.0, 1)
        store.updateStatus("s1", RecordingStatus.PAUSED, 4_000L, 0.0, 1)
        assertThat(store.loadUnfinalizedSession()!!.status).isEqualTo(RecordingStatus.PAUSED)
        assertThat(store.loadUnfinalizedSession()!!.elapsedMs).isEqualTo(4_000L)

        store.updateStatus("s1", RecordingStatus.RECORDING, 4_000L, 0.0, 1)
        assertThat(store.loadUnfinalizedSession()!!.status).isEqualTo(RecordingStatus.RECORDING)
    }

    @Test
    fun finalizingWritesTheLastPointsMarksTheSessionDoneAndAddsAHikeToTheLibrary() = runBlocking {
        val db = open()
        val store = RoomRecordingStore(db)
        store.createSession("s1", 1_700_000_000_000L)
        store.appendPoints("s1", RecordingStatus.RECORDING, listOf(point(0)), 1_000L, 0.0, 1)

        store.finalizeSession(
            sessionId = "s1",
            endedAtMs = 1_700_000_060_000L,
            elapsedMs = 60_000L,
            distanceMeters = 1234.0,
            pointCount = 2,
            pendingPoints = listOf(point(1)),
        )

        assertThat(store.loadUnfinalizedSession()).isNull()
        assertThat(store.loadPoints("s1")).hasSize(2)
        val session = db.recordingDao().getSession("s1")!!
        assertThat(session.status).isEqualTo("FINALIZED")
        assertThat(session.endedAt).isEqualTo(1_700_000_060_000L)
        val hike = db.hikeDao().getHikeById("s1")!!
        assertThat(hike.durationSeconds).isEqualTo(60.0)
        assertThat(hike.summary).isEqualTo("1.2 km")
        assertThat(hike.isRecording).isFalse()
        assertThat(hike.createdAt).isEqualTo(1_700_000_000_000L)
    }

    @Test
    fun aSessionWithNoPointsIsDiscardedInsteadOfBecomingAnEmptyHike() = runBlocking {
        val db = open()
        val store = RoomRecordingStore(db)
        store.createSession("s1", 1L)
        store.finalizeSession("s1", 2L, 1_000L, 0.0, 0, emptyList())

        assertThat(db.recordingDao().getSession("s1")).isNull()
        assertThat(db.hikeDao().getHikeById("s1")).isNull()
        assertThat(store.loadUnfinalizedSession()).isNull()
    }

    @Test
    fun theLatestUnfinalizedSessionIsTheOneRestored() = runBlocking {
        val store = RoomRecordingStore(open())
        store.createSession("old", 1_000L)
        store.createSession("new", 2_000L)
        assertThat(store.loadUnfinalizedSession()!!.id).isEqualTo("new")
    }

    @Test
    fun upgradingFromVersion1KeepsExistingHikesAndAddsTheRecordingTables() = runBlocking {
        val path = context.getDatabasePath("migration-test.db")
        path.parentFile!!.mkdirs()
        // The exact version 1 schema, with a hike the user already has.
        SQLiteDatabase.openOrCreateDatabase(path, null).use { raw ->
            VERSION_1_SCHEMA.forEach { raw.execSQL(it) }
            raw.execSQL(
                "INSERT INTO hikes (id, name, created_at, summary, duration_seconds, is_recording, line_revision) " +
                    "VALUES ('existing', 'Old hike', 5, '3 km', 90.0, 0, 1)"
            )
            raw.version = 1
        }

        val db = Room.databaseBuilder(context, OpenHikesDatabase::class.java, "migration-test.db")
            .addMigrations(*OpenHikesDatabase.ALL_MIGRATIONS)
            .build()
        database = db

        assertThat(db.hikeDao().getHikeById("existing")!!.name).isEqualTo("Old hike")
        val store = RoomRecordingStore(db)
        store.createSession("after-upgrade", 1L)
        store.appendPoints("after-upgrade", RecordingStatus.RECORDING, listOf(point(0)), 1L, 0.0, 1)
        assertThat(store.loadPoints("after-upgrade")).hasSize(1)
    }

    private companion object {
        /** Room's generated SQL for schema version 1 (before the recording tables). */
        val VERSION_1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `hikes` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `summary` TEXT NOT NULL, `duration_seconds` REAL NOT NULL, `route_file_path` TEXT, `raw_route_file_path` TEXT, `original_route_file_path` TEXT, `is_recording` INTEGER NOT NULL, `line_revision` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `hike_local_state` (`hike_id` TEXT NOT NULL, `owns_recording_draft` INTEGER NOT NULL, `active_walk_payload` TEXT, `tile_claims_payload` TEXT, `health_owed` INTEGER NOT NULL, PRIMARY KEY(`hike_id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `trail_points` (`id` TEXT NOT NULL, `hike_id` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `elevation` REAL, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `wikidata_id` TEXT, `sequence_index` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_trail_points_hike_id` ON `trail_points` (`hike_id`)",
            "CREATE TABLE IF NOT EXISTS `hike_photos` (`id` TEXT NOT NULL, `hike_id` TEXT NOT NULL, `place_id` TEXT, `file_path` TEXT NOT NULL, `thumbnail_path` TEXT NOT NULL, `captured_at` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `license` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_hike_photos_hike_id` ON `hike_photos` (`hike_id`)",
        )
    }
}
