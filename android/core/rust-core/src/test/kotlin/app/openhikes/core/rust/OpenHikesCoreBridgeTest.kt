package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class OpenHikesCoreBridgeTest {

    @Test
    fun testDistanceCalculation() {
        val c1 = GeoCoordinate(0.0, 0.0)
        val c2 = GeoCoordinate(0.0, 1.0)

        val dist = OpenHikesCoreBridge.calculateDistance(c1, c2)
        // 1 degree longitude at equator ~ 111.319 km
        assertThat(dist).isGreaterThan(111000.0)
        assertThat(dist).isLessThan(112000.0)
    }

    @Test
    fun testPolylineSimplification() {
        val p1 = GeoCoordinate(0.0, 0.0)
        val p2 = GeoCoordinate(0.0, 0.0001) // slight deviation
        val p3 = GeoCoordinate(0.0, 1.0)

        val simplified = OpenHikesCoreBridge.simplifyCoordinates(listOf(p1, p2, p3), epsilonMeters = 50.0)
        assertThat(simplified).hasSize(2)
        assertThat(simplified.first()).isEqualTo(p1)
        assertThat(simplified.last()).isEqualTo(p3)
    }
}
