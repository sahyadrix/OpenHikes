package app.openhikes.core.gpx

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream

/** What one imported file may cost. Mirrors the Swift `GPXImport.Limits.standard` and the Rust `Limits::default()`. */
object GpxImportLimits {
    /**
     * Largest accepted file: 32 MiB. A day at 1 Hz is about 2 MB (6 MB with Garmin or Strava
     * extensions), so this is loose on purpose. The Rust parser enforces the same bound again.
     */
    const val MAX_FILE_SIZE_BYTES: Int = 32 * 1024 * 1024

    /** Most `<trkpt>`/`<rtept>`/`<wpt>` in one file. Enforced by the Rust parser. */
    const val MAX_POINT_COUNT: Int = 500_000

    /** Most hikes one file may become. Enforced by the Rust parser. */
    const val MAX_TRACK_COUNT: Int = 50

    internal const val READ_CHUNK_BYTES: Int = 64 * 1024
}

/**
 * Reads a stream into memory without ever holding more than [maxBytes] plus one chunk, and without
 * trusting what the provider says about the size. Never truncates: a stream that goes past the
 * bound is refused as [GpxImportFailure.TOO_LARGE].
 *
 * Works on non-seekable streams (it only reads forward) and on providers that report no size.
 */
object BoundedStreamReader {

    /**
     * @param declaredSizeBytes the provider's claim, used only to refuse early. A smaller claim is
     *   not believed: the bound is enforced while streaming.
     * @throws GpxImportException [GpxImportFailure.TOO_LARGE], [GpxImportFailure.UNREADABLE] (empty or
     *   I/O failure) or [GpxImportFailure.ACCESS_DENIED] (revoked while reading).
     */
    suspend fun readAll(
        stream: InputStream,
        maxBytes: Int = GpxImportLimits.MAX_FILE_SIZE_BYTES,
        declaredSizeBytes: Long? = null,
    ): ByteArray {
        if (declaredSizeBytes != null && declaredSizeBytes > maxBytes) {
            throw GpxImportException(GpxImportFailure.TOO_LARGE)
        }
        val context = currentCoroutineContext()
        val chunks = ArrayList<ByteArray>()
        val buffer = ByteArray(GpxImportLimits.READ_CHUNK_BYTES)
        var total = 0
        while (true) {
            context.ensureActive()
            val read = try {
                stream.read(buffer)
            } catch (e: SecurityException) {
                throw GpxImportException(GpxImportFailure.ACCESS_DENIED, e)
            } catch (e: IOException) {
                throw GpxImportException(GpxImportFailure.UNREADABLE, e)
            }
            if (read < 0) break
            if (read == 0) continue
            // Checked before the chunk is kept, so an endless stream costs at most maxBytes.
            if (read.toLong() + total > maxBytes) throw GpxImportException(GpxImportFailure.TOO_LARGE)
            chunks += buffer.copyOf(read)
            total += read
        }
        // An empty file is unreadable, as in Swift (`!data.isEmpty`).
        if (total == 0) throw GpxImportException(GpxImportFailure.UNREADABLE)
        val bytes = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(bytes, offset)
            offset += chunk.size
        }
        return bytes
    }
}
