package app.openhikes

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import app.openhikes.core.gpx.GpxShareStaging
import app.openhikes.core.gpx.StagedGpx
import java.io.File

/** What happened when the Sharesheet was asked for. Launching it says nothing about the receiver. */
enum class GpxShareOutcome {
    /** The chooser was opened. The receiving app may still never read the file. */
    CHOOSER_OPENED,

    /** The system found nothing that can show a chooser. */
    NO_RECIPIENT,

    /** The URI or the launch was refused. */
    FAILED,
}

/**
 * Builds and launches the Android Sharesheet for one staged GPX file.
 *
 * The file is offered only as a `content://` URI of the app's own non-exported FileProvider with a
 * **read-only**, one-URI grant (`FLAG_GRANT_READ_URI_PERMISSION`, never write). Nothing here needs
 * Google Play Services, storage permission or the network.
 */
object GpxShareIntents {

    /** What the file is: GPX 1.1 XML, which is what the Rust writer produces. */
    const val MIME_TYPE = "application/gpx+xml"

    /** Unique to this app: the application id plus a fixed suffix (the manifest uses `${applicationId}`). */
    fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

    /**
     * The FileProvider URI of [file], which must be inside `cacheDir/gpx-exports/`.
     *
     * @throws IllegalArgumentException when the file is outside what the provider exposes.
     */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** The `ACTION_SEND` intent for [file]: type, stream, ClipData and a read-only grant. */
    fun sendIntent(context: Context, file: File): Intent {
        val uri = uriFor(context, file)
        return Intent(Intent.ACTION_SEND).apply {
            type = MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            // ClipData carries the grant to the receiver on every API level this app supports.
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * The chooser around [sendIntent]. OpenHikes' own [MainActivity] is excluded where the system
     * supports it, so the person is not offered an import of the file they just exported.
     */
    fun chooserIntent(context: Context, file: File, title: CharSequence = DEFAULT_TITLE): Intent =
        Intent.createChooser(sendIntent(context, file), title).apply {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    /**
     * Opens the Sharesheet for [staged]. Never throws and never logs the file's name or contents.
     * The result describes the launch only; there is no callback for what the receiver does.
     */
    fun launch(context: Context, staged: StagedGpx): GpxShareOutcome = try {
        context.startActivity(chooserIntent(context, staged.file))
        GpxShareOutcome.CHOOSER_OPENED
    } catch (_: ActivityNotFoundException) {
        GpxShareOutcome.NO_RECIPIENT
    } catch (_: RuntimeException) {
        // SecurityException, IllegalArgumentException (file outside the provider's paths) and the like.
        GpxShareOutcome.FAILED
    }

    /** The cache directory staged GPX files live in: `cacheDir/gpx-exports`. */
    fun stagingRoot(context: Context): File = File(context.cacheDir, GpxShareStaging.DIRECTORY_NAME)

    private const val AUTHORITY_SUFFIX = ".gpxfileprovider"
    private const val DEFAULT_TITLE = "Share GPX"
}
