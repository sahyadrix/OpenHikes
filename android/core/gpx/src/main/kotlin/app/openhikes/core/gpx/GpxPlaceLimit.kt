package app.openhikes.core.gpx

/**
 * How many `<wpt>` places one import keeps (Swift `GPXImport.maximumPlaces` and `placesKept(of:)`).
 *
 * A cap and not a refusal: the line is fine, only the places past the limit are left out. It is per
 * import and not per track, so a file of many tracks cannot write thousands. The file's first
 * [MAXIMUM_PLACES] places are kept, in the order the file lists them.
 */
object GpxPlaceLimit {
    const val MAXIMUM_PLACES = 200

    /**
     * How many of each track's places are kept: the file's first [MAXIMUM_PLACES] among all of the
     * tracks', by [ImportedTrack.placeOffsets]. A track's places are in file order, so what it keeps is
     * the start of its own list.
     */
    fun keptCounts(tracks: List<ImportedTrack>): List<Int> {
        // Only the first MAXIMUM_PLACES + 1 of each track can matter: the extra one is where the cut falls.
        val earliest = tracks.flatMap { it.placeOffsets.take(MAXIMUM_PLACES + 1) }
            .sorted()
            .take(MAXIMUM_PLACES + 1)
        if (earliest.size <= MAXIMUM_PLACES) return tracks.map { it.placeOffsets.size }
        // The first place past the cap: it, and every place after it in the file, is cut.
        val firstCut = earliest[MAXIMUM_PLACES]
        return tracks.map { track -> track.placeOffsets.takeWhile { it < firstCut }.size }
    }

    /** [tracks] with their places cut to [keptCounts], and how many places that cut left out. */
    fun apply(tracks: List<ImportedTrack>): Pair<List<ImportedTrack>, Int> {
        val kept = keptCounts(tracks)
        var cut = 0
        val limited = tracks.mapIndexed { index, track ->
            val keep = kept[index]
            cut += track.places.size - keep
            if (keep == track.places.size) {
                track
            } else {
                track.copy(places = track.places.take(keep), placeOffsets = track.placeOffsets.take(keep))
            }
        }
        return limited to cut
    }
}
