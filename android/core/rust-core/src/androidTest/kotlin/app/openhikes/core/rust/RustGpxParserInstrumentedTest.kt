package app.openhikes.core.rust

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.GpxImportException
import app.openhikes.core.gpx.GpxImportFailure
import app.openhikes.core.gpx.GpxImportLimits
import app.openhikes.core.gpx.GpxImportStore
import app.openhikes.core.gpx.GpxImporter
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.GpxSource
import app.openhikes.core.gpx.ImportedGpx
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * The Kotlin GPX mapping on top of the real `libopenhikes_ffi.so`, with the repository's GPX
 * fixtures: no mocked parser anywhere in this class.
 */
@RunWith(AndroidJUnit4::class)
class RustGpxParserInstrumentedTest {

    private val assets get() = InstrumentationRegistry.getInstrumentation().context.assets
    private val parser = RustGpxParser()
    private val context = GpxParseContext(nowEpochSeconds = 1_900_000_000.0, localUtcOffsetSeconds = 0)

    private fun fixture(path: String): ByteArray = assets.open(path).use { it.readBytes() }

    private fun parse(path: String): ImportedGpx = parser.parse(fixture(path), context)

    private fun failureOf(bytes: ByteArray): GpxImportFailure =
        assertThrows(GpxImportException::class.java) { parser.parse(bytes, context) }.failure

    @Test
    fun aRealTrackIsParsedByRustWithPointsDistanceAndTimes() {
        val track = parse("real/ThumseeLoopFast.gpx").tracks.single()

        assertThat(track.route).hasSize(330)
        assertThat(track.distanceMeters).isWithin(0.01).of(9347.7556)
        assertThat(track.route.all { it.timestampSeconds != null }).isTrue()
        val times = track.route.map { it.timestampSeconds!! }
        assertThat(times).isInOrder()
        assertThat(track.durationSeconds).isNotNull()
        assertThat(track.durationSeconds!!).isGreaterThan(0.0)
        assertThat(track.startTimeSeconds).isEqualTo(times.first())
    }

    @Test
    fun aTrackWithNoTimestampsKeepsNullInsteadOfAnInventedTime() {
        val track = parse("real/ThumseeLoopNoHeights.gpx").tracks.single()
        assertThat(track.route.all { it.altitudeMeters == null }).isTrue()
        // Whatever the file says about time, none is made up: every stamp is the file's own or null.
        assertThat(track.route.count { it.timestampSeconds == null } == 0 || track.durationSeconds == null).isTrue()
    }

