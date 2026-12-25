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
 * Observable state of the GPX import. No state holds file bytes: the largest thing in one is the
 * summary of what was saved.
 */
sealed interface GpxImportState {
    /** Nothing is happening and nothing is waiting to be acknowledged. */
    data object Idle : GpxImportState

    /** The system document picker is open. */
    data object Selecting : GpxImportState

    data object Reading : GpxImportState
    data object Parsing : GpxImportState
    data object Validating : GpxImportState
    data object Persisting : GpxImportState

    /** [summary] stays until [GpxImportController.acknowledge] (or the next import). */
    data class Completed(val summary: GpxImportSummary) : GpxImportState

    data class Failed(val failure: GpxImportFailure) : GpxImportState

    /** The picker was dismissed or the import was cancelled. Nothing was saved. */
    data object Cancelled : GpxImportState
}

/** True while a file is being read, parsed, validated or written. */
val GpxImportState.isRunning: Boolean
    get() = this is GpxImportState.Reading || this is GpxImportState.Parsing ||
        this is GpxImportState.Validating || this is GpxImportState.Persisting

/** True while a new import must not be started or offered. */
val GpxImportState.isInProgress: Boolean
    get() = isRunning || this is GpxImportState.Selecting

/**
 * Runs imports one at a time on [scope] (the process, not an Activity), so a configuration change
 * neither stops an import nor starts it twice. The state is in memory only: an import is not
 * resumed after the process dies, and nothing is saved until the last step.
 */
class GpxImportController(
    private val importer: GpxImporter,
    private val scope: CoroutineScope,
) {
    private val lock = Any()
    private val _state = MutableStateFlow<GpxImportState>(GpxImportState.Idle)
    val state: StateFlow<GpxImportState> = _state.asStateFlow()

    private var job: Job? = null
    private var persisting = false

    /** The picker is about to open. Returns `false`, changing nothing, when an import is already in progress. */
    fun beginSelection(): Boolean = synchronized(lock) {
        if (_state.value.isInProgress) return false
        _state.value = GpxImportState.Selecting
        true
    }

    /** The picker closed with no file. */
    fun selectionCancelled() {
        synchronized(lock) {
            if (_state.value == GpxImportState.Selecting) _state.value = GpxImportState.Cancelled
        }
    }

    /**
     * Starts importing [source]. Returns `false`, changing nothing, when an import is already
     * running: two concurrent imports can never persist the same file twice.
     */
    fun start(source: GpxSource): Boolean = synchronized(lock) {
        if (_state.value.isRunning) return false
        _state.value = GpxImportState.Reading
        persisting = false
        // ATOMIC: a cancel that arrives before the first instruction still runs the body, which
        // then ends at its first suspension point with state Cancelled.
        job = scope.launch(start = CoroutineStart.ATOMIC) { run(source) }
        true
    }

    /**
     * Cancels the running import. Returns `false` when there is none, or when it has reached the
     * write: that step is one transaction and is finished, not abandoned.
     */
    fun cancel(): Boolean = synchronized(lock) {
        val running = job ?: return false
        if (!_state.value.isRunning || persisting) return false
        running.cancel()
        true
    }

    /** Dismisses a Completed, Failed or Cancelled state. */
    fun acknowledge() {
        synchronized(lock) {
            val state = _state.value
            if (state is GpxImportState.Completed || state is GpxImportState.Failed || state == GpxImportState.Cancelled) {
                _state.value = GpxImportState.Idle
            }
        }
    }

    private suspend fun run(source: GpxSource) {
        val observer = GpxImportObserver { stage ->
            synchronized(lock) {
                when (stage) {
                    GpxImportStage.READING -> _state.value = GpxImportState.Reading
                    GpxImportStage.PARSING -> _state.value = GpxImportState.Parsing
                    GpxImportStage.VALIDATING -> _state.value = GpxImportState.Validating
                    GpxImportStage.PERSISTING -> {
                        // Decided under the same lock as cancel(): either the cancel wins and nothing
                        // is written, or the write begins and the cancel is refused.
                        if (job?.isCancelled == true) throw CancellationException("cancelled before the write")
                        persisting = true
                        _state.value = GpxImportState.Persisting
                    }
                }
            }
        }
        try {
            val summary = importer.import(source, observer)
            _state.value = GpxImportState.Completed(summary)
        } catch (e: CancellationException) {
            _state.value = GpxImportState.Cancelled
            throw e
        } catch (e: GpxImportException) {
            _state.value = GpxImportState.Failed(e.failure)
        } catch (e: Exception) {
            // The importer types every failure; this only keeps an unexpected one from leaving the state running.
            _state.value = GpxImportState.Failed(GpxImportFailure.UNREADABLE)
        }
    }
}
