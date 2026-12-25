package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** The write rules of the SAF sink, on a fake document: no Android needed. */
class DocumentGpxSinkTest {

    /** A document that records what happened to it. [size] is what the provider reports before the write. */
    private class FakeDocument(
        private val size: Long? = 0L,
        private val onOpen: () -> Unit = {},
        private val onWrite: (chunkIndex: Int) -> Unit = {},
        private val failOnFlush: Boolean = false,
        private val failOnClose: Boolean = false,
    ) : GpxDocument {
        val content = ByteArrayOutputStream()
        val chunkSizes = mutableListOf<Int>()
        var opened = 0
            private set
        var flushed = 0
            private set
        var closed = 0
            private set
        var deleted = 0
            private set

        override fun sizeBytes(): Long? = size

        override fun openForWrite(): OutputStream {
            opened++
            onOpen()
            // A plain OutputStream: it cannot seek, sync or report a position, like a pipe.
            return object : OutputStream() {
                override fun write(b: Int) = throw UnsupportedOperationException("sink must write chunks")

                override fun write(b: ByteArray, off: Int, len: Int) {
                    onWrite(chunkSizes.size)
                    chunkSizes += len
                    content.write(b, off, len)
                }

                override fun flush() {
                    flushed++
                    if (failOnFlush) throw IOException("flush failed")
                }

                override fun close() {
                    closed++
                    if (failOnClose) throw IOException("close failed")
                }
            }
        }

        override fun delete(): Boolean {
            deleted++
            return true
        }
    }

    private val document = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx>Gipfel ⛰ Ünïcode 日本語</gpx>\n").toByteArray(Charsets.UTF_8)

    private fun write(sink: GpxSink, bytes: ByteArray = document) = runBlocking { sink.write("Hike-2026-01-01.gpx", bytes) }

    @Test
    fun theCompleteDocumentIsWrittenInOrderInBoundedChunks() {
        val doc = FakeDocument()

        write(DocumentGpxSink(doc, chunkBytes = 7))

        assertThat(doc.content.toByteArray()).isEqualTo(document)
        assertThat(doc.chunkSizes.all { it in 1..7 }).isTrue()
        assertThat(doc.chunkSizes.sum()).isEqualTo(document.size)
        assertThat(doc.chunkSizes.size).isEqualTo((document.size + 6) / 7)
    }

    @Test
    fun theBytesAreExactlyTheUtf8BytesNothingIsReencodedOrTruncated() {
        val doc = FakeDocument()

        write(DocumentGpxSink(doc, chunkBytes = 5))

        // A chunk boundary may fall inside a multi-byte character; the bytes still join up.
        assertThat(String(doc.content.toByteArray(), Charsets.UTF_8)).contains("Gipfel ⛰ Ünïcode 日本語")
        assertThat(doc.content.size()).isEqualTo(document.size)
    }

    @Test
    fun aDocumentLargerThanOneDefaultChunkIsWrittenWhole() {
        val big = ByteArray(DocumentGpxSink.DEFAULT_CHUNK_BYTES * 3 + 123) { (it % 251).toByte() }
        val doc = FakeDocument()

        write(DocumentGpxSink(doc), big)

        assertThat(doc.content.toByteArray()).isEqualTo(big)
        assertThat(doc.chunkSizes.max()).isEqualTo(DocumentGpxSink.DEFAULT_CHUNK_BYTES)
    }

    @Test
    fun theStreamIsFlushedAndClosedExactlyOnceAndNothingIsDeletedOnSuccess() {
        val doc = FakeDocument()

        write(DocumentGpxSink(doc))

        assertThat(doc.opened).isEqualTo(1)
        assertThat(doc.flushed).isEqualTo(1)
        assertThat(doc.closed).isEqualTo(1)
        assertThat(doc.deleted).isEqualTo(0)
    }

    @Test
    fun anEmptyDocumentWritesNothingAndStillCloses() {
        val doc = FakeDocument()

        write(DocumentGpxSink(doc), ByteArray(0))

        assertThat(doc.content.size()).isEqualTo(0)
        assertThat(doc.closed).isEqualTo(1)
    }

    @Test
    fun aWriteFailureIsPropagatedTheStreamIsClosedAndAnEmptyPlaceholderIsRemoved() {
        val doc = FakeDocument(size = 0L, onWrite = { index -> if (index == 2) throw IOException("disk full") })

        val error = assertThrows(IOException::class.java) { write(DocumentGpxSink(doc, chunkBytes = 4)) }

        assertThat(error).hasMessageThat().isEqualTo("disk full")
        assertThat(doc.closed).isEqualTo(1)
        assertThat(doc.deleted).isEqualTo(1)
    }

