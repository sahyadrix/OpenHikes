package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate

/**
 * Everything one exported GPX file says, read from storage and not yet judged ([GpxExportValidator])
 * or written. Platform-neutral: no Room, Rust or Android types.
 *
 * Nothing here is invented. A point without a time or an elevation keeps `null` and is written
 * without `<time>` or `<ele>`. Places and photographs use the shapes the importer produces
 * ([ImportedPlace], [ImportedPhotograph]), so a round trip needs no second mapping.
 */
data class GpxExportTrack(
    /** The hike's id. Never written to the file. */
    val hikeId: String,
    /** Written as both `<metadata><name>` and `<trk><name>`. */
    val name: String,
    /** Written as `<desc>` only when present. */
    val description: String?,
    /** Written as `<author><name>` only when present. */
    val author: String?,
    /** Written as `<keywords>` only when present. */
    val keywords: String?,
    /** The hike's date, Unix milliseconds: `<metadata><time>` and the date in the file name. */
    val dateMs: Long,
    /** The line in order; a [RouteCoordinate.isPauseBoundary] point opens a new `<trkseg>`. */
    val route: List<RouteCoordinate>,
    val photographs: List<ImportedPhotograph> = emptyList(),
    /** In the order they are written. A place's OSM element becomes a `<link>`. */
    val places: List<ImportedPlace> = emptyList(),
)

/** What one export wrote. Holds counts and names, never the GPX bytes. */
data class GpxExportResult(
    /** The name the file was offered under ([GpxExportFileName.of]). */
    val fileName: String,
    val hikeName: String,
    val byteCount: Int,
    val pointCount: Int,
    val placeCount: Int,
    val photographCount: Int,
)
