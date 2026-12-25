package app.openhikes.core.gpx

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.UUID

/** The steps of one import, in order. */
enum class GpxImportStage { READING, PARSING, VALIDATING, PERSISTING }

/**
 * Told when each stage begins. [onStage] for [GpxImportStage.PERSISTING] may throw a
 * [CancellationException] to stop the import **before** anything is written; once it returns, the
 * write is committed to and cannot be cancelled half-way.
 */
fun interface GpxImportObserver {
    fun onStage(stage: GpxImportStage)
}

/**
 * The import pipeline: bounded read, Rust parse, validation, naming, one transactional write.
 *
 * All work is off the calling thread. The GPX bytes live only inside [parseSource], so a finished or
 * failed import retains nothing large.
 */
class GpxImporter(
    private val parser: GpxParser,
    private val store: GpxImportStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /**
     * @throws GpxImportException for every failure, typed. [CancellationException] when cancelled; a
     *   cancelled import writes nothing.
     */
    suspend fun import(source: GpxSource, observer: GpxImportObserver = GpxImportObserver { }): GpxImportSummary {
        observer.onStage(GpxImportStage.READING)
        val importedAtMs = nowMs()
        val (fileName, parsed) = parseSource(source, importedAtMs, observer)

        observer.onStage(GpxImportStage.VALIDATING)
        val valid = withContext(cpuDispatcher) { GpxValidator.validate(parsed) }

        // The cap on places is per import, spent in file order (Swift `placesKept`).
        val (tracks, placesPastLimit) = GpxPlaceLimit.apply(valid.tracks)
        val trackCount = tracks.size
        val drafts = tracks.mapIndexed { index, track ->
            GpxHikeNaming.draft(
                id = newId(),
                track = track,
                name = GpxHikeNaming.name(track.name, fileName, trackNumber = index + 1, trackCount = trackCount),
                importedAtMs = importedAtMs,
            )
        }

        // The last chance to cancel: past here the transaction is committed to.
        currentCoroutineContext().ensureActive()
        observer.onStage(GpxImportStage.PERSISTING)
        withContext(NonCancellable) {
            try {
                store.insertAll(drafts)
            } catch (e: Exception) {
                throw GpxImportException(GpxImportFailure.NOT_SAVED, e)
            } catch (e: OutOfMemoryError) {
                throw GpxImportException(GpxImportFailure.NOT_SAVED, e)
            }
        }
        return GpxImportSummary(
            hikes = drafts.map {
                ImportedHike(
                    id = it.id,
                    name = it.name,
                    distanceMeters = it.distanceMeters,
                    durationSeconds = it.durationSeconds.takeIf { seconds -> seconds > 0.0 },
                    pointCount = it.route.size,
                    placeCount = it.places.size,
                    photographCount = it.photographs.size,
                )
            },
            unplacedWaypoints = valid.unplacedWaypoints,
            placesPastLimit = placesPastLimit,
        )
    }

    /** Reads and parses; the byte array is out of scope when this returns. */
    private suspend fun parseSource(
        source: GpxSource,
        importedAtMs: Long,
        observer: GpxImportObserver,
    ): Pair<String?, ImportedGpx> {
        val (fileName, bytes) = withContext(ioDispatcher) { read(source) }
        observer.onStage(GpxImportStage.PARSING)
        val context = GpxParseContext(
            nowEpochSeconds = importedAtMs / 1000.0,
            localUtcOffsetSeconds = TimeZone.getDefault().getOffset(importedAtMs) / 1000,
        )
        val parsed = withContext(cpuDispatcher) {
            try {
                parser.parse(bytes, context)
            } catch (e: GpxImportException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                throw GpxImportException(GpxImportFailure.TOO_LARGE, e)
            } catch (e: Exception) {
                throw GpxImportException(GpxImportFailure.UNREADABLE, e)
            }
        }
        return fileName to parsed
    }

    private suspend fun read(source: GpxSource): Pair<String?, ByteArray> {
        val name = try {
            source.displayName()
        } catch (_: Exception) {
            null
        }
        val declared = try {
            source.declaredSizeBytes()
        } catch (_: Exception) {
            null
        }
        val stream = try {
            source.open()
        } catch (e: SecurityException) {
            throw GpxImportException(GpxImportFailure.ACCESS_DENIED, e)
        } catch (e: Exception) {
            // FileNotFoundException, a provider that has gone away, a null stream: all unreadable.
            throw GpxImportException(GpxImportFailure.UNREADABLE, e)
        }
        val bytes = try {
            BoundedStreamReader.readAll(stream, declaredSizeBytes = declared)
        } catch (e: OutOfMemoryError) {
            throw GpxImportException(GpxImportFailure.TOO_LARGE, e)
        } finally {
            // A close that fails after the bytes were read is not a failed import.
            try {
                stream.close()
            } catch (_: Exception) {
            }
        }
        return name to bytes
    }
}
