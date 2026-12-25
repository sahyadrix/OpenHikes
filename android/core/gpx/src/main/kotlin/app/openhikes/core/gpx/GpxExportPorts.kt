package app.openhikes.core.gpx

/** Reads one hike for export. The production implementation is Room (`RoomGpxExportSource`). */
interface GpxExportSource {
    /**
     * Reads the hike's metadata, route, places and photographs in **one** consistent read, route in
     * order. Suspends; may touch the disk.
     *
     * @throws GpxExportException [GpxExportFailure.NOT_FOUND] or [GpxExportFailure.READ_FAILED].
     */
    suspend fun load(hikeId: String): GpxExportTrack
}

/**
 * Turns a [GpxExportTrack] into GPX 1.1 bytes (UTF-8). The production implementation is the Rust
 * core (`RustGpxExporter`); there is deliberately no Kotlin implementation, so the file cannot
 * differ between devices that can and cannot load the native library.
 *
 * Blocking and CPU-bound: called off the main thread. Implementations throw [GpxExportException]
 * and nothing else.
 */
interface GpxSerializer {
    fun serialize(track: GpxExportTrack): ByteArray
}

/**
 * Where the bytes go: a user-chosen `content://` document or a private staging file, never a public
 * path. Chosen per export, so it already knows its destination; [fileName] is the name the file
 * was offered under, for sinks that name their own file.
 *
 * A sink writes sequentially (the stream may not be seekable), treats a failure to flush or close
 * as a failed write, and stops promptly when its coroutine is cancelled. On failure or
 * cancellation it removes what it created if it safely can; it never assumes the destination
 * writes atomically.
 *
 * @throws java.io.IOException or [SecurityException], which the exporter types; or [GpxExportException].
 */
fun interface GpxSink {
    suspend fun write(fileName: String, bytes: ByteArray)

    /**
     * Called instead of [write] when the export ended before the destination was written to
     * (the hike failed validation, serialization failed, or the user cancelled). A destination
     * picker may already have created an empty document; remove it if, and only if, it is clearly
     * empty and ours. Never throws; a destination that cannot be cleaned is left as it is.
     */
    suspend fun discard() {}
}
