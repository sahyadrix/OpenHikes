package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class GpxValidatorTest {

    private fun failureOf(gpx: ImportedGpx) =
        assertThrows(GpxImportException::class.java) { GpxValidator.validate(gpx) }.failure

    @Test
    fun noTracksIsNoUsablePoints() {
        assertThat(failureOf(ImportedGpx(emptyList(), 0))).isEqualTo(GpxImportFailure.NO_USABLE_POINTS)
    }

    @Test
    fun onlyOnePointIsTooShort() {
        assertThat(failureOf(ImportedGpx(listOf(track(points = 1)), 0))).isEqualTo(GpxImportFailure.TOO_SHORT)
    }

    @Test
    fun aOnePointTrackIsDroppedButItsSiblingsStay() {
        val kept = track(name = "keep", points = 4)
        val result = GpxValidator.validate(ImportedGpx(listOf(track(name = "drop", points = 1), kept), 2))
        assertThat(result.tracks).containsExactly(kept)
        assertThat(result.unplacedWaypoints).isEqualTo(2)
    }

    @Test
    fun moreThanFiftyTracksIsTooLarge() {
        val tracks = List(GpxImportLimits.MAX_TRACK_COUNT + 1) { track() }
        assertThat(failureOf(ImportedGpx(tracks, 0))).isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun fiftyTracksAreAccepted() {
        val tracks = List(GpxImportLimits.MAX_TRACK_COUNT) { track(name = "t$it") }
        assertThat(GpxValidator.validate(ImportedGpx(tracks, 0)).tracks).hasSize(50)
    }

    @Test
    fun outOfRangeOrNonFiniteCoordinatesAreInvalidData() {
        val badLat = track().copy(route = listOf(point(91.0, 0.0), point(1.0, 1.0)))
        val badLon = track().copy(route = listOf(point(0.0, 181.0), point(1.0, 1.0)))
        val nan = track().copy(route = listOf(point(Double.NaN, 0.0), point(1.0, 1.0)))
        for (bad in listOf(badLat, badLon, nan)) {
            assertThat(failureOf(ImportedGpx(listOf(bad), 0))).isEqualTo(GpxImportFailure.INVALID_DATA)
        }
    }

    @Test
    fun nonFiniteElevationTimeOrDistanceIsInvalidData() {
        val badEle = track().copy(route = listOf(point(1.0, 1.0, ele = Double.POSITIVE_INFINITY), point(2.0, 2.0)))
        val badTime = track().copy(route = listOf(point(1.0, 1.0, time = Double.NaN), point(2.0, 2.0)))
        val badDistance = track(distance = -1.0)
        val badDuration = track(duration = Double.NaN)
        for (bad in listOf(badEle, badTime, badDistance, badDuration)) {
            assertThat(failureOf(ImportedGpx(listOf(bad), 0))).isEqualTo(GpxImportFailure.INVALID_DATA)
        }
    }

    @Test
    fun aPlaceOffTheGlobeIsInvalidData() {
        val place = ImportedPlace(95.0, 0.0, "x", null, "")
        assertThat(failureOf(ImportedGpx(listOf(track(places = listOf(place))), 0)))
            .isEqualTo(GpxImportFailure.INVALID_DATA)
    }

    @Test
    fun missingElevationAndTimeAreNotAnError() {
        val result = GpxValidator.validate(ImportedGpx(listOf(track()), 0))
        assertThat(result.tracks.single().route.all { it.timestampSeconds == null }).isTrue()
    }
}
