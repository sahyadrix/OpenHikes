package app.openhikes

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExporter
import app.openhikes.core.gpx.GpxExportSource
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.GpxSerializer
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID

/** What a destination looks like from outside the app process: the provider lives in the test APK. */
internal class SinkDoc(private val resolver: ContentResolver, query: String = "", preexisting: Int = 0) {
    val id: String = UUID.randomUUID().toString()
    val uri: Uri = TestGpxSinkProvider.doc(id, query)

    init {
        resolver.call(uri, "create", id, Bundle().apply { putInt("preexisting", preexisting) })
    }

    private fun state(): Bundle = resolver.call(uri, "state", id, null)!!
    val exists: Boolean get() = state().getBoolean("exists")
    val length: Long get() = state().getLong("length")
    val bytes: ByteArray get() = state().getByteArray("bytes") ?: ByteArray(0)

    /** A pipe's reader copies on its own thread; wait for the bytes to land. */
    fun awaitLength(expected: Long, timeoutMs: Long = 10_000): Long {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end && length < expected) Thread.sleep(50)
        return length
    }
}

/**
 * The ContentResolver sink against a real `content://` provider in another process: complete writes,
 * pipes that cannot seek, truncation, and every way a provider can fail.
 */
@RunWith(AndroidJUnit4::class)
class ContentResolverGpxSinkInstrumentedTest {

    private val resolver: ContentResolver =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.contentResolver

