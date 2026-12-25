package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.ZoneOffset

/**
 * The pre-serialization size check: a hike is refused early only when the smallest GPX document it
 * could possibly produce is already past [GpxImportLimits.MAX_FILE_SIZE_BYTES]. These tests pin both
 * halves: oversized hikes are refused, and nothing that may fit is.
 */
class GpxExportSizeBoundTest {

    private val limit = GpxImportLimits.MAX_FILE_SIZE_BYTES.toLong()

    private fun failureOf(track: GpxExportTrack): GpxExportFailure =
        assertThrows(GpxExportException::class.java) { GpxExportValidator.validate(track) }.failure

    private fun bare(count: Int) = List(count) { RouteCoordinate(47.0, 11.0) }

    private fun full(count: Int) = List(count) { point(47.0, 11.0, ele = 1.0, time = 1.0) }

    private fun place(name: String = "Hut", note: String = "") = ImportedPlace(47.0, 11.0, name, null, note)

    @Test
    fun anEmptyHikeKeepsItsOwnFailure() {
        assertThat(failureOf(exportTrack(route = emptyList()))).isEqualTo(GpxExportFailure.NO_POINTS)
    }

    @Test
    fun aSinglePointHikeKeepsItsOwnFailure() {
        assertThat(failureOf(exportTrack(points = 1))).isEqualTo(GpxExportFailure.TOO_SHORT)
    }

    @Test
    fun aNormalHikeIsAcceptedAndItsMinimumIsFarFromTheLimit() {
        val track = exportTrack(
            points = 5_000,
            places = listOf(place(note = "Spring")),
            photographs = listOf(ImportedPhotograph(47.0, 11.0, 5.0)),
        )
        GpxExportValidator.validate(track)
        assertThat(GpxExportSizeBound.minimumBytes(track)).isLessThan(limit / 20)
    }

    @Test
    fun theMaximumSupportedPointCountIsAcceptedWhenItsSmallestDocumentFits() {
        // 500,000 bare points need at least ~23.5 MB: under 32 MiB, so no early refusal.
        val track = exportTrack(route = bare(GpxImportLimits.MAX_POINT_COUNT))
        GpxExportValidator.validate(track)
        assertThat(GpxExportSizeBound.minimumBytes(track)).isLessThan(limit)
    }

