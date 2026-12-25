package app.openhikes.core.gpx

/**
 * Judges what the parser returned. The Rust core already refuses unprojectable coordinates; this is
 * the second line, so that nothing malformed reaches the database, and it applies the app's import
 * policy: a track of fewer than two points is not a hike (Swift `contents.tracks.removeAll { count < 2 }`).
 */
object GpxValidator {

    /**
     * @return the tracks that are lines, in file order.
     * @throws GpxImportException [GpxImportFailure.NO_USABLE_POINTS], [GpxImportFailure.TOO_SHORT],
     *   [GpxImportFailure.TOO_LARGE] or [GpxImportFailure.INVALID_DATA].
     */
    fun validate(gpx: ImportedGpx): ImportedGpx {
        if (gpx.tracks.isEmpty()) throw GpxImportException(GpxImportFailure.NO_USABLE_POINTS)
        if (gpx.tracks.size > GpxImportLimits.MAX_TRACK_COUNT) throw GpxImportException(GpxImportFailure.TOO_LARGE)
        gpx.tracks.forEach(::requireWellFormed)
        val lines = gpx.tracks.filter { it.route.size >= 2 }
        if (lines.isEmpty()) throw GpxImportException(GpxImportFailure.TOO_SHORT)
        return gpx.copy(tracks = lines)
    }

    private fun requireWellFormed(track: ImportedTrack) {
        if (!track.distanceMeters.isFinite() || track.distanceMeters < 0.0) invalid()
        track.durationSeconds?.let { if (!it.isFinite() || it < 0.0) invalid() }
        track.startTimeSeconds?.let { if (!it.isFinite()) invalid() }
        for (point in track.route) {
            if (!point.latitude.isFinite() || point.latitude !in -90.0..90.0) invalid()
            if (!point.longitude.isFinite() || point.longitude !in -180.0..180.0) invalid()
            point.altitudeMeters?.let { if (!it.isFinite()) invalid() }
            point.timestampSeconds?.let { if (!it.isFinite()) invalid() }
        }
        for (place in track.places) {
            if (!place.latitude.isFinite() || place.latitude !in -90.0..90.0) invalid()
            if (!place.longitude.isFinite() || place.longitude !in -180.0..180.0) invalid()
        }
        for (photo in track.photographs) {
            if (!photo.latitude.isFinite() || photo.latitude !in -90.0..90.0) invalid()
            if (!photo.longitude.isFinite() || photo.longitude !in -180.0..180.0) invalid()
            if (!photo.capturedAtSeconds.isFinite()) invalid()
        }
    }

    private fun invalid(): Nothing = throw GpxImportException(GpxImportFailure.INVALID_DATA)
}
