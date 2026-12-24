package app.openhikes.core.rust

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.model.Mercator
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.GpxExport
import app.openhikes.core.rust.ffi.TrackPoint
import app.openhikes.core.rust.ffi.coreVersion
import app.openhikes.core.rust.ffi.decimate
import app.openhikes.core.rust.ffi.decimateKeeping
import app.openhikes.core.rust.ffi.despikeElevations
import app.openhikes.core.rust.ffi.legDistances
import app.openhikes.core.rust.ffi.parseGpx
import app.openhikes.core.rust.ffi.pathLength
import app.openhikes.core.rust.ffi.projectMercator
import app.openhikes.core.rust.ffi.routeStatistics
import app.openhikes.core.rust.ffi.simplifyRdp
import app.openhikes.core.rust.ffi.summarizeElevation
import app.openhikes.core.rust.ffi.validateCoordinates
import app.openhikes.core.rust.ffi.writeGpx
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the real `libopenhikes_ffi.so` of the device ABI through the generated UniFFI/JNA bindings:
 * library load, plain functions, GPX, error propagation, coordinate validation, simplification and
 * elevation. Objects (profile, tracker, graph) are in [RustCoreObjectsInstrumentedTest].
 */
@RunWith(AndroidJUnit4::class)
class RustCoreFunctionsInstrumentedTest {

    private val assets get() = InstrumentationRegistry.getInstrumentation().context.assets

    private fun fixture(path: String): ByteArray = assets.open(path).use { it.readBytes() }

    private fun point(lat: Double, lon: Double, elevation: Double? = null, timestamp: Double? = null) = TrackPoint(
        lat = lat, lon = lon, elevation = elevation, timestamp = timestamp,
        inferred = false, paused = false, nonPedestrian = false,
    )

    private fun flat(vararg pairs: Pair<Double, Double>): List<Double> = pairs.flatMap { listOf(it.first, it.second) }

    // region load and initialisation

    @Test
    fun nativeLibraryLoadsAndUniffiInitialises() {
        // First call loads libopenhikes_ffi.so, libjnidispatch.so and runs UniFFI's contract/checksum check.
        assertThat(coreVersion()).isNotEmpty()
        assertThat(coreVersion()).matches("\\d+\\.\\d+\\.\\d+.*")
    }

    @Test
    fun theBridgeUsesTheNativeLibraryOnADevice() {
        assertThat(OpenHikesCoreBridge.isUsingNative).isTrue()
    }

    // endregion

    // region distance

    @Test
    fun distanceOfOneDegreeAtTheEquator() {
        val metres = legDistances(flat(0.0 to 0.0, 0.0 to 1.0)).single()
        assertThat(metres).isWithin(1.0).of(111_195.0)
        assertThat(pathLength(flat(0.0 to 0.0, 0.0 to 1.0, 0.0 to 2.0))).isWithin(1.0).of(2 * 111_195.0)
    }

    @Test
    fun bridgeAgreesWithThePureKotlinImplementation() {
        val a = GeoCoordinate(47.6, 12.8)
        val b = GeoCoordinate(47.7, 12.95)
        assertThat(OpenHikesCoreBridge.calculateDistance(a, b)).isWithin(0.01).of(Geodesy.distanceMeters(a, b))

        val (x, y) = OpenHikesCoreBridge.projectToMercator(b)
        assertThat(x).isWithin(1e-3).of(Mercator.toMercatorX(b.longitude))
        assertThat(y).isWithin(1e-3).of(Mercator.toMercatorY(b.latitude))

        val line = (0..40).map { GeoCoordinate(47.0 + it * 0.0005, 11.0 + it * 0.0003 + (if (it % 2 == 0) 0.00001 else 0.0)) }
        val simplified = OpenHikesCoreBridge.simplifyCoordinates(line, 5.0)
        assertThat(simplified.first()).isEqualTo(line.first())
        assertThat(simplified.last()).isEqualTo(line.last())
        assertThat(simplified.size).isLessThan(line.size)
    }

