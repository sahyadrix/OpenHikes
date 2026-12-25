package app.openhikes

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.openhikes.core.gpx.DocumentGpxSink
import app.openhikes.core.gpx.GpxDocument
import app.openhikes.core.gpx.GpxSink
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * The GPX document the user chose with `ActivityResultContracts.CreateDocument`, written through
 * [ContentResolver]: a `content://` URI, never a path, and no storage permission. The write rules
 * (chunks, flush and close errors, cancellation, cleanup of an empty placeholder only) are
 * [DocumentGpxSink]'s.
 *
 * Give it the **application** context's resolver. An Activity's resolver would keep that Activity
 * alive for as long as the export runs, and the export outlives a configuration change.
 */
class ContentResolverGpxSink private constructor(
    private val delegate: GpxSink,
) : GpxSink by delegate {

    constructor(resolver: ContentResolver, uri: Uri) : this(DocumentGpxSink(ContentResolverGpxDocument(resolver, uri)))
}

/** [GpxDocument] over a `content://` URI. Providers differ, so every query and the delete are best effort. */
internal class ContentResolverGpxDocument(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : GpxDocument {

    override fun sizeBytes(): Long? {
        if (!isContentUri()) return null
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
            }?.takeIf { it >= 0 }
        } catch (_: Exception) {
            null
        }
    }

    override fun openForWrite(): OutputStream {
        // A file:// URI would let a crafted result point the export at this app's own private files.
        if (!isContentUri()) throw SecurityException("Only content:// documents can be written")
        // "wt" truncates; a plain "w" does not on every provider, which would leave old bytes after ours.
        // A provider may return null instead of throwing.
        return resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException("The document could not be opened")
    }

    override fun delete(): Boolean {
        if (!isContentUri()) return false
        return try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (_: Exception) {
            // Not a document URI, not supported by the provider, already gone, or no longer permitted.
            false
        }
    }

    private fun isContentUri() = uri.scheme == ContentResolver.SCHEME_CONTENT
}
