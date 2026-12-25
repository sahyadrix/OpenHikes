package app.openhikes.core.database

import androidx.room.withTransaction
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRoutePointEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.gpx.GpxHikeDraft
import app.openhikes.core.gpx.GpxImportStore
import java.util.UUID

/**
 * Writes imported hikes into Room. Everything of one import (every hike, route point, place and
 * photograph) is one transaction, so a failure anywhere rolls the whole import back and leaves the
 * database exactly as it was.
 */
class RoomGpxImportStore(private val database: OpenHikesDatabase) : GpxImportStore {

    override suspend fun insertAll(drafts: List<GpxHikeDraft>) {
        val dao = database.hikeImportDao()
        database.withTransaction {
            dao.insertHikes(drafts.map { it.toHikeEntity() })
            for (draft in drafts) {
                // Chunked so a 500,000-point route never builds one enormous statement batch in memory.
                draft.route.asSequence().withIndex().chunked(ROUTE_CHUNK).forEach { chunk ->
                    dao.insertRoutePoints(
                        chunk.map { (index, point) ->
                            HikeRoutePointEntity(
                                hikeId = draft.id,
                                sequence = index,
                                latitude = point.latitude,
                                longitude = point.longitude,
                                elevation = point.altitudeMeters,
                                timestampSeconds = point.timestampSeconds,
                                isPauseBoundary = point.isPauseBoundary
                            )
                        }
                    )
                }
                if (draft.places.isNotEmpty()) {
                    dao.insertPlaces(
                        draft.places.mapIndexed { index, place ->
                            TrailPointEntity(
                                id = UUID.randomUUID().toString(),
                                hikeId = draft.id,
                                latitude = place.latitude,
                                longitude = place.longitude,
                                name = place.name,
                                kind = place.symbol ?: CUSTOM_KIND,
                                sequenceIndex = index,
                                note = place.note.ifEmpty { null },
                                osmElementType = place.osmElementType,
                                osmElementId = place.osmElementId
                            )
                        }
                    )
                }
                if (draft.photographs.isNotEmpty()) {
                    dao.insertPhotos(
                        draft.photographs.map { photo ->
                            HikePhotoEntity(
                                id = UUID.randomUUID().toString(),
                                hikeId = draft.id,
                                filePath = "",
                                thumbnailPath = "",
                                capturedAt = (photo.capturedAtSeconds * 1000.0).toLong(),
                                latitude = photo.latitude,
                                longitude = photo.longitude,
                                isPlaceOnly = true
                            )
                        }
                    )
                }
            }
        }
    }

    private fun GpxHikeDraft.toHikeEntity() = HikeEntity(
        id = id,
        name = name,
        createdAt = createdAtMs,
        summary = summary,
        durationSeconds = durationSeconds,
        description = description,
        author = author,
        keywords = keywords,
        distanceMeters = distanceMeters
    )

    private companion object {
        const val ROUTE_CHUNK = 5_000
        const val CUSTOM_KIND = "custom"
    }
}
