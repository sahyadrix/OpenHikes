package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class GpxExportValidatorTest {

    private fun failureOf(track: GpxExportTrack): GpxExportFailure =
        assertThrows(GpxExportException::class.java) { GpxExportValidator.validate(track) }.failure

    private fun place(lat: Double = 47.0, lon: Double = 11.0, type: String? = null, id: Long? = null) =
        ImportedPlace(lat, lon, "Hut", "Shelter", "", osmElementType = type, osmElementId = id)

    @Test
    fun aHikeOfTwoOrMorePointsIsAccepted() {
        GpxExportValidator.validate(exportTrack(points = 2))
        GpxExportValidator.validate(exportTrack(points = 50))
    }

    @Test
    fun anEmptyHikeIsRefusedAsNoPoints() {
        assertThat(failureOf(exportTrack(route = emptyList()))).isEqualTo(GpxExportFailure.NO_POINTS)
    }

    @Test
    fun aSinglePointHikeIsRefusedAsTooShort() {
        assertThat(failureOf(exportTrack(points = 1))).isEqualTo(GpxExportFailure.TOO_SHORT)
    }

    @Test
    fun missingElevationAndTimestampsAreValidAndNothingIsInventedForThem() {
        val route = List(3) { point(47.0 + it * 0.001, 11.0) }
        GpxExportValidator.validate(exportTrack(route = route))
        assertThat(route.all { it.altitudeMeters == null && it.timestampSeconds == null }).isTrue()
    }

    @Test
    fun aNonFiniteElevationIsNotRefusedBecauseTheWriterLeavesItOut() {
        GpxExportValidator.validate(exportTrack(route = listOf(point(47.0, 11.0, ele = Double.NaN), point(47.1, 11.0))))
    }

    @Test
    fun coordinatesThatAreNotFiniteOrOutOfRangeAreRefusedWholeNotRepaired() {
        val bad = listOf(
            point(Double.NaN, 11.0), point(47.0, Double.POSITIVE_INFINITY),
            point(90.0001, 11.0), point(-90.0001, 11.0), point(47.0, 180.0001), point(47.0, -181.0),
        )
        for (invalid in bad) {
            val route = listOf(point(47.0, 11.0), invalid, point(47.2, 11.0))
            assertThat(failureOf(exportTrack(route = route))).isEqualTo(GpxExportFailure.INVALID_DATA)
        }
    }

    @Test
    fun theLimitsOfTheRangeAreAccepted() {
        GpxExportValidator.validate(exportTrack(route = listOf(point(90.0, 180.0), point(-90.0, -180.0))))
    }

    @Test
    fun aNonFiniteTimestampIsRefused() {
        val route = listOf(point(47.0, 11.0, time = 1.0), point(47.1, 11.0, time = Double.NaN))
        assertThat(failureOf(exportTrack(route = route))).isEqualTo(GpxExportFailure.INVALID_DATA)
    }

    @Test
    fun anInvalidPlaceOrPhotographPositionIsRefused() {
        assertThat(failureOf(exportTrack(places = listOf(place(lat = 95.0))))).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(failureOf(exportTrack(photographs = listOf(ImportedPhotograph(47.0, Double.NaN, 1.0)))))
            .isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(failureOf(exportTrack(photographs = listOf(ImportedPhotograph(47.0, 11.0, Double.NaN)))))
            .isEqualTo(GpxExportFailure.INVALID_DATA)
    }

    @Test
    fun halfAnOsmElementIsRefusedNotCompleted() {
        assertThat(failureOf(exportTrack(places = listOf(place(type = "node"))))).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(failureOf(exportTrack(places = listOf(place(id = 5))))).isEqualTo(GpxExportFailure.INVALID_DATA)
        GpxExportValidator.validate(exportTrack(places = listOf(place(type = "node", id = 5), place())))
    }

    @Test
    fun aHikeThatWouldBePastTheImportersPointLimitIsTooLarge() {
        val route = List(GpxImportLimits.MAX_POINT_COUNT) { RouteCoordinate(47.0, 11.0) }
        GpxExportValidator.validate(exportTrack(route = route))
        assertThat(failureOf(exportTrack(route = route, places = listOf(place())))).isEqualTo(GpxExportFailure.TOO_LARGE)
    }
}
