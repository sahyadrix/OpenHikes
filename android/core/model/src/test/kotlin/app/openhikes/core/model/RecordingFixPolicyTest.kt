package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingFixPolicyTest {

    private fun fix(
        lat: Double = 47.0,
        lon: Double = 11.0,
        ts: Double? = 1_700_000_100.0,
        accuracy: Float? = 5f,
        speed: Float? = 1f,
    ) = RouteCoordinate(
        latitude = lat,
        longitude = lon,
        timestampSeconds = ts,
        horizontalAccuracyMeters = accuracy,
        speedMps = speed,
    )

    private val previous = fix(ts = 1_700_000_000.0)

    @Test
    fun precheckAcceptsFirstGoodFix() {
        assertThat(RecordingFixPolicy.precheck(fix(), previous = null)).isNull()
    }

    @Test
    fun precheckRejectsInvalidCoordinates() {
        listOf(
            fix(lat = Double.NaN),
            fix(lat = 90.5),
            fix(lat = -91.0),
            fix(lon = Double.POSITIVE_INFINITY),
            fix(lon = 180.1),
            fix(lon = -181.0),
        ).forEach { assertThat(RecordingFixPolicy.precheck(it, null)).isEqualTo(FixRejection.INVALID_COORDINATE) }
    }

    @Test
    fun precheckRejectsMissingOrNonsenseTimestamp() {
        assertThat(RecordingFixPolicy.precheck(fix(ts = null), null)).isEqualTo(FixRejection.INVALID_TIMESTAMP)
        assertThat(RecordingFixPolicy.precheck(fix(ts = 0.0), null)).isEqualTo(FixRejection.INVALID_TIMESTAMP)
        assertThat(RecordingFixPolicy.precheck(fix(ts = Double.NaN), null)).isEqualTo(FixRejection.INVALID_TIMESTAMP)
    }

    @Test
    fun precheckRejectsPoorAccuracyButAllowsUnknown() {
        assertThat(RecordingFixPolicy.precheck(fix(accuracy = 50.1f), null)).isEqualTo(FixRejection.POOR_ACCURACY)
        assertThat(RecordingFixPolicy.precheck(fix(accuracy = -1f), null)).isEqualTo(FixRejection.POOR_ACCURACY)
        assertThat(RecordingFixPolicy.precheck(fix(accuracy = 50f), null)).isNull()
        assertThat(RecordingFixPolicy.precheck(fix(accuracy = null), null)).isNull()
    }

    @Test
    fun precheckRejectsDuplicateAndOutOfOrderTimestamps() {
        assertThat(RecordingFixPolicy.precheck(fix(ts = 1_700_000_000.0), previous))
            .isEqualTo(FixRejection.NOT_AFTER_PREVIOUS)
        assertThat(RecordingFixPolicy.precheck(fix(ts = 1_699_999_990.0), previous))
            .isEqualTo(FixRejection.NOT_AFTER_PREVIOUS)
        assertThat(RecordingFixPolicy.precheck(fix(ts = 1_700_000_001.0), previous)).isNull()
    }

    @Test
    fun checkRejectsImplausibleJumpUnlessReceiverSpeedBearsItOut() {
        // 100 m in 5 s = 20 m/s, over the 8 m/s on-foot limit.
        val jump = fix(ts = 1_700_000_005.0, speed = 1f)
        assertThat(RecordingFixPolicy.check(jump, previous, 100.0)).isEqualTo(FixRejection.IMPLAUSIBLE_JUMP)
        // The receiver reports ~20 m/s too: a vehicle, and the speed corroborates.
        val driven = fix(ts = 1_700_000_005.0, speed = 19f)
        assertThat(RecordingFixPolicy.check(driven, previous, 100.0)).isNull()
        // No reported speed bears out nothing.
        val unknown = fix(ts = 1_700_000_005.0, speed = null)
        assertThat(RecordingFixPolicy.check(unknown, previous, 100.0)).isEqualTo(FixRejection.IMPLAUSIBLE_JUMP)
    }

    @Test
    fun checkDoesNotLockOutARecordingAfterALongGap() {
        // 2000 m after 12 s is far too fast for a walk, but the interval is past the 10 s limit,
        // so a bad anchor cannot lock the recording out.
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_012.0), previous, 2000.0)).isNull()
    }

    @Test
    fun checkRejectsFixesCloserThanTheReceiverCanResolve() {
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_002.0), previous, 3.0)).isEqualTo(FixRejection.TOO_CLOSE)
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_002.0), previous, 5.0)).isNull()
        // The gate grows with the reported accuracy: half of 30 m.
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_002.0, accuracy = 30f), previous, 10.0))
            .isEqualTo(FixRejection.TOO_CLOSE)
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_002.0, accuracy = 30f), previous, 15.0)).isNull()
        // Standing still is still recorded, but only every 10 s.
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_010.0), previous, 0.5)).isNull()
    }

    @Test
    fun checkRejectsAnInvalidMeasurement() {
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_005.0), previous, Double.NaN))
            .isEqualTo(FixRejection.GEO_ENGINE_ERROR)
        assertThat(RecordingFixPolicy.check(fix(ts = 1_700_000_005.0), previous, -1.0))
            .isEqualTo(FixRejection.GEO_ENGINE_ERROR)
    }

    @Test
    fun recordingStateTransitionsAreDerivedFromStatus() {
        val idle = RecordingState()
        assertThat(idle.canStart).isTrue()
        assertThat(idle.canPause).isFalse()
        assertThat(idle.canResume).isFalse()
        assertThat(idle.canStop).isFalse()

        val recording = RecordingState(status = RecordingStatus.RECORDING)
        assertThat(recording.canStart).isFalse()
        assertThat(recording.canPause).isTrue()
        assertThat(recording.canResume).isFalse()
        assertThat(recording.canStop).isTrue()

        val paused = RecordingState(status = RecordingStatus.PAUSED)
        assertThat(paused.canStart).isFalse()
        assertThat(paused.canPause).isFalse()
        assertThat(paused.canResume).isTrue()
        assertThat(paused.canStop).isTrue()
    }
}
