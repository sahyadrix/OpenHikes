package app.openhikes.core.model

import kotlin.math.abs
import kotlin.math.max

/** Lifecycle of a hike recording. */
enum class RecordingStatus {
    IDLE,
    RECORDING,
    PAUSED,
}

/** Why a recording is degraded or stopped capturing. Surfaced to the UI as the error state. */
enum class RecordingError {
    /** The permission needed to record was never granted (or only approximate location was). */
    PERMISSION_DENIED,

    /** A permission was withdrawn while a session existed; the session was paused. */
    PERMISSION_REVOKED,

    /** The GPS provider is switched off in system settings. Recording resumes when it is switched on. */
    LOCATION_DISABLED,

    /** No fix has arrived for a while (tunnel, dense cover). Clears by itself with the next fix. */
    NO_GPS_SIGNAL,

    /** Accepted points could not be written to the database; they are kept in memory and retried. */
    STORAGE_FAILURE,

    /** The recording service stopped or failed unexpectedly; the session was paused. */
    SERVICE_FAILURE,
}

/** Live, observable state of the recording shown by the UI and the notification. */
data class RecordingState(
    val status: RecordingStatus = RecordingStatus.IDLE,
    val sessionId: String? = null,
    val distanceMeters: Double = 0.0,
    val elapsedSeconds: Double = 0.0,
    val acceptedPointCount: Int = 0,
    val currentLocation: RouteCoordinate? = null,
    val horizontalAccuracyMeters: Float? = null,
    val error: RecordingError? = null,
    /** True when this session was restored from the database after the process had ended. */
    val isRecovered: Boolean = false,
) {
    val canStart: Boolean get() = status == RecordingStatus.IDLE
    val canPause: Boolean get() = status == RecordingStatus.RECORDING
    val canResume: Boolean get() = status == RecordingStatus.PAUSED
    val canStop: Boolean get() = status != RecordingStatus.IDLE
}

/** Why a GPS fix was not added to the recording. */
enum class FixRejection {
    INVALID_COORDINATE,
    INVALID_TIMESTAMP,
    POOR_ACCURACY,

    /** Same or older timestamp than the last accepted point: a duplicate or out-of-order fix. */
    NOT_AFTER_PREVIOUS,

    /** Implied speed no walk supports and the receiver's own speed does not bear it out. */
    IMPLAUSIBLE_JUMP,

    /** Closer to the last accepted point than the receiver can resolve. */
    TOO_CLOSE,

    /** The geographic engine failed to measure the leg. */
    GEO_ENGINE_ERROR,
}

/**
 * Fix acceptance rules, ported from the Swift `RecordingFixPolicy`
 * (accuracy 50 m, 8 m/s on-foot speed, 5 m minimum displacement, 10 s maximum interval).
 *
 * The policy never measures distance: callers pass in the leg length computed by the Rust-backed
 * geographic engine, so there is exactly one distance algorithm. The Swift bearing-change
 * exception is not ported (the Android fix model carries no course).
 */
object RecordingFixPolicy {
    const val MAX_HORIZONTAL_ACCURACY_METERS = 50f
    const val MAX_ON_FOOT_SPEED_MPS = 8.0
    const val MIN_DISPLACEMENT_METERS = 5.0
    const val MAX_INTERVAL_SECONDS = 10.0
    private const val DISPLACEMENT_GATE_FRACTION = 0.5
    private const val SPEED_TOLERANCE_BASE = 2.0
    private const val SPEED_TOLERANCE_FRACTION = 0.35

    /**
     * Checks that need no distance: coordinate range, timestamp, accuracy and ordering.
     * Returns the reason to reject, or `null` when the fix needs the displacement checks.
     */
    fun precheck(fix: RouteCoordinate, previous: RouteCoordinate?): FixRejection? {
        if (!fix.latitude.isFinite() || fix.latitude !in -90.0..90.0 ||
            !fix.longitude.isFinite() || fix.longitude !in -180.0..180.0
        ) {
            return FixRejection.INVALID_COORDINATE
        }
        val ts = fix.timestampSeconds
        if (ts == null || !ts.isFinite() || ts <= 0.0) return FixRejection.INVALID_TIMESTAMP

        val accuracy = fix.horizontalAccuracyMeters
        if (accuracy != null && (accuracy.isNaN() || accuracy < 0f || accuracy > MAX_HORIZONTAL_ACCURACY_METERS)) {
            return FixRejection.POOR_ACCURACY
        }

        val previousTs = previous?.timestampSeconds
        if (previousTs != null && ts <= previousTs) return FixRejection.NOT_AFTER_PREVIOUS
        return null
    }

    /**
     * Displacement checks for a fix that passed [precheck], given the measured distance from
     * [previous] to [fix]. Returns the reason to reject, or `null` to accept.
     */
    fun check(fix: RouteCoordinate, previous: RouteCoordinate, displacementMeters: Double): FixRejection? {
        if (!displacementMeters.isFinite() || displacementMeters < 0.0) return FixRejection.GEO_ENGINE_ERROR
        val interval = (fix.timestampSeconds ?: return FixRejection.INVALID_TIMESTAMP) -
            (previous.timestampSeconds ?: return FixRejection.INVALID_TIMESTAMP)
        if (interval <= 0.0) return FixRejection.NOT_AFTER_PREVIOUS

        val impliedSpeed = displacementMeters / interval
        if (impliedSpeed > MAX_ON_FOOT_SPEED_MPS &&
            interval < MAX_INTERVAL_SECONDS &&
            !reportedSpeedCorroborates(fix.speedMps, impliedSpeed)
        ) {
            return FixRejection.IMPLAUSIBLE_JUMP
        }

        val gate = max(MIN_DISPLACEMENT_METERS, (fix.horizontalAccuracyMeters ?: 0f) * DISPLACEMENT_GATE_FRACTION)
        return if (displacementMeters >= gate || interval >= MAX_INTERVAL_SECONDS) null else FixRejection.TOO_CLOSE
    }

    /** Whether the receiver-reported speed bears out the implied speed (Swift `reportedSpeed`). */
    internal fun reportedSpeedCorroborates(reported: Float?, implied: Double): Boolean {
        if (reported == null || reported < 0f || !implied.isFinite()) return false
        val tolerance = max(SPEED_TOLERANCE_BASE, implied * SPEED_TOLERANCE_FRACTION)
        return abs(reported.toDouble() - implied) <= tolerance
    }
}