    @Test
    fun projectMercatorGivesUnitSquareCoordinates() {
        val (x, y) = projectMercator(flat(0.0 to 0.0))
        assertThat(x).isWithin(1e-12).of(0.5)
        assertThat(y).isWithin(1e-12).of(0.5)
    }

    // endregion

    // region GPX

    @Test
    fun gpxParseOfARealTrack() {
        val contents = parseGpx(fixture("real/ThumseeLoopFast.gpx"), NOW, 0, "Photograph")
        val track = contents.tracks.single()
        assertThat(track.route).hasSize(330)
        assertThat(track.distanceMeters).isWithin(0.01).of(9347.7556)
        assertThat(track.route.first().timestamp).isNotNull()
    }

    @Test
    fun gpxSerializeAndParseRoundTrip() {
        val track = parseGpx(fixture("real/KoenigsseeRinnkendlsteig.gpx"), NOW, 0, "Photograph").tracks.single()
        assertThat(track.route).hasSize(507)
        val xml = writeGpx(
            GpxExport(
                name = "Round trip", description = null, author = null, keywords = null,
                date = 1.7e9, route = track.route, photographs = emptyList(), places = emptyList(),
            ),
            "Photograph",
        )
        assertThat(xml).contains("<gpx")
        val again = parseGpx(xml.toByteArray(Charsets.UTF_8), NOW, 0, "Photograph").tracks.single()
        assertThat(again.route).hasSize(507)
        assertThat(again.distanceMeters).isWithin(0.5).of(track.distanceMeters)
    }

    @Test
    fun everyBundledFixtureParsesOrFailsWithATypedError() {
        for (dir in listOf("real", "synthetic", "hostile")) {
            for (name in assets.list(dir).orEmpty()) {
                val bytes = fixture("$dir/$name")
                try {
                    val contents = parseGpx(bytes, NOW, 0, "Photograph")
                    for (track in contents.tracks) {
                        assertThat(track.distanceMeters.isFinite()).isTrue()
                        for (p in track.route) {
                            assertThat(p.lat in -90.0..90.0 && p.lon in -180.0..180.0).isTrue()
                        }
                    }
                } catch (_: CoreException) {
                    // a typed refusal is the other allowed outcome
                }
            }
        }
    }

    // endregion

    // region errors

    @Test
    fun errorsCrossTheBoundaryAsTypedExceptions() {
        assertThrows(CoreException.LengthMismatch::class.java) { legDistances(listOf(1.0, 2.0, 3.0)) }
        assertThrows(CoreException.LengthMismatch::class.java) { pathLength(listOf(1.0)) }
        assertThrows(CoreException.GpxUnreadable::class.java) { parseGpx(ByteArray(0), NOW, 0, "Photograph") }
        assertThrows(CoreException.GpxUnreadable::class.java) {
            parseGpx("this is a photograph, not a track".toByteArray(), NOW, 0, "Photograph")
        }
        assertThrows(CoreException.GpxNoUsablePoints::class.java) {
            parseGpx("<html><body><p>Not a hike</p></body></html>".toByteArray(), NOW, 0, "Photograph")
        }
        assertThrows(CoreException.InvalidParameter::class.java) { simplifyRdp(flat(0.0 to 0.0, 1.0 to 1.0, 2.0 to 2.0), Double.NaN) }
    }

    @Test
    fun hostileFilesNeverCrashTheProcess() {
        for (name in listOf("billion_laughs", "external_entity", "deep_nesting_5000", "attribute_flood", "huge_attribute")) {
            val bytes = fixture("hostile/$name.gpx")
            try {
                parseGpx(bytes, NOW, 0, "Photograph")
            } catch (_: CoreException) {
                // refused: fine
            }
        }
    }

