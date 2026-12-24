package app.openhikes.core.location

import app.openhikes.core.database.RecordingStore
import app.openhikes.core.database.RestorableSession
import app.openhikes.core.database.SessionPoint
import app.openhikes.core.model.FixRejection
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.GeoEngine
import app.openhikes.core.rust.GeoRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Counts calls and measures with [measure], standing in for the Rust-backed engine. */
private class FakeGeoEngine(var measure: (GeoCoordinate, GeoCoordinate) -> Double) : GeoEngine {
    var distanceCalls = 0
    override val isNativeAvailable = true
    override fun coreVersion() = "fake"
    override fun calculateDistance(from: GeoCoordinate, to: GeoCoordinate): Double {
        distanceCalls++
        return measure(from, to)
    }
    override fun pathLength(coordinates: List<GeoCoordinate>) = error("not used by recording")
    override fun validateCoordinates(coordinates: List<GeoCoordinate>) = error("not used by recording")
    override fun projectToMercator(coordinate: GeoCoordinate) = error("not used by recording")
    override fun simplifyCoordinates(coordinates: List<GeoCoordinate>, epsilonMeters: Double) =
        error("not used by recording")
}

private class FakeStore : RecordingStore {
    var created: Pair<String, Long>? = null
    val points = mutableListOf<SessionPoint>()
    var lastStatus: RecordingStatus? = null
    var lastElapsedMs = 0L
    var lastDistance = 0.0
    var lastPointCount = 0
    var finalized: Finalized? = null
    var restorable: RestorableSession? = null
    var failAppends = false
    var failFinalize = false
    var failCreate = false
    var appendCalls = 0

    data class Finalized(val sessionId: String, val elapsedMs: Long, val distance: Double, val pointCount: Int)

    override suspend fun createSession(id: String, startedAtMs: Long) {
        if (failCreate) throw IllegalStateException("disk full")
        created = id to startedAtMs
    }

    override suspend fun appendPoints(
        sessionId: String,
        status: RecordingStatus,
        points: List<SessionPoint>,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    ) {
        appendCalls++
        if (failAppends) throw IllegalStateException("disk full")
        this.points += points
        lastStatus = status
        lastElapsedMs = elapsedMs
        lastDistance = distanceMeters
        lastPointCount = pointCount
    }

    override suspend fun updateStatus(
        sessionId: String,
        status: RecordingStatus,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    ) {
        lastStatus = status
        lastElapsedMs = elapsedMs
        lastDistance = distanceMeters
        lastPointCount = pointCount
    }

    override suspend fun finalizeSession(
        sessionId: String,
        endedAtMs: Long,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
        pendingPoints: List<SessionPoint>,
    ) {
        if (failFinalize) throw IllegalStateException("disk full")
        points += pendingPoints
        finalized = Finalized(sessionId, elapsedMs, distanceMeters, pointCount)
    }

