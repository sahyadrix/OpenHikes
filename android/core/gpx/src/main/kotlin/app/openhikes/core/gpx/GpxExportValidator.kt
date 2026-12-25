package app.openhikes.core.gpx

/**
 * Judges what storage returned, before anything is serialized. The Rust writer refuses non-finite
 * numbers and malformed OpenStreetMap links itself; this is the earlier, cheaper line, and it
 * applies the app's policy: a hike of fewer than two points is not exported (Swift disables the
 * share at `pointCount <= 1`). It never repairs or drops data: a bad hike is refused whole.
 *
 * An absent time or elevation is valid and stays absent. A non-finite elevation is not refused:
 * the writer leaves such an `<ele>` out, as the Swift writer does.
 */
object GpxExportValidator {

    /**
     * @throws GpxExportException [GpxExportFailure.NO_POINTS], [GpxExportFailure.TOO_SHORT],
     *   [GpxExportFailure.TOO_LARGE] or [GpxExportFailure.INVALID_DATA].
     */
    fun validate(track: GpxExportTrack) {
        if (track.route.isEmpty()) throw GpxExportException(GpxExportFailure.NO_POINTS)
        if (track.route.size == 1) throw GpxExportException(GpxExportFailure.TOO_SHORT)
        // The importer counts `<trkpt>` and `<wpt>` together; a file past its limit could not be read back.
        val elements = track.route.size.toLong() + track.places.size + track.photographs.size
        if (elements > GpxImportLimits.MAX_POINT_COUNT) throw GpxExportException(GpxExportFailure.TOO_LARGE)

        for (point in track.route) {
            requirePosition(point.latitude, point.longitude)
            point.timestampSeconds?.let { if (!it.isFinite()) invalid() }
        }
        for (place in track.places) {
            requirePosition(place.latitude, place.longitude)
            // A half-described element is not provenance, and none is invented for it.
            if ((place.osmElementType == null) != (place.osmElementId == null)) invalid()
        }
        for (photo in track.photographs) {
            requirePosition(photo.latitude, photo.longitude)
            if (!photo.capturedAtSeconds.isFinite()) invalid()
        }
        // Last, so a malformed hike is still reported as INVALID_DATA. Refuses only a hike whose smallest
        // possible document is already past the file limit; the exact check on the real bytes still follows.
        GpxExportSizeBound.check(track)
    }

    private fun requirePosition(latitude: Double, longitude: Double) {
        if (!latitude.isFinite() || latitude !in -90.0..90.0) invalid()
        if (!longitude.isFinite() || longitude !in -180.0..180.0) invalid()
    }

    private fun invalid(): Nothing = throw GpxExportException(GpxExportFailure.INVALID_DATA)
}
