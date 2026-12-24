package app.openhikes.core.location

import app.openhikes.core.database.RecordingStore
import app.openhikes.core.database.SessionPoint
import app.openhikes.core.model.FixRejection
import app.openhikes.core.model.RecordingError
import app.openhikes.core.model.RecordingFixPolicy
import app.openhikes.core.model.RecordingState
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.GeoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** What [RecordingController.onFix] did with a GPS fix. */
data class FixOutcome(val accepted: Boolean, val rejection: FixRejection? = null) {
    companion object {
        val ACCEPTED = FixOutcome(accepted = true)
        /** The fix arrived while no recording was capturing, so it was not considered. */
        val IGNORED = FixOutcome(accepted = false)
    }
}

/**
 * Owns the recording session: the state machine (IDLE → RECORDING ⇄ PAUSED → IDLE), the fix
 * filtering, the running statistics and their persistence. It has no Android dependencies, so the
 * whole recording behaviour is unit-testable on the host JVM.
 *
 * - **One distance algorithm**: leg lengths come from [GeoRepository] (Rust-backed), once per
 *   candidate fix and never for the first fix or the first fix after a resume; the same value feeds
 *   both the acceptance policy and the running total.
 * - **Serialized**: every mutation holds one mutex, so fixes are processed in arrival order and a
 *   late fix cannot slip in after a pause.
 * - **Off the main thread**: nothing here touches the main thread; the geographic engine and the
 *   store switch to their own dispatchers.
 * - **Elapsed time** is read from [elapsedRealtimeMs], which must keep counting while the device
 *   sleeps (`SystemClock.elapsedRealtime`).
 */
