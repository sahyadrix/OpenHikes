package app.openhikes.core.gpx

import java.io.InputStream

/** Everything the Swift importer read from its environment, made explicit so the same bytes give the same tracks. */
data class GpxParseContext(
    /** "Now", for the future-timestamp plausibility check. Unix seconds. */
    val nowEpochSeconds: Double,
    /** Offset applied to a `<time>` with no zone designator (the device zone). */
    val localUtcOffsetSeconds: Int,
)

/**
 * Reads GPX bytes into [ImportedGpx]. The production implementation is the Rust core
 * (`RustGpxParser`); there is deliberately no Kotlin implementation, so GPX behavior cannot differ
 * between devices that can and cannot load the native library.
 *
 * Implementations throw [GpxImportException] and nothing else.
 */
interface GpxParser {
    fun parse(bytes: ByteArray, context: GpxParseContext): ImportedGpx
}

/**
 * Where the bytes come from: a `content://` document, never a file path. Methods block and are
 * called off the main thread.
 */
interface GpxSource {
    /** The user-visible file name, if the provider has one. */
    fun displayName(): String?

    /** What the provider says the size is. A hint only: it may be missing or wrong. */
    fun declaredSizeBytes(): Long?

    /**
     * Opens the document. May throw [SecurityException] (access revoked) or an [java.io.IOException].
     * The caller closes the stream.
     */
    fun open(): InputStream
}

/** Durable storage of imported hikes. */
interface GpxImportStore {
    /**
     * Writes every draft (hike, route, places, photographs) in **one** transaction: all of them
     * or none. Throws on failure, leaving nothing behind.
     */
    suspend fun insertAll(drafts: List<GpxHikeDraft>)
}
