package app.openhikes

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.gpx.GpxShareStaging
import app.openhikes.core.gpx.StagedGpx
import app.openhikes.core.gpx.StagedGpxSink
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The FileProvider and the share intent, on a real device: configuration read back from the
 * installed package, which paths resolve and which never do, what another UID may and may not do
 * with a read-only grant (the test APK is another UID), the chooser's structure, and cleanup in the
 * real cache directory. Nothing is mocked except the Context that refuses to launch.
 */
@RunWith(AndroidJUnit4::class)
class GpxShareFileProviderInstrumentedTest {

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = instrumentation.targetContext
    private val testContext: Context = instrumentation.context
    private val root = GpxShareIntents.stagingRoot(app)
    private val staging = GpxShareStaging(root)
    private val staged = mutableListOf<StagedGpx>()
    private val extraDirectories = mutableListOf<File>()

    private val document: ByteArray =
        ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OpenHikes\">\n" +
            "<metadata><name>Höhenweg – 山</name></metadata>\n</gpx>\n").toByteArray(Charsets.UTF_8)

    @After
    fun tearDown() {
        staged.forEach { staging.delete(it) }
        extraDirectories.forEach { it.deleteRecursively() }
    }

    private fun stage(name: String = "Walk-2024-06-12.gpx", bytes: ByteArray = document): StagedGpx = runBlocking {
        val sink = StagedGpxSink(staging)
        sink.write(name, bytes)
        sink.staged!!.also { staged += it }
    }

    // ---- provider configuration --------------------------------------------------------------

    @Test
    fun theProviderIsNotExportedGrantsUriPermissionsAndUsesTheDedicatedAuthority() {
        val authority = GpxShareIntents.authority(app)

        val info = app.packageManager.resolveContentProvider(authority, 0)!!

        assertThat(authority).isEqualTo("app.openhikes.gpxfileprovider")
        assertThat(info.exported).isFalse()
        assertThat(info.grantUriPermissions).isTrue()
        assertThat(info.name).isEqualTo("androidx.core.content.FileProvider")
        assertThat(info.packageName).isEqualTo(app.packageName)
        // Not even a global read or write permission is declared: access is the per-URI grant only.
        assertThat(info.readPermission).isNull()
        assertThat(info.writePermission).isNull()
    }

    @Test
    fun theAuthorityIsUniqueAmongEveryProviderOfTheAppAndOfTheTestApk() {
        val authorities = mutableListOf<String>()
        for (pkg in listOf(app.packageName, testContext.packageName)) {
            val providers = app.packageManager.getPackageInfo(pkg, PackageManager.GET_PROVIDERS).providers.orEmpty()
            providers.forEach { authorities += it.authority.split(';') }
        }

        assertThat(authorities.filter { it == GpxShareIntents.authority(app) }).hasSize(1)
        assertThat(authorities).containsNoDuplicates()
    }

    @Test
    fun theAppDeclaresNoStoragePermissionAndNoNetworkWriterForSharing() {
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toList()

        assertThat(requested).doesNotContain("android.permission.READ_EXTERNAL_STORAGE")
        assertThat(requested).doesNotContain("android.permission.WRITE_EXTERNAL_STORAGE")
        assertThat(requested).doesNotContain("android.permission.MANAGE_EXTERNAL_STORAGE")
        assertThat(requested).doesNotContain("android.permission.READ_MEDIA_IMAGES")
    }

    // ---- which files can be turned into a URI ------------------------------------------------

    @Test
    fun aStagedFileGetsAContentUriOfTheDedicatedAuthorityNeverAFileUri() {
        val file = stage().file

        val uri = GpxShareIntents.uriFor(app, file)

        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo(GpxShareIntents.authority(app))
        assertThat(uri.toString()).doesNotContain(app.cacheDir.path)
        assertThat(uri.toString()).doesNotContain("file:")
        assertThat(file.canonicalPath).startsWith(app.cacheDir.canonicalPath + "/gpx-exports/")
        assertThat(file.canonicalPath).doesNotContain("/sdcard")
    }

    @Test
    fun onlyFilesInsideTheGpxExportDirectoryCanBeExposed() {
        val inside = File(root, "some-share/Walk-2024-06-12.gpx")
        assertThat(GpxShareIntents.uriFor(app, inside).scheme).isEqualTo("content")

        val outside = mutableListOf(
            File(app.cacheDir, "Walk-2024-06-12.gpx"),
            File(app.cacheDir, "gpx-exports-evil/Walk-2024-06-12.gpx"),
            File(app.cacheDir, "other/Walk-2024-06-12.gpx"),
            File(root, "../Walk-2024-06-12.gpx"),
            File(root, "x/../../Walk-2024-06-12.gpx"),
            File(app.filesDir, "Walk-2024-06-12.gpx"),
            app.getDatabasePath("openhikes.db"),
            File(app.dataDir, "shared_prefs/x.xml"),
        )
        app.externalCacheDir?.let { outside += File(it, "gpx-exports/x.gpx") }
        for (file in outside) {
            assertThrows("${file.path} must not be shareable", IllegalArgumentException::class.java) {
                GpxShareIntents.uriFor(app, file)
            }
        }
    }

    @Test
    fun aCraftedUriCannotReachTheDatabaseOrAnythingOutsideTheExportDirectory() {
        val authority = GpxShareIntents.authority(app)
        val database = app.getDatabasePath("openhikes.db")
        assertThat(database.exists()).isTrue()
        val crafted = listOf(
            "content://$authority/gpx_exports/../../databases/openhikes.db",
            "content://$authority/gpx_exports/..%2F..%2Fdatabases%2Fopenhikes.db",
            "content://$authority/gpx_exports/%2e%2e/%2e%2e/databases/openhikes.db",
            "content://$authority/databases/openhikes.db",
            "content://$authority/cache/gpx-exports/x/y.gpx",
            "content://$authority/",
        )

        val outcomes = crafted.associateWith { text ->
            val failure = runCatching { app.contentResolver.openInputStream(Uri.parse(text))?.use { it.read() } }.exceptionOrNull()
            failure?.javaClass?.simpleName ?: "OPENED"
        }
        // Whatever the refusal, nothing was opened. The bare root URI makes FileProvider itself throw
        // StringIndexOutOfBoundsException under the app's own UID. Another UID without a grant is
        // refused before FileProvider is consulted (next test); one that holds a grant for any file
        // reaches getType only, and GpxShareProviderRootProbeInstrumentedTest shows that is harmless.
        val refused = setOf(
            "SecurityException", "IllegalArgumentException", "FileNotFoundException", "StringIndexOutOfBoundsException",
        )
        assertThat(outcomes.filterValues { it !in refused }).isEmpty()
    }

    // ---- what another app can do with the grant ----------------------------------------------
    //
    // Instrumentation runs under the app's own UID, so the test context cannot stand in for another
    // app. The shell (UID 2000, package com.android.shell) is a real second UID: the grant is made
    // exactly as a share intent makes it (grantUriPermission with FLAG_GRANT_READ_URI_PERMISSION)
    // and the shell's `content` command is the receiver.

    private class Shell(val out: ByteArray, val err: String)

    private fun shell(command: String): Shell {
        val streams = instrumentation.uiAutomation.executeShellCommandRwe(command)
        // Nothing to send: close stdin at once so a command that waits for input sees end-of-file.
        ParcelFileDescriptor.AutoCloseOutputStream(streams[1]).close()
        val out = ParcelFileDescriptor.AutoCloseInputStream(streams[0]).use { it.readBytes() }
        val err = ParcelFileDescriptor.AutoCloseInputStream(streams[2]).use { it.readBytes() }.decodeToString()
        return Shell(out, err)
    }

    private fun grantToShell(uri: Uri) = app.grantUriPermission(SHELL_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun Shell.isDenied() = err.contains("SecurityException") || err.contains("Permission Denial")

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun anotherUidIsRefusedEveryCraftedUriBeforeTheProviderIsConsulted() {
        val authority = GpxShareIntents.authority(app)
        val real = GpxShareIntents.uriFor(app, stage().file)
        val crafted = listOf(
            "content://$authority/gpx_exports/../../databases/openhikes.db",
            "content://$authority/gpx_exports/..%2F..%2Fdatabases%2Fopenhikes.db",
            "content://$authority/databases/openhikes.db",
            "content://$authority/",
            real.toString().replace("/gpx_exports/", "/gpx_exports/../"),
        )

        for (uri in crafted) {
            val read = shell("content read --uri $uri")
            assertThat(read.out).isEmpty()
            assertThat(read.isDenied()).isTrue()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun withoutAGrantAnotherUidCannotOpenTheStagedFile() {
        val uri = GpxShareIntents.uriFor(app, stage().file)

        val read = shell("content read --uri $uri")

        assertThat(read.out).isEmpty()
        assertThat(read.isDenied()).isTrue()
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun aReadGrantLetsAnotherUidReadTheExactBytesAndNothingMore() {
        val file = stage().file
        val uri = GpxShareIntents.uriFor(app, file)
        grantToShell(uri)

        val read = shell("content read --uri $uri")
        assertThat(read.out).isEqualTo(document)
        assertThat(read.isDenied()).isFalse()

        // The grant is read-only: truncating/writing and deleting are refused, and the file is intact.
        val write = shell("content write --uri $uri")
        assertThat(write.isDenied()).isTrue()
        val delete = shell("content delete --uri $uri")
        assertThat(delete.isDenied()).isTrue()
        assertThat(file.readBytes()).isEqualTo(document)

        app.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val afterRevoke = shell("content read --uri $uri")
        assertThat(afterRevoke.out).isEmpty()
        assertThat(afterRevoke.isDenied()).isTrue()
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun aGrantForOneShareDoesNotOpenAnotherSharesFile() {
        val granted = GpxShareIntents.uriFor(app, stage("A-2024-06-12.gpx").file)
        val other = GpxShareIntents.uriFor(app, stage("B-2024-06-12.gpx").file)
        grantToShell(granted)

        assertThat(shell("content read --uri $granted").out).isEqualTo(document)
        val denied = shell("content read --uri $other")
        assertThat(denied.out).isEmpty()
        assertThat(denied.isDenied()).isTrue()
        app.revokeUriPermission(granted, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    fun theProviderReportsTheDeterministicFileNameAndSize() {
        val file = stage("Höhenweg-2024-06-12.gpx").file
        val uri = GpxShareIntents.uriFor(app, file)

        app.contentResolver.query(uri, null, null, null, null)!!.use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))).isEqualTo("Höhenweg-2024-06-12.gpx")
            assertThat(cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))).isEqualTo(document.size.toLong())
        }
    }

    // ---- the share intent --------------------------------------------------------------------

    @Test
    fun theChooserWrapsAReadOnlyGpxSendIntentWithTheFileProviderUri() {
        val file = stage().file
        val uri = GpxShareIntents.uriFor(app, file)

        val chooser = GpxShareIntents.chooserIntent(app, file)
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!

        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("application/gpx+xml")
        assertThat(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(send.data).isNull()
        assertThat(send.clipData!!.itemCount).isEqualTo(1)
        assertThat(send.clipData!!.getItemAt(0).uri).isEqualTo(uri)
        for (flags in listOf(send.flags, chooser.flags)) {
            assertThat(flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
            assertThat(flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
            assertThat(flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).isEqualTo(0)
            assertThat(flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).isEqualTo(0)
        }
        // Nothing but the stream travels: no path, no extra text with coordinates.
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isNull()
        assertThat(send.extras!!.keySet()).containsExactly(Intent.EXTRA_STREAM)
    }

    @Test
    fun openHikesOwnImporterIsExcludedFromItsOwnChooser() {
        val chooser = GpxShareIntents.chooserIntent(app, stage().file)

        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList()

        assertThat(excluded).containsExactly(ComponentName(app, MainActivity::class.java))
    }

    // ---- launching ---------------------------------------------------------------------------

    private class FailingContext(base: Context, private val failure: RuntimeException) : ContextWrapper(base) {
        var attempts = 0
        override fun startActivity(intent: Intent) {
            attempts++
            throw failure
        }
    }

    @Test
    fun noRecipientIsReportedAsSuchAndNothingIsThrown() {
        val context = FailingContext(app, ActivityNotFoundException("none"))

        val outcome = GpxShareIntents.launch(context, stage())

        assertThat(outcome).isEqualTo(GpxShareOutcome.NO_RECIPIENT)
        assertThat(context.attempts).isEqualTo(1)
    }

    @Test
    fun aRefusedLaunchIsReportedAsFailedAndNothingIsThrown() {
        assertThat(GpxShareIntents.launch(FailingContext(app, SecurityException("no")), stage())).isEqualTo(GpxShareOutcome.FAILED)
        assertThat(GpxShareIntents.launch(FailingContext(app, IllegalStateException("no")), stage())).isEqualTo(GpxShareOutcome.FAILED)
    }

    @Test
    fun aFileOutsideTheProviderPathsIsFailedNotShared() {
        val stray = File(app.cacheDir, "stray-${System.nanoTime()}.gpx").apply { writeText("x") }
        extraDirectories += stray
        val context = FailingContext(app, IllegalStateException("must not be launched"))

        val outcome = GpxShareIntents.launch(context, StagedGpx("stray", stray))

        assertThat(outcome).isEqualTo(GpxShareOutcome.FAILED)
        assertThat(context.attempts).isEqualTo(0)
    }

    // ---- storage and cleanup in the real cache -----------------------------------------------

    @Test
    fun stagedFilesLiveInTheAppsPrivateCacheNotInExternalStorage() {
        val staged = stage()

        assertThat(root.canonicalPath).isEqualTo(File(app.cacheDir, "gpx-exports").canonicalPath)
        assertThat(staged.file.canonicalPath).startsWith(app.cacheDir.canonicalPath)
        app.externalCacheDir?.let { assertThat(staged.file.canonicalPath).doesNotContain(it.canonicalPath) }
        assertThat(staged.file.parentFile!!.parentFile!!.canonicalFile).isEqualTo(root.canonicalFile)
        assertThat(staged.file.readBytes()).isEqualTo(document)
    }

    @Test
    fun anExpiredShareIsPurgedFromTheRealCacheAndARecentOneAndUnrelatedFilesAreKept() {
        root.mkdirs()
        val old = File(root, "old-" + System.nanoTime()).apply { mkdirs() }
        File(old, "Old-2024-01-01.gpx").writeText("old")
        val recent = File(root, "recent-" + System.nanoTime()).apply { mkdirs() }
        File(recent, "Recent-2024-01-01.gpx").writeText("recent")
        val unrelated = File(app.cacheDir, "unrelated-" + System.nanoTime() + ".tmp").apply { writeText("keep") }
        extraDirectories += listOf(old, recent, unrelated)
        val twoHoursAgo = System.currentTimeMillis() - 2 * GpxShareStaging.DEFAULT_TTL_MS
        old.listFiles()!!.forEach { it.setLastModified(twoHoursAgo) }
        old.setLastModified(twoHoursAgo)
        unrelated.setLastModified(twoHoursAgo)

        // A fresh instance, as after a process restart: it remembers nothing but what is on disk.
        val result = GpxShareStaging(root).purgeExpired()

        assertThat(result.failed).isEqualTo(0)
        assertThat(old.exists()).isFalse()
        assertThat(recent.exists()).isTrue()
        assertThat(unrelated.readText()).isEqualTo("keep")
    }

    @Test
    fun anActiveShareSurvivesAPurgeEvenWhenItIsOldAndGoesOnceReleased() {
        var now = System.currentTimeMillis()
        val aging = GpxShareStaging(root, clockMs = { now })
        val held = aging.reserve("Held-2024-06-12.gpx", 1L)
        held.file.writeText("x")
        extraDirectories += held.file.parentFile!!
        now += 5 * GpxShareStaging.DEFAULT_TTL_MS

        aging.purgeExpired()

        assertThat(held.file.exists()).isTrue()
        aging.release(held)
        aging.purgeExpired()
        assertThat(held.file.exists()).isFalse()
    }

    @Test
    fun theApplicationPurgesOldSharesAtStartUp() {
        val application = app.applicationContext as OpenHikesApplication
        root.mkdirs()
        val old = File(root, "startup-" + System.nanoTime()).apply { mkdirs() }
        File(old, "Old-2024-01-01.gpx").writeText("old")
        extraDirectories += old
        val longAgo = System.currentTimeMillis() - 3 * GpxShareStaging.DEFAULT_TTL_MS
        old.listFiles()!!.forEach { it.setLastModified(longAgo) }
        old.setLastModified(longAgo)

        // Exactly what OpenHikesApplication.onCreate runs.
        runBlocking { application.gpxShare.purgeExpiredAsync().join() }

        assertThat(old.exists()).isFalse()
    }
}