    @Test
    fun aFailureToFlushIsAFailedWrite() {
        val doc = FakeDocument(failOnFlush = true)

        assertThrows(IOException::class.java) { write(DocumentGpxSink(doc)) }

        assertThat(doc.closed).isEqualTo(1)
        assertThat(doc.deleted).isEqualTo(1)
    }

    @Test
    fun aFailureToCloseIsAFailedWriteNotASuccess() {
        val doc = FakeDocument(failOnClose = true)

        val error = assertThrows(IOException::class.java) { write(DocumentGpxSink(doc)) }

        assertThat(error).hasMessageThat().isEqualTo("close failed")
        assertThat(doc.deleted).isEqualTo(1)
    }

    @Test
    fun aProviderThatCannotOpenTheDocumentFailsWithoutWriting() {
        val doc = FakeDocument(onOpen = { throw SecurityException("revoked") })

        assertThrows(SecurityException::class.java) { write(DocumentGpxSink(doc)) }

        assertThat(doc.content.size()).isEqualTo(0)
        assertThat(doc.deleted).isEqualTo(1)
    }

    @Test
    fun aDocumentThatAlreadyHadContentIsNeverDeleted() {
        val doc = FakeDocument(size = 42L, onWrite = { throw IOException("boom") })

        assertThrows(IOException::class.java) { write(DocumentGpxSink(doc)) }

        assertThat(doc.deleted).isEqualTo(0)
    }

    @Test
    fun aDocumentWhoseSizeIsUnknownIsNeverDeleted() {
        val doc = FakeDocument(size = null, onWrite = { throw IOException("boom") })

        assertThrows(IOException::class.java) { write(DocumentGpxSink(doc)) }

        assertThat(doc.deleted).isEqualTo(0)
    }

    @Test
    fun cancellationStopsBetweenChunksClosesTheStreamAndRemovesAnEmptyPlaceholder() = runBlocking<Unit> {
        lateinit var job: Job
        val doc = FakeDocument(onWrite = { index -> if (index == 1) job.cancel() })
        val sink = DocumentGpxSink(doc, chunkBytes = 4)

        job = launch { sink.write("x.gpx", document) }
        job.join()

        assertThat(job.isCancelled).isTrue()
        // The chunk in flight finished; no further chunk was started.
        assertThat(doc.chunkSizes).hasSize(2)
        assertThat(doc.content.size()).isLessThan(document.size)
        assertThat(doc.closed).isEqualTo(1)
        assertThat(doc.deleted).isEqualTo(1)
    }

    @Test
    fun cancellationDoesNotDeleteADocumentThatWasNotEmpty() = runBlocking<Unit> {
        lateinit var job: Job
        val doc = FakeDocument(size = 10L, onWrite = { index -> if (index == 0) job.cancel() })

        job = launch { DocumentGpxSink(doc, chunkBytes = 4).write("x.gpx", document) }
        job.join()

        assertThat(job.isCancelled).isTrue()
        assertThat(doc.deleted).isEqualTo(0)
    }

    @Test
    fun aCancelledWriteReportsCancellationNotAFailure() {
        val doc = FakeDocument()
        val job = Job()
        job.cancel()

        assertThrows(CancellationException::class.java) {
            runBlocking(job) { DocumentGpxSink(doc).write("x.gpx", document) }
        }

        assertThat(doc.content.size()).isEqualTo(0)
    }

    @Test
    fun discardRemovesAnEmptyPlaceholderOnly() = runBlocking<Unit> {
        val empty = FakeDocument(size = 0L)
        val full = FakeDocument(size = 9L)
        val unknown = FakeDocument(size = null)

        DocumentGpxSink(empty).discard()
        DocumentGpxSink(full).discard()
        DocumentGpxSink(unknown).discard()

        assertThat(empty.deleted).isEqualTo(1)
        assertThat(full.deleted).isEqualTo(0)
        assertThat(unknown.deleted).isEqualTo(0)
        assertThat(empty.opened + full.opened + unknown.opened).isEqualTo(0)
    }

    @Test
    fun aChunkSizeOfZeroIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { DocumentGpxSink(FakeDocument(), chunkBytes = 0) }
    }
}
