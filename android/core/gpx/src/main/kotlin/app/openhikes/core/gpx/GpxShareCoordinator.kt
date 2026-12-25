package app.openhikes.core.gpx

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Writes the export into a private, uniquely named directory of [GpxShareStaging], for a share.
 *
 * The chunked, cancellable write is [DocumentGpxSink]'s. On any failure or cancellation the whole
 * share directory is removed, so no incomplete file is left behind, and [staged] stays `null`: a
 * half-written file is never offered to another app. Failures are typed
 * [GpxExportFailure.SHARE_STAGING_FAILED]; nothing about the file's contents is logged or reported.
 */
class StagedGpxSink(
    private val staging: GpxShareStaging,
    private val documentFor: (File) -> GpxDocument = { FileGpxDocument(it) },
) : GpxSink {

    /** The complete file once the write finished; `null` before that and after any failure. */
    @Volatile
    var staged: StagedGpx? = null
        private set

    override suspend fun write(fileName: String, bytes: ByteArray) {
        // The size is known before anything is written, so capacity is decided before a file exists.
        val target = staging.reserve(fileName, bytes.size.toLong())
        try {
            DocumentGpxSink(documentFor(target.file)).write(fileName, bytes)
            staged = target
        } catch (t: Throwable) {
            withContext(NonCancellable) { staging.delete(target) }
            throw when (t) {
                is CancellationException, is GpxExportException, is Error -> t
                else -> GpxExportException(GpxExportFailure.SHARE_STAGING_FAILED, t)
            }
        }
    }
}

/**
 * Runs the Sharesheet flow on top of the one export pipeline: the same [GpxExportController]
 * (so the same state, progress, Cancel and single-flight rule) with a [StagedGpxSink] as the
 * destination. When an export of that kind completes, the staged file is published once through
 * [pending]; the UI takes it with [take] and launches the chooser.
 *
 * Process-wide, like the controller, so an Activity recreation neither repeats nor loses a share:
 * [take] hands each staged file to exactly one caller.
 */
class GpxShareCoordinator(
    private val controller: GpxExportController,
    private val staging: GpxShareStaging,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Any()
    private var activeSink: StagedGpxSink? = null
    private var lastPublished: StagedGpx? = null

    private val _pending = MutableStateFlow<StagedGpx?>(null)

    /** A finished staged file waiting for the UI to launch the chooser, or `null`. */
    val pending: StateFlow<StagedGpx?> = _pending.asStateFlow()

    private val _sharing = MutableStateFlow(false)

    /** True when the controller's current or last export was started as a share, so the UI words it so. */
    val sharing: StateFlow<Boolean> = _sharing.asStateFlow()

    init {
        scope.launch { controller.state.collect { onState(it) } }
    }

    /**
     * Prepares [hikeId] for sharing. `false`, changing nothing, when an export is running.
     * Expired staged files are purged in the background first.
     */
    fun share(hikeId: String): Boolean {
        val sink = StagedGpxSink(staging)
        synchronized(lock) {
            if (!controller.start(hikeId, sink)) return false
            activeSink = sink
            _sharing.value = true
            dropPendingLocked()
        }
        purgeExpiredAsync()
        return true
    }

    /** Starts an ordinary export to a user-chosen document through the same controller. */
    fun startDocumentExport(hikeId: String, sink: GpxSink): Boolean = synchronized(lock) {
        if (!controller.start(hikeId, sink)) return false
        activeSink = null
        _sharing.value = false
        true
    }

    /**
     * Hands the waiting file to one caller and forgets it here: a second call returns `null`, so a
     * recreated Activity cannot launch the same share twice. From now on the one-hour age, not the
     * hold, protects the file while the receiving app reads it.
     */
    fun take(): StagedGpx? = synchronized(lock) {
        val staged = _pending.value ?: return null
        _pending.value = null
        staging.release(staged)
        staged
    }

    /** Removes a taken file that could not be launched (no recipient, launch failure). */
    fun discard(staged: StagedGpx) {
        scope.launch(ioDispatcher) { staging.delete(staged) }
    }

    /** Deletes expired staged files now, off the calling thread. */
    fun purgeExpiredAsync(): Job = scope.launch(ioDispatcher) { staging.purgeExpired() }

    /** What the temporary sharing directory holds now. Reads the disk off the calling thread. */
    suspend fun temporaryUsage(): GpxStorageUsage = withContext(ioDispatcher) { staging.usage() }

    /**
     * Manual cleanup: removes every staged file except those of a share still being prepared. Never
     * touches anything outside the staging directory, so SAF exports and the rest of the cache stay.
     */
    suspend fun clearTemporaryFiles(): GpxPurgeResult = withContext(ioDispatcher) { staging.clearAll() }

    private fun onState(state: GpxExportState) {
        if (state !is GpxExportState.Completed) return
        synchronized(lock) {
            val staged = activeSink?.staged ?: return
            if (staged === lastPublished) return
            lastPublished = staged
            _pending.value = staged
        }
    }

    private fun dropPendingLocked() {
        val old = _pending.value ?: return
        _pending.value = null
        discard(old)
    }
}