    @Test
    fun theMaximumPointCountWithElevationAndTimeCannotFitAndIsRefusedEarly() {
        val track = exportTrack(route = full(GpxImportLimits.MAX_POINT_COUNT))
        assertThat(GpxExportSizeBound.minimumBytes(track)).isGreaterThan(limit)
        assertThat(failureOf(track)).isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun aPointCountAboveTheMaximumIsRefused() {
        assertThat(failureOf(exportTrack(route = bare(GpxImportLimits.MAX_POINT_COUNT + 1))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun largeMetadataPastTheLimitIsRefusedAndAllowedMetadataIsNot() {
        val base = exportTrack(points = 2)
        GpxExportValidator.validate(
            base.copy(description = "d".repeat(1_000_000), author = "a".repeat(1_000_000), keywords = "k".repeat(1_000_000)),
        )

        // The description is written twice (metadata and track), so 17 M characters alone are 34 M bytes.
        assertThat(failureOf(base.copy(description = "d".repeat(17_000_000)))).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(failureOf(base.copy(keywords = "k".repeat(GpxImportLimits.MAX_FILE_SIZE_BYTES))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(failureOf(base.copy(author = "a".repeat(GpxImportLimits.MAX_FILE_SIZE_BYTES))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(failureOf(base.copy(name = "n".repeat(17_000_000)))).isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun largeWaypointTextPastTheLimitIsRefusedAndAllowedTextIsNot() {
        GpxExportValidator.validate(exportTrack(places = listOf(place(note = "n".repeat(1_000_000)))))
        assertThat(failureOf(exportTrack(places = listOf(place(note = "n".repeat(GpxImportLimits.MAX_FILE_SIZE_BYTES))))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(failureOf(exportTrack(places = listOf(place(name = "n".repeat(GpxImportLimits.MAX_FILE_SIZE_BYTES))))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun theBoundaryAtExactly32MiBIsAcceptedAndOneByteMoreIsRefused() {
        val base = exportTrack(points = 2).copy(description = "", keywords = "")
        // The description counts twice, the keywords once, so any gap is hit exactly.
        val gap = limit - GpxExportSizeBound.minimumBytes(base)
        val atLimit = base.copy(description = "d".repeat((gap / 2).toInt()), keywords = "k".repeat((gap % 2).toInt()))

        assertThat(GpxExportSizeBound.minimumBytes(atLimit)).isEqualTo(limit)
        GpxExportValidator.validate(atLimit)

        val over = atLimit.copy(keywords = atLimit.keywords + "k")
        assertThat(GpxExportSizeBound.minimumBytes(over)).isEqualTo(limit + 1)
        assertThat(failureOf(over)).isEqualTo(GpxExportFailure.TOO_LARGE)
    }

    @Test
    fun unicodeTextIsCountedInUtf8BytesAndWhatTheWriterDropsIsNotCounted() {
        assertThat(GpxExportSizeBound.textBytes("abc")).isEqualTo(3)
        assertThat(GpxExportSizeBound.textBytes("é")).isEqualTo(2)
        assertThat(GpxExportSizeBound.textBytes("日本")).isEqualTo(6)
        assertThat(GpxExportSizeBound.textBytes("\uD83E\uDD7E")).isEqualTo(4)
        assertThat(GpxExportSizeBound.textBytes("a\tb\nc\r")).isEqualTo(6)
        // Dropped by the writer: other controls, U+FFFE, U+FFFF; a lone surrogate is never over-counted.
        assertThat(GpxExportSizeBound.textBytes("a\u0000\u0001\u001F\uFFFE\uFFFFb")).isEqualTo(2)
        assertThat(GpxExportSizeBound.textBytes("a\uD83Eb\uDD7E")).isEqualTo(2)
        // Escaping only lengthens: "&" is written as "&amp;", counted as the 1 byte it is at least.
        assertThat(GpxExportSizeBound.textBytes("&<>\"'")).isEqualTo(5)
    }

    @Test
    fun unicodeMetadataIsRefusedOnlyWhenItsUtf8SizeDoesNotFit() {
        // A 3-byte character written twice by the description: 6 M characters are 36 MB, too large.
        assertThat(failureOf(exportTrack(points = 2).copy(description = "日".repeat(6_000_000))))
            .isEqualTo(GpxExportFailure.TOO_LARGE)
        // The same character count as ASCII is only 12 MB: fits.
        GpxExportValidator.validate(exportTrack(points = 2).copy(description = "d".repeat(6_000_000)))
        // Characters the writer drops contribute nothing, however many there are.
        GpxExportValidator.validate(exportTrack(points = 2).copy(description = "\u0001".repeat(20_000_000)))
    }

    @Test
    fun arithmeticThatOverflowsIsATypedTooLargeNotAWrapAround() {
        val product = assertThrows(GpxExportException::class.java) { GpxExportSizeBound.mul(Long.MAX_VALUE, 2) }
        assertThat(product.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        val sum = assertThrows(GpxExportException::class.java) { GpxExportSizeBound.add(Long.MAX_VALUE, 1) }
        assertThat(sum.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(GpxExportSizeBound.add(1, 2)).isEqualTo(3)
        assertThat(GpxExportSizeBound.mul(0, Long.MAX_VALUE)).isEqualTo(0)
    }

    @Test
    fun aMalformedHikeIsStillInvalidDataEvenWhenItWouldAlsoBeTooLarge() {
        val route = full(GpxImportLimits.MAX_POINT_COUNT - 1) + point(99.0, 0.0)
        assertThat(failureOf(exportTrack(route = route))).isEqualTo(GpxExportFailure.INVALID_DATA)
    }

    @Test
    fun anEarlyRefusalNeverReachesTheSerializerOrTheSinkAndItsTypeIsPreserved() {
        val serializer = FakeSerializer()
        val sink = RecordingSink()
        val source = FakeExportSource { exportTrack(route = full(GpxImportLimits.MAX_POINT_COUNT)) }

        val error = assertThrows(GpxExportException::class.java) {
            runBlocking { GpxExporter(source, serializer, zone = { ZoneOffset.UTC }).export("h1", sink) }
        }

        assertThat(error.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(serializer.calls).isEqualTo(0)
        assertThat(sink.calls).isEqualTo(0)
    }

    @Test
    fun theExactCheckOnTheRealBytesStillRefusesWhatTheBoundLetsThrough() {
        // The bound lets this small hike through; a writer that returns 32 MiB + 1 is still refused afterwards.
        val serializer = FakeSerializer { ByteArray(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1) }
        val sink = RecordingSink()
        val error = assertThrows(GpxExportException::class.java) {
            runBlocking { GpxExporter(FakeExportSource(), serializer, zone = { ZoneOffset.UTC }).export("h1", sink) }
        }
        assertThat(error.failure).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(serializer.calls).isEqualTo(1)
        assertThat(sink.calls).isEqualTo(0)
    }
}
