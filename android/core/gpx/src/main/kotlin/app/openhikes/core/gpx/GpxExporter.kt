package app.openhikes.core.gpx

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

/** The steps of one export, in order. */
enum class GpxExportStage { LOADING, VALIDATING, SERIALIZING, WRITING }

/** Told when each stage begins. */
fun interface GpxExportObserver {
    fun onStage(stage: GpxExportStage)
}

/**
 * The export pipeline: one read, validation, Rust serialization, a check of what came back, one
 * write to a [GpxSink]. One GPX file holds exactly one hike and one track.
 *
 * All work is off the calling thread. The serialized bytes live only inside [export], so a finished
 * or failed export retains nothing large. This class builds no XML: it never looks inside the bytes
 * beyond checking they are a closed GPX document.
 */
class GpxExporter(
    private val source: GpxExportSource,
    private val serializer: GpxSerializer,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /**
     * @throws GpxExportException for every failure, typed. [CancellationException] when cancelled: the
     *   sink was told to stop and clean up, and nothing is reported as written.
     */
    suspend fun export(
        hikeId: String,
        sink: GpxSink,
        observer: GpxExportObserver = GpxExportObserver { },
    ): GpxExportResult {
        var writeStarted = false
        try {
            return run(hikeId, sink, observer) { writeStarted = true }
        } catch (e: Throwable) {
            // The destination may be an empty document the picker already created: say so, once, to the sink.
            if (!writeStarted) discard(sink)
            throw e
        }
    }

    private suspend fun discard(sink: GpxSink) {
        withContext(NonCancellable + ioDispatcher) {
            try {
                sink.discard()
            } catch (_: Exception) {
                // Best effort: the export's own failure is the one that matters.
            }
        }
    }

    private suspend fun run(
        hikeId: String,
        sink: GpxSink,
        observer: GpxExportObserver,
        onWriteStarted: () -> Unit,
    ): GpxExportResult {
        observer.onStage(GpxExportStage.LOADING)
        val track = withContext(ioDispatcher) { load(hikeId) }

        observer.onStage(GpxExportStage.VALIDATING)
        withContext(cpuDispatcher) { GpxExportValidator.validate(track) }

        observer.onStage(GpxExportStage.SERIALIZING)
        val bytes = withContext(cpuDispatcher) { serialize(track) }
        // Rust cannot be interrupted half-way; a cancel that arrived meanwhile stops here, before the destination is touched.
        currentCoroutineContext().ensureActive()
        requireClosedDocument(bytes)

        val fileName = GpxExportFileName.of(track.name, track.dateMs, zone())
        observer.onStage(GpxExportStage.WRITING)
        // From here the sink owns cleanup of its destination.
        withContext(ioDispatcher) {
            onWriteStarted()
            write(sink, fileName, bytes)
        }
        return GpxExportResult(
            fileName = fileName,
            hikeName = track.name,
            byteCount = bytes.size,
            pointCount = track.route.size,
            placeCount = track.places.size,
            photographCount = track.photographs.size,
        )
    }

    private suspend fun load(hikeId: String): GpxExportTrack = try {
        source.load(hikeId)
    } catch (e: GpxExportException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw GpxExportException(GpxExportFailure.TOO_LARGE, e)
    } catch (e: Exception) {
        throw GpxExportException(GpxExportFailure.READ_FAILED, e)
    }

    private fun serialize(track: GpxExportTrack): ByteArray = try {
        serializer.serialize(track)
    } catch (e: GpxExportException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw GpxExportException(GpxExportFailure.TOO_LARGE, e)
    } catch (e: Exception) {
        throw GpxExportException(GpxExportFailure.SERIALIZATION_FAILED, e)
    }

    /**
     * The writer's output must be a closed GPX document no bigger than the importer accepts, so the
     * app can read back every file it writes. A cut-off or empty result is refused, not written.
     */
    private fun requireClosedDocument(bytes: ByteArray) {
        if (bytes.size > GpxImportLimits.MAX_FILE_SIZE_BYTES) throw GpxExportException(GpxExportFailure.TOO_LARGE)
        if (!bytes.startsWith(XML_DECLARATION) || !bytes.endsWith(GPX_CLOSE)) {
            throw GpxExportException(GpxExportFailure.SERIALIZATION_FAILED)
        }
    }

    private suspend fun write(sink: GpxSink, fileName: String, bytes: ByteArray) {
        try {
            sink.write(fileName, bytes)
        } catch (e: GpxExportException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw GpxExportException(GpxExportFailure.ACCESS_DENIED, e)
        } catch (e: IOException) {
            throw GpxExportException(GpxExportFailure.WRITE_FAILED, e)
        } catch (e: Exception) {
            throw GpxExportException(GpxExportFailure.WRITE_FAILED, e)
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun ByteArray.endsWith(suffix: ByteArray): Boolean =
        size >= suffix.size && suffix.indices.all { this[size - suffix.size + it] == suffix[it] }

    private companion object {
        val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>".toByteArray(Charsets.UTF_8)
        val GPX_CLOSE = "</gpx>\n".toByteArray(Charsets.UTF_8)
    }
}
