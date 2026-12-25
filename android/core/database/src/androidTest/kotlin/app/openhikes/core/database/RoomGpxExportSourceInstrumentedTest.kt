package app.openhikes.core.database

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.RecordingPointEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [RoomGpxExportSource] against real SQLite on the device: recorded and imported hikes are written
 * by the app's own stores ([RoomRecordingStore], [RoomGpxImportStore]) and read back for export.
 */
@RunWith(AndroidJUnit4::class)
class RoomGpxExportSourceInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: OpenHikesDatabase
    private lateinit var recording: RoomRecordingStore
    private lateinit var imports: RoomGpxImportStore

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        recording = RoomRecordingStore(db)
        imports = RoomGpxImportStore(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun source(pageSize: Int = 5_000) = RoomGpxExportSource(db, pageSize)

    private fun line(count: Int, lat0: Double = 47.0, time0: Double? = 1_700_000_000.0) = List(count) {
        RouteCoordinate(
            latitude = lat0 + it * 1e-4,
            longitude = 11.0 + it * 1e-4,
            altitudeMeters = 500.0 + it,
            timestampSeconds = time0?.plus(it * 5.0),
            isPauseBoundary = false,
        )
    }

    private suspend fun record(id: String, route: List<RouteCoordinate>, startedAtMs: Long = 1_700_000_000_000L) {
        recording.createSession(id, startedAtMs)
        recording.appendPoints(
            sessionId = id,
            status = RecordingStatus.RECORDING,
            points = route.mapIndexed { index, c -> SessionPoint(index, c) },
            elapsedMs = 60_000,
            distanceMeters = 100.0,
            pointCount = route.size,
        )
        recording.finalizeSession(id, startedAtMs + 60_000, 60_000, 100.0, route.size, emptyList())
    }

    private fun draft(
        id: String,
        route: List<RouteCoordinate> = line(6),
        places: List<ImportedPlace> = emptyList(),
        photos: List<ImportedPhotograph> = emptyList(),
        description: String? = "A description",
        author: String? = "An author",
        keywords: String? = "alpha, beta",
    ) = GpxHikeDraft(
        id = id,
        name = "Imported $id",
        createdAtMs = 1_700_000_000_000L,
        durationSeconds = 30.0,
        distanceMeters = 50.0,
        summary = "50 m",
        description = description,
        author = author,
        keywords = keywords,
        route = route,
        places = places,
        photographs = photos,
    )

    // ---- recorded hikes ----------------------------------------------------------------------

    @Test
    fun aRecordedHikeIsReadFromRecordingPointsInOrderWithElevationAndTime() = runBlocking<Unit> {
        val route = line(7)
        record("rec-1", route)

        val track = source().load("rec-1")

        assertThat(track.hikeId).isEqualTo("rec-1")
        assertThat(track.dateMs).isEqualTo(1_700_000_000_000L)
        assertThat(track.route.map { it.latitude }).containsExactlyElementsIn(route.map { it.latitude }).inOrder()
        assertThat(track.route.map { it.longitude }).containsExactlyElementsIn(route.map { it.longitude }).inOrder()
        assertThat(track.route.map { it.altitudeMeters }).containsExactlyElementsIn(route.map { it.altitudeMeters }).inOrder()
        assertThat(track.route.map { it.timestampSeconds }).containsExactlyElementsIn(route.map { it.timestampSeconds }).inOrder()
    }

    @Test
    fun aRecordedHikeKeepsItsPauseBoundaries() = runBlocking<Unit> {
        val route = line(6).mapIndexed { i, c -> c.copy(isPauseBoundary = i == 3) }
        record("rec-1", route)

        val track = source().load("rec-1")

        assertThat(track.route.map { it.isPauseBoundary })
            .containsExactly(false, false, false, true, false, false).inOrder()
    }

    @Test
    fun aRecordedHikeHasNoMetadataItDoesNotStore() = runBlocking<Unit> {
        record("rec-1", line(3))

        val track = source().load("rec-1")

        assertThat(track.description).isNull()
        assertThat(track.author).isNull()
        assertThat(track.keywords).isNull()
        assertThat(track.name).startsWith("Hike ")
        assertThat(track.places).isEmpty()
    }

    @Test
    fun aRecordedTimeOfZeroIsReadAsAbsentNotAs1970() = runBlocking<Unit> {
        record("rec-1", line(3, time0 = null))

        val track = source().load("rec-1")

        assertThat(track.route.map { it.timestampSeconds }).containsExactly(null, null, null)
    }

    @Test
    fun aRecordedMissingElevationStaysNull() = runBlocking<Unit> {
        record("rec-1", line(3).map { it.copy(altitudeMeters = null) })

        assertThat(source().load("rec-1").route.map { it.altitudeMeters }).containsExactly(null, null, null)
    }

    @Test
    fun twoRecordedSessionsAreNeverMixed() = runBlocking<Unit> {
        val a = line(5, lat0 = 10.0)
        val b = line(4, lat0 = 20.0)
        record("rec-a", a)
        record("rec-b", b)

        val readA = source().load("rec-a").route
        val readB = source().load("rec-b").route

        assertThat(readA.map { it.latitude }).containsExactlyElementsIn(a.map { it.latitude }).inOrder()
        assertThat(readB.map { it.latitude }).containsExactlyElementsIn(b.map { it.latitude }).inOrder()
    }

    @Test
    fun aRecordedRouteLargerThanOnePageKeepsEveryPointInOrder() = runBlocking<Unit> {
        val route = line(23)
        record("rec-1", route)

        val read = source(pageSize = 5).load("rec-1").route

        assertThat(read.map { it.latitude }).containsExactlyElementsIn(route.map { it.latitude }).inOrder()
    }

    @Test
    fun aRouteWhoseLengthIsAnExactMultipleOfThePageSizeIsNotTruncated() = runBlocking<Unit> {
        val route = line(10)
        record("rec-1", route)

        assertThat(source(pageSize = 5).load("rec-1").route).hasSize(10)
        assertThat(source(pageSize = 10).load("rec-1").route).hasSize(10)
        assertThat(source(pageSize = 1).load("rec-1").route).hasSize(10)
    }

    // ---- imported hikes ----------------------------------------------------------------------

    @Test
    fun anImportedHikeIsReadFromRoutePointsWithMetadata() = runBlocking<Unit> {
        val route = line(6)
        imports.insertAll(listOf(draft("imp-1", route)))

        val track = source().load("imp-1")

        assertThat(track.name).isEqualTo("Imported imp-1")
        assertThat(track.description).isEqualTo("A description")
        assertThat(track.author).isEqualTo("An author")
        assertThat(track.keywords).isEqualTo("alpha, beta")
        assertThat(track.dateMs).isEqualTo(1_700_000_000_000L)
        assertThat(track.route.map { it.latitude }).containsExactlyElementsIn(route.map { it.latitude }).inOrder()
        assertThat(track.route.map { it.altitudeMeters }).containsExactlyElementsIn(route.map { it.altitudeMeters }).inOrder()
        assertThat(track.route.map { it.timestampSeconds }).containsExactlyElementsIn(route.map { it.timestampSeconds }).inOrder()
    }

    @Test
    fun anImportedHikeKeepsPauseBoundariesAndMissingValues() = runBlocking<Unit> {
        val route = line(6).mapIndexed { i, c ->
            c.copy(
                isPauseBoundary = i == 2,
                altitudeMeters = if (i % 2 == 0) c.altitudeMeters else null,
                timestampSeconds = if (i % 3 == 0) c.timestampSeconds else null,
            )
        }
        imports.insertAll(listOf(draft("imp-1", route)))

        val read = source().load("imp-1").route

        assertThat(read.map { it.isPauseBoundary }).containsExactlyElementsIn(route.map { it.isPauseBoundary }).inOrder()
        assertThat(read.map { it.altitudeMeters }).containsExactlyElementsIn(route.map { it.altitudeMeters }).inOrder()
        assertThat(read.map { it.timestampSeconds }).containsExactlyElementsIn(route.map { it.timestampSeconds }).inOrder()
    }

    @Test
    fun anImportedRouteLargerThanOnePageKeepsEveryPointInOrder() = runBlocking<Unit> {
        val route = line(23)
        imports.insertAll(listOf(draft("imp-1", route)))

        val read = source(pageSize = 4).load("imp-1").route

        assertThat(read.map { it.longitude }).containsExactlyElementsIn(route.map { it.longitude }).inOrder()
    }

    @Test
    fun blankMetadataIsReadAsAbsent() = runBlocking<Unit> {
        imports.insertAll(listOf(draft("imp-1", description = "  ", author = "", keywords = " ")))

        val track = source().load("imp-1")

        assertThat(track.description).isNull()
        assertThat(track.author).isNull()
        assertThat(track.keywords).isNull()
    }

    @Test
    fun twoImportedHikesAreNeverMixed() = runBlocking<Unit> {
        val a = line(5, lat0 = 10.0)
        val b = line(3, lat0 = 20.0)
        imports.insertAll(listOf(draft("imp-a", a), draft("imp-b", b)))

        assertThat(source().load("imp-a").route.map { it.latitude }).containsExactlyElementsIn(a.map { it.latitude }).inOrder()
        assertThat(source().load("imp-b").route.map { it.latitude }).containsExactlyElementsIn(b.map { it.latitude }).inOrder()
    }

    @Test
    fun placesKeepOrderSymbolNoteAndOsmProvenance() = runBlocking<Unit> {
        val places = listOf(
            ImportedPlace(47.1, 11.1, "Summit", "Summit", "Great view", "node", 12345L),
            ImportedPlace(47.2, 11.2, "Hut", null, "", "way", 99L),
            ImportedPlace(47.3, 11.3, "Spring", "Water", "", null, null),
        )
        imports.insertAll(listOf(draft("imp-1", places = places)))

        val read = source().load("imp-1").places

        assertThat(read.map { it.name }).containsExactly("Summit", "Hut", "Spring").inOrder()
        assertThat(read.map { it.note }).containsExactly("Great view", "", "").inOrder()
        assertThat(read.map { it.osmElementType }).containsExactly("node", "way", null).inOrder()
        assertThat(read.map { it.osmElementId }).containsExactly(12345L, 99L, null).inOrder()
        assertThat(read[0].latitude).isEqualTo(47.1)
        assertThat(read[0].longitude).isEqualTo(11.1)
    }

    @Test
    fun aPlaceStoredAsCustomIsReadWithoutASymbol() = runBlocking<Unit> {
        db.hikeDao().insertHike(HikeEntity(id = "h", name = "H", createdAt = 1L, summary = "", durationSeconds = 0.0))
        db.trailPointDao().insertPoint(TrailPointEntity(hikeId = "h", latitude = 1.0, longitude = 2.0, name = "P", kind = "custom"))
        db.trailPointDao().insertPoint(TrailPointEntity(hikeId = "h", latitude = 1.0, longitude = 2.0, name = "Q", kind = "Summit", sequenceIndex = 1))

        val read = source().load("h").places

        assertThat(read.map { it.symbol }).containsExactly(null, "Summit").inOrder()
    }

    @Test
    fun photographsAreReadWithTheirCaptureTimeInSeconds() = runBlocking<Unit> {
        db.hikeDao().insertHike(HikeEntity(id = "h", name = "H", createdAt = 1L, summary = "", durationSeconds = 0.0))
        db.hikePhotoDao().insertPhoto(
            HikePhotoEntity(hikeId = "h", filePath = "a", thumbnailPath = "b", capturedAt = 1_700_000_123_000L, latitude = 47.0, longitude = 11.0),
        )

        val read = source().load("h").photographs

        assertThat(read).hasSize(1)
        assertThat(read[0].capturedAtSeconds).isEqualTo(1_700_000_123.0)
        assertThat(read[0].latitude).isEqualTo(47.0)
    }

    @Test
    fun anotherHikesPlacesAndPhotosAreNeverIncluded() = runBlocking<Unit> {
        imports.insertAll(
            listOf(
                draft("imp-a", places = listOf(ImportedPlace(1.0, 2.0, "A-place", null, "", null, null))),
                draft("imp-b", places = listOf(ImportedPlace(3.0, 4.0, "B-place", null, "", null, null))),
            ),
        )

        assertThat(source().load("imp-a").places.map { it.name }).containsExactly("A-place")
    }

    @Test
    fun aHikeWithImportedPointsIgnoresRecordingPointsOfTheSameId() = runBlocking<Unit> {
        imports.insertAll(listOf(draft("same", line(4, lat0 = 30.0))))
        db.recordingDao().insertSession(
            app.openhikes.core.database.entity.RecordingSessionEntity(
                id = "same", startedAt = 1L, status = "FINALIZED", updatedAt = 1L,
            ),
        )
        db.recordingDao().insertPoints(
            listOf(RecordingPointEntity(sessionId = "same", sequence = 0, timestampMs = 1, latitude = 99.0, longitude = 99.0)),
        )

        val read = source().load("same").route

        assertThat(read).hasSize(4)
        assertThat(read.map { it.latitude }).doesNotContain(99.0)
    }

    // ---- edge cases and failures -------------------------------------------------------------

    @Test
    fun aMissingHikeIsNotFound() = runBlocking<Unit> {
        val e = runCatching { source().load("nope") }.exceptionOrNull()

        assertThat(e).isInstanceOf(GpxExportException::class.java)
        assertThat((e as GpxExportException).failure).isEqualTo(GpxExportFailure.NOT_FOUND)
    }

    @Test
    fun anEmptyHikeIsReadAsAnEmptyRouteForTheValidatorToJudge() = runBlocking<Unit> {
        db.hikeDao().insertHike(HikeEntity(id = "empty", name = "Empty", createdAt = 1L, summary = "", durationSeconds = 0.0))

        assertThat(source().load("empty").route).isEmpty()
    }

    @Test
    fun aSinglePointHikeIsReadAsOnePoint() = runBlocking<Unit> {
        imports.insertAll(listOf(draft("one", line(1))))

        assertThat(source().load("one").route).hasSize(1)
    }

    @Test
    fun invalidStoredCoordinatesAreReturnedAsStoredNotRepaired() = runBlocking<Unit> {
        imports.insertAll(listOf(draft("bad", line(3).mapIndexed { i, c -> if (i == 1) c.copy(latitude = 123.0) else c })))

        assertThat(source().load("bad").route.map { it.latitude }[1]).isEqualTo(123.0)
    }

    @Test
    fun aDatabaseErrorIsAReadFailureWithTheCauseKept() = runBlocking<Unit> {
        imports.insertAll(listOf(draft("imp-1")))
        val source = source()
        // A broken schema stands in for a corrupt or unreadable database: SQLite raises an error.
        db.openHelper.writableDatabase.execSQL("DROP TABLE hike_route_points")

        val e = assertThrows(GpxExportException::class.java) { runBlocking { source.load("imp-1") } }

        assertThat(e.failure).isEqualTo(GpxExportFailure.READ_FAILED)
        assertThat(e.cause).isNotNull()
    }

    @Test
    fun theSourceDoesNotModifyTheDatabase() = runBlocking<Unit> {
        record("rec-1", line(5))
        imports.insertAll(listOf(draft("imp-1")))
        val before = snapshot()

        source().load("rec-1")
        source().load("imp-1")

        assertThat(snapshot()).isEqualTo(before)
    }

    private fun snapshot(): List<Int> = listOf("hikes", "hike_route_points", "recording_points", "trail_points", "hike_photos")
        .map { table -> db.query("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) } }

    @Test
    fun aConcurrentWriteIsNeverHalfVisibleInOneExport() = runBlocking<Unit> {
        // One export is one transaction: a writer running at the same time either lands completely
        // before the export or completely after it, never between two pages.
        val initial = 40
        val added = 25
        record("rec-1", line(initial))
        val source = source(pageSize = 3)

        val results = List(20) {
            async {
                source.load("rec-1").route.size
            }
        }
        val writer = async {
            db.withTransaction {
                db.recordingDao().insertPoints(
                    List(added) {
                        RecordingPointEntity(
                            sessionId = "rec-1",
                            sequence = initial + it,
                            timestampMs = 1_700_000_999_000L + it,
                            latitude = 47.5 + it * 1e-4,
                            longitude = 11.5,
                        )
                    },
                )
            }
            0
        }
        val sizes = (results + writer).awaitAll().filterIndexed { index, _ -> index < results.size }

        assertThat(sizes.toSet().all { it == initial || it == initial + added }).isTrue()
    }
}
