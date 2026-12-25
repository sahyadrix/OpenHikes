package app.openhikes

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.gpx.GpxShareStaging
import app.openhikes.core.gpx.StagedGpx
import app.openhikes.core.gpx.StagedGpxSink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Probe for the "bare provider root URI" behavior of AndroidX `FileProvider`, from another UID that
 * holds a legitimate read grant for one staged file (the shell UID, as in the other cross-UID tests).
 *
 * `FileProvider.getType`/`openFile`/`query` on `content://<authority>/` (no path) throw
 * `StringIndexOutOfBoundsException` inside the provider. Whether another app can trigger that depends
 * on what the platform lets a non-exported provider's callers do. The test records what the caller
 * sees and asserts that the app process and the staged file survive.
 */
@RunWith(AndroidJUnit4::class)
class GpxShareProviderRootProbeInstrumentedTest {

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val TAG = "GpxProviderRootProbe"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = instrumentation.targetContext
    private val root = GpxShareIntents.stagingRoot(app)
    private val staging = GpxShareStaging(root)
    private val staged = mutableListOf<StagedGpx>()
    private val document = "<?xml version=\"1.0\"?>\n<gpx version=\"1.1\"></gpx>\n".toByteArray()

    @After
    fun tearDown() {
        staged.forEach { staging.delete(it) }
    }

    private class Shell(val out: String, val err: String)

    private fun shell(command: String): Shell {
        val streams = instrumentation.uiAutomation.executeShellCommandRwe(command)
        ParcelFileDescriptor.AutoCloseOutputStream(streams[1]).close()
        val out = ParcelFileDescriptor.AutoCloseInputStream(streams[0]).use { it.readBytes() }.decodeToString()
        val err = ParcelFileDescriptor.AutoCloseInputStream(streams[2]).use { it.readBytes() }.decodeToString()
        return Shell(out, err)
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun aCallerHoldingOneGrantCannotCrashTheAppOrReachAnythingThroughTheBareRoot() {
        val sink = StagedGpxSink(staging)
        runBlocking { sink.write("Walk-2024-06-12.gpx", document) }
        val file = sink.staged!!.also { staged += it }.file
        val granted = GpxShareIntents.uriFor(app, file)
        app.grantUriPermission(SHELL_PACKAGE, granted, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val authority = GpxShareIntents.authority(app)
        val pid = Process.myPid()

        val probes = listOf(
            "content gettype --uri content://$authority/",
            "content gettype --uri content://$authority",
            "content read --uri content://$authority/",
            "content query --uri content://$authority/",
            "content gettype --uri content://$authority/gpx_exports/../../databases/openhikes.db",
            "content read --uri content://$authority/gpx_exports/../../databases/openhikes.db",
            "content query --uri content://$authority/gpx_exports/../../databases/openhikes.db",
        )
        val results = probes.associateWith { shell(it) }
        results.forEach { (command, result) ->
            Log.i(TAG, "$command -> out='${result.out.trim().take(120)}' err='${result.err.trim().take(160).replace('\n', ' ')}'")
        }

        // The provider's process is still this process, and nothing leaked.
        assertThat(Process.myPid()).isEqualTo(pid)
        assertThat(file.readBytes()).isEqualTo(document)
        val database = app.getDatabasePath("openhikes.db")
        results.forEach { (command, result) ->
            assertThat(result.out).doesNotContain("SQLite format")
            assertThat(result.out).doesNotContain(database.name)
            if (command.startsWith("content read")) assertThat(result.out).doesNotContain("<gpx")
        }
    }
}
