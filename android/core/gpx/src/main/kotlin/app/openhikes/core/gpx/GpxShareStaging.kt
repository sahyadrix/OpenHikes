package app.openhikes.core.gpx

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID

/**
 * One GPX file staged for one share: `<root>/<directoryName>/<fileName>`. The directory is unique to
 * the share, so two shares of the same hike never overwrite each other and a name can never collide.
 */
data class StagedGpx(val directoryName: String, val file: File) {
    /** The deterministic, user-facing name ([GpxExportFileName]); what a receiving app shows. */
    val fileName: String get() = file.name
}

/**
 * What one [GpxShareStaging.purgeExpired] or [GpxShareStaging.clearAll] did. [kept] counts entries that
 * were not removed on purpose (not yet expired, or an active preparation); a [failed] entry could not
 * be removed and is retried by the next purge.
 */
data class GpxPurgeResult(val deleted: Int, val kept: Int, val failed: Int)

/** What the temporary sharing directory holds now: staged shares (one GPX file each) and their bytes. */
data class GpxStorageUsage(val fileCount: Int, val totalBytes: Long)

/**
 * The private directory GPX files wait in while the system Sharesheet hands them to another app.
 *
 * **Cleanup is by age, not by event.** Android reports neither when the chooser closes nor when the
 * receiving app has finished reading, so nothing here claims a share is "done". Instead:
 * - Each share directory is named `s<createdAtMs>-<hours>-<id>`: the moment it was created and the
 *   retention that was in force then. Its expiry is `created + retention`, read from the name, so it
 *   is **not reset by an app restart**, and a later change of the preference **never moves it**.
 * - Entries held by this process (being written, or waiting to be launched) are kept whatever their age.
 * - Everything else directly inside [root] that has outlived its retention is deleted, at app start, when
 *   the app comes to the foreground, before every share and on the person's request. [root] is
 *   dedicated to this class, so nothing else is ever touched; symbolic links are removed, never followed.
 * - An entry whose name carries no stamp (a leftover of a build before retention existed, or foreign)
 *   falls back to its newest file time and the original one-hour limit.
 * - A receiver still reading after the retention loses the file. That limit is accepted and documented.
 *
 * **Fixed capacity** ([MAX_ENTRIES] files, [MAX_TOTAL_BYTES] bytes): [reserve] first removes what has
 * expired, then counts what is left, *including* the file it is about to make and any share still being
 * prepared, and refuses with a typed error when that would exceed a limit. It never deletes an unexpired
 * file to make room and never truncates. Count, size, free-space check and directory creation happen
 * under one lock, so two shares cannot both pass the check and then overshoot.
 *
 * Cleanup is best-effort and only happens while the app runs.
 *
 * Plain `java.io`, so the rules run on the JVM. [root] must be a directory only this app can read
 * (the app's cache subdirectory), never external storage.
 */
