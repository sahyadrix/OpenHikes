package app.openhikes.core.gpx

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Observable state of the GPX export. No state holds file bytes: the largest thing in one is the
 * result's counts and file name.
 */
sealed interface GpxExportState {
    /** Nothing is happening and nothing is waiting to be acknowledged. */
    data object Idle : GpxExportState

    data object Loading : GpxExportState
    data object Validating : GpxExportState
    data object Serializing : GpxExportState
    data object Writing : GpxExportState

    /** [result] stays until [GpxExportController.acknowledge] (or the next export). */
    data class Completed(val result: GpxExportResult) : GpxExportState

    data class Failed(val failure: GpxExportFailure) : GpxExportState

    /** The export was cancelled. The sink was told to remove anything it had started. */
    data object Cancelled : GpxExportState
}

/** True while a hike is being read, validated, serialized or written. */
val GpxExportState.isRunning: Boolean
    get() = this is GpxExportState.Loading || this is GpxExportState.Validating ||
        this is GpxExportState.Serializing || this is GpxExportState.Writing

/**
 * Runs exports one at a time on [scope] (the process, not an Activity), so a configuration change
 * neither stops an export nor starts it twice. The state is in memory only: an export is not
 * resumed after the process dies.
 */
class GpxExportController(
    private val exporter: GpxExporter,
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<GpxExportState>(GpxExportState.Idle)
    val state: StateFlow<GpxExportState> = _state.asStateFlow()

    private var job: Job? = null

    /**
     * Starts exporting [hikeId] to [sink]. Returns `false`, changing nothing, when an export is
     * already running: two exports can never write at once.
     */
    fun start(hikeId: String, sink: GpxSink): Boolean = synchronized(lock) {
        if (_state.value.isRunning) return false
        _state.value = GpxExportState.Loading
        // ATOMIC: a cancel that arrives before the first instruction still runs the body, which
        // then ends at its first suspension point with state Cancelled.
        job = scope.launch(start = CoroutineStart.ATOMIC) { run(hikeId, sink) }
        true
    }

    /**
     * Cancels the running export, at any stage: the sink stops promptly and cleans up. Returns
     * `false` when none is running. Rust serialization cannot be interrupted, so a cancel during it
     * takes effect when it returns, before the destination is touched.
     */
    fun cancel(): Boolean = synchronized(lock) {
        val running = job ?: return false
        if (!_state.value.isRunning) return false
        running.cancel()
        true
    }

    /** Dismisses a Completed, Failed or Cancelled state. */
    fun acknowledge() {
        synchronized(lock) {
            val state = _state.value
            if (state is GpxExportState.Completed || state is GpxExportState.Failed || state == GpxExportState.Cancelled) {
                _state.value = GpxExportState.Idle
            }
        }
    }

    private suspend fun run(hikeId: String, sink: GpxSink) {
        val observer = GpxExportObserver { stage ->
            synchronized(lock) {
                // A stage report that arrives after a cancel must not turn Cancelled back into running.
                if (job?.isCancelled == true) return@GpxExportObserver
                _state.value = when (stage) {
                    GpxExportStage.LOADING -> GpxExportState.Loading
                    GpxExportStage.VALIDATING -> GpxExportState.Validating
                    GpxExportStage.SERIALIZING -> GpxExportState.Serializing
                    GpxExportStage.WRITING -> GpxExportState.Writing
                }
            }
        }
        try {
            _state.value = GpxExportState.Completed(exporter.export(hikeId, sink, observer))
        } catch (e: CancellationException) {
            _state.value = GpxExportState.Cancelled
            throw e
        } catch (e: GpxExportException) {
            _state.value = GpxExportState.Failed(e.failure)
        } catch (e: Exception) {
            // The exporter types every failure; this only keeps an unexpected one from leaving the state running.
            _state.value = GpxExportState.Failed(GpxExportFailure.SERIALIZATION_FAILED)
        }
    }
}
