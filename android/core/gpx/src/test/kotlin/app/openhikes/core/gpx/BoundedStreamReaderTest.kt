package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class BoundedStreamReaderTest {

    private fun failure(block: suspend () -> Unit): GpxImportFailure {
        val error = assertThrows(GpxImportException::class.java) { runBlocking { block() } }
        return error.failure
    }

    @Test
    fun readsEveryByteOfAFileLargerThanOneChunk() = runBlocking {
        val data = ByteArray(200_000) { (it % 251).toByte() }
        assertThat(BoundedStreamReader.readAll(ByteArrayInputStream(data), maxBytes = 1_000_000)).isEqualTo(data)
    }

    @Test
    fun readsAStreamThatReturnsOneByteAtATime() = runBlocking {
        val data = "<gpx>hello</gpx>".toByteArray()
        val trickle = object : InputStream() {
            var index = 0
            override fun read(): Int = if (index < data.size) data[index++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val one = read()
                if (one < 0) return -1
                b[off] = one.toByte()
                return 1
            }
        }
        assertThat(BoundedStreamReader.readAll(trickle, maxBytes = 100)).isEqualTo(data)
    }

    @Test
    fun aFileExactlyAtTheLimitIsAccepted() = runBlocking {
        val data = ByteArray(1000) { 1 }
        assertThat(BoundedStreamReader.readAll(ByteArrayInputStream(data), maxBytes = 1000)).hasLength(1000)
    }

    @Test
    fun aFileOneByteOverTheLimitIsRefusedNotTruncated() {
        val data = ByteArray(1001) { 1 }
        assertThat(failure { BoundedStreamReader.readAll(ByteArrayInputStream(data), maxBytes = 1000) })
            .isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun aDeclaredSizeOverTheLimitIsRefusedBeforeReading() {
        val stream = object : InputStream() {
            var reads = 0
            override fun read(): Int {
                reads++
                return 1
            }
        }
        assertThat(failure { BoundedStreamReader.readAll(stream, maxBytes = 1000, declaredSizeBytes = 5000) })
            .isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(stream.reads).isEqualTo(0)
    }

    @Test
    fun aProviderThatUnderstatesTheSizeIsStillBoundedWhileStreaming() {
        // Claims 10 bytes, delivers without end: the bound holds because it is enforced on the bytes read.
        val endless = object : InputStream() {
            override fun read(): Int = 7
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(7, off, off + len)
                return len
            }
        }
        assertThat(failure { BoundedStreamReader.readAll(endless, maxBytes = 300_000, declaredSizeBytes = 10) })
            .isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun anUnknownSizeIsFine() = runBlocking {
        val data = "<gpx/>".toByteArray()
        assertThat(BoundedStreamReader.readAll(ByteArrayInputStream(data), declaredSizeBytes = null)).isEqualTo(data)
    }

    @Test
    fun anEmptyFileIsUnreadable() {
        assertThat(failure { BoundedStreamReader.readAll(ByteArrayInputStream(ByteArray(0))) })
            .isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun anIoErrorIsUnreadable() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("provider died")
        }
        assertThat(failure { BoundedStreamReader.readAll(broken) }).isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun aRevokedGrantMidReadIsAccessDenied() {
        val revoked = object : InputStream() {
            override fun read(): Int = throw SecurityException("grant revoked")
        }
        assertThat(failure { BoundedStreamReader.readAll(revoked) }).isEqualTo(GpxImportFailure.ACCESS_DENIED)
    }

    @Test
    fun cancellationStopsTheReadOfAnEndlessStream() = runBlocking {
        var reads = 0
        var reader: Job? = null
        val endless = object : InputStream() {
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                if (reads == 3) reader!!.cancel()
                b.fill(1, off, off + len)
                return len
            }
        }
        var outcome: Throwable? = null
        val launched = launch(start = CoroutineStart.UNDISPATCHED) {
            reader = coroutineContext[Job]
            try {
                BoundedStreamReader.readAll(endless, maxBytes = Int.MAX_VALUE)
            } catch (e: CancellationException) {
                outcome = e
                throw e
            }
        }
        launched.join()
        assertThat(outcome).isInstanceOf(CancellationException::class.java)
        assertThat(reads).isEqualTo(3)
    }
}
