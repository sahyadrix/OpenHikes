package app.openhikes.core.rust

import app.openhikes.core.gpx.GpxImportException
import app.openhikes.core.gpx.GpxImportFailure
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.GpxParser
import app.openhikes.core.gpx.ImportedGpx
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.gpx.ImportedTrack
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.GpxContents
import app.openhikes.core.rust.ffi.GpxTrack
import app.openhikes.core.rust.ffi.parseGpx as ffiParseGpx
import app.openhikes.core.rust.ffi.routeStatistics as ffiRouteStatistics

/**
 * [GpxParser] backed by the Rust core (`parse_gpx` through UniFFI): the same parser, sanitization,
 * placeholder filtering, track split and limits as the Swift importer was ported to. A whole file is
 * one call in and one result out, plus one statistics call per track.
 *
 * There is **no Kotlin fallback**. If the native library cannot be loaded the import fails with
 * [GpxImportFailure.ENGINE_UNAVAILABLE]; it never parses with different rules.
 */
class RustGpxParser : GpxParser {

    override fun parse(bytes: ByteArray, context: GpxParseContext): ImportedGpx {
        val contents = try {
            ffiParseGpx(bytes, context.nowEpochSeconds, context.localUtcOffsetSeconds, PHOTOGRAPH_NAME)
        } catch (e: CoreException) {
            throw GpxImportException(failureOf(e), e)
        } catch (e: LinkageError) {
            // UnsatisfiedLinkError, NoClassDefFoundError, ExceptionInInitializerError
            throw GpxImportException(GpxImportFailure.ENGINE_UNAVAILABLE, e)
        }
        return toImported(contents)
    }

    private fun toImported(contents: GpxContents): ImportedGpx = try {
        ImportedGpx(
            tracks = contents.tracks.map(::toImported),
            unplacedWaypoints = contents.unplacedWaypoints.toInt(),
        )
    } catch (e: CoreException) {
        throw GpxImportException(failureOf(e), e)
    } catch (e: LinkageError) {
        throw GpxImportException(GpxImportFailure.ENGINE_UNAVAILABLE, e)
    }

    private fun toImported(track: GpxTrack): ImportedTrack {
        // Durations come from the Rust statistics, not from a Kotlin re-implementation.
        val statistics = ffiRouteStatistics(track.route)
        return ImportedTrack(
            name = track.name,
            description = track.description,
            author = track.author,
            keywords = track.keywords,
            startTimeSeconds = track.startTime,
            route = track.route.map {
                RouteCoordinate(
                    latitude = it.lat,
                    longitude = it.lon,
                    altitudeMeters = it.elevation,
                    timestampSeconds = it.timestamp,
                    isPauseBoundary = it.paused,
                )
            },
            distanceMeters = track.distanceMeters,
            durationSeconds = statistics.duration,
            photographs = track.photographs.map { ImportedPhotograph(it.lat, it.lon, it.capturedAt) },
            places = track.places.map {
                ImportedPlace(
                    latitude = it.lat,
                    longitude = it.lon,
                    name = it.name,
                    symbol = it.symbol?.let { symbol -> symbol.name.lowercase().replaceFirstChar(Char::uppercase) },
                    note = it.note,
                    osmElementType = it.osmElementType,
                    osmElementId = it.osmElementId,
                )
            },
            // Where each place stands among all the file's places: the import's place cap is spent in this order.
            placeOffsets = track.placeOffsets.map { it.toInt() },
        )
    }

    private fun failureOf(error: CoreException): GpxImportFailure = when (error) {
        is CoreException.GpxNoUsablePoints -> GpxImportFailure.NO_USABLE_POINTS
        is CoreException.GpxTooLarge -> GpxImportFailure.TOO_LARGE
        is CoreException.GpxTooShort -> GpxImportFailure.TOO_SHORT
        is CoreException.GpxUnreadable -> GpxImportFailure.UNREADABLE
        // Not reachable from parse_gpx, which only raises the four above; refused rather than guessed at.
        else -> GpxImportFailure.INVALID_DATA
    }

    private companion object {
        /** This device's word for a photograph waypoint (Swift `GPXExport.photographName`). */
        const val PHOTOGRAPH_NAME = "Photo"
    }
}
