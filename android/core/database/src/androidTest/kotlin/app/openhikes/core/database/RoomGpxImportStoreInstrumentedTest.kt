package app.openhikes.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The transactional write of imported hikes, on real SQLite on the device. */
@RunWith(AndroidJUnit4::class)
class RoomGpxImportStoreInstrumentedTest {

    private lateinit var context: Context
    private lateinit var db: OpenHikesDatabase
    private lateinit var store: RoomGpxImportStore
    private val migrationFile = "gpx-migration-test.db"

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(migrationFile)
        db = Room.inMemoryDatabaseBuilder(context, OpenHikesDatabase::class.java).build()
        store = RoomGpxImportStore(db)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(migrationFile)
    }

    private fun route(count: Int, lat0: Double = 47.0) = List(count) {
        RouteCoordinate(
            latitude = lat0 + it * 1e-5,
            longitude = 11.0 + it * 1e-5,
            altitudeMeters = if (it % 2 == 0) 500.0 + it else null,
            timestampSeconds = if (it % 3 == 0) 1_700_000_000.25 + it else null,
            isPauseBoundary = it == 4,
        )
    }

    private fun draft(
        id: String,
        name: String = "Hike $id",
        route: List<RouteCoordinate> = route(8),
        places: List<ImportedPlace> = emptyList(),
        photos: List<ImportedPhotograph> = emptyList(),
    ) = GpxHikeDraft(
        id = id,
        name = name,
        createdAtMs = 1_700_000_000_000L,
        durationSeconds = 600.0,
        distanceMeters = 2345.6,
        summary = "2.3 km",
        description = "A description",
        author = "An author",
        keywords = "alpha, beta",
        route = route,
        places = places,
        photographs = photos,
    )

    private suspend fun counts(): List<Int> = listOf(
        db.hikeImportDao().countHikes(),
        db.query("SELECT COUNT(*) FROM hike_route_points", null).use { it.moveToFirst(); it.getInt(0) },
        db.query("SELECT COUNT(*) FROM trail_points", null).use { it.moveToFirst(); it.getInt(0) },
        db.query("SELECT COUNT(*) FROM hike_photos", null).use { it.moveToFirst(); it.getInt(0) },
    )

    @Test
    fun anImportedHikeIsStoredWithItsMetadata() = runBlocking<Unit> {
        store.insertAll(listOf(draft("h1")))

        val hike = db.hikeDao().getHikeById("h1")!!
        assertThat(hike.name).isEqualTo("Hike h1")
        assertThat(hike.createdAt).isEqualTo(1_700_000_000_000L)
        assertThat(hike.durationSeconds).isEqualTo(600.0)
        assertThat(hike.summary).isEqualTo("2.3 km")
        assertThat(hike.description).isEqualTo("A description")
        assertThat(hike.author).isEqualTo("An author")
        assertThat(hike.keywords).isEqualTo("alpha, beta")
        assertThat(hike.distanceMeters).isEqualTo(2345.6)
        assertThat(hike.isRecording).isFalse()
    }

    @Test
    fun routePointsKeepOrderPrecisionNullsAndPauseBoundaries() = runBlocking<Unit> {
        val source = route(8)
        store.insertAll(listOf(draft("h1", route = source)))

        val stored = db.hikeImportDao().getRoutePoints("h1")
        assertThat(stored.map { it.sequence }).containsExactlyElementsIn(0 until 8).inOrder()
        assertThat(stored.map { it.latitude }).containsExactlyElementsIn(source.map { it.latitude }).inOrder()
        assertThat(stored.map { it.longitude }).containsExactlyElementsIn(source.map { it.longitude }).inOrder()
        // Missing elevation and time stay null: nothing is invented.
        assertThat(stored.map { it.elevation }).containsExactlyElementsIn(source.map { it.altitudeMeters }).inOrder()
        assertThat(stored.map { it.timestampSeconds }).containsExactlyElementsIn(source.map { it.timestampSeconds }).inOrder()
        assertThat(stored.map { it.isPauseBoundary }).containsExactlyElementsIn(source.map { it.isPauseBoundary }).inOrder()
    }

    @Test
    fun aRouteLargerThanOneInsertChunkKeepsEveryPointInOrder() = runBlocking<Unit> {
        val big = route(12_345)
        store.insertAll(listOf(draft("big", route = big)))

        val stored = db.hikeImportDao().getRoutePoints("big")
        assertThat(stored).hasSize(12_345)
        assertThat(stored.map { it.sequence }).isInOrder()
        assertThat(stored.first().latitude).isEqualTo(big.first().latitude)
        assertThat(stored[5_000].latitude).isEqualTo(big[5_000].latitude)
        assertThat(stored.last().latitude).isEqualTo(big.last().latitude)
    }

    @Test
    fun placesKeepNameSymbolNoteAndOrder() = runBlocking<Unit> {
        val places = listOf(
            ImportedPlace(47.1, 11.1, "Top", "Summit", "windy"),
            ImportedPlace(47.2, 11.2, "Odd spot", null, ""),
        )
        store.insertAll(listOf(draft("h1", places = places)))

        val stored = db.hikeImportDao().getPlaces("h1")
        assertThat(stored.map { it.name }).containsExactly("Top", "Odd spot").inOrder()
        assertThat(stored.map { it.kind }).containsExactly("Summit", "custom").inOrder()
        assertThat(stored.map { it.note }).containsExactly("windy", null).inOrder()
        assertThat(stored.map { it.sequenceIndex }).containsExactly(0, 1).inOrder()
        assertThat(stored[0].latitude).isEqualTo(47.1)
    }

    @Test
    fun anOpenStreetMapElementOfAPlaceIsStoredAndOthersStayNull() = runBlocking<Unit> {
        val places = listOf(
            ImportedPlace(47.1, 11.1, "Hut", "Shelter", "", osmElementType = "way", osmElementId = 9_876_543_210L),
            ImportedPlace(47.2, 11.2, "Own place", null, ""),
        )
        store.insertAll(listOf(draft("h1", places = places)))

        val stored = db.hikeImportDao().getPlaces("h1")
        assertThat(stored.map { it.osmElementType }).containsExactly("way", null).inOrder()
        assertThat(stored.map { it.osmElementId }).containsExactly(9_876_543_210L, null).inOrder()
    }

    @Test
    fun photographWaypointsBecomePlaceOnlyPhotosWithNoFiles() = runBlocking<Unit> {
        store.insertAll(listOf(draft("h1", photos = listOf(ImportedPhotograph(47.5, 11.5, 1_700_000_100.0)))))

        val photo = db.hikeImportDao().getPhotos("h1").single()
        assertThat(photo.isPlaceOnly).isTrue()
        assertThat(photo.filePath).isEmpty()
        assertThat(photo.thumbnailPath).isEmpty()
        assertThat(photo.capturedAt).isEqualTo(1_700_000_100_000L)
        assertThat(photo.latitude).isEqualTo(47.5)
    }

    @Test
    fun severalTracksBecomeSeparateHikesWithTheirOwnRoutes() = runBlocking<Unit> {
        store.insertAll(
            listOf(
                draft("a", name = "Day 1", route = route(3, lat0 = 10.0)),
                draft("b", name = "Day 2", route = route(5, lat0 = 20.0)),
                draft("c", name = "Day 3", route = route(7, lat0 = 30.0)),
            )
        )

        assertThat(counts().first()).isEqualTo(3)
        assertThat(db.hikeImportDao().getRoutePoints("a")).hasSize(3)
        assertThat(db.hikeImportDao().getRoutePoints("b")).hasSize(5)
        assertThat(db.hikeImportDao().getRoutePoints("c")).hasSize(7)
        assertThat(db.hikeImportDao().getRoutePoints("b").first().latitude).isEqualTo(20.0)
    }

    @Test
    fun aFailureAfterSomeRowsWereWrittenRollsBackEverything() = runBlocking<Unit> {
        val explodes = object : AbstractList<RouteCoordinate>() {
            override val size = 3
            override fun get(index: Int): RouteCoordinate = throw IllegalStateException("boom")
        }
        val before = counts()

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                store.insertAll(
                    listOf(
                        draft("good", places = listOf(ImportedPlace(1.0, 1.0, "p", null, ""))),
                        draft("bad", route = explodes),
                    )
                )
            }
        }

        // The first hike, its route, place and the second hike's row are all gone.
        assertThat(counts()).isEqualTo(before)
        assertThat(db.hikeDao().getHikeById("good")).isNull()
        assertThat(db.hikeDao().getHikeById("bad")).isNull()
    }

    @Test
    fun aDuplicateIdFailsTheWholeImportAndNeverOverwritesTheExistingHike() = runBlocking<Unit> {
        db.hikeDao().insertHike(HikeEntity(id = "exists", name = "Mine", createdAt = 5L, summary = "3 km", durationSeconds = 90.0))
        db.trailPointDao().insertPoint(TrailPointEntity(id = "p1", hikeId = "exists", latitude = 1.0, longitude = 1.0, name = "Keep me"))

        assertThrows(Exception::class.java) {
            runBlocking { store.insertAll(listOf(draft("fresh"), draft("exists", name = "Overwrite"))) }
        }

        assertThat(db.hikeDao().getHikeById("fresh")).isNull()
        assertThat(db.hikeDao().getHikeById("exists")!!.name).isEqualTo("Mine")
        // REPLACE would have cascade-deleted this; ABORT leaves it.
        assertThat(db.hikeImportDao().getPlaces("exists").map { it.name }).containsExactly("Keep me")
    }

    @Test
    fun existingHikesAndTheirDataAreUntouchedByASuccessfulImport() = runBlocking<Unit> {
        db.hikeDao().insertHike(HikeEntity(id = "rec", name = "Recorded", createdAt = 9L, summary = "1.2 km", durationSeconds = 60.0))
        db.hikePhotoDao().insertPhoto(
            HikePhotoEntity(id = "ph", hikeId = "rec", filePath = "/f.jpg", thumbnailPath = "/t.jpg", capturedAt = 1L, latitude = 1.0, longitude = 2.0)
        )

        store.insertAll(listOf(draft("imp")))

        val recorded = db.hikeDao().getHikeById("rec")!!
        assertThat(recorded.name).isEqualTo("Recorded")
        assertThat(recorded.description).isNull()
        assertThat(recorded.distanceMeters).isNull()
        val photo = db.hikeImportDao().getPhotos("rec").single()
        assertThat(photo.filePath).isEqualTo("/f.jpg")
        assertThat(photo.isPlaceOnly).isFalse()
        assertThat(db.hikeImportDao().getRoutePoints("rec")).isEmpty()
        assertThat(db.hikeImportDao().countHikes()).isEqualTo(2)
    }

    @Test
    fun deletingAnImportedHikeRemovesItsRoutePlacesAndPhotos() = runBlocking<Unit> {
        store.insertAll(
            listOf(draft("h1", places = listOf(ImportedPlace(1.0, 1.0, "p", null, "")), photos = listOf(ImportedPhotograph(1.0, 1.0, 5.0))))
        )
        db.hikeDao().deleteHikeById("h1")

        assertThat(counts()).isEqualTo(listOf(0, 0, 0, 0))
    }

    @Test
    fun anEmptyListWritesNothing() = runBlocking<Unit> {
        store.insertAll(emptyList())
        assertThat(counts()).isEqualTo(listOf(0, 0, 0, 0))
    }

    @Test
    fun upgradingFromVersion2KeepsEveryRowAndTheNewColumnsStartEmpty() = runBlocking<Unit> {
        val path = context.getDatabasePath(migrationFile)
        path.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { raw ->
            VERSION_2_SCHEMA.forEach { raw.execSQL(it) }
            raw.execSQL("INSERT INTO hikes (id, name, created_at, summary, duration_seconds, is_recording, line_revision) VALUES ('old', 'Old hike', 5, '3 km', 90.0, 0, 1)")
            raw.execSQL("INSERT INTO trail_points (id, hike_id, latitude, longitude, name, kind, sequence_index) VALUES ('tp', 'old', 1.0, 2.0, 'Old place', 'custom', 0)")
            raw.execSQL("INSERT INTO hike_photos (id, hike_id, file_path, thumbnail_path, captured_at, latitude, longitude) VALUES ('ph', 'old', '/a.jpg', '/b.jpg', 7, 1.0, 2.0)")
            raw.version = 2
        }

        val upgraded = Room.databaseBuilder(context, OpenHikesDatabase::class.java, migrationFile)
            .addMigrations(*OpenHikesDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val old = upgraded.hikeDao().getHikeById("old")!!
            assertThat(old.name).isEqualTo("Old hike")
            assertThat(old.description).isNull()
            assertThat(old.author).isNull()
            assertThat(old.keywords).isNull()
            assertThat(old.distanceMeters).isNull()
            val place = upgraded.hikeImportDao().getPlaces("old").single()
            assertThat(place.name).isEqualTo("Old place")
            assertThat(place.note).isNull()
            assertThat(place.osmElementType).isNull()
            assertThat(place.osmElementId).isNull()
            val photo = upgraded.hikeImportDao().getPhotos("old").single()
            assertThat(photo.filePath).isEqualTo("/a.jpg")
            assertThat(photo.isPlaceOnly).isFalse()

            // The upgraded database accepts an import next to the old hike.
            RoomGpxImportStore(upgraded).insertAll(listOf(draft("new")))
            assertThat(upgraded.hikeImportDao().countHikes()).isEqualTo(2)
            assertThat(upgraded.hikeImportDao().getRoutePoints("new")).hasSize(8)
        } finally {
            upgraded.close()
        }
    }

    @Test
    fun upgradingFromVersion3KeepsEveryPlaceAndAddsEmptyOpenStreetMapColumns() = runBlocking<Unit> {
        val path = context.getDatabasePath(migrationFile)
        path.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { raw ->
            VERSION_2_SCHEMA.forEach { raw.execSQL(it) }
            VERSION_3_ADDITIONS.forEach { raw.execSQL(it) }
            raw.execSQL("INSERT INTO hikes (id, name, created_at, summary, duration_seconds, is_recording, line_revision, description, distance_meters) VALUES ('v3', 'V3 hike', 5, '3 km', 90.0, 0, 1, 'kept', 1234.5)")
            raw.execSQL("INSERT INTO trail_points (id, hike_id, latitude, longitude, name, kind, sequence_index, note) VALUES ('tp3', 'v3', 1.0, 2.0, 'V3 place', 'Summit', 0, 'windy')")
            raw.execSQL("INSERT INTO hike_route_points (hike_id, sequence, latitude, longitude, is_pause_boundary) VALUES ('v3', 0, 1.0, 2.0, 0)")
            raw.version = 3
        }

        val upgraded = Room.databaseBuilder(context, OpenHikesDatabase::class.java, migrationFile)
            .addMigrations(*OpenHikesDatabase.ALL_MIGRATIONS)
            .build()
        try {
            val hike = upgraded.hikeDao().getHikeById("v3")!!
            assertThat(hike.description).isEqualTo("kept")
            assertThat(hike.distanceMeters).isEqualTo(1234.5)
            val place = upgraded.hikeImportDao().getPlaces("v3").single()
            assertThat(place.name).isEqualTo("V3 place")
            assertThat(place.kind).isEqualTo("Summit")
            assertThat(place.note).isEqualTo("windy")
            assertThat(place.osmElementType).isNull()
            assertThat(place.osmElementId).isNull()
            assertThat(upgraded.hikeImportDao().getRoutePoints("v3")).hasSize(1)

            RoomGpxImportStore(upgraded).insertAll(
                listOf(draft("new", places = listOf(ImportedPlace(1.0, 2.0, "Spring", "Water", "", "node", 42L)))),
            )
            assertThat(upgraded.hikeImportDao().getPlaces("new").single().osmElementId).isEqualTo(42L)
        } finally {
            upgraded.close()
        }
    }

    private companion object {
        /** What schema version 3 added to version 2 (frozen; the migration under test is 3 to 4). */
        val VERSION_3_ADDITIONS = listOf(
            "ALTER TABLE `hikes` ADD COLUMN `description` TEXT",
            "ALTER TABLE `hikes` ADD COLUMN `author` TEXT",
            "ALTER TABLE `hikes` ADD COLUMN `keywords` TEXT",
            "ALTER TABLE `hikes` ADD COLUMN `distance_meters` REAL",
            "ALTER TABLE `trail_points` ADD COLUMN `note` TEXT",
            "ALTER TABLE `hike_photos` ADD COLUMN `is_place_only` INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE IF NOT EXISTS `hike_route_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `hike_id` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `elevation` REAL, `timestamp_seconds` REAL, `is_pause_boundary` INTEGER NOT NULL, FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_hike_route_points_hike_id_sequence` ON `hike_route_points` (`hike_id`, `sequence`)",
        )

        /** Room's generated SQL for schema version 2 (recording tables, before GPX import). */
        val VERSION_2_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `hikes` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `summary` TEXT NOT NULL, `duration_seconds` REAL NOT NULL, `route_file_path` TEXT, `raw_route_file_path` TEXT, `original_route_file_path` TEXT, `is_recording` INTEGER NOT NULL, `line_revision` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `hike_local_state` (`hike_id` TEXT NOT NULL, `owns_recording_draft` INTEGER NOT NULL, `active_walk_payload` TEXT, `tile_claims_payload` TEXT, `health_owed` INTEGER NOT NULL, PRIMARY KEY(`hike_id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `trail_points` (`id` TEXT NOT NULL, `hike_id` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `elevation` REAL, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `wikidata_id` TEXT, `sequence_index` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_trail_points_hike_id` ON `trail_points` (`hike_id`)",
            "CREATE TABLE IF NOT EXISTS `hike_photos` (`id` TEXT NOT NULL, `hike_id` TEXT NOT NULL, `place_id` TEXT, `file_path` TEXT NOT NULL, `thumbnail_path` TEXT NOT NULL, `captured_at` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `license` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`hike_id`) REFERENCES `hikes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_hike_photos_hike_id` ON `hike_photos` (`hike_id`)",
            "CREATE TABLE IF NOT EXISTS `recording_sessions` (`id` TEXT NOT NULL, `started_at` INTEGER NOT NULL, `ended_at` INTEGER, `status` TEXT NOT NULL, `elapsed_ms` INTEGER NOT NULL, `distance_meters` REAL NOT NULL, `point_count` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `recording_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `session_id` TEXT NOT NULL, `sequence` INTEGER NOT NULL, `timestamp_ms` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `altitude` REAL, `accuracy` REAL, `speed` REAL, `is_pause_boundary` INTEGER NOT NULL, FOREIGN KEY(`session_id`) REFERENCES `recording_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_recording_points_session_id_sequence` ON `recording_points` (`session_id`, `sequence`)",
        )
    }
}
