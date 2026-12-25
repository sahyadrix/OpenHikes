package app.openhikes

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import app.openhikes.core.gpx.GpxSource
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * A GPX document chosen through the Storage Access Framework or shared by another app. It is a
 * `content://` URI and never a path: the provider decides where the bytes live, and no storage
 * permission is involved.
 *
 * Only `content://` is accepted. A `file://` URI would let another app point the importer at a file
 * of this app's own private storage.
 */
class ContentResolverGpxSource(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : GpxSource {

    override fun displayName(): String? = queryColumn(OpenableColumns.DISPLAY_NAME) { cursor, index ->
        cursor.getString(index)
    }

    override fun declaredSizeBytes(): Long? = queryColumn(OpenableColumns.SIZE) { cursor, index ->
        if (cursor.isNull(index)) null else cursor.getLong(index)
    }?.takeIf { it >= 0 }

    override fun open(): InputStream {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            throw SecurityException("Only content:// documents can be imported")
        }
        // A provider may return null instead of throwing.
        return resolver.openInputStream(uri) ?: throw FileNotFoundException("The document could not be opened")
    }

    /** Providers differ: some have no cursor, some omit a column, some throw. Metadata is a hint, never required. */
    private fun <T> queryColumn(column: String, read: (android.database.Cursor, Int) -> T?): T? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        return try {
            resolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(column)
                if (index >= 0 && cursor.moveToFirst()) read(cursor, index) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
