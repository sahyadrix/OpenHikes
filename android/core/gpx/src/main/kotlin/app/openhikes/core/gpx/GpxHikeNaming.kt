package app.openhikes.core.gpx

import app.openhikes.core.model.HikeFormatters
import java.text.BreakIterator
import kotlin.math.roundToLong

/** Trims and bounds free text (Swift `BoundedText`): by characters a person would count, and by UTF-8 bytes. */
internal object BoundedText {
    /** A hike's name (Swift `TextBound.title`). */
    const val TITLE_CHARACTERS = 128

    fun bounded(raw: String?, maxCharacters: Int): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val maxBytes = maxCharacters * 4
        val clusters = BreakIterator.getCharacterInstance()
        clusters.setText(trimmed)
        var end = 0
        var count = 0
        var bytes = 0
        var next = clusters.next()
        // Whole grapheme clusters only, so the cut cannot split a flag or a skin-toned emoji.
        while (next != BreakIterator.DONE && count < maxCharacters) {
            val clusterBytes = trimmed.substring(end, next).toByteArray(Charsets.UTF_8).size
            if (bytes + clusterBytes > maxBytes) break
            bytes += clusterBytes
            end = next
            count++
            next = clusters.next()
        }
        return trimmed.substring(0, end).trim().ifEmpty { null }
    }
}

/** How an imported track is called (Swift `HikeTitle.imported`). */
object GpxHikeNaming {
    /** Used when the track has no name and the provider gave no file name. Swift would store an empty title. */
    const val FALLBACK_NAME = "Imported hike"

    /**
     * The track's own `<name>` when it has a usable one, otherwise the file's name. A file of several
     * tracks numbers an unnamed one (`"<file>, Track 2"`), because the file's name alone would give a
     * list of identical rows. Both sources are the sender's, so both are bounded.
     */
    fun name(trackName: String?, fileName: String?, trackNumber: Int, trackCount: Int): String {
        BoundedText.bounded(trackName, BoundedText.TITLE_CHARACTERS)?.let { return it }
        val base = fileName?.let { baseName(it) }?.takeIf { it.isNotBlank() } ?: FALLBACK_NAME
        val label = if (trackCount > 1) "$base, Track $trackNumber" else base
        return BoundedText.bounded(label, BoundedText.TITLE_CHARACTERS) ?: FALLBACK_NAME
    }

    private fun baseName(fileName: String): String {
        val leaf = fileName.substringAfterLast('/')
        val dot = leaf.lastIndexOf('.')
        return if (dot > 0) leaf.substring(0, dot) else leaf
    }

    internal fun draft(
        id: String,
        track: ImportedTrack,
        name: String,
        importedAtMs: Long,
    ) = GpxHikeDraft(
        id = id,
        name = name,
        // The track's own start, otherwise the moment of import (Swift `startTime ?? .now`).
        createdAtMs = track.startTimeSeconds?.let { (it * 1000.0).roundToLong() } ?: importedAtMs,
        durationSeconds = track.durationSeconds ?: 0.0,
        distanceMeters = track.distanceMeters,
        summary = HikeFormatters.formatDistance(track.distanceMeters),
        description = track.description,
        author = track.author,
        keywords = track.keywords,
        route = track.route,
        places = track.places,
        photographs = track.photographs,
    )
}