class GpxShareStaging(
    private val root: File,
    private val retention: () -> GpxRetention = { GpxRetention.DEFAULT },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val usableSpaceBytes: (File) -> Long = { it.usableSpace },
) {
    private val lock = Any()

    /** Directory name → bytes promised to the share that holds it. Guarded by [lock]. */
    private val held: MutableMap<String, Long> = HashMap()

    /**
     * Creates the unique directory for one share and holds it (the purge skips it, and it counts
     * against capacity) until [release] or [delete]. The file itself is not created. [sizeBytes] is
     * what will be written.
     *
     * @throws GpxExportException [GpxExportFailure.SHARE_STAGING_FAILED] for an unsafe [fileName] or
     *   a directory that cannot be created, [GpxExportFailure.SHARE_CACHE_FULL] when 50 files or
     *   256 MiB would be exceeded after expired files were removed, and
     *   [GpxExportFailure.SHARE_DEVICE_STORAGE_LOW] when the device itself lacks the space.
     */
    fun reserve(fileName: String, sizeBytes: Long): StagedGpx = synchronized(lock) {
        if (sizeBytes < 0 || !isSafeFileName(fileName)) throw staging()
        if (isSymbolicLink(root) || (!root.isDirectory && !root.mkdirs() && !root.isDirectory)) throw staging()
        val id = newId()
        if (!isSafeFileName(id, requireGpxSuffix = false)) throw staging()

        purgeLocked()
        requireCapacity(sizeBytes)

        val now = clockMs()
        val name = "$STAMP_PREFIX$now-${retention().hours}-$id"
        val directory = File(root, name)
        // mkdir, not mkdirs: an existing directory means a collision, and nothing is shared between shares.
        if (!directory.mkdir()) throw staging()
        val file = File(directory, fileName)
        val contained = try {
            file.canonicalFile.parentFile == directory.canonicalFile &&
                directory.canonicalFile.parentFile == root.canonicalFile
        } catch (_: java.io.IOException) {
            false
        }
        if (!contained) {
            deleteTree(directory)
            throw staging()
        }
        held[name] = sizeBytes
        StagedGpx(name, file)
    }

    /** The staged file no longer needs protection from the purge; its age now decides. */
    fun release(staged: StagedGpx) {
        synchronized(lock) { held -= staged.directoryName }
    }

    /** Removes the share's directory and file now. `true` when nothing is left; never throws. */
    fun delete(staged: StagedGpx): Boolean = synchronized(lock) {
        held -= staged.directoryName
        deleteTree(staged.file.parentFile ?: return false)
    }

    /** Deletes every entry in [root] that has outlived its retention and is not held. Never throws. */
    fun purgeExpired(): GpxPurgeResult = synchronized(lock) { purgeLocked() }

    /**
     * Deletes every entry in [root] that is not held by a share being prepared, expired or not: the
     * person asked for it. Only [root]'s own children are touched; never anything outside it, never
     * through a symbolic link. Never throws; a [GpxPurgeResult.failed] entry is retried by later purges.
     */
    fun clearAll(): GpxPurgeResult = synchronized(lock) {
        val entries = entriesLocked() ?: return GpxPurgeResult(0, 0, 0)
        var deleted = 0
        var kept = 0
        var failed = 0
        for (entry in entries) {
            when {
                entry.name in held -> kept++
                deleteTree(entry) -> deleted++
                else -> failed++
            }
        }
        GpxPurgeResult(deleted, kept, failed)
    }

    /** How many staged files [root] holds and how large they are. Symbolic links are never followed. */
    fun usage(): GpxStorageUsage = synchronized(lock) {
        val entries = entriesLocked() ?: return GpxStorageUsage(0, 0L)
        GpxStorageUsage(entries.size, entries.sumOf { diskBytes(it) })
    }

    private fun purgeLocked(): GpxPurgeResult {
        val entries = entriesLocked() ?: return GpxPurgeResult(0, 0, 0)
        val now = clockMs()
        var deleted = 0
        var kept = 0
        var failed = 0
        for (entry in entries) {
            if (entry.name in held || !isExpired(entry, now)) {
                kept++
            } else if (deleteTree(entry)) {
                deleted++
            } else {
                failed++
            }
        }
        return GpxPurgeResult(deleted, kept, failed)
    }

    /** [root]'s children, or `null` when it is missing, unreadable or a symbolic link (never listed through one). */
    private fun entriesLocked(): Array<File>? {
        if (isSymbolicLink(root)) return null
        return try {
            root.listFiles()
        } catch (_: SecurityException) {
            null
        }
    }

    private fun requireCapacity(sizeBytes: Long) {
        val entries = entriesLocked() ?: throw staging()
        if (entries.size >= MAX_ENTRIES) throw GpxExportException(GpxExportFailure.SHARE_CACHE_FULL)
        var total = 0L
        for (entry in entries) total += maxOf(diskBytes(entry), held[entry.name] ?: 0L)
        // Written to avoid overflow: total + sizeBytes > MAX_TOTAL_BYTES.
        if (sizeBytes > MAX_TOTAL_BYTES - total) throw GpxExportException(GpxExportFailure.SHARE_CACHE_FULL)
        // The limit is not a promise that the device has the space.
        if (usableSpaceBytes(root) < sizeBytes + FREE_SPACE_MARGIN_BYTES) {
            throw GpxExportException(GpxExportFailure.SHARE_DEVICE_STORAGE_LOW)
        }
    }

    /**
     * Expired when its retention has run out, counted from the creation time in its name. A creation
     * time further in the future than the retention (a clock that was wrong) counts as expired, so a
     * bad clock cannot make a file immortal. A link is never ours and is always removed.
     */
    private fun isExpired(entry: File, now: Long): Boolean {
        if (isSymbolicLink(entry)) return true
        val stamp = STAMP.matchEntire(entry.name)
        val createdMs: Long
        val ttlMs: Long
        val parsedRetention = stamp?.groupValues?.get(2)?.toIntOrNull()?.let { GpxRetention.fromHours(it) }
        val parsedCreated = stamp?.groupValues?.get(1)?.toLongOrNull()
        if (parsedRetention != null && parsedCreated != null) {
            createdMs = parsedCreated
            ttlMs = parsedRetention.ttlMs
        } else {
            createdMs = newestModified(entry)
            ttlMs = DEFAULT_TTL_MS
        }
        val age = now - createdMs
        return age >= ttlMs || age < -ttlMs
    }

    private fun newestModified(entry: File): Long {
        var newest = entry.lastModified()
        entry.listFiles()?.forEach { newest = maxOf(newest, it.lastModified()) }
        return newest
    }

    private fun staging() = GpxExportException(GpxExportFailure.SHARE_STAGING_FAILED)

    companion object {
        /** The retention before the preference existed; applies to entries that carry no stamp. */
        const val DEFAULT_TTL_MS: Long = 60L * 60L * 1000L

        /** Fixed internal limits. They are not settings and are not shown as settings. */
        const val MAX_ENTRIES: Int = 50
        const val MAX_TOTAL_BYTES: Long = 256L * 1024L * 1024L

        /** Free space that must remain on the device beyond the file itself. */
        const val FREE_SPACE_MARGIN_BYTES: Long = 8L * 1024L * 1024L

        /** The cache subdirectory name, and the FileProvider path that exposes only it. */
        const val DIRECTORY_NAME = "gpx-exports"

        private const val STAMP_PREFIX = "s"
        private val STAMP = Regex("^s(\\d{1,15})-(\\d)-.+$")

        private const val MAX_NAME_BYTES = 255

        /**
         * A bare file name: no separator, no `.`/`..`, no control character, 255 bytes at most and a
         * `.gpx` extension. [GpxExportFileName] already produces such names; this refuses anything else.
         */
        fun isSafeFileName(name: String, requireGpxSuffix: Boolean = true): Boolean {
            if (name.isEmpty() || name == "." || name == "..") return false
            if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) return false
            if (name.any { it == '/' || it == '\\' || it == ':' || it.isISOControl() }) return false
            return !requireGpxSuffix || name.endsWith(".gpx", ignoreCase = true)
        }

        private fun isSymbolicLink(file: File): Boolean = try {
            Files.isSymbolicLink(file.toPath())
        } catch (_: Exception) {
            false
        }

        /** Bytes below [file], counting regular files only and never following a symbolic link. */
        private fun diskBytes(file: File): Long = when {
            isSymbolicLink(file) -> 0L
            file.isFile -> file.length()
            file.isDirectory -> file.listFiles()?.sumOf { diskBytes(it) } ?: 0L
            else -> 0L
        }

        /** Deletes [file] and what is below it. A symbolic link is removed itself and never followed. */
        internal fun deleteTree(file: File): Boolean {
            var clean = true
            if (!isSymbolicLink(file) && file.isDirectory) {
                val children = file.listFiles()
                if (children == null) clean = false else children.forEach { clean = deleteTree(it) && clean }
            }
            return try {
                (file.delete() || !file.exists()) && clean
            } catch (_: SecurityException) {
                false
            }
        }
    }
}

/** [GpxDocument] over a file this share just reserved: ours, and empty until the write starts. */
internal class FileGpxDocument(private val file: File) : GpxDocument {
    override fun sizeBytes(): Long = if (file.exists()) file.length() else 0L

    override fun openForWrite(): OutputStream = file.outputStream()

    override fun delete(): Boolean = try {
        file.delete()
    } catch (_: SecurityException) {
        false
    }
}
