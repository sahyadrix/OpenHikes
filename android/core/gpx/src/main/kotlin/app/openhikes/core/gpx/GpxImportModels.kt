package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate

/**
 * What the Android import keeps of a GPX file: the platform-neutral result of the Rust parser,
 * before it is judged ([GpxValidator]) and stored ([GpxImportStore]).
 *
 * Nothing here is invented: an absent `<time>` or `<ele>` stays `null`.
 */
data class ImportedGpx(
    /** One per `<trk>` (or `<rte>`) that carried usable points, in the order the file lists them. */
    val tracks: List<ImportedTrack>,
    /** Loose `<wpt>`s of a file of several tracks that lay on none of them (and were left out). */
    val unplacedWaypoints: Int,
)

data class ImportedTrack(
    val name: String?,
    val description: String?,
    val author: String?,
    val keywords: String?,
    /** First timestamped point, or the file's own `<time>` for a lone track with none. Unix seconds. */
    val startTimeSeconds: Double?,
    /** The line; a segment join is a [RouteCoordinate.isPauseBoundary] on the point the segment opens with. */
    val route: List<RouteCoordinate>,
    /** Length of [route] as the Rust core measures it (pauses count for nothing). */
    val distanceMeters: Double,
    /** First stamp to last as the Rust core measures it, or `null` when the clock does not run forward. */
    val durationSeconds: Double?,
    val photographs: List<ImportedPhotograph>,
    val places: List<ImportedPlace>,
    /**
     * Where each of [places] stands among all the `<wpt>` places of the file, rising (Swift
     * `Track.placeOffsets`). The place cap is spent in this order. Defaults to the position in [places],
     * which is the file order for a file of one track.
     */
    val placeOffsets: List<Int> = places.indices.toList(),
) {
    init {
        require(placeOffsets.size == places.size) { "placeOffsets must have one entry per place" }
    }
}

/** A `<wpt>` the file marked as a photograph: where one was taken, and when. There are no pixels. */
data class ImportedPhotograph(
    val latitude: Double,
    val longitude: Double,
    val capturedAtSeconds: Double,
)

/** A `<wpt>` read as a marked place. [symbol] is one of the eight raw values ("Summit", "Water", ...) or `null`. */
data class ImportedPlace(
    val latitude: Double,
    val longitude: Double,
    val name: String,
    val symbol: String?,
    val note: String,
    /** `node`, `way` or `relation` when the waypoint's `<link>` names an OpenStreetMap element, else `null`. */
    val osmElementType: String? = null,
    /** The element's number; `null` exactly when [osmElementType] is. */
    val osmElementId: Long? = null,
)

/** One hike ready to be written, with every decision (name, date, statistics) already made. */
data class GpxHikeDraft(
    val id: String,
    val name: String,
    val createdAtMs: Long,
    val durationSeconds: Double,
    val distanceMeters: Double,
    val summary: String,
    val description: String?,
    val author: String?,
    val keywords: String?,
    val route: List<RouteCoordinate>,
    val places: List<ImportedPlace>,
    val photographs: List<ImportedPhotograph>,
)

/** A hike the import persisted. */
data class ImportedHike(
    val id: String,
    val name: String,
    val distanceMeters: Double,
    val durationSeconds: Double?,
    val pointCount: Int,
    val placeCount: Int,
    val photographCount: Int,
)

/** What one import did. */
data class GpxImportSummary(
    val hikes: List<ImportedHike>,
    val unplacedWaypoints: Int,
    /** Places left out because the import already kept [GpxPlaceLimit.MAXIMUM_PLACES] (Swift `unannouncedPlacesPastLimit`). */
    val placesPastLimit: Int = 0,
)
