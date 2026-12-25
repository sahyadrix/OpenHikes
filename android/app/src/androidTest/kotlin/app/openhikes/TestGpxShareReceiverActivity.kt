package app.openhikes

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Log

/**
 * A stand-in for the app a person picks in the Sharesheet, for manual emulator verification only.
 * When the test APK is installed normally it is another UID that is handed a share intent and can
 * read the file only through the URI grant the intent carries. Test APK only; not part of the app.
 *
 * It logs what a real receiver could and could not do: how many bytes it read, and the class of the
 * exception when writing or deleting is refused. It never logs the content or the URI path.
 */
class TestGpxShareReceiverActivity : Activity() {

    // The test APK's class loader has no androidx, so only platform APIs are used here.
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val uri = intent.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
            Log.i(TAG, "received action=${intent.action} type=${intent.type} hasStream=${uri != null} " +
                "readGrant=${intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0} " +
                "writeGrant=${intent.flags and android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0}")
            if (uri != null) {
                val read = try {
                    "bytes=" + countBytes(uri)
                } catch (t: Throwable) {
                    "failed=" + t.javaClass.simpleName
                }
                val write = try {
                    contentResolver.openOutputStream(uri, "w")?.close()
                    "ALLOWED"
                } catch (t: Throwable) {
                    "refused=" + t.javaClass.simpleName
                }
                val delete = try {
                    contentResolver.delete(uri, null, null)
                    "ALLOWED"
                } catch (t: Throwable) {
                    "refused=" + t.javaClass.simpleName
                }
                Log.i(TAG, "read $read; write $write; delete $delete")
            }
        } finally {
            finish()
        }
    }

    // Plain java.io only: the test APK has no Kotlin stdlib of its own, and only the byte count is kept.
    private fun countBytes(uri: Uri): Int {
        val stream = contentResolver.openInputStream(uri) ?: return -1
        try {
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) return total
                total += n
            }
        } finally {
            stream.close()
        }
    }

    private companion object {
        const val TAG = "GpxShareReceiver"
    }
}