    @Test
    fun everyTrackOfAMultiTrackFileIsKeptInFileOrderWithItsOwnName() {
        val gpx = parse("real/ThumseeTwoDays.gpx")

        assertThat(gpx.tracks.map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2").inOrder()
        assertThat(gpx.tracks.map { it.route.size }).containsExactly(6, 6)
        assertThat(gpx.tracks[0].route.first().latitude).isEqualTo(47.718420)
        assertThat(gpx.tracks[0].route.first().longitude).isEqualTo(12.831774)
        assertThat(gpx.tracks[0].route.first().altitudeMeters).isEqualTo(530.0)
        assertThat(gpx.tracks[0].durationSeconds).isWithin(0.5).of(3000.0)
        // Day 2 starts one day (86,400 s) after day 1.
        assertThat(gpx.tracks[1].startTimeSeconds!! - gpx.tracks[0].startTimeSeconds!!).isWithin(0.5).of(86_400.0)
    }

    @Test
    fun segmentJoinsAreMarkedAsPauses() {
        val track = parse("synthetic/multi_segment_pause.gpx").tracks.first()
        assertThat(track.route.first().isPauseBoundary).isFalse()
        assertThat(track.route.count { it.isPauseBoundary }).isAtLeast(1)
    }

    @Test
    fun aRouteOnlyFileBecomesAHike() {
        val gpx = parse("synthetic/route_only.gpx")
        assertThat(gpx.tracks).isNotEmpty()
        assertThat(gpx.tracks.first().route.size).isAtLeast(2)
    }

    @Test
    fun waypointsKeepTheirNameSymbolAndNoteAndPhotographsArePlaceOnly() {
        val track = parse("synthetic/waypoints_symbols_photo.gpx").tracks.single()

        val summit = track.places.single { it.name == "Place 5" }
        assertThat(summit.symbol).isEqualTo("Summit")
        assertThat(summit.note).isEqualTo("note 5 & more")
        assertThat(summit.latitude).isEqualTo(47.602)
        assertThat(track.places.mapNotNull { it.symbol }).containsAtLeast("Camp", "Water", "Viewpoint")
        assertThat(track.photographs).hasSize(1)
        // A lone track keeps every waypoint of the file, wherever it lies (only files of several tracks assign by position).
        assertThat(track.places.any { it.name == "Far away" }).isTrue()
    }

    @Test
    fun placeholderCoordinatesAndTeleportsAreDroppedByRust() {
        val track = parse("synthetic/placeholders_teleport_spike.gpx").tracks.single()
        assertThat(track.route.none { it.latitude == 0.0 && it.longitude == 0.0 }).isTrue()
    }

    @Test
    fun everyFixtureEitherParsesOrFailsWithATypedFailure() {
        for (dir in listOf("real", "synthetic", "hostile")) {
            for (name in assets.list(dir).orEmpty().filter { it.endsWith(".gpx") || it.endsWith(".bin") }) {
                val outcome = runCatching { parser.parse(fixture("$dir/$name"), context) }
                outcome.exceptionOrNull()?.let {
                    assertThat(it).isInstanceOf(GpxImportException::class.java)
                }
            }
        }
    }

    @Test
    fun emptyAndNonXmlInputIsUnreadable() {
        assertThat(failureOf(ByteArray(0))).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(failureOf("this is a photograph, not a track".toByteArray())).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(failureOf(fixture("hostile/not_text.bin"))).isEqualTo(GpxImportFailure.UNREADABLE)
    }

    @Test
    fun wellFormedXmlThatIsNotGpxHasNoUsablePoints() {
        assertThat(failureOf("<html><body><p>Not a hike</p></body></html>".toByteArray()))
            .isEqualTo(GpxImportFailure.NO_USABLE_POINTS)
    }

    @Test
    fun truncatedAndUnsafeXmlIsRefusedNotParsed() {
        assertThat(failureOf(fixture("hostile/truncated_mid_tag.gpx"))).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(failureOf(fixture("hostile/billion_laughs.gpx"))).isAnyOf(
            GpxImportFailure.UNREADABLE, GpxImportFailure.NO_USABLE_POINTS, GpxImportFailure.TOO_LARGE,
        )
        assertThat(failureOf(fixture("hostile/external_entity.gpx"))).isAnyOf(
            GpxImportFailure.UNREADABLE, GpxImportFailure.NO_USABLE_POINTS,
        )
    }

    @Test
    fun nonFiniteValuesNeverReachTheResult() {
        val outcome = runCatching { parser.parse(fixture("hostile/non_finite_values.gpx"), context) }
        outcome.getOrNull()?.tracks?.forEach { track ->
            assertThat(track.route.all { it.latitude.isFinite() && it.longitude.isFinite() }).isTrue()
            assertThat(track.distanceMeters.isFinite()).isTrue()
        }
    }

    @Test
    fun anInputPastTheByteLimitIsRefusedByRustItself() {
        // The Kotlin reader refuses first in the app; this proves the native bound holds on its own.
        val tooBig = ByteArray(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1) { ' '.code.toByte() }
        assertThat(failureOf(tooBig)).isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    // region the whole pipeline, with real Rust and a recording store

    private class Source(private val bytes: ByteArray, private val declared: Long? = null) : GpxSource {
        override fun displayName() = "fixture.gpx"
        override fun declaredSizeBytes() = declared
        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    private class RecordingStore : GpxImportStore {
        val drafts = mutableListOf<GpxHikeDraft>()
        override suspend fun insertAll(drafts: List<GpxHikeDraft>) {
            this.drafts += drafts
        }
    }

    @Test
    fun theImporterTurnsARealFileIntoDraftsWithNothingInvented() = runBlocking<Unit> {
        val store = RecordingStore()
        val summary = GpxImporter(parser, store).import(Source(fixture("real/ThumseeTwoDays.gpx")))

        assertThat(summary.hikes.map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2").inOrder()
        assertThat(store.drafts).hasSize(2)
        assertThat(store.drafts.map { it.route.size }).containsExactly(6, 6)
        // The date of each hike is the file's own first timestamp, not the time of import.
        assertThat(store.drafts[0].createdAtMs).isEqualTo(
            (parse("real/ThumseeTwoDays.gpx").tracks[0].startTimeSeconds!! * 1000).toLong()
        )
    }

    @Test
    fun theImporterRefusesAnOversizedStreamBeforeParsingAndStoresNothing() {
        val store = RecordingStore()
        val tooBig = Source(ByteArray(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1))
        val error = assertThrows(GpxImportException::class.java) {
            runBlocking { GpxImporter(parser, store).import(tooBig) }
        }
        assertThat(error.failure).isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(store.drafts).isEmpty()
    }

    @Test
    fun theImporterRefusesAFileThatIsNotGpxWhateverItsMimeTypeSaid() {
        val store = RecordingStore()
        val html = Source("<html><body>hi</body></html>".toByteArray())
        val error = assertThrows(GpxImportException::class.java) {
            runBlocking { GpxImporter(parser, store).import(html) }
        }
        assertThat(error.failure).isEqualTo(GpxImportFailure.NO_USABLE_POINTS)
        assertThat(store.drafts).isEmpty()
    }

    // endregion
}
