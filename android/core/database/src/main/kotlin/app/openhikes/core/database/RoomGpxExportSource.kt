package app.openhikes.core.database

import androidx.room.withTransaction
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRoutePointEntity
import app.openhikes.core.database.entity.RecordingPointEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportSource
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RouteCoordinate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads one stored hike for export. The hike row, its route, places and photographs are read in
 * **one** Room transaction, so a recording or an import running at the same time cannot produce a
 * file that mixes two states of the hike.
 *
 * A hike's line lives in one of two tables, and this class is the only place that knows which:
 * - an **imported** hike has rows in `hike_route_points` keyed by the hike id;
 * - a **recorded** hike has none: its points stay in `recording_points`, keyed by the recording
 *   session id, which is also the hike id (`RoomRecordingStore.finalizeSession`).
 *
 * Only the rows of this hike's own id are ever read: points of two sessions or two hikes are never
 * joined. The source reads, never repairs: judging the data (empty, one point, out-of-range
 * coordinates) is [app.openhikes.core.gpx.GpxExportValidator]'s job, and nothing is invented. A
 * missing time or elevation stays `null`; a stored time of 0 is the recorder's "no time" and is
 * read as absent, never written as 1970.
 */
class RoomGpxExportSource(
    private val database: OpenHikesDatabase,
    private val pageSize: Int = PAGE_SIZE,
) : GpxExportSource {

    init {
        require(pageSize > 0) { "pageSize must be positive" }
    }

    override suspend fun load(hikeId: String): GpxExportTrack = try {
        database.withTransaction { read(hikeId) }
    } catch (e: GpxExportException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // SQLiteException, a closed database, a corrupt row: the cause is kept, never shown.
        throw GpxExportException(GpxExportFailure.READ_FAILED, e)
    }

    private suspend fun read(hikeId: String): GpxExportTrack {
        val hike = database.hikeDao().getHikeById(hikeId) ?: throw GpxExportException(GpxExportFailure.NOT_FOUND)
        val dao = database.hikeExportDao()
        val imported = importedRoute(hike.id)
        return GpxExportTrack(
            hikeId = hike.id,
            name = hike.name,
            description = hike.description.orNullIfBlank(),
            author = hike.author.orNullIfBlank(),
            keywords = hike.keywords.orNullIfBlank(),
            dateMs = hike.createdAt,
            route = imported.ifEmpty { recordedRoute(hike.id) },
            photographs = dao.photos(hike.id).map { it.toPhotograph() },
            places = dao.places(hike.id).map { it.toPlace() },
        )
    }

    private suspend fun importedRoute(hikeId: String): List<RouteCoordinate> {
        val dao = database.hikeExportDao()
        val route = ArrayList<RouteCoordinate>()
        var after = BEFORE_FIRST
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = dao.importedRoutePage(hikeId, after, pageSize)
            page.mapTo(route) { it.toCoordinate() }
            if (page.size < pageSize) return route
            after = page.last().sequence
        }
    }

    private suspend fun recordedRoute(sessionId: String): List<RouteCoordinate> {
        val dao = database.hikeExportDao()
        val route = ArrayList<RouteCoordinate>()
        var after = BEFORE_FIRST
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = dao.recordedRoutePage(sessionId, after, pageSize)
            page.mapTo(route) { it.toCoordinate() }
            if (page.size < pageSize) return route
            after = page.last().sequence
        }
    }

    private fun HikeRoutePointEntity.toCoordinate() = RouteCoordinate(
        latitude = latitude,
        longitude = longitude,
        altitudeMeters = elevation,
        timestampSeconds = timestampSeconds,
        isPauseBoundary = isPauseBoundary,
    )

    private fun RecordingPointEntity.toCoordinate() = RouteCoordinate(
        latitude = latitude,
        longitude = longitude,
        altitudeMeters = altitude,
        timestampSeconds = if (timestampMs > 0L) timestampMs / MILLIS_PER_SECOND else null,
        isPauseBoundary = isPauseBoundary,
    )

    private fun TrailPointEntity.toPlace() = ImportedPlace(
        latitude = latitude,
        longitude = longitude,
        name = name,
        // Import stores "custom" for a place that had no symbol; that is not a GPX symbol.
        symbol = kind.takeUnless { it == CUSTOM_KIND },
        note = note.orEmpty(),
        osmElementType = osmElementType,
        osmElementId = osmElementId,
    )

    private fun HikePhotoEntity.toPhotograph() = ImportedPhotograph(
        latitude = latitude,
        longitude = longitude,
        capturedAtSeconds = capturedAt / MILLIS_PER_SECOND,
    )

    private fun String?.orNullIfBlank(): String? = this?.takeIf { it.isNotBlank() }

    private companion object {
        const val PAGE_SIZE = 5_000
        const val BEFORE_FIRST = -1
        const val CUSTOM_KIND = "custom"
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
