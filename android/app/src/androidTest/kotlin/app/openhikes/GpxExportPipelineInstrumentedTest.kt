package app.openhikes

import android.content.ContentResolver
import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RoomGpxExportSource
import app.openhikes.core.database.RoomGpxImportStore
import app.openhikes.core.database.RoomRecordingStore
import app.openhikes.core.database.SessionPoint
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExporter
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.ImportedGpx
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.RustGpxExporter
import app.openhikes.core.rust.RustGpxParser
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole export, end to end and with nothing replaced except the database file: real Room data
 * (written by the app's own recording and import stores), the real Rust writer, the real
 * ContentResolver sink into a provider in another process, and the real Rust parser to read the
 * exported bytes back.
 */
@RunWith(AndroidJUnit4::class)
class GpxExportPipelineInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: OpenHikesDatabase
    private lateinit var exporter: GpxExporter
    private val resolver: ContentResolver =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.contentResolver

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        exporter = GpxExporter(source = RoomGpxExportSource(db), serializer = RustGpxExporter())
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
    }

    @After
    fun tearDown() {
        db.close()
        resolver.call(TestGpxSinkProvider.doc("x"), "reset", null, null)
    }

    private fun line(count: Int, lat0: Double = 47.0, time0: Double? = 1_700_000_000.0) = List(count) {
        RouteCoordinate(
            latitude = lat0 + it * 1e-4,
            longitude = 11.0 + it * 1e-4,
            altitudeMeters = 500.0 + it,
            timestampSeconds = time0?.plus(it * 5.0),
            isPauseBoundary = false,
        )
    }

    private suspend fun record(id: String, route: List<RouteCoordinate>) {
        val store = RoomRecordingStore(db)
        store.createSession(id, 1_700_000_000_000L)
        store.appendPoints(id, RecordingStatus.RECORDING, route.mapIndexed { i, c -> SessionPoint(i, c) }, 60_000, 100.0, route.size)
        store.finalizeSession(id, 1_700_000_060_000L, 60_000, 100.0, route.size, emptyList())
    }

    private suspend fun import(
        id: String,
        route: List<RouteCoordinate> = line(6),
        places: List<ImportedPlace> = emptyList(),
        name: String = "Imported $id",
    ) = RoomGpxImportStore(db).insertAll(
        listOf(
            GpxHikeDraft(
                id = id, name = name, createdAtMs = 1_700_000_000_000L, durationSeconds = 25.0, distanceMeters = 50.0,
                summary = "50 m", description = "A description", author = "An author", keywords = "alpha, beta",
                route = route, places = places, photographs = emptyList(),
            ),
        ),
    )

    private fun exportTo(id: String, query: String = ""): Pair<SinkDoc, ByteArray> = runBlocking {
        val doc = SinkDoc(resolver, query)
        exporter.export(id, ContentResolverGpxSink(resolver, doc.uri))
        doc to doc.bytes
    }

    private fun parse(bytes: ByteArray): ImportedGpx =
        RustGpxParser().parse(bytes, GpxParseContext(nowEpochSeconds = 1_800_000_000.0, localUtcOffsetSeconds = 0))

    private fun assertSameLine(actual: List<RouteCoordinate>, expected: List<RouteCoordinate>) {
        assertThat(actual).hasSize(expected.size)
        actual.zip(expected).forEach { (a, e) ->
            assertThat(a.latitude).isWithin(1e-9).of(e.latitude)
            assertThat(a.longitude).isWithin(1e-9).of(e.longitude)
            if (e.altitudeMeters == null) assertThat(a.altitudeMeters).isNull() else assertThat(a.altitudeMeters).isWithin(1e-6).of(e.altitudeMeters!!)
            if (e.timestampSeconds == null) assertThat(a.timestampSeconds).isNull() else assertThat(a.timestampSeconds).isWithin(1e-3).of(e.timestampSeconds!!)
        }
    }

    // ---- successful exports ------------------------------------------------------------------

    @Test
    fun aRecordedHikeIsExportedAsValidGpxAndReadsBackThroughTheRustParser() = runBlocking<Unit> {
        val route = line(12)
        record("rec-1", route)

        val (_, bytes) = exportTo("rec-1")

        val text = String(bytes, Charsets.UTF_8)
        assertThat(text).startsWith("<?xml")
        assertThat(text).contains("<gpx")
        val parsed = parse(bytes)
        assertThat(parsed.tracks).hasSize(1)
        assertSameLine(parsed.tracks[0].route, route)
    }

    @Test
    fun anImportedHikeIsExportedWithItsMetadataAndReadsBackIdentically() = runBlocking<Unit> {
        val route = line(9)
        import("imp-1", route)

        val (_, bytes) = exportTo("imp-1")

        val track = parse(bytes).tracks.single()
        assertThat(track.name).isEqualTo("Imported imp-1")
        assertThat(track.description).isEqualTo("A description")
        assertThat(track.author).isEqualTo("An author")
        assertThat(track.keywords).isEqualTo("alpha, beta")
        assertSameLine(track.route, route)
    }

    @Test
    fun pauseBoundariesBecomeSeparateSegmentsAndComeBackAsBoundaries() = runBlocking<Unit> {
        val route = line(8).mapIndexed { i, c -> c.copy(isPauseBoundary = i == 4) }
        import("imp-1", route)

        val (_, bytes) = exportTo("imp-1")

        assertThat(Regex("<trkseg>").findAll(String(bytes, Charsets.UTF_8)).count()).isEqualTo(2)
        val back = parse(bytes).tracks.single().route
        assertThat(back.map { it.isPauseBoundary }).containsExactlyElementsIn(route.map { it.isPauseBoundary }).inOrder()
    }

    @Test
    fun aRecordedPauseSurvivesTheWholeRoundTrip() = runBlocking<Unit> {
        val route = line(8).mapIndexed { i, c -> c.copy(isPauseBoundary = i == 3) }
        record("rec-1", route)

        val back = parse(exportTo("rec-1").second).tracks.single().route

        assertThat(back.map { it.isPauseBoundary }).containsExactlyElementsIn(route.map { it.isPauseBoundary }).inOrder()
    }

    @Test
    fun missingTimesAndElevationsAreNotInventedInTheFile() = runBlocking<Unit> {
        val route = line(5, time0 = null).map { it.copy(altitudeMeters = null) }
        import("imp-1", route)

        val (_, bytes) = exportTo("imp-1")

        val text = String(bytes, Charsets.UTF_8)
        assertThat(text).doesNotContain("<ele>")
        // The only <time> is the file's own metadata date, not a track point's.
        assertThat(Regex("<time>").findAll(text).count()).isAtMost(1)
        assertSameLine(parse(bytes).tracks.single().route, route)
    }

    @Test
    fun placesAreExportedWithSymbolNoteAndOsmProvenance() = runBlocking<Unit> {
        val places = listOf(
            ImportedPlace(47.0002, 11.0002, "Summit", "Summit", "Great view", "node", 12345L),
            ImportedPlace(47.0003, 11.0003, "Hut", null, "", "way", 99L),
            ImportedPlace(47.0004, 11.0004, "Spring", "Water", "Cold", null, null),
        )
        import("imp-1", places = places)

        val back = parse(exportTo("imp-1").second).tracks.single().places

        assertThat(back.map { it.name }).containsExactly("Summit", "Hut", "Spring")
        val summit = back.first { it.name == "Summit" }
        assertThat(summit.note).isEqualTo("Great view")
        assertThat(summit.osmElementType).isEqualTo("node")
        assertThat(summit.osmElementId).isEqualTo(12345L)
        val hut = back.first { it.name == "Hut" }
        assertThat(hut.osmElementType).isEqualTo("way")
        assertThat(hut.osmElementId).isEqualTo(99L)
        assertThat(back.first { it.name == "Spring" }.osmElementId).isNull()
    }

    @Test
    fun aHikeWithManyPointsAcrossPagesIsExportedCompleteAndInOrder() = runBlocking<Unit> {
        // Small pages force many page reads; the test provider hands bytes back in a Binder bundle (< 1 MiB).
        exporter = GpxExporter(source = RoomGpxExportSource(db, pageSize = 700), serializer = RustGpxExporter())
        val route = line(3_000)
        record("rec-big", route)

        val (_, bytes) = exportTo("rec-big")

        assertSameLine(parse(bytes).tracks.single().route, route)
    }

    @Test
    fun exportingNeverChangesTheStoredHike() = runBlocking<Unit> {
        import("imp-1")
        record("rec-1", line(5))
        val before = listOf("imp-1", "rec-1").map { db.hikeDao().getHikeById(it) }

        exportTo("imp-1")
        exportTo("rec-1")

        assertThat(listOf("imp-1", "rec-1").map { db.hikeDao().getHikeById(it) }).isEqualTo(before)
    }

    @Test
    fun theFileNameOfferedIsDeterministicAndReported() = runBlocking<Unit> {
        import("imp-1", name = "Loop around the Thumsee")
        val doc = SinkDoc(resolver)

        val result = exporter.export("imp-1", ContentResolverGpxSink(resolver, doc.uri))

        assertThat(result.fileName).endsWith(".gpx")
        assertThat(result.pointCount).isEqualTo(6)
        assertThat(result.byteCount).isEqualTo(doc.bytes.size)
    }

    // ---- failures ----------------------------------------------------------------------------

    private fun failureOf(id: String, query: String = ""): Pair<GpxExportFailure, SinkDoc> {
        val doc = SinkDoc(resolver, query)
        val e = assertThrows(GpxExportException::class.java) {
            runBlocking { exporter.export(id, ContentResolverGpxSink(resolver, doc.uri)) }
        }
        return e.failure to doc
    }

    @Test
    fun aMissingHikeFailsAndTheEmptyPlaceholderIsRemoved() {
        val (failure, doc) = failureOf("does-not-exist")

        assertThat(failure).isEqualTo(GpxExportFailure.NOT_FOUND)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun anEmptyHikeFailsAndTheEmptyPlaceholderIsRemoved() {
        runBlocking { db.hikeDao().insertHike(HikeEntity(id = "empty", name = "Empty", createdAt = 1L, summary = "", durationSeconds = 0.0)) }

        val (failure, doc) = failureOf("empty")

        assertThat(failure).isEqualTo(GpxExportFailure.NO_POINTS)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aSinglePointHikeFailsAndNothingIsLeftBehind() {
        runBlocking { import("one", line(1)) }

        val (failure, doc) = failureOf("one")

        assertThat(failure).isEqualTo(GpxExportFailure.TOO_SHORT)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun invalidStoredCoordinatesFailAndNothingIsLeftBehind() {
        runBlocking { import("bad", line(3).mapIndexed { i, c -> if (i == 1) c.copy(latitude = 123.0) else c }) }

        val (failure, doc) = failureOf("bad")

        assertThat(failure).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aDatabaseErrorIsAReadFailureAndNothingIsLeftBehind() {
        runBlocking { import("imp-1") }
        db.openHelper.writableDatabase.execSQL("DROP TABLE hike_route_points")

        val (failure, doc) = failureOf("imp-1")

        assertThat(failure).isEqualTo(GpxExportFailure.READ_FAILED)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aDestinationThatRefusesWritesIsAccessDenied() {
        runBlocking { import("imp-1") }

        val (failure, doc) = failureOf("imp-1", "readonly=1")

        assertThat(failure).isEqualTo(GpxExportFailure.ACCESS_DENIED)
        assertThat(doc.length).isAtMost(0L)
    }

    @Test
    fun aWriteThatFailsHalfWayIsWriteFailedAndTheEmptyPlaceholderItCreatedIsRemoved() {
        runBlocking { import("big", line(6_000)) }

        val (failure, doc) = failureOf("big", "failafter=20000")

        assertThat(failure).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(doc.exists).isFalse()
    }

    @Test
    fun aWriteFailureNeverRemovesADocumentThatAlreadyHadContent() {
        runBlocking { import("big", line(6_000)) }
        val doc = SinkDoc(resolver, "failafter=20000", preexisting = 10)

        val e = assertThrows(GpxExportException::class.java) {
            runBlocking { exporter.export("big", ContentResolverGpxSink(resolver, doc.uri)) }
        }

        assertThat(e.failure).isEqualTo(GpxExportFailure.WRITE_FAILED)
        assertThat(doc.exists).isTrue()
    }
}
