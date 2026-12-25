package app.openhikes

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RoomGpxImportStore
import app.openhikes.core.gpx.GpxImportController
import app.openhikes.core.gpx.GpxImportFailure
import app.openhikes.core.gpx.GpxImportLimits
import app.openhikes.core.gpx.GpxImportState
import app.openhikes.core.gpx.GpxImporter
import app.openhikes.core.gpx.isRunning
import app.openhikes.core.model.HikeFormatters
import app.openhikes.core.rust.RustGpxParser
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole import pipeline with nothing mocked: a `content://` document from a real
 * ContentProvider (a pipe, so the stream cannot seek), the real Rust parser through UniFFI, and a
 * real Room database. The database is in memory, so the user's own library is never touched.
 */
@RunWith(AndroidJUnit4::class)
class GpxImportPipelineInstrumentedTest {

    private val context = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
    private lateinit var db: OpenHikesDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var controller: GpxImportController

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        controller = GpxImportController(GpxImporter(RustGpxParser(), RoomGpxImportStore(db)), scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun source(uri: android.net.Uri) = ContentResolverGpxSource(context.contentResolver, uri)

    private fun importAndWait(uri: android.net.Uri): GpxImportState = runBlocking {
        assertThat(controller.start(source(uri))).isTrue()
        withTimeout(60_000) { controller.state.first { !it.isRunning } }
    }

    private fun failureOf(state: GpxImportState): GpxImportFailure {
        assertThat(state).isInstanceOf(GpxImportState.Failed::class.java)
        return (state as GpxImportState.Failed).failure
    }

    private fun hikeCount() = runBlocking { db.hikeImportDao().countHikes() }

    @Test
    fun aMultiTrackFileFromAContentUriBecomesOneHikePerTrackWithItsRealCoordinates() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeTwoDays.gpx"))

        val done = state as GpxImportState.Completed
        assertThat(done.summary.hikes.map { it.name }).containsExactly("Thumsee Day 1", "Thumsee Day 2").inOrder()
        runBlocking {
            val dao = db.hikeImportDao()
            val day1 = done.summary.hikes[0]
            val day2 = done.summary.hikes[1]

            val stored1 = dao.getRoutePoints(day1.id)
            assertThat(stored1).hasSize(6)
            assertThat(stored1.first().latitude).isEqualTo(47.718420)
            assertThat(stored1.first().longitude).isEqualTo(12.831774)
            assertThat(stored1.first().elevation).isEqualTo(530.0)
            assertThat(stored1.last().latitude).isEqualTo(47.722420)
            assertThat(dao.getRoutePoints(day2.id).first().latitude).isEqualTo(47.722000)

            // Statistics are the Rust core's: 5 legs of 0.0008 degrees of latitude.
            val hike1 = db.hikeDao().getHikeById(day1.id)!!
            assertThat(hike1.distanceMeters).isWithin(1.0).of(5 * 0.0008 * 111_195.0)
            assertThat(hike1.summary).isEqualTo(HikeFormatters.formatDistance(hike1.distanceMeters!!))
            assertThat(hike1.durationSeconds).isWithin(0.5).of(3000.0)
            // The date of the hike is the track's own first timestamp.
            assertThat(hike1.createdAt).isEqualTo(stored1.first().timestampSeconds!!.times(1000).toLong())
        }
    }

    @Test
    fun aRealTrackKeepsItsPointCountAndDistance() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeLoopFast.gpx", "name=Morning%20Loop.gpx"))

