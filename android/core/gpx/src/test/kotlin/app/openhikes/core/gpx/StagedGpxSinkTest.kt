package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream

class StagedGpxSinkTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val root get() = File(tmp.root, GpxShareStaging.DIRECTORY_NAME)
    private val staging get() = GpxShareStaging(root)

    private fun gpx(extra: String = "") =
        ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OpenHikes\">\n$extra</gpx>\n")
            .toByteArray(Charsets.UTF_8)

    private fun rootEntries() = root.list()?.toList().orEmpty()

    @Test
    fun theWrittenFileHasExactlyTheSerializedUtf8BytesUnderTheDeterministicName() = runBlocking<Unit> {
        val bytes = gpx("<!-- Höhenweg – 山 -->\n")
        val sink = StagedGpxSink(staging)

        sink.write("Höhenweg-2024-06-12.gpx", bytes)

        val staged = sink.staged!!
        assertThat(staged.fileName).isEqualTo("Höhenweg-2024-06-12.gpx")
        assertThat(staged.file.readBytes()).isEqualTo(bytes)
        assertThat(staged.file.readText(Charsets.UTF_8)).contains("Höhenweg – 山")
        assertThat(staged.file.parentFile!!.list()!!.toList()).containsExactly("Höhenweg-2024-06-12.gpx")
    }

    @Test
    fun aLargeDocumentIsWrittenInFullAcrossChunks() = runBlocking<Unit> {
        val bytes = gpx("x".repeat(300_000))
        val sink = StagedGpxSink(staging)

        sink.write("Big-2024-06-12.gpx", bytes)

        assertThat(sink.staged!!.file.length()).isEqualTo(bytes.size.toLong())
    }

    @Test
    fun aWriteFailureIsTypedRemovesTheWholeShareDirectoryAndPublishesNothing() = runBlocking<Unit> {
        val sink = StagedGpxSink(staging) { file ->
            object : GpxDocument {
                override fun sizeBytes() = 0L
                override fun openForWrite(): OutputStream = object : OutputStream() {
                    private val real = file.outputStream()
                    override fun write(b: Int) = real.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        real.write(b, off, len)
                        throw IOException("disk full")
                    }
                    override fun close() = real.close()
                }
                override fun delete() = file.delete()
            }
        }

        val failure = assertThrows(GpxExportException::class.java) { runBlocking { sink.write("Walk-2024-06-12.gpx", gpx()) } }

        assertThat(failure.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(sink.staged).isNull()
        assertThat(rootEntries()).isEmpty()
    }

    @Test
    fun aFailureToCloseTheFileIsAFailureToo() = runBlocking<Unit> {
        val sink = StagedGpxSink(staging) { file ->
            object : GpxDocument {
                override fun sizeBytes() = 0L
                override fun openForWrite(): OutputStream = object : OutputStream() {
                    private val real = file.outputStream()
                    override fun write(b: Int) = real.write(b)
                    override fun close() {
                        real.close()
                        throw IOException("close failed")
                    }
                }
                override fun delete() = file.delete()
            }
        }

        val failure = assertThrows(GpxExportException::class.java) { runBlocking { sink.write("Walk-2024-06-12.gpx", gpx()) } }

        assertThat(failure.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(rootEntries()).isEmpty()
    }

    @Test
    fun cancellingDuringTheWriteRemovesTheIncompleteFileAndStaysACancellation() = runBlocking<Unit> {
        lateinit var job: Job
        val sink = StagedGpxSink(staging) { file ->
            object : GpxDocument {
                override fun sizeBytes() = 0L
                override fun openForWrite(): OutputStream = object : OutputStream() {
                    private val real = file.outputStream()
                    override fun write(b: Int) = real.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        real.write(b, off, len)
                        job.cancel()
                    }
                    override fun close() = real.close()
                }
                override fun delete() = file.delete()
            }
        }
        var thrown: Throwable? = null
        job = launch(start = CoroutineStart.LAZY) {
            try {
                sink.write("Big-2024-06-12.gpx", gpx("x".repeat(400_000)))
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }
        job.start()
        job.join()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(sink.staged).isNull()
        assertThat(rootEntries()).isEmpty()
    }

    @Test
    fun anUnsafeNameIsRefusedBeforeAnythingIsCreated() = runBlocking<Unit> {
        val sink = StagedGpxSink(staging)

        val failure = assertThrows(GpxExportException::class.java) { runBlocking { sink.write("../escape.gpx", gpx()) } }

        assertThat(failure.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
        assertThat(sink.staged).isNull()
        assertThat(tmp.root.walkTopDown().filter { it.isFile }.toList()).isEmpty()
    }

    @Test
    fun anUnwritableRootIsATypedFailure() = runBlocking<Unit> {
        // A regular file where the directory must be: it can neither be listed nor created.
        File(tmp.root, GpxShareStaging.DIRECTORY_NAME).writeText("not a directory")
        val sink = StagedGpxSink(staging)

        val failure = assertThrows(GpxExportException::class.java) { runBlocking { sink.write("Walk-2024-06-12.gpx", gpx()) } }

        assertThat(failure.failure).isEqualTo(GpxExportFailure.SHARE_STAGING_FAILED)
    }
}
