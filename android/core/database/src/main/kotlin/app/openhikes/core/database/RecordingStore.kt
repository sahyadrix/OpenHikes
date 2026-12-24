package app.openhikes.core.database

import androidx.room.withTransaction
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.RecordingPointEntity
import app.openhikes.core.database.entity.RecordingSessionEntity
import app.openhikes.core.model.HikeFormatters
import app.openhikes.core.model.RecordingStatus
import app.openhikes.core.model.RouteCoordinate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/** An accepted point and its place in the recording. */
data class SessionPoint(val sequence: Int, val coordinate: RouteCoordinate)

/** A recording the process ended without finalizing, as last checkpointed. */
data class RestorableSession(
    val id: String,
    val startedAtMs: Long,
    val status: RecordingStatus,
    val elapsedMs: Long,
    val distanceMeters: Double,
    val pointCount: Int,
    val lastPoint: RouteCoordinate?,
)

/**
 * Durable storage of GPS recordings. Every write is a single transaction, so a crash leaves either
 * the previous checkpoint or the new one, never a point without its counters.
 */
interface RecordingStore {
    suspend fun createSession(id: String, startedAtMs: Long)

    /** Inserts [points] and checkpoints the session (with [status]) in one transaction. */
    suspend fun appendPoints(
        sessionId: String,
        status: RecordingStatus,
        points: List<SessionPoint>,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    )

    /** Records a pause/resume transition with the counters at that moment. */
    suspend fun updateStatus(
        sessionId: String,
        status: RecordingStatus,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    )

    /**
     * Writes the last [pendingPoints], then finalizes the session. A session with no points is
     * discarded; any other becomes a [HikeEntity] in the library.
     */
    suspend fun finalizeSession(
        sessionId: String,
        endedAtMs: Long,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
        pendingPoints: List<SessionPoint>,
    )

    suspend fun loadUnfinalizedSession(): RestorableSession?

    /** All points of the session in the order they were accepted. */
    suspend fun loadPoints(sessionId: String): List<RouteCoordinate>
}

class RoomRecordingStore(
    private val database: OpenHikesDatabase,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : RecordingStore {

    private val dao get() = database.recordingDao()

    override suspend fun createSession(id: String, startedAtMs: Long) {
        dao.insertSession(
            RecordingSessionEntity(
                id = id,
                startedAt = startedAtMs,
                status = RecordingStatus.RECORDING.name,
                updatedAt = nowMs(),
            ),
        )
    }

    override suspend fun appendPoints(
        sessionId: String,
        status: RecordingStatus,
        points: List<SessionPoint>,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    ) {
        database.withTransaction {
            dao.insertPoints(points.map { it.toEntity(sessionId) })
            dao.updateCheckpoint(
                id = sessionId,
                status = status.name,
                elapsedMs = elapsedMs,
                distanceMeters = distanceMeters,
                pointCount = pointCount,
                updatedAt = nowMs(),
            )
        }
    }

    override suspend fun updateStatus(
        sessionId: String,
        status: RecordingStatus,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
    ) {
        require(status != RecordingStatus.IDLE) { "A stored session is never IDLE" }
        dao.updateCheckpoint(sessionId, status.name, elapsedMs, distanceMeters, pointCount, nowMs())
    }

    override suspend fun finalizeSession(
        sessionId: String,
        endedAtMs: Long,
        elapsedMs: Long,
        distanceMeters: Double,
        pointCount: Int,
        pendingPoints: List<SessionPoint>,
    ) {
        database.withTransaction {
            val session = dao.getSession(sessionId) ?: return@withTransaction
            if (pointCount == 0) {
                dao.deleteSession(sessionId)
                return@withTransaction
            }
            if (pendingPoints.isNotEmpty()) dao.insertPoints(pendingPoints.map { it.toEntity(sessionId) })
            dao.markFinalized(sessionId, endedAtMs, elapsedMs, distanceMeters, pointCount)
            database.hikeDao().insertHike(
                HikeEntity(
                    id = sessionId,
                    name = "Hike ${HIKE_NAME_FORMAT.format(Instant.ofEpochMilli(session.startedAt))}",
                    createdAt = session.startedAt,
                    summary = HikeFormatters.formatDistance(distanceMeters),
                    durationSeconds = elapsedMs / 1000.0,
                ),
            )
        }
    }

    override suspend fun loadUnfinalizedSession(): RestorableSession? {
        val session = dao.getUnfinalizedSession() ?: return null
        return RestorableSession(
            id = session.id,
            startedAtMs = session.startedAt,
            status = RecordingStatus.valueOf(session.status),
            elapsedMs = session.elapsedMs,
            distanceMeters = session.distanceMeters,
            pointCount = session.pointCount,
            lastPoint = dao.getLastPoint(session.id)?.toCoordinate(),
        )
    }

    override suspend fun loadPoints(sessionId: String): List<RouteCoordinate> =
        dao.getPoints(sessionId).map { it.toCoordinate() }

    private fun SessionPoint.toEntity(sessionId: String) = RecordingPointEntity(
        sessionId = sessionId,
        sequence = sequence,
        timestampMs = ((coordinate.timestampSeconds ?: 0.0) * 1000.0).roundToLong(),
        latitude = coordinate.latitude,
        longitude = coordinate.longitude,
        altitude = coordinate.altitudeMeters,
        accuracy = coordinate.horizontalAccuracyMeters,
        speed = coordinate.speedMps,
        isPauseBoundary = coordinate.isPauseBoundary,
    )

    private fun RecordingPointEntity.toCoordinate() = RouteCoordinate(
        latitude = latitude,
        longitude = longitude,
        altitudeMeters = altitude,
        timestampSeconds = timestampMs / 1000.0,
        horizontalAccuracyMeters = accuracy,
        speedMps = speed,
        isPauseBoundary = isPauseBoundary,
    )

    private companion object {
        val HIKE_NAME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm", Locale.getDefault()).withZone(ZoneId.systemDefault())
    }
}