    override suspend fun loadUnfinalizedSession() = restorable
    override suspend fun loadPoints(sessionId: String) = points.map { it.coordinate }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingControllerTest {

    private val engine = FakeGeoEngine { a, b -> Geodesy.distanceMeters(a, b) }
    private val store = FakeStore()
    private var clock = 10_000L
    private val controller = RecordingController(
        store = store,
        geo = GeoRepository(engine, UnconfinedTestDispatcher()),
        elapsedRealtimeMs = { clock },
        wallClockMs = { 1_700_000_000_000L },
        newSessionId = { "session-1" },
    )

    private val t0 = 1_700_000_000.0

    /** A fix [northMeters] north of the origin, [seconds] after t0. 1e-5 degrees of latitude is ~1.11 m. */
    private fun fix(
        northMeters: Double,
        seconds: Double,
        accuracy: Float? = 5f,
        speed: Float? = 1.2f,
    ) = RouteCoordinate(
        latitude = 47.0 + northMeters / 111_195.0,
        longitude = 11.0,
        timestampSeconds = t0 + seconds,
        horizontalAccuracyMeters = accuracy,
        speedMps = speed,
    )

    @Test
    fun startMovesFromIdleToRecordingAndCreatesTheSession() = runTest {
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
        assertThat(controller.start()).isTrue()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(controller.state.value.sessionId).isEqualTo("session-1")
        assertThat(store.created).isEqualTo("session-1" to 1_700_000_000_000L)
    }

    @Test
    fun invalidTransitionsAreRefusedAndChangeNothing() = runTest {
        assertThat(controller.pause()).isFalse()
        assertThat(controller.resume()).isFalse()
        assertThat(controller.stop()).isFalse()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)

        controller.start()
        assertThat(controller.start()).isFalse()
        assertThat(controller.resume()).isFalse()

        controller.pause()
        assertThat(controller.pause()).isFalse()
        assertThat(controller.start()).isFalse()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.PAUSED)
    }

    @Test
    fun firstFixIsAcceptedWithoutMeasuringAndLaterFixesAreMeasuredByTheEngine() = runTest {
        controller.start()
        assertThat(controller.onFix(fix(0.0, 0.0)).accepted).isTrue()
        assertThat(engine.distanceCalls).isEqualTo(0)

        // The engine is the only source of distance: a scripted 12.5 m must be what is counted.
        engine.measure = { _, _ -> 12.5 }
        assertThat(controller.onFix(fix(10.0, 5.0)).accepted).isTrue()
        assertThat(engine.distanceCalls).isEqualTo(1)
        assertThat(controller.state.value.distanceMeters).isEqualTo(12.5)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(2)
    }

    @Test
    fun distanceIsTheSumOfEngineMeasuredLegsBetweenAcceptedPoints() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.onFix(fix(10.0, 5.0))
        controller.onFix(fix(25.0, 10.0))
        assertThat(controller.state.value.distanceMeters).isWithin(0.5).of(25.0)
        assertThat(engine.distanceCalls).isEqualTo(2)
    }

    @Test
    fun invalidCoordinatesAreRejectedWithoutTouchingTheEngineOrTheStatistics() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        val bad = fix(10.0, 5.0).copy(latitude = Double.NaN)
        val outcome = controller.onFix(bad)
        assertThat(outcome.accepted).isFalse()
        assertThat(outcome.rejection).isEqualTo(FixRejection.INVALID_COORDINATE)
        assertThat(controller.onFix(fix(10.0, 6.0).copy(longitude = 200.0)).rejection)
            .isEqualTo(FixRejection.INVALID_COORDINATE)
        assertThat(engine.distanceCalls).isEqualTo(0)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
        assertThat(controller.state.value.currentLocation!!.latitude).isWithin(1e-9).of(47.0)
    }

    @Test
    fun duplicateAndOutOfOrderFixesAreRejected() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 10.0))
        assertThat(controller.onFix(fix(50.0, 10.0)).rejection).isEqualTo(FixRejection.NOT_AFTER_PREVIOUS)
        assertThat(controller.onFix(fix(50.0, 4.0)).rejection).isEqualTo(FixRejection.NOT_AFTER_PREVIOUS)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
        assertThat(controller.state.value.distanceMeters).isEqualTo(0.0)
    }

    @Test
    fun fixesTooCloseToTheLastPointAreRejectedAndStandingStillIsSampledEveryTenSeconds() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        assertThat(controller.onFix(fix(1.0, 1.0)).rejection).isEqualTo(FixRejection.TOO_CLOSE)
        assertThat(controller.onFix(fix(1.0, 9.0)).rejection).isEqualTo(FixRejection.TOO_CLOSE)
        assertThat(controller.onFix(fix(1.0, 10.5)).accepted).isTrue()
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(2)
    }

    @Test
    fun aGpsJumpIsRejectedAndTheNextGoodFixIsMeasuredFromTheLastAcceptedPoint() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.onFix(fix(10.0, 5.0))
        val jump = controller.onFix(fix(600.0, 7.0))
        assertThat(jump.rejection).isEqualTo(FixRejection.IMPLAUSIBLE_JUMP)
        assertThat(controller.state.value.distanceMeters).isWithin(0.5).of(10.0)

        assertThat(controller.onFix(fix(20.0, 10.0)).accepted).isTrue()
        assertThat(controller.state.value.distanceMeters).isWithin(0.5).of(20.0)
    }

    @Test
    fun aPoorAccuracyFixIsNotRecordedButStillReportsTheCurrentLocation() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        val outcome = controller.onFix(fix(20.0, 5.0, accuracy = 80f))
        assertThat(outcome.rejection).isEqualTo(FixRejection.POOR_ACCURACY)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
        assertThat(controller.state.value.horizontalAccuracyMeters).isEqualTo(80f)
    }

    @Test
    fun aGeoEngineFailureRejectsTheFixInsteadOfCrashing() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        engine.measure = { _, _ -> throw IllegalStateException("native failure") }
        val outcome = controller.onFix(fix(10.0, 5.0))
        assertThat(outcome.rejection).isEqualTo(FixRejection.GEO_ENGINE_ERROR)
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.RECORDING)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
    }

    @Test
    fun fixesAreIgnoredWhileIdleAndWhilePaused() = runTest {
        assertThat(controller.onFix(fix(0.0, 0.0))).isEqualTo(FixOutcome.IGNORED)
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.pause()
        assertThat(controller.onFix(fix(10.0, 5.0))).isEqualTo(FixOutcome.IGNORED)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
        assertThat(controller.state.value.distanceMeters).isEqualTo(0.0)
    }

    @Test
    fun resumeContinuesTheSameSessionAndTheGapAcrossThePauseIsNotCounted() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.onFix(fix(10.0, 5.0))
        val distanceBeforePause = controller.state.value.distanceMeters
        controller.pause()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.state.value.sessionId).isEqualTo("session-1")

        // The hiker was carried 5 km during the pause; that is not walked ground.
        val first = controller.onFix(fix(5_000.0, 600.0))
        assertThat(first.accepted).isTrue()
        assertThat(controller.state.value.distanceMeters).isEqualTo(distanceBeforePause)
        assertThat(store.points.last().coordinate.isPauseBoundary).isTrue()
        assertThat(store.points.map { it.coordinate.isPauseBoundary }.dropLast(1).none { it }).isTrue()

        controller.onFix(fix(5_010.0, 605.0))
        assertThat(controller.state.value.distanceMeters).isWithin(0.5).of(distanceBeforePause + 10.0)
    }

    @Test
    fun elapsedTimeAdvancesWhileRecordingAndStandsStillWhilePaused() = runTest {
        controller.start()
        clock += 5_000
        controller.onTick()
        assertThat(controller.state.value.elapsedSeconds).isEqualTo(5.0)

        controller.pause()
        clock += 60_000
        controller.onTick()
        assertThat(controller.state.value.elapsedSeconds).isEqualTo(5.0)

        controller.resume()
        clock += 3_000
        controller.onTick()
        assertThat(controller.state.value.elapsedSeconds).isEqualTo(8.0)
    }

    @Test
    fun pointsArePersistedIncrementallyInOrderWithTheirCounters() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        clock += 5_000
        controller.onFix(fix(10.0, 5.0))
        controller.onFix(fix(20.0, 10.0))

        assertThat(store.points.map { it.sequence }).containsExactly(0, 1, 2).inOrder()
        assertThat(store.points.map { it.coordinate.timestampSeconds })
            .containsExactly(t0, t0 + 5, t0 + 10).inOrder()
        assertThat(store.lastPointCount).isEqualTo(3)
        assertThat(store.lastDistance).isWithin(0.5).of(20.0)
        assertThat(store.lastElapsedMs).isEqualTo(5_000L)
        assertThat(store.lastStatus).isEqualTo(RecordingStatus.RECORDING)
    }

    @Test
    fun pauseAndResumeAreCheckpointed() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        clock += 4_000
        controller.pause()
        assertThat(store.lastStatus).isEqualTo(RecordingStatus.PAUSED)
        assertThat(store.lastElapsedMs).isEqualTo(4_000L)
        controller.resume()
        assertThat(store.lastStatus).isEqualTo(RecordingStatus.RECORDING)
    }

    @Test
    fun aStorageFailureIsReportedKeptInMemoryAndRetriedWithTheNextPoint() = runTest {
        controller.start()
        store.failAppends = true
        controller.onFix(fix(0.0, 0.0))
        assertThat(controller.state.value.error).isEqualTo(RecordingError.STORAGE_FAILURE)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)
        assertThat(store.points).isEmpty()

        store.failAppends = false
        controller.onFix(fix(10.0, 5.0))
        assertThat(controller.state.value.error).isNull()
        // Both points arrive, in order, in one retry.
        assertThat(store.points.map { it.sequence }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun aStartThatCannotCreateItsSessionDoesNotStartRecording() = runTest {
        store.failCreate = true
        assertThat(controller.start()).isFalse()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
        assertThat(controller.state.value.error).isEqualTo(RecordingError.STORAGE_FAILURE)
    }

    @Test
    fun stopFinalizesTheSessionWithItsTotalsAndReturnsToIdle() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        clock += 7_000
        controller.onFix(fix(30.0, 7.0))
        assertThat(controller.stop()).isTrue()

        val finalized = store.finalized!!
        assertThat(finalized.sessionId).isEqualTo("session-1")
        assertThat(finalized.pointCount).isEqualTo(2)
        assertThat(finalized.elapsedMs).isEqualTo(7_000L)
        assertThat(finalized.distance).isWithin(0.5).of(30.0)
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
        assertThat(controller.state.value.distanceMeters).isEqualTo(0.0)
        assertThat(controller.state.value.sessionId).isNull()
        // A new session can start afterwards.
        assertThat(controller.start()).isTrue()
    }

    @Test
    fun stopFromPausedFinalizesToo() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.pause()
        assertThat(controller.stop()).isTrue()
        assertThat(store.finalized!!.pointCount).isEqualTo(1)
    }

    @Test
    fun aFailedFinalizeKeepsTheSessionRecoverableAndPaused() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        store.failFinalize = true
        assertThat(controller.stop()).isFalse()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.PAUSED)
        assertThat(controller.state.value.error).isEqualTo(RecordingError.STORAGE_FAILURE)
        assertThat(controller.state.value.acceptedPointCount).isEqualTo(1)

        store.failFinalize = false
        assertThat(controller.stop()).isTrue()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
    }

    @Test
    fun restoreBringsBackAnUnfinalizedSessionAsPausedAndResumeContinuesIt() = runTest {
        val last = fix(100.0, 50.0)
        store.restorable = RestorableSession(
            id = "old-session",
            startedAtMs = 1L,
            status = RecordingStatus.RECORDING,
            elapsedMs = 90_000L,
            distanceMeters = 123.0,
            pointCount = 8,
            lastPoint = last,
        )
        assertThat(controller.restore()).isTrue()
        val state = controller.state.value
        assertThat(state.status).isEqualTo(RecordingStatus.PAUSED)
        assertThat(state.isRecovered).isTrue()
        assertThat(state.sessionId).isEqualTo("old-session")
        assertThat(state.distanceMeters).isEqualTo(123.0)
        assertThat(state.acceptedPointCount).isEqualTo(8)
        assertThat(state.elapsedSeconds).isEqualTo(90.0)
        assertThat(state.currentLocation).isEqualTo(last)

        assertThat(controller.start()).isFalse()
        assertThat(controller.resume()).isTrue()
        assertThat(controller.state.value.isRecovered).isFalse()
        // The device may have moved a long way since the last checkpoint: the first fix is a gap.
        controller.onFix(fix(4_000.0, 4_000.0))
        assertThat(controller.state.value.distanceMeters).isEqualTo(123.0)
        assertThat(store.points.single().sequence).isEqualTo(8)
    }

    @Test
    fun restoreDoesNothingWhenThereIsNothingToRestore() = runTest {
        assertThat(controller.restore()).isFalse()
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
    }

    @Test
    fun aMissingGpsSignalIsReportedAndClearsWithTheNextFix() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        clock += RecordingController.NO_SIGNAL_AFTER_MS + 1
        controller.onTick()
        assertThat(controller.state.value.error).isEqualTo(RecordingError.NO_GPS_SIGNAL)

        controller.onFix(fix(10.0, 20.0))
        assertThat(controller.state.value.error).isNull()
    }

    @Test
    fun aDisabledGpsProviderIsReportedAndClearsWhenItIsEnabled() = runTest {
        controller.start()
        controller.onProviderEnabledChanged(false)
        assertThat(controller.state.value.error).isEqualTo(RecordingError.LOCATION_DISABLED)
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.RECORDING)
        controller.onProviderEnabledChanged(true)
        assertThat(controller.state.value.error).isNull()
    }

    @Test
    fun failPausesTheSessionWithTheReasonAndResumeClearsIt() = runTest {
        controller.start()
        controller.onFix(fix(0.0, 0.0))
        controller.fail(RecordingError.PERMISSION_REVOKED)
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.PAUSED)
        assertThat(controller.state.value.error).isEqualTo(RecordingError.PERMISSION_REVOKED)
        assertThat(store.lastStatus).isEqualTo(RecordingStatus.PAUSED)

        controller.resume()
        assertThat(controller.state.value.error).isNull()
    }

    @Test
    fun failWhileIdleReportsTheErrorUntilTheNextStart() = runTest {
        controller.fail(RecordingError.PERMISSION_DENIED)
        assertThat(controller.state.value.status).isEqualTo(RecordingStatus.IDLE)
        assertThat(controller.state.value.error).isEqualTo(RecordingError.PERMISSION_DENIED)
        controller.start()
        assertThat(controller.state.value.error).isNull()
    }
}
