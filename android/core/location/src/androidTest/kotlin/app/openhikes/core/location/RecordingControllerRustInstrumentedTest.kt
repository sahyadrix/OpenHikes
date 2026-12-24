package app.openhikes.core.location

import android.content.Context
import android.os.SystemClock
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RoomRecordingStore
import app.openhikes.core.model.FixRejection
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.GeoRepository
import app.openhikes.core.rust.RustGeoEngine
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The recording controller with the real Rust geographic engine (through UniFFI) and a real Room
 * database, on a device. The distance asserted here can only have come from the native library.
 */
@RunWith(AndroidJUnit4::class)
class RecordingControllerRustInstrumentedTest {

    private lateinit var context: Context
    private lateinit var database: OpenHikesDatabase
    private lateinit var engine: RustGeoEngine
    private var clockMs = 1_000L

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        engine = RustGeoEngine()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun newController(): RecordingController = RecordingController(
        store = RoomRecordingStore(database),
        geo = GeoRepository(engine),
        elapsedRealtimeMs = { clockMs },
    )

    private fun fix(index: Int, latitude: Double = 47.0 + index * 1e-4, accuracy: Float = 5f) = RouteCoordinate(
        latitude = latitude,
        longitude = 11.0,
        altitudeMeters = 1500.0,
        timestampSeconds = 1_700_000_000.0 + index * 5.0,
        horizontalAccuracyMeters = accuracy,
        speedMps = null,
    )

    @Test
    fun nativeEngineIsLoadedAndDistanceComesFromRust() = runBlocking {
        assertThat(engine.isNativeAvailable).isTrue()
        val controller = newController()
        assertThat(controller.start()).isTrue()

        val fixes = (0..4).map { fix(it) }
        fixes.forEach { assertThat(controller.onFix(it).accepted).isTrue() }

        val expected = (1..4).sumOf {
            engine.calculateDistance(fixes[it - 1].geoCoordinate, fixes[it].geoCoordinate)
        }
        val state = controller.state.value
        assertThat(state.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(state.acceptedPointCount).isEqualTo(5)
        assertThat(state.distanceMeters).isWithin(1e-6).of(expected)
        // 4 legs of 1e-4 degrees of latitude: about 44.5 m.
        assertThat(state.distanceMeters).isWithin(1.0).of(44.5)
    }

    @Test
    fun invalidDuplicateAndJumpFixesAreRejectedAndDoNotChangeDistance() = runBlocking {
        val controller = newController()
        controller.start()
        controller.onFix(fix(0))
        controller.onFix(fix(1))
        val before = controller.state.value

        val invalid = controller.onFix(fix(2, latitude = 91.0))
        val duplicate = controller.onFix(fix(1))
        // 0.01 degrees (~1.1 km) in 5 s is far beyond walking speed.
        val jump = controller.onFix(fix(2, latitude = 47.01))

        assertThat(invalid.rejection).isEqualTo(FixRejection.INVALID_COORDINATE)
        assertThat(duplicate.accepted).isFalse()
        assertThat(jump.rejection).isNotNull()
        val after = controller.state.value
        assertThat(after.acceptedPointCount).isEqualTo(before.acceptedPointCount)
        assertThat(after.distanceMeters).isEqualTo(before.distanceMeters)
    }

    @Test
    fun pauseAddsNoDistanceAndResumeContinuesTheSameSession() = runBlocking {
        val controller = newController()
        controller.start()
        controller.onFix(fix(0))
        controller.onFix(fix(1))
        val sessionId = controller.state.value.sessionId
        val distanceAtPause = controller.state.value.distanceMeters

        assertThat(controller.pause()).isTrue()
        // A fix that arrives while paused is ignored.
        assertThat(controller.onFix(fix(2)).accepted).isFalse()
        assertThat(controller.state.value.distanceMeters).isEqualTo(distanceAtPause)

        assertThat(controller.resume()).isTrue()
        // The first fix after the resume is far away: it starts a new run, no leg is measured.
        assertThat(controller.onFix(fix(30, latitude = 47.05)).accepted).isTrue()
        assertThat(controller.state.value.distanceMeters).isEqualTo(distanceAtPause)
        assertThat(controller.state.value.sessionId).isEqualTo(sessionId)

        // From there on distance accumulates again.
        assertThat(controller.onFix(fix(31, latitude = 47.05 + 1e-4)).accepted).isTrue()
        assertThat(controller.state.value.distanceMeters).isGreaterThan(distanceAtPause)
    }

    @Test
    fun elapsedTimeFollowsTheMonotonicClockAndSkipsPausedTime() = runBlocking {
        val controller = newController()
        controller.start()
        clockMs += 10_000
        controller.onTick()
        assertThat(controller.state.value.elapsedSeconds).isWithin(0.001).of(10.0)

        controller.pause()
        clockMs += 60_000
        controller.resume()
        clockMs += 5_000
        controller.onTick()
        assertThat(controller.state.value.elapsedSeconds).isWithin(0.001).of(15.0)
    }

    @Test
    fun stopFinalizesTheSessionAndAddsTheHikeToTheLibrary() = runBlocking {
        val controller = newController()
        controller.start()
        (0..3).forEach { controller.onFix(fix(it)) }
        val distance = controller.state.value.distanceMeters
        val sessionId = requireNotNull(controller.state.value.sessionId)

        assertThat(controller.stop()).isTrue()

        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
        assertThat(RoomRecordingStore(database).loadUnfinalizedSession()).isNull()
        assertThat(RoomRecordingStore(database).loadPoints(sessionId)).hasSize(4)
        val db = database.openHelper.readableDatabase
        db.query("SELECT COUNT(*) FROM hikes").use {
            it.moveToFirst()
            assertThat(it.getInt(0)).isEqualTo(1)
        }
        db.query("SELECT distance_meters, status FROM recording_sessions WHERE id = ?", arrayOf(sessionId)).use {
            it.moveToFirst()
            assertThat(it.getDouble(0)).isWithin(1e-6).of(distance)
            assertThat(it.getString(1)).isEqualTo("FINALIZED")
        }
    }

    @Test
    fun aSessionLeftBehindIsRestoredAsPausedByANewController() = runBlocking {
        val first = newController()
        first.start()
        (0..3).forEach { first.onFix(fix(it)) }
        val distance = first.state.value.distanceMeters
        val sessionId = first.state.value.sessionId
        clockMs += 8_000
        first.pause()
        // The process ends here: a new controller is built over the same database.

        val second = newController()
        assertThat(second.restore()).isTrue()
        val state = second.state.value
        assertThat(state.status).isEqualTo(RecordingStatus.PAUSED)
        assertThat(state.isRecovered).isTrue()
        assertThat(state.sessionId).isEqualTo(sessionId)
        assertThat(state.acceptedPointCount).isEqualTo(4)
        assertThat(state.distanceMeters).isWithin(1e-6).of(distance)
        assertThat(state.elapsedSeconds).isWithin(0.001).of(8.0)

        // It can be resumed and carries on counting points from where it stopped.
        assertThat(second.resume()).isTrue()
        assertThat(second.onFix(fix(40, latitude = 47.2)).accepted).isTrue()
        assertThat(second.state.value.acceptedPointCount).isEqualTo(5)
        assertThat(second.state.value.distanceMeters).isWithin(1e-6).of(distance)
    }
}