    @Test
    fun anUnwritableTrackIsATypedError() {
        val bad = GpxExport(
            name = "x", description = null, author = null, keywords = null, date = 0.0,
            route = listOf(point(Double.NaN, 0.0), point(1.0, 1.0)), photographs = emptyList(), places = emptyList(),
        )
        assertThrows(CoreException::class.java) { writeGpx(bad, "Photograph") }
    }

    // endregion

    // region coordinate validation

    @Test
    fun coordinateValidation() {
        validateCoordinates(flat(47.0 to 11.0, -90.0 to 180.0, 90.0 to -180.0))
        validateCoordinates(emptyList())
        assertThrows(CoreException.InvalidParameter::class.java) { validateCoordinates(flat(91.0 to 0.0)) }
        assertThrows(CoreException.InvalidParameter::class.java) { validateCoordinates(flat(0.0 to 181.0)) }
        assertThrows(CoreException.InvalidParameter::class.java) { validateCoordinates(flat(Double.NaN to 0.0)) }
        assertThrows(CoreException.InvalidParameter::class.java) { validateCoordinates(flat(0.0 to Double.POSITIVE_INFINITY)) }
        assertThrows(CoreException.LengthMismatch::class.java) { validateCoordinates(listOf(1.0, 2.0, 3.0)) }
    }

    // endregion

    // region simplification

    @Test
    fun simplificationKeepsTheEndsAndReportsIndices() {
        val line = flat(47.0 to 11.0, 47.0005 to 11.0005, 47.001 to 11.001, 47.001 to 11.002)
        val kept = simplifyRdp(line, 1.0)
        assertThat(kept.first()).isEqualTo(0u)
        assertThat(kept.last()).isEqualTo(3u)
        assertThat(simplifyRdp(emptyList(), 1.0)).isEmpty()
        assertThat(simplifyRdp(flat(47.0 to 11.0), 1.0)).containsExactly(0u)
    }

    @Test
    fun decimationIsBounded() {
        assertThat(decimate(10u, 4)).hasSize(4)
        assertThat(decimate(0u, 4)).isEmpty()
        assertThat(decimate(1u, 4)).containsExactly(0u)
        assertThat(decimate(1_000_000u, 10)).hasSize(10)
        assertThrows(CoreException.InputTooLarge::class.java) { decimate(UInt.MAX_VALUE, 4) }
        assertThrows(CoreException.InputTooLarge::class.java) { decimateKeeping(UInt.MAX_VALUE, 4, emptyList()) }
        val keeping = decimateKeeping(100u, 5, listOf(50u))
        assertThat(keeping).contains(50u)
        assertThat(keeping.size).isAtMost(5)
    }

    // endregion

    // region elevation

    @Test
    fun elevationSummaryAndStatistics() {
        val route = (0..4).map { point(47.0 + it * 0.001, 11.0, 1000.0 + 10.0 * it, 1.7e9 + 60.0 * it) }
        val summary = summarizeElevation(route)
        assertThat(summary.lowMeters).isEqualTo(1000.0)
        assertThat(summary.highMeters).isEqualTo(1040.0)
        assertThat(summary.gainMeters).isEqualTo(40.0)
        assertThat(summary.lossMeters).isEqualTo(0.0)

        val stats = routeStatistics(route)
        assertThat(stats.pointCount).isEqualTo(5u)
        assertThat(stats.duration).isEqualTo(240.0)
        assertThat(summarizeElevation(emptyList()).gainMeters).isNull()
    }

    @Test
    fun despikeKeepsTheRouteLengthAndEmptiesSpikes() {
        val route = listOf(
            point(47.000, 11.0, 1000.0), point(47.001, 11.0, 1001.0), point(47.002, 11.0, 9000.0),
            point(47.003, 11.0, 1002.0), point(47.004, 11.0, 1003.0),
        )
        val cleaned = despikeElevations(route)
        assertThat(cleaned).hasSize(route.size)
        assertThat(cleaned.map { it.lat }).isEqualTo(route.map { it.lat })
    }

    // endregion

    private companion object {
        const val NOW = 1.8e9
    }
}
