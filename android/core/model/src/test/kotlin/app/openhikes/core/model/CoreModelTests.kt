package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class GeodesyTest {

    @Test
    fun testHaversineDistanceBetweenSanFranciscoAndOakland() {
        // SF: 37.7749° N, 122.4194° W
        val sf = GeoCoordinate(37.7749, -122.4194)
        // Oakland: 37.8044° N, 122.2712° W
        val oakland = GeoCoordinate(37.8044, -122.2712)

        val distance = Geodesy.distanceMeters(sf, oakland)
        // Expected distance ~13.5 km (13500 m)
        assertThat(distance).isGreaterThan(13000.0)
        assertThat(distance).isLessThan(14000.0)
    }

    @Test
    fun testBearingCalculation() {
        val origin = GeoCoordinate(0.0, 0.0)
        val north = GeoCoordinate(1.0, 0.0)
        val east = GeoCoordinate(0.0, 1.0)

        assertThat(Geodesy.bearingDegrees(origin, north)).isWithin(0.01).of(0.0)
        assertThat(Geodesy.bearingDegrees(origin, east)).isWithin(0.01).of(90.0)
    }
}

class MercatorTest {

    @Test
    fun testMercatorProjectionEquator() {
        val x = Mercator.toMercatorX(0.0)
        val y = Mercator.toMercatorY(0.0)

        assertThat(x).isWithin(0.001).of(0.0)
        assertThat(y).isWithin(0.001).of(0.0)
    }

    @Test
    fun testMercatorRoundtrip() {
        val origLat = 45.0
        val origLon = 10.0

        val x = Mercator.toMercatorX(origLon)
        val y = Mercator.toMercatorY(origLat)

        val roundtripLon = Mercator.toLongitude(x)
        val roundtripLat = Mercator.toLatitude(y)

        assertThat(roundtripLon).isWithin(0.0001).of(origLon)
        assertThat(roundtripLat).isWithin(0.0001).of(origLat)
    }
}

class RouteProfileTest {

    @Test
    fun testEmptyProfile() {
        val profile = RouteProfile.fromCoordinates(emptyList())
        assertThat(profile.totalDistanceMeters).isEqualTo(0.0)
        assertThat(profile.elevationGainMeters).isEqualTo(0.0)
    }

    @Test
    fun testElevationGainWithDeadband() {
        val c1 = RouteCoordinate(0.0, 0.0, altitudeMeters = 100.0, timestampSeconds = 1000.0)
        // Small fluctuation (< 2.5m deadband)
        val c2 = RouteCoordinate(0.001, 0.001, altitudeMeters = 101.0, timestampSeconds = 1010.0)
        // Significant climb (+10m)
        val c3 = RouteCoordinate(0.002, 0.002, altitudeMeters = 110.0, timestampSeconds = 1020.0)

        val profile = RouteProfile.fromCoordinates(listOf(c1, c2, c3))
        assertThat(profile.elevationGainMeters).isEqualTo(10.0)
        assertThat(profile.durationSeconds).isEqualTo(20.0)
    }
}

class AutoPauseWatchTest {

    @Test
    fun testTransitionToPausedWhenSpeedBelowThreshold() {
        val autoPause = AutoPauseWatch(speedThresholdMps = 0.5f, stationaryWindowSeconds = 10.0)

        val fix1 = RouteCoordinate(0.0, 0.0, speedMps = 0.2f, timestampSeconds = 1000.0)
        val changed1 = autoPause.evaluate(fix1)
        assertThat(changed1).isFalse()
        assertThat(autoPause.state).isEqualTo(AutoPauseWatch.State.RECORDING)

        // 12 seconds later still stationary
        val fix2 = RouteCoordinate(0.0, 0.0, speedMps = 0.1f, timestampSeconds = 1012.0)
        val changed2 = autoPause.evaluate(fix2)
        assertThat(changed2).isTrue()
        assertThat(autoPause.state).isEqualTo(AutoPauseWatch.State.PAUSED)
    }
}

class HikeFormattersTest {

    @Test
    fun testDistanceFormattingMetricAndImperial() {
        assertThat(HikeFormatters.formatDistance(500.0, imperial = false)).isEqualTo("500 m")
        assertThat(HikeFormatters.formatDistance(2500.0, imperial = false)).isEqualTo("2.5 km")
    }

    @Test
    fun testDurationFormatting() {
        assertThat(HikeFormatters.formatDuration(45.0)).isEqualTo("0:45")
        assertThat(HikeFormatters.formatDuration(125.0)).isEqualTo("2:05")
        assertThat(HikeFormatters.formatDuration(3665.0)).isEqualTo("1h 01m")
    }
}
