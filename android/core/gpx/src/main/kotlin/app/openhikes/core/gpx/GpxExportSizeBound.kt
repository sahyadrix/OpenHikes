package app.openhikes.core.gpx

/**
 * A provable lower bound of the GPX document the Rust writer (`export.rs`) would build for a track, used
 * to refuse a hike that cannot fit in [GpxImportLimits.MAX_FILE_SIZE_BYTES] before anything is serialized.
 *
 * It is a **minimum**, never an estimate: every part below is the least the writer can emit for it, so a
 * hike is refused only when even that least already exceeds the limit. A hike whose real document is
 * larger than the bound but still within the limit is not refused here; the exact size check on the
 * serialized bytes ([GpxExporter]) still decides it. Nothing is built or allocated beyond counters.
 *
 * What the bound counts, per the writer:
 * - the fixed header, footer and element tags, exactly;
 * - a coordinate as at least 9 characters (`{:.7}` always writes a digit, a point and seven decimals);
 * - an elevation as at least 4 characters (`{:.2}`), only when finite (the writer omits others);
 * - a timestamp as exactly 24 characters (`YYYY-MM-DDThh:mm:ss.mmmZ`);
 * - text as its UTF-8 size after the writer drops the characters XML 1.0 cannot carry (escaping only
 *   ever lengthens it);
 * - one `<trkseg>`, however many pauses cut the track into more.
 *
 * What it leaves out (so it can only under-count): extra segments, place symbols, a place's OSM link
 * beyond its fixed part, a nameless place's fallback name, the photograph name and symbol, and digits
 * beyond the minimum.
 */
object GpxExportSizeBound {

    /** @throws GpxExportException [GpxExportFailure.TOO_LARGE] when the least possible document exceeds the limit. */
    fun check(track: GpxExportTrack) {
        if (minimumBytes(track) > GpxImportLimits.MAX_FILE_SIZE_BYTES) throw GpxExportException(GpxExportFailure.TOO_LARGE)
    }

    /** @throws GpxExportException [GpxExportFailure.TOO_LARGE] if the arithmetic itself overflows a [Long]. */
    fun minimumBytes(track: GpxExportTrack): Long =
        sum(HEADER_AND_FOOTER, metadata(track), trackFrame(track), points(track), places(track), photographs(track))

    private fun metadata(track: GpxExportTrack): Long {
        var n = sum(METADATA_FRAME, element(NAME, track.name), TIME_LINE)
        track.description?.let { n = add(n, element(DESC, it)) }
        track.author?.let { n = sum(n, AUTHOR_FRAME, element(AUTHOR_NAME, it)) }
        track.keywords?.let { n = add(n, element(KEYWORDS, it)) }
        return n
    }

    private fun trackFrame(track: GpxExportTrack): Long {
        var n = sum(TRACK_FRAME, element(NAME, track.name))
        track.description?.let { n = add(n, element(DESC, it)) }
        return n
    }

    private fun points(track: GpxExportTrack): Long {
        var bare = 0L
        var elevated = 0L
        var stamped = 0L
        for (point in track.route) {
            val hasElevation = point.altitudeMeters?.isFinite() == true
            val hasTime = point.timestampSeconds != null
            if (hasElevation) elevated++
            if (hasTime) stamped++
            if (!hasElevation && !hasTime) bare++
        }
        val full = track.route.size.toLong() - bare
        return sum(
            mul(bare, SELF_CLOSED_POINT),
            mul(full, add(OPEN_POINT, CLOSE_POINT)),
            mul(elevated, ELEVATION_LINE),
            mul(stamped, TIME_LINE),
        )
    }

    private fun places(track: GpxExportTrack): Long {
        var n = 0L
        for (place in track.places) {
            // The name line is always written; its text is the place's name, or a fallback this bound does not count.
            var each = sum(WAYPOINT_FRAME, element(NAME, place.name))
            if (place.note.isNotEmpty()) each = add(each, element(DESC, place.note))
            if (place.osmElementType != null) each = add(each, LINK_FRAME)
            n = add(n, each)
        }
        return n
    }

    private fun photographs(track: GpxExportTrack): Long =
        mul(track.photographs.size.toLong(), sum(WAYPOINT_FRAME, TIME_LINE, NAME, SYM))

    /** An element line with its text: tags, indentation and newline plus the least its text can come to. */
    private fun element(frame: Long, text: String): Long = add(frame, textBytes(text))

    /** UTF-8 bytes of [text] that survive the writer's escaping; escaping never shortens what survives. */
    internal fun textBytes(text: String): Long {
        var bytes = 0L
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                    bytes += 4
                    i++
                }
                c.isSurrogate() -> Unit
                c.code < 0x20 -> if (c.code == 0x9 || c.code == 0xA || c.code == 0xD) bytes += 1
                c.code < 0x80 -> bytes += 1
                c.code < 0x800 -> bytes += 2
                c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }

    internal fun add(a: Long, b: Long): Long = try {
        Math.addExact(a, b)
    } catch (e: ArithmeticException) {
        throw GpxExportException(GpxExportFailure.TOO_LARGE, e)
    }

    internal fun mul(a: Long, b: Long): Long = try {
        Math.multiplyExact(a, b)
    } catch (e: ArithmeticException) {
        throw GpxExportException(GpxExportFailure.TOO_LARGE, e)
    }

    private fun sum(vararg parts: Long): Long = parts.fold(0L, ::add)

    // Pure ASCII, so a literal's length is its byte count. Each mirrors a line of `export.rs`.
    private fun bytes(literal: String): Long = literal.length.toLong()

    private const val MIN_COORDINATE = 9L // "0.0000000"
    private const val MIN_ELEVATION = 4L // "0.00"
    private const val TIMESTAMP = 24L // "2000-01-01T00:00:00.000Z"

    private val HEADER_AND_FOOTER = bytes(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.1\" creator=\"OpenHikes\"" +
            " xmlns=\"http://www.topografix.com/GPX/1/1\"" +
            " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"" +
            " xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd\">\n" +
            "</gpx>\n",
    )

    // Element lines without their text: indentation, open and close tag, newline.
    private val NAME = bytes("    <name></name>\n")
    private val DESC = bytes("    <desc></desc>\n")
    private val KEYWORDS = bytes("    <keywords></keywords>\n")
    private val AUTHOR_NAME = bytes("      <name></name>\n")
    private val SYM = bytes("    <sym></sym>\n")
    private val TIME_LINE = bytes("    <time></time>\n") + TIMESTAMP
    private val AUTHOR_FRAME = bytes("    <author>\n    </author>\n")

    private val METADATA_FRAME = bytes("  <metadata>\n  </metadata>\n")
    private val TRACK_FRAME = bytes("  <trk>\n    <trkseg>\n    </trkseg>\n  </trk>\n")

    private val WAYPOINT_FRAME =
        bytes("  <wpt lat=\"") + MIN_COORDINATE + bytes("\" lon=\"") + MIN_COORDINATE + bytes("\">\n") + bytes("  </wpt>\n")
    private val LINK_FRAME = bytes("    <link href=\"https://www.openstreetmap.org/\"/>\n")

    private val POINT_START = bytes("      <trkpt lat=\"") + MIN_COORDINATE + bytes("\" lon=\"") + MIN_COORDINATE
    private val SELF_CLOSED_POINT = POINT_START + bytes("\"/>\n")
    private val OPEN_POINT = POINT_START + bytes("\">\n")
    private val CLOSE_POINT = bytes("      </trkpt>\n")
    private val ELEVATION_LINE = bytes("        <ele></ele>\n") + MIN_ELEVATION
}
