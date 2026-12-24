package app.openhikes.core.rust

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.rust.ffi.CoreException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Host-JVM unit tests for [GeoEngine], [RustGeoEngine], and [GeoRepository].
 *
 * Verifies domain interfaces, coordinate validation, mathematical bounds, and repository state updates
 * when running in host-JVM unit test environments where native JNI/UniFFI libraries fall back to pure Kotlin.
 */
class RustGeoEngineTest {

    private val engine: GeoEngine = RustGeoEngine()

    @Test
    fun testDistanceCalculationAtEquator() {
        val c1 = GeoCoordinate(0.0, 0.0)
        val c2 = GeoCoordinate(0.0, 1.0)

        val dist = engine.calculateDistance(c1, c2)
        // 1 degree longitude at equator is ~ 111,195 to 111,319 meters
        assertThat(dist).isGreaterThan(111000.0)
        assertThat(dist).isLessThan(112000.0)
    }

    @Test
    fun testPathLengthCalculation() {
        val p1 = GeoCoordinate(0.0, 0.0)
        val p2 = GeoCoordinate(0.0, 1.0)
        val p3 = GeoCoordinate(0.0, 2.0)

        val length = engine.pathLength(listOf(p1, p2, p3))
        val leg1 = engine.calculateDistance(p1, p2)
        val leg2 = engine.calculateDistance(p2, p3)

        assertThat(length).isWithin(1.0).of(leg1 + leg2)
    }

    @Test
    fun testCoordinateValidationSucceedsForValidCoordinates() {
        val valid = listOf(
            GeoCoordinate(47.5858, 12.9892),
            GeoCoordinate(0.0, 0.0),
            GeoCoordinate(-90.0, 180.0),
            GeoCoordinate(90.0, -180.0)
        )
        // Should not throw
        engine.validateCoordinates(valid)
        engine.validateCoordinates(emptyList())
    }

    @Test
    fun testMercatorProjection() {
        val c = GeoCoordinate(0.0, 0.0)
        val (x, y) = engine.projectToMercator(c)

        assertThat(x).isWithin(1e-3).of(0.0)
        assertThat(y).isWithin(1e-3).of(0.0)
    }

    @Test
    fun testPolylineSimplificationPreservesEndpoints() {
        val p1 = GeoCoordinate(47.0, 11.0)
        val p2 = GeoCoordinate(47.0001, 11.0001)
        val p3 = GeoCoordinate(47.1, 11.1)

        val simplified = engine.simplifyCoordinates(listOf(p1, p2, p3), epsilonMeters = 50.0)
        assertThat(simplified.size).isAtMost(3)
        assertThat(simplified.first()).isEqualTo(p1)
        assertThat(simplified.last()).isEqualTo(p3)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testGeoRepositoryUpdatesApplicationState() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val repository = GeoRepository(engine, testDispatcher)

        assertThat(repository.lastCalculatedDistance.value).isNull()

        val from = GeoCoordinate(47.5858, 12.9892)
        val to = GeoCoordinate(47.5458, 12.9692)

        val result = repository.calculateDistance(from, to)

        assertThat(result.isSuccess).isTrue()
        val dist = result.getOrThrow()
        assertThat(dist).isGreaterThan(4000.0)
        assertThat(dist).isLessThan(6000.0)
        assertThat(repository.lastCalculatedDistance.value).isEqualTo(dist)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testGeoRepositoryLegDistanceMatchesEngineWithoutPublishingReferenceState() = runTest {
        val repository = GeoRepository(engine, StandardTestDispatcher(testScheduler))
        val from = GeoCoordinate(47.5858, 12.9892)
        val to = GeoCoordinate(47.5458, 12.9692)

        val result = repository.calculateLegDistance(from, to)

        assertThat(result.getOrThrow()).isEqualTo(engine.calculateDistance(from, to))
        assertThat(repository.lastCalculatedDistance.value).isNull()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testGeoRepositoryPathLengthAndValidation() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val repository = GeoRepository(engine, testDispatcher)

        val coords = listOf(
            GeoCoordinate(47.0, 11.0),
            GeoCoordinate(47.1, 11.1)
        )

        val pathResult = repository.calculatePathLength(coords)
        assertThat(pathResult.isSuccess).isTrue()
        assertThat(pathResult.getOrThrow()).isGreaterThan(0.0)

        val valResult = repository.validateCoordinates(coords)
        assertThat(valResult.isSuccess).isTrue()
    }
}
