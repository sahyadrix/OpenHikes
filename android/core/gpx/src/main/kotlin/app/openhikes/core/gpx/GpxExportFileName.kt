package app.openhikes.core.gpx

import java.text.BreakIterator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The name an exported hike is offered under, e.g. `Thumsee Loop-2026-06-12.gpx`: a port of Swift
 * `GPXExport.fileName(for:)`. Deterministic: the same name, date and zone always give the same file
 * name. Dated, because two walks of the same trail would otherwise export to the same file.
 */
object GpxExportFileName {
    /** Used when nothing of a hike's name is left (Swift `fallbackFileStem`). */
    const val FALLBACK_STEM = "Hike"

    /** Most characters a person would count in the name part (Swift `maximumFileStemLength`). */
    const val MAX_STEM_CHARACTERS = 64

    /** `NAME_MAX`: what file systems ration the last path component in, in UTF-8 bytes. */
    const val MAX_FILE_NAME_BYTES = 255

    private const val EXTENSION = ".gpx"

    /** Path separators and the characters Windows and cloud drives reject. */
    private val RESERVED = "/\\:?%*|\"<>".toSet()

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /**
     * @param dateMs the hike's date, Unix milliseconds.
     * @param zone the zone the date is read in: the person's own day, as in Swift.
     */
    fun of(hikeName: String, dateMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        // The suffix gets its bytes first: the date and the extension are what make the name useful.
        val suffix = "-${DATE.format(LocalDate.ofInstant(Instant.ofEpochMilli(dateMs), zone))}$EXTENSION"
        val available = MAX_FILE_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        return stem(hikeName, available) + suffix
    }

    /**
     * Reserved characters become hyphens rather than disappearing, so two hikes whose names differ
     * only in punctuation still export to different files. A leading dot is dropped, because it would
     * hide the file. Cut a whole grapheme at a time, so a flag or an accent is never split.
     */
    private fun stem(name: String, availableBytes: Int): String {
        val replaced = buildString(name.length) {
            name.codePoints().forEach { cp ->
                if (isReserved(cp)) append('-') else appendCodePoint(cp)
            }
        }
        val clusters = graphemes(trimmed(replaced)).take(MAX_STEM_CHARACTERS).toMutableList()
        while (clusters.isNotEmpty() && clusters.sumOf { it.toByteArray(Charsets.UTF_8).size } > availableBytes) {
            clusters.removeAt(clusters.lastIndex)
        }
        // Trimmed again because a cut can expose whitespace that was interior.
        return trimmed(clusters.joinToString("")).ifEmpty { FALLBACK_STEM }
    }

    private fun isReserved(codePoint: Int): Boolean {
        if (codePoint <= 0xFFFF && codePoint.toChar() in RESERVED) return true
        val type = Character.getType(codePoint)
        return type == Character.CONTROL.toInt() || type == Character.UNASSIGNED.toInt() ||
            type == Character.SURROGATE.toInt()
    }

    private fun trimmed(text: String): String =
        text.trim { it == '.' || it.isWhitespace() || Character.isSpaceChar(it) }

    private fun graphemes(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
        boundaries.setText(text)
        val out = ArrayList<String>()
        var start = 0
        var end = boundaries.next()
        while (end != BreakIterator.DONE) {
            out += text.substring(start, end)
            start = end
            end = boundaries.next()
        }
        return out
    }
}