class RecordingController(
    private val store: RecordingStore,
    private val geo: GeoRepository,
    private val elapsedRealtimeMs: () -> Long,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(RecordingState())

    /** The single source of truth the UI and the notification observe. */
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private var status = RecordingStatus.IDLE
    private var sessionId: String? = null
    private var activeMs = 0L
    private var segmentStartMs: Long? = null
    private var distanceMeters = 0.0
    private var pointCount = 0
    private var nextSequence = 0
    private var lastAccepted: RouteCoordinate? = null
    private var resumeBoundaryPending = false
    private var currentLocation: RouteCoordinate? = null
    private var lastFixAtMs = 0L
    private var recovered = false
    private val unsaved = ArrayList<SessionPoint>()

    private var pauseError: RecordingError? = null
    private var storageFailed = false
    private var providerDisabled = false
    private var signalLost = false

    /**
     * Restores a session the process ended without finalizing, as PAUSED: the time since its last
     * checkpoint was not recorded, and the hiker decides whether to resume or stop.
     */
    suspend fun restore(): Boolean = mutex.withLock {
        if (status != RecordingStatus.IDLE) return false
        val session = try {
            store.loadUnfinalizedSession()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageFailed = true
            publish()
            return false
        } ?: return false

        resetSession()
        sessionId = session.id
        activeMs = session.elapsedMs
        distanceMeters = session.distanceMeters
        pointCount = session.pointCount
        nextSequence = session.pointCount
        lastAccepted = session.lastPoint
        currentLocation = session.lastPoint
        status = RecordingStatus.PAUSED
        // Whatever happened between the last checkpoint and now is a gap, not a leg.
        resumeBoundaryPending = true
        recovered = true
        publish()
        true
    }

    /** Starts a new session. Refused unless IDLE. */
    suspend fun start(): Boolean = mutex.withLock {
        if (status != RecordingStatus.IDLE) return false
        resetSession()
        val id = newSessionId()
        val wall = wallClockMs()
        try {
            store.createSession(id, wall)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageFailed = true
            publish()
            return false
        }
        sessionId = id
        val now = elapsedRealtimeMs()
        segmentStartMs = now
        lastFixAtMs = now
        status = RecordingStatus.RECORDING
        publish()
        true
    }

    /** Pauses an active recording. Refused unless RECORDING. */
    suspend fun pause(): Boolean = mutex.withLock { pauseLocked() }

    /** Resumes the same session. Refused unless PAUSED. */
    suspend fun resume(): Boolean = mutex.withLock {
        if (status != RecordingStatus.PAUSED) return false
        val now = elapsedRealtimeMs()
        segmentStartMs = now
        lastFixAtMs = now
        pauseError = null
        providerDisabled = false
        signalLost = false
        recovered = false
        status = RecordingStatus.RECORDING
        persistStatus()
        publish()
        true
    }

    /**
     * Finalizes the session and returns to IDLE. Refused unless RECORDING or PAUSED. If the store
     * fails the session stays PAUSED, still recoverable, with [RecordingError.STORAGE_FAILURE].
     */
    suspend fun stop(): Boolean = mutex.withLock {
        if (status == RecordingStatus.IDLE) return false
        val id = sessionId ?: return false
        if (status == RecordingStatus.RECORDING) closeSegment()
        try {
            store.finalizeSession(
                sessionId = id,
                endedAtMs = wallClockMs(),
                elapsedMs = activeMs,
                distanceMeters = distanceMeters,
                pointCount = pointCount,
                pendingPoints = unsaved.toList(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = RecordingStatus.PAUSED
            resumeBoundaryPending = true
            storageFailed = true
            publish()
            return false
        }
        resetSession()
        status = RecordingStatus.IDLE
        publish()
        true
    }

    /** Pauses the session because capture cannot continue, and reports why. */
    suspend fun fail(error: RecordingError) = mutex.withLock {
        if (status == RecordingStatus.RECORDING) pauseLocked()
        pauseError = error
        publish()
    }

    /** Reports whether the GPS provider is enabled; a disabled provider is a temporary condition. */
    suspend fun onProviderEnabledChanged(enabled: Boolean) = mutex.withLock {
        if (status != RecordingStatus.RECORDING) return@withLock
        providerDisabled = !enabled
        publish()
    }

    /** Called about once a second while capturing: advances elapsed time and detects a lost signal. */
    suspend fun onTick() = mutex.withLock {
        if (status != RecordingStatus.RECORDING) return@withLock
        if (elapsedRealtimeMs() - lastFixAtMs >= NO_SIGNAL_AFTER_MS) signalLost = true
        publish()
    }

    /** Considers one GPS fix: filters it, measures it with the Rust engine, persists it, updates the state. */
    suspend fun onFix(fix: RouteCoordinate): FixOutcome = mutex.withLock {
        if (status != RecordingStatus.RECORDING) return FixOutcome.IGNORED
        val id = sessionId ?: return FixOutcome.IGNORED
        val previous = lastAccepted

        val early = RecordingFixPolicy.precheck(fix, previous)
        val usable = early != FixRejection.INVALID_COORDINATE && early != FixRejection.INVALID_TIMESTAMP
        if (usable) {
            // The receiver is alive, even if this fix is not good enough to record.
            currentLocation = fix
            lastFixAtMs = elapsedRealtimeMs()
            signalLost = false
            providerDisabled = false
        }
        if (early != null) {
            publish()
            return FixOutcome(accepted = false, rejection = early)
        }

        val isResumeBoundary = resumeBoundaryPending && previous != null
        var leg = 0.0
        if (previous != null && !isResumeBoundary) {
            leg = geo.calculateLegDistance(previous.geoCoordinate, fix.geoCoordinate).getOrElse { e ->
                if (e is CancellationException) throw e
                publish()
                return FixOutcome(accepted = false, rejection = FixRejection.GEO_ENGINE_ERROR)
            }
            val rejection = RecordingFixPolicy.check(fix, previous, leg)
            if (rejection != null) {
                publish()
                return FixOutcome(accepted = false, rejection = rejection)
            }
        }

        val accepted = fix.copy(isPauseBoundary = isResumeBoundary)
        distanceMeters += leg
        lastAccepted = accepted
        resumeBoundaryPending = false
        unsaved.add(SessionPoint(nextSequence, accepted))
        nextSequence++
        pointCount++
        flushUnsaved(id, RecordingStatus.RECORDING)
        publish()
        FixOutcome.ACCEPTED
    }

    private suspend fun pauseLocked(): Boolean {
        if (status != RecordingStatus.RECORDING) return false
        closeSegment()
        status = RecordingStatus.PAUSED
        // Fixes taken after the resume are a new run: the leg from the last point before the
        // pause is a gap the hiker may have been carried across, not ground walked.
        resumeBoundaryPending = true
        signalLost = false
        providerDisabled = false
        persistStatus()
        publish()
        return true
    }

    private fun closeSegment() {
        segmentStartMs?.let { activeMs += (elapsedRealtimeMs() - it).coerceAtLeast(0L) }
        segmentStartMs = null
    }

    private fun elapsedMs(): Long {
        val open = segmentStartMs?.let { (elapsedRealtimeMs() - it).coerceAtLeast(0L) } ?: 0L
        return activeMs + open
    }

    /** Writes the unsaved points with the counters; on failure keeps them for the next attempt. */
    private suspend fun flushUnsaved(id: String, writeStatus: RecordingStatus) {
        try {
            store.appendPoints(id, writeStatus, unsaved.toList(), elapsedMs(), distanceMeters, pointCount)
            unsaved.clear()
            storageFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageFailed = true
        }
    }

    private suspend fun persistStatus() {
        val id = sessionId ?: return
        if (unsaved.isNotEmpty()) {
            flushUnsaved(id, status)
            return
        }
        try {
            store.updateStatus(id, status, elapsedMs(), distanceMeters, pointCount)
            storageFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            storageFailed = true
        }
    }

    private fun resetSession() {
        sessionId = null
        activeMs = 0L
        segmentStartMs = null
        distanceMeters = 0.0
        pointCount = 0
        nextSequence = 0
        lastAccepted = null
        resumeBoundaryPending = false
        currentLocation = null
        lastFixAtMs = 0L
        recovered = false
        unsaved.clear()
        pauseError = null
        storageFailed = false
        providerDisabled = false
        signalLost = false
    }

    private fun publish() {
        _state.value = RecordingState(
            status = status,
            sessionId = sessionId,
            distanceMeters = distanceMeters,
            elapsedSeconds = elapsedMs() / 1000.0,
            acceptedPointCount = pointCount,
            currentLocation = currentLocation,
            horizontalAccuracyMeters = currentLocation?.horizontalAccuracyMeters,
            error = pauseError
                ?: RecordingError.STORAGE_FAILURE.takeIf { storageFailed }
                ?: RecordingError.LOCATION_DISABLED.takeIf { providerDisabled }
                ?: RecordingError.NO_GPS_SIGNAL.takeIf { signalLost },
            isRecovered = recovered,
        )
    }

    companion object {
        /** No fix for this long while recording is reported as [RecordingError.NO_GPS_SIGNAL]. */
        const val NO_SIGNAL_AFTER_MS = 15_000L
    }
}
