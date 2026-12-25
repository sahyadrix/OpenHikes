package app.openhikes.core.rust

import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.GpxSerializer
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.GpxExport
import app.openhikes.core.rust.ffi.GpxPhotograph
import app.openhikes.core.rust.ffi.GpxPlace
import app.openhikes.core.rust.ffi.GpxPlaceSymbol
import app.openhikes.core.rust.ffi.TrackPoint
import app.openhikes.core.rust.ffi.writeGpx as ffiWriteGpx

/**
 * [GpxSerializer] backed by the Rust core (`write_gpx` through UniFFI): the one GPX 1.1 writer. This
 * class only maps [GpxExportTrack] onto the FFI records and the typed errors back; it writes no XML.
 *
 * There is **no Kotlin fallback**. If the native library cannot be loaded the export fails with
 * [GpxExportFailure.ENGINE_UNAVAILABLE]; it never writes with different rules.
 *
 * Nothing is logged here: a failure carries its cause for diagnosis, never a coordinate.
 */
class RustGpxExporter : GpxSerializer {

    override fun serialize(track: GpxExportTrack): ByteArray {
        val text = try {
            ffiWriteGpx(toFfi(track), PHOTOGRAPH_NAME)
        } catch (e: CoreException) {
            throw GpxExportException(failureOf(e), e)
        } catch (e: LinkageError) {
            // UnsatisfiedLinkError, NoClassDefFoundError, ExceptionInInitializerError
            throw GpxExportException(GpxExportFailure.ENGINE_UNAVAILABLE, e)
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    internal fun toFfi(track: GpxExportTrack): GpxExport = GpxExport(
        name = track.name,
        description = track.description,
        author = track.author,
        keywords = track.keywords,
        // Unix seconds; the Rust side formats it as the file's `<metadata><time>`.
        date = track.dateMs / MILLIS_PER_SECOND,
        route = track.route.map {
            TrackPoint(
                lat = it.latitude,
                lon = it.longitude,
                elevation = it.altitudeMeters,
                timestamp = it.timestampSeconds,
                // The stored route keeps neither flag; the writer does not emit them.
                inferred = false,
                paused = it.isPauseBoundary,
                nonPedestrian = false,
            )
        },
        photographs = track.photographs.map { GpxPhotograph(lat = it.latitude, lon = it.longitude, capturedAt = it.capturedAtSeconds) },
        places = track.places.map {
            GpxPlace(
                lat = it.latitude,
                lon = it.longitude,
                name = it.name,
                symbol = symbolOf(it.symbol),
                note = it.note,
                osmElementType = it.osmElementType,
                osmElementId = it.osmElementId,
            )
        },
    )

    /** A stored symbol is one of the eight or nothing; an unknown word is dropped, never guessed at. */
    internal fun symbolOf(symbol: String?): GpxPlaceSymbol? =
        symbol?.let { word -> GpxPlaceSymbol.entries.firstOrNull { it.name.equals(word, ignoreCase = true) } }

    internal fun failureOf(error: CoreException): GpxExportFailure = when (error) {
        is CoreException.InvalidParameter,
        is CoreException.LengthMismatch,
        is CoreException.IndexOutOfRange,
        -> GpxExportFailure.INVALID_DATA
        is CoreException.InputTooLarge -> GpxExportFailure.TOO_LARGE
        else -> GpxExportFailure.SERIALIZATION_FAILED
    }

    private companion object {
        /** This device's word for a photograph waypoint (Swift `GPXExport.photographName`). */
        const val PHOTOGRAPH_NAME = "Photo"
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