    /** Bigger than the 64 KiB chunk and the 64 KiB pipe buffer, with multi-byte characters across chunk edges. */
    private val document: ByteArray = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx>")
        repeat(40_000) { append("Gipfel ⛰ 日本語 ") }
        append("</gpx>\n")
    }.toByteArray(Charsets.UTF_8)

    @Before
    fun setUp() {
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
    }

    @After
    fun tearDown() {
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
    }

    private fun sinkFor(doc: SinkDoc) = ContentResolverGpxSink(resolver, doc.uri)

    private fun write(doc: SinkDoc, bytes: ByteArray = document) = runBlocking { sinkFor(doc).write("Hike-2026-01-01.gpx", bytes) }

    @Test
    fun theCompleteDocumentIsWrittenThroughTheResolver() {
        val doc = SinkDoc(resolver)

        write(doc)

        assertThat(doc.bytes).isEqualTo(document)
        assertThat(String(doc.bytes, Charsets.UTF_8)).contains("Gipfel ⛰ 日本語")
    }

    @Test
    fun aPipeThatCannotSeekReceivesTheWholeDocumentInOrder() {
        val doc = SinkDoc(resolver, "pipe=1")

        write(doc)

        assertThat(doc.awaitLength(document.size.toLong())).isEqualTo(document.size.toLong())
        assertThat(doc.bytes).isEqualTo(document)
    }

    @Test
    fun anExistingLongerDocumentIsReplacedNotOverwrittenInPlace() {
        val doc = SinkDoc(resolver, preexisting = 50_000)

        write(doc, "short".toByteArray())

        assertThat(doc.bytes).isEqualTo("short".toByteArray())
    }

    @Test
    fun aRevokedPermissionIsASecurityExceptionAndNothingIsWritten() {
        val doc = SinkDoc(resolver, "readonly=1")

        assertThrows(SecurityException::class.java) { write(doc) }

        assertThat(doc.length).isAtMost(0L)
    }

    @Test
    fun aProviderThatReturnsNoStreamIsAFileNotFoundAndTheEmptyPlaceholderIsRemoved() {
        val doc = SinkDoc(resolver, "nullstream=1")

        assertThrows(FileNotFoundException::class.java) { write(doc) }

        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aDocumentThatCannotBeOpenedFailsAndTheEmptyPlaceholderIsRemoved() {
        val doc = SinkDoc(resolver, "notfound=1")

        assertThrows(FileNotFoundException::class.java) { write(doc) }

        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aBrokenPipeIsAnIoFailureAndTheEmptyPlaceholderIsRemoved() {
        val doc = SinkDoc(resolver, "failafter=0")

        assertThrows(IOException::class.java) { write(doc) }

        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aFailureHalfWayThroughRemovesThePartialFileItCreated() {
        val doc = SinkDoc(resolver, "failafter=100000")

        assertThrows(IOException::class.java) { write(doc) }

        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aFailureHalfWayNeverDeletesADocumentThatAlreadyHadContent() {
        val doc = SinkDoc(resolver, "failafter=100000", preexisting = 10)

        assertThrows(IOException::class.java) { write(doc) }

        // Ownership is not clear (it was not empty), so the partial file is left, not deleted.
        assertThat(doc.exists).isTrue()
    }

    @Test
    fun aProviderThatDoesNotReportASizeIsNeverDeletedFrom() {
        val doc = SinkDoc(resolver, "failafter=100000&nosize=1")

        assertThrows(IOException::class.java) { write(doc) }

        assertThat(doc.exists).isTrue()
        assertThat(doc.length).isLessThan(document.size.toLong())
    }

    @Test
    fun aProviderThatCannotDeleteLeavesThePartialFileAndStillReportsTheWriteFailure() {
        val doc = SinkDoc(resolver, "failafter=100000&nodelete=1")

        assertThrows(IOException::class.java) { write(doc) }

        assertThat(doc.exists).isTrue()
    }

    @Test
    fun aFileUriIsRefusedAndNothingIsTouched() {
        val sink = ContentResolverGpxSink(resolver, Uri.parse("file:///data/data/app.openhikes/databases/openhikes.db"))

        assertThrows(SecurityException::class.java) { runBlocking { sink.write("x.gpx", document) } }
    }

    @Test
    fun discardRemovesAnEmptyPlaceholderButNeverADocumentWithContent() {
        val empty = SinkDoc(resolver)
        val full = SinkDoc(resolver, preexisting = 7)

        runBlocking {
            sinkFor(empty).discard()
            sinkFor(full).discard()
        }

        assertThat(empty.exists).isFalse()
        assertThat(full.exists).isTrue()
    }

    @Test
    fun cancellingABlockedWriteStopsAtTheNextChunkAndRemovesTheEmptyPlaceholder() = runBlocking<Unit> {
        // The reader starts 1.5 s late, so the writer blocks once the pipe is full.
        val doc = SinkDoc(resolver, "delay=1500")
        val big = ByteArray(2 * 1024 * 1024) { 'a'.code.toByte() }
        val job = CoroutineScope(Dispatchers.IO).async { sinkFor(doc).write("x.gpx", big) }

        delay(300)
        job.cancel()
        withTimeout(20_000) { runCatching { job.await() } }

        assertThat(job.isCancelled).isTrue()
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun theWholePipelineMapsProviderFailuresToTypedExportFailures() = runBlocking<Unit> {
        val source = object : GpxExportSource {
            override suspend fun load(hikeId: String) = GpxExportTrack(
                hikeId, "Loop", null, null, null, 1_718_181_000_000L,
                List(3) { RouteCoordinate(47.0 + it * 0.001, 11.0) },
            )
        }
        val serializer = object : GpxSerializer {
            override fun serialize(track: GpxExportTrack) = document
        }
        val exporter = GpxExporter(source, serializer)

        fun failure(query: String): GpxExportFailure {
            val doc = SinkDoc(resolver, query)
            return assertThrows(GpxExportException::class.java) {
                runBlocking { exporter.export("h", sinkFor(doc)) }
            }.failure
        }

        assertThat(failure("readonly=1")).isEqualTo(GpxExportFailure.ACCESS_DENIED)
        assertThat(failure("failafter=0")).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(failure("nullstream=1")).isEqualTo(GpxExportFailure.WRITE_FAILED)
    }
}