        val hike = (state as GpxImportState.Completed).summary.hikes.single()
        assertThat(hike.pointCount).isEqualTo(330)
        assertThat(hike.distanceMeters).isWithin(0.01).of(9347.7556)
        assertThat(runBlocking { db.hikeImportDao().getRoutePoints(hike.id) }).hasSize(330)
    }

    @Test
    fun aProviderThatReportsNoSizeStillImports() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "nosize=1"))
        assertThat(state).isInstanceOf(GpxImportState.Completed::class.java)
        assertThat(hikeCount()).isEqualTo(2)
    }

    @Test
    fun aTrackWithoutElevationOrTimeIsStoredWithoutThem() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeLoopNoHeights.gpx"))
        val hike = (state as GpxImportState.Completed).summary.hikes.single()
        val points = runBlocking { db.hikeImportDao().getRoutePoints(hike.id) }
        assertThat(points.all { it.elevation == null }).isTrue()
    }

    @Test
    fun waypointsAndPhotographsArePersisted() {
        val state = importAndWait(TestGpxProvider.asset("synthetic/waypoints_symbols_photo.gpx"))
        val hike = (state as GpxImportState.Completed).summary.hikes.single()
        runBlocking {
            val places = db.hikeImportDao().getPlaces(hike.id)
            assertThat(places.map { it.name }).contains("Place 5")
            assertThat(places.single { it.name == "Place 5" }.kind).isEqualTo("Summit")
            assertThat(places.single { it.name == "Place 5" }.note).isEqualTo("note 5 & more")
            assertThat(db.hikeImportDao().getPhotos(hike.id).single().isPlaceOnly).isTrue()
        }
    }

    @Test
    fun aFileWithMoreThanTwoHundredPlacesKeepsTwoHundredAndReportsTheRest() {
        // 201 real waypoints in one track: Swift's `GPXImport.maximumPlaces` keeps the first 200.
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeCrowdedPlaces.gpx"))

        val done = state as GpxImportState.Completed
        assertThat(done.summary.placesPastLimit).isEqualTo(1)
        runBlocking {
            val places = db.hikeImportDao().getPlaces(done.summary.hikes.single().id)
            assertThat(places).hasSize(200)
            assertThat(places.map { it.name }).doesNotContain("Marker 201")
        }
    }

    @Test
    fun aWaypointLinkToAnOpenStreetMapElementIsStoredAsProvenance() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeLoopPlaces.gpx"))

        val hike = (state as GpxImportState.Completed).summary.hikes.single()
        runBlocking {
            val places = db.hikeImportDao().getPlaces(hike.id)
            val spring = places.single { it.name == "Thumsee Spring" }
            assertThat(spring.osmElementType).isEqualTo("node")
            assertThat(spring.osmElementId).isEqualTo(123456L)
            // A place without such a link gets no invented provenance.
            val boathouse = places.single { it.name == "Boathouse" }
            assertThat(boathouse.osmElementType).isNull()
            assertThat(boathouse.osmElementId).isNull()
        }
    }

    @Test
    fun malformedXmlFailsSafelyAndStoresNothing() {
        val state = importAndWait(TestGpxProvider.asset("hostile/truncated_mid_tag.gpx"))
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun unsafeXmlAndNonTextAreRefusedAndStoreNothing() {
        for (name in listOf("hostile/billion_laughs.gpx", "hostile/external_entity.gpx", "hostile/not_text.bin")) {
            controller.acknowledge()
            val state = importAndWait(TestGpxProvider.asset(name))
            assertThat(state).isInstanceOf(GpxImportState.Failed::class.java)
        }
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun anOversizedStreamWithNoDeclaredSizeIsRefusedWhileStreaming() {
        val state = importAndWait(TestGpxProvider.bytes(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1L, "nosize=1"))
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun anOversizedFileThatDeclaresItsSizeIsRefused() {
        val state = importAndWait(TestGpxProvider.bytes(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1L, ""))
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun aRevokedDocumentIsAccessDenied() {
        val state = importAndWait(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "revoked=1"))
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.ACCESS_DENIED)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun aDocumentThatCannotBeOpenedIsUnreadable() {
        val state = importAndWait(TestGpxProvider.missing())
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.UNREADABLE)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun aFileUriIsRefusedSoAnotherAppCannotPointTheImporterAtPrivateStorage() {
        val state = importAndWait(android.net.Uri.parse("file:///data/data/app.openhikes/databases/openhikes.db"))
        assertThat(failureOf(state)).isEqualTo(GpxImportFailure.ACCESS_DENIED)
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun cancellingWhileTheProviderIsStillDeliveringLeavesNoRecord() = runBlocking<Unit> {
        // The first byte arrives after 4 s: the import is in Reading when it is cancelled.
        assertThat(controller.start(source(TestGpxProvider.asset("real/ThumseeTwoDays.gpx", "delay=4000")))).isTrue()
        withTimeout(10_000) { controller.state.first { it == GpxImportState.Reading } }
        assertThat(controller.cancel()).isTrue()

        withTimeout(30_000) { controller.state.first { it == GpxImportState.Cancelled } }
        assertThat(hikeCount()).isEqualTo(0)
    }

    @Test
    fun importingTheSameFileTwiceCreatesTwoHikesAsTheSwiftAppDoes() {
        importAndWait(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"))
        controller.acknowledge()
        importAndWait(TestGpxProvider.asset("real/ThumseeLoopFast.gpx"))
        // Swift parity: the original app has no duplicate detection, so a second import is a second hike.
        assertThat(hikeCount()).isEqualTo(2)
    }
}
