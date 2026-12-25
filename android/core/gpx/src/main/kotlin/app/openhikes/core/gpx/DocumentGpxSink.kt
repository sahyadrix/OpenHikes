package app.openhikes.core.gpx

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.OutputStream
import kotlin.math.min

/**
 * The one document an export writes to, as the sink needs it. Platform-neutral so the write rules
 * below run on the JVM; the Android implementation is `ContentResolverGpxDocument`.
 */
interface GpxDocument {
    /** The size the provider reports now, or `null` when it does not say. Never throws. */
    fun sizeBytes(): Long?

    /**
     * Opens the document for writing, replacing any content. The stream is only written
     * sequentially: it may be a pipe and cannot be assumed seekable or syncable.
     *
     * @throws java.io.IOException, [SecurityException] or [IllegalArgumentException] as the provider does.
     */
    fun openForWrite(): OutputStream

    /** Asks the provider to delete the document. `true` only when it did. Never throws. */
    fun delete(): Boolean
}

/**
 * Writes a complete GPX document to a [GpxDocument], in bounded chunks, in order.
 *
 * - **No atomicity is claimed.** A document provider decides whether a half-written file is visible.
 *   If the write fails or is cancelled after it started, the bytes already delivered may remain.
 * - **Cleanup only when ownership is clear.** The destination was created by the picker for this
 *   export, so it is removed only if the provider reported it empty before the first byte. A
 *   document that already had content, or whose size is unknown, is never deleted.
 * - A failure to flush or close is a failed write: buffered bytes may not have reached the provider.
 * - Cancellation is observed between chunks. A single blocked `write` call cannot be interrupted.
 */
class DocumentGpxSink(
    private val document: GpxDocument,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
) : GpxSink {

    init {
        require(chunkBytes > 0) { "chunkBytes must be positive" }
    }

    override suspend fun write(fileName: String, bytes: ByteArray) {
        val ownedEmpty = document.sizeBytes() == 0L
        try {
            document.openForWrite().use { out ->
                var offset = 0
                while (offset < bytes.size) {
                    currentCoroutineContext().ensureActive()
                    val count = min(chunkBytes, bytes.size - offset)
                    out.write(bytes, offset, count)
                    offset += count
                }
                out.flush()
            }
        } catch (t: Throwable) {
            if (ownedEmpty) removeQuietly()
            throw t
        }
    }

    override suspend fun discard() {
        if (document.sizeBytes() == 0L) removeQuietly()
    }

    private suspend fun removeQuietly() {
        // Also runs while cancelled: cleanup must not be skipped because the user pressed Cancel.
        withContext(NonCancellable) {
            try {
                document.delete()
            } catch (_: Exception) {
                // GpxDocument.delete never throws; this keeps a broken one from masking the real failure.
            }
        }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 64 * 1024
    }
}
