package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Swift `GPXExportTests+FileName`, one test per Swift test. */
class GpxExportFileNameTest {

    private val utc = ZoneOffset.UTC
    private val date = 1_718_181_000_000L // 2024-06-12T08:50:00Z

    private fun name(hike: String, dateMs: Long = date, zone: ZoneId = utc) = GpxExportFileName.of(hike, dateMs, zone)

    private fun combining(graphemes: Int, marks: Int) = "e${"\u0301".repeat(marks)}".repeat(graphemes)

    @Test
    fun theNameIsTheHikesNameItsDateAndGpx() {
        assertThat(name("Thumsee Loop")).isEqualTo("Thumsee Loop-2024-06-12.gpx")
    }

    @Test
    fun theDateIsTheHikesOwnDayInTheGivenZone() {
        // 23:30 UTC on 12 June is already 13 June in Tokyo.
        val late = Instant.parse("2024-06-12T23:30:00Z").toEpochMilli()
        assertThat(name("Walk", late, ZoneOffset.UTC)).isEqualTo("Walk-2024-06-12.gpx")
        assertThat(name("Walk", late, ZoneId.of("Asia/Tokyo"))).isEqualTo("Walk-2024-06-13.gpx")
    }

    @Test
    fun theSameInputsAlwaysGiveTheSameName() {
        assertThat(name("Ridge: 1")).isEqualTo(name("Ridge: 1"))
    }

    @Test
    fun charactersAFileSystemWontTakeBecomeHyphens() {
        assertThat(name("Ridge/Loop: 2\\3")).startsWith("Ridge-Loop- 2-3-")
        assertThat(name("a?b*c|d\"e<f>g%h")).startsWith("a-b-c-d-e-f-g-h-")
        assertThat(name("tab\there\nnewline")).startsWith("tab-here-newline-")
    }

    @Test
    fun namesThatDifferOnlyInPunctuationStayDifferent() {
        // Replaced, not deleted: "a/b" does not collapse onto "ab".
        assertThat(name("a/b")).isEqualTo("a-b-2024-06-12.gpx")
        assertThat(name("a/b")).isNotEqualTo(name("ab"))
    }

    @Test
    fun aLeadingDotIsTrimmedRatherThanExportedAsAHiddenFile() {
        assertThat(name(".hidden")).startsWith("hidden-")
    }

    @Test
    fun aNameWithNothingUsableLeftFallsBack() {
        assertThat(name("")).startsWith("Hike-")
        assertThat(name("   ")).startsWith("Hike-")
        assertThat(name("...")).startsWith("Hike-")
        // Control characters are not "nothing": they become hyphens, which are usable.
        assertThat(name("\u0000\u0001")).startsWith("--")
    }

    @Test
    fun aVeryLongNameIsTruncatedToTheStemLimit() {
        val stem = name("a".repeat(GpxExportFileName.MAX_STEM_CHARACTERS * 3)).takeWhile { it == 'a' }
        assertThat(stem).hasLength(GpxExportFileName.MAX_STEM_CHARACTERS)
    }

    @Test
    fun aNameShortInCharactersAndHeavyInBytesIsBoundedByBytesToo() {
        val heavy = combining(graphemes = 12, marks = 20)
        assertThat(heavy.toByteArray().size).isGreaterThan(GpxExportFileName.MAX_FILE_NAME_BYTES)

        val fileName = name(heavy)

        assertThat(fileName.toByteArray().size).isAtMost(GpxExportFileName.MAX_FILE_NAME_BYTES)
        assertThat(fileName).endsWith("-2024-06-12.gpx")
    }

    @Test
    fun theByteBoundCutsOnGraphemeBoundaries() {
        // Two scalars (8 UTF-8 bytes) per flag, so 64 of them are far past the budget.
        val flag = "\uD83C\uDDE9\uD83C\uDDEA"
        val fileName = name(flag.repeat(GpxExportFileName.MAX_STEM_CHARACTERS))
        val stem = fileName.removeSuffix("-2024-06-12.gpx")

        assertThat(stem).isNotEmpty()
        assertThat(stem.chunked(flag.length).all { it == flag }).isTrue()
        assertThat(fileName.toByteArray().size).isAtMost(GpxExportFileName.MAX_FILE_NAME_BYTES)
    }

    @Test
    fun aNameWhoseFirstGraphemeAloneIsTooHeavyFallsBack() {
        assertThat(name(combining(graphemes = 1, marks = 300))).startsWith("Hike-")
    }

    @Test
    fun theNameIsNeverLongerThanAFileSystemTakes() {
        listOf("a".repeat(500), combining(40, 5), "ä".repeat(200), "\uD83E\uDDED".repeat(100)).forEach {
            assertThat(name(it).toByteArray().size).isAtMost(GpxExportFileName.MAX_FILE_NAME_BYTES)
        }
    }
}
