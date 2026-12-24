package app.openhikes.core.rust

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.model.Mercator
import app.openhikes.core.rust.ffi.CoreException
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android instrumentation test exercising [RustGeoEngine] and [GeoRepository] on device
 * against the real compiled `libopenhikes_ffi.so` binary through UniFFI bindings.
 */
@RunWith(AndroidJUnit4::class)
class RustGeoEngineInstrumentedTest {

    private val engine: GeoEngine = RustGeoEngine()
    private val repository = GeoRepository(engine)

    @Test
    fun nativeLibraryLoadsAndReportsVersion() {
        assertThat(engine.isNativeAvailable).isTrue()
        assertThat(engine.coreVersion()).matches("\\d+\\.\\d+\\.\\d+.*")
    }

    @Test
    fun calculateDistanceMatchesRustNativeAccuracy() {
        val a = GeoCoordinate(47.5858, 12.9892)
        val b = GeoCoordinate(47.5458, 12.9692)

        val rustDist = engine.calculateDistance(a, b)
        val kotlinDist = Geodesy.distanceMeters(a, b)

        assertThat(rustDist).isWithin(0.01).of(kotlinDist)
        assertThat(rustDist).isWithin(1.0).of(4694.11)
    }

    @Test
    fun pathLengthMatchesLegSum() {
        val p1 = GeoCoordinate(0.0, 0.0)
        val p2 = GeoCoordinate(0.0, 1.0)
        val p3 = GeoCoordinate(0.0, 2.0)

        val totalLength = engine.pathLength(listOf(p1, p2, p3))
        assertThat(totalLength).isWithin(2.0).of(2 * 111_195.0)
    }

    @Test
    fun coordinateValidationEnforcesGeographicBounds() {
        val valid = listOf(
            GeoCoordinate(47.0, 11.0),
            GeoCoordinate(-90.0, 180.0),
            GeoCoordinate(90.0, -180.0)
        )
        engine.validateCoordinates(valid)
        engine.validateCoordinates(emptyList())

        // FFI layer rejects raw invalid lists with typed CoreException
        assertThrows(CoreException.InvalidParameter::class.java) {
            app.openhikes.core.rust.ffi.validateCoordinates(listOf(91.0, 0.0))
        }
        assertThrows(CoreException.LengthMismatch::class.java) {
            app.openhikes.core.rust.ffi.validateCoordinates(listOf(47.0, 11.0, 48.0))
        }
    }

    @Test
    fun projectToMercatorMatchesFormula() {
        val coord = GeoCoordinate(47.7, 12.95)
        val (rustX, rustY) = engine.projectToMercator(coord)

        assertThat(rustX).isWithin(1e-3).of(Mercator.toMercatorX(coord.longitude))
        assertThat(rustY).isWithin(1e-3).of(Mercator.toMercatorY(coord.latitude))
    }

    @Test
    fun simplifyCoordinatesReducesPolylineDensity() {
        val line = (0..40).map {
            GeoCoordinate(47.0 + it * 0.0005, 11.0 + it * 0.0003 + (if (it % 2 == 0) 0.00001 else 0.0))
        }
        val simplified = engine.simplifyCoordinates(line, 5.0)

        assertThat(simplified.first()).isEqualTo(line.first())
        assertThat(simplified.last()).isEqualTo(line.last())
        assertThat(simplified.size).isLessThan(line.size)
    }

    @Test
    fun geoRepositoryCalculatesDistanceAndUpdatesState() {
        runBlocking {
            val start = GeoCoordinate(47.5858, 12.9892)
            val dest = GeoCoordinate(47.5458, 12.9692)

            val result = repository.calculateDistance(start, dest)
            assertThat(result.isSuccess).isTrue()

            val distance = result.getOrThrow()
            assertThat(distance).isGreaterThan(4600.0)
            assertThat(distance).isLessThan(4800.0)

            assertThat(repository.lastCalculatedDistance.value).isEqualTo(distance)
        }
    }
}
