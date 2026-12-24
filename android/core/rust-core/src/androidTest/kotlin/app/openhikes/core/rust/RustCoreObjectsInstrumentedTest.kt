package app.openhikes.core.rust

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.Fix
import app.openhikes.core.rust.ffi.GapDistance
import app.openhikes.core.rust.ffi.RouteProfileHandle
import app.openhikes.core.rust.ffi.TrackPoint
import app.openhikes.core.rust.ffi.TrailEdge
import app.openhikes.core.rust.ffi.TrailGraphIndex
import app.openhikes.core.rust.ffi.TrailNode
import app.openhikes.core.rust.ffi.TrailPoint
import app.openhikes.core.rust.ffi.WatchTrackerHandle
import app.openhikes.core.rust.ffi.legDistances
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * The three exported objects on a device: lifecycle, route profile, watch tracker, trail graph,
 * map matching (which routes through the graph), and their error paths.
 */
@RunWith(AndroidJUnit4::class)
class RustCoreObjectsInstrumentedTest {

    private fun flat(vararg pairs: Pair<Double, Double>): List<Double> = pairs.flatMap { listOf(it.first, it.second) }

    /** Five points 111 m apart walking north, climbing 10 m each. */
    private fun climb(): List<TrackPoint> = (0..4).map {
        TrackPoint(
            lat = 47.0 + 0.001 * it, lon = 11.0, elevation = 1000.0 + 10.0 * it, timestamp = 1.7e9 + 60.0 * it,
            inferred = false, paused = false, nonPedestrian = false,
        )
    }

    private fun trail(): List<TrailPoint> = climb().map { TrailPoint(lat = it.lat, lon = it.lon, elevationMeters = it.elevation) }

    private fun fix(lat: Double, lon: Double, t: Double) = Fix(
        lat = lat, lon = lon, timestamp = t, horizontalAccuracy = 5.0,
        elevation = null, course = null, speed = null, flags = 0u,
    )

    private fun graph(): Pair<List<TrailNode>, List<TrailEdge>> {
        val nodes = listOf(
            TrailNode(id = 1, lat = 47.0, lon = 11.0),
            TrailNode(id = 2, lat = 47.0, lon = 11.0008),
            TrailNode(id = 3, lat = 47.0, lon = 11.0016),
            TrailNode(id = 4, lat = 47.0008, lon = 11.0008),
        )
        fun length(a: Int, b: Int) =
            legDistances(flat(nodes[a].lat to nodes[a].lon, nodes[b].lat to nodes[b].lon)).single()
        fun edge(way: Long, segment: Long, from: Int, to: Int, highway: String, name: String) = TrailEdge(
            wayId = way, segmentIndex = segment, fromNode = nodes[from].id, toNode = nodes[to].id,
            lengthMeters = length(from, to), name = name, hikingRouteName = null, sacScale = null,
            trailVisibility = null, access = null, surface = null, tracktype = null, highway = highway,
        )
        val edges = listOf(
            edge(100, 0, 0, 1, "path", "Row"),
            edge(100, 1, 1, 2, "path", "Row"),
            edge(200, 0, 1, 3, "footway", "Spur"),
            edge(300, 0, 0, 3, "residential", "Lane"),
        )
        return nodes to edges
    }

    // region lifecycle

    @Test
    fun objectsCanBeClosedOnceAndAreRefusedAfterwards() {
        val profile = RouteProfileHandle(climb())
        assertThat(profile.totalDistanceMeters()).isGreaterThan(400.0)
        profile.close()
        profile.close() // idempotent
        assertThrows(IllegalStateException::class.java) { profile.totalDistanceMeters() }

        val tracker = WatchTrackerHandle(trail(), emptyList(), 444.4)
        tracker.use { assertThat(it.isUsable()).isTrue() }
        assertThrows(IllegalStateException::class.java) { tracker.isUsable() }

        val (nodes, edges) = graph()
        val index = TrailGraphIndex(nodes, edges)
        index.destroy()
        assertThrows(IllegalStateException::class.java) { index.edgeCount() }
    }

    @Test
    fun manyObjectsCanBeCreatedClosedAndGarbageCollected() {
        repeat(300) { RouteProfileHandle(climb()).close() }
        repeat(300) { RouteProfileHandle(climb()) } // left to the cleaner
        System.gc()
        System.runFinalization()
        RouteProfileHandle(climb()).use { assertThat(it.totalDistanceMeters()).isGreaterThan(0.0) }
    }

    // endregion

    // region route profile

    @Test
    fun routeProfile() {
        RouteProfileHandle(climb()).use { profile ->
            val total = profile.totalDistanceMeters()
            assertThat(total).isWithin(1.0).of(444.4)
            val elevation = profile.elevation()
            assertThat(elevation.gainMeters).isEqualTo(40.0)
            assertThat(profile.samples()).isNotEmpty()
            assertThat(profile.samples().size).isAtMost(500)

            val at = profile.coordinatesAt(listOf(0.0, total / 2, total, Double.NaN))
            assertThat(at[0]!!.lat).isWithin(1e-9).of(47.0)
            assertThat(at[1]!!.lat).isWithin(1e-4).of(47.002)
            assertThat(at[3]).isNull()
            assertThat(profile.climbBetween(0.0, total)!!.gainMeters).isWithin(1e-6).of(40.0)

            val matches = profile.matchFixes(flat(47.001 to 11.0, 47.002 to 11.0, 47.002 to 11.00026), emptyList(), null)
            assertThat(matches).hasSize(3)
            assertThat(matches[0]!!.offRouteMeters).isLessThan(1.0)
            assertThat(matches[2]!!.offRouteMeters).isGreaterThan(10.0)
        }
    }

    @Test
    fun routeProfileErrorPaths() {
        RouteProfileHandle(climb()).use { profile ->
            assertThrows(CoreException.LengthMismatch::class.java) { profile.matchFixes(listOf(47.0, 11.0, 47.1), emptyList(), null) }
            assertThrows(CoreException.LengthMismatch::class.java) {
                profile.matchFixes(flat(47.0 to 11.0, 47.001 to 11.0), listOf(0.0), null)
            }
        }
        RouteProfileHandle(emptyList()).use { empty ->
            assertThat(empty.totalDistanceMeters()).isEqualTo(0.0)
            assertThat(empty.samples()).isEmpty()
            assertThat(empty.climbBetween(0.0, 10.0)).isNull()
        }
    }

    // endregion

    // region watch tracker

    @Test
    fun watchTrackerFollowsAHikerUpTheTrail() {
        WatchTrackerHandle(trail(), emptyList(), 444.4).use { tracker ->
            assertThat(tracker.isUsable()).isTrue()
            val positions = tracker.advanceBatch(flat(47.0005 to 11.0, 47.002 to 11.0, 47.0035 to 11.0), emptyList())
            assertThat(positions).hasSize(3)
            val (a, b, c) = positions.map { it!! }
            assertThat(a.isOnTrail && b.isOnTrail && c.isOnTrail).isTrue()
            assertThat(a.distanceAlongRouteMeters).isLessThan(b.distanceAlongRouteMeters)
            assertThat(b.distanceAlongRouteMeters).isLessThan(c.distanceAlongRouteMeters)
            assertThat(b.trailElevationMeters!!).isWithin(1.0).of(1020.0)
            tracker.forgetPosition()
            assertThat(tracker.advanceBatch(flat(47.0005 to 11.0), emptyList())).hasSize(1)
        }
    }

    @Test
    fun watchTrackerErrorPathsAndDegenerateTrail() {
        WatchTrackerHandle(trail(), listOf(2u), 444.4).use { tracker ->
            assertThrows(CoreException.LengthMismatch::class.java) { tracker.advanceBatch(listOf(47.0), emptyList()) }
            assertThrows(CoreException.LengthMismatch::class.java) {
                tracker.advanceBatch(flat(47.0 to 11.0, 47.1 to 11.0), listOf(null))
            }
        }
        WatchTrackerHandle(emptyList(), emptyList(), 0.0).use { assertThat(it.isUsable()).isFalse() }
    }

    // endregion

    // region trail graph and matching

    @Test
    fun graphIndexKeepsTrailsAndFindsTheNearestEdges() {
        val (nodes, edges) = graph()
        TrailGraphIndex(nodes, edges).use { index ->
            assertThat(index.edgeCount()).isEqualTo(3u) // the residential road is left out
            val near = index.nearestEdges(flat(47.00002 to 11.0004, 48.0 to 12.0), listOf(5.0, 5.0))
            assertThat(near).hasSize(2)
            assertThat(near[0]).isNotEmpty()
            assertThat(near[0].size).isAtMost(8)
            assertThat(near[0].first().offRouteMeters).isLessThan(5.0)
            assertThat(near[1]).isEmpty()
        }
    }

    @Test
    fun mapMatchingNamesTheTrailAndIsDeterministic() {
        val (nodes, edges) = graph()
        TrailGraphIndex(nodes, edges).use { index ->
            val fixes = (0..5).map { fix(47.00003, 11.0001 + 0.00009 * it, 1000.0 + 5.0 * it) }
            val result = index.matchRecording(fixes, emptyList())
            assertThat(result.legs).hasSize(5)
            assertThat(result.matchedTrailName).isEqualTo("Row")
            assertThat(result.currentTrail?.name).isEqualTo("Row")
            assertThat(result.points.first().timestamp).isEqualTo(1000.0)
            assertThat(result.points.last().timestamp).isEqualTo(1025.0)
            assertThat(index.matchRecording(fixes, emptyList())).isEqualTo(result)
        }
    }

    @Test
    fun aLongSilenceWithAPedometerGapIsInferred() {
        val (nodes, edges) = graph()
        TrailGraphIndex(nodes, edges).use { index ->
            val result = index.matchRecording(
                listOf(fix(47.0, 11.0, 0.0), fix(47.0, 11.0012, 600.0)),
                listOf(GapDistance(fixIndex = 1u, meters = 90.0)),
            )
            assertThat(result.legs.first().isInferred).isTrue()
            assertThat(result.legs.first().unobservedDuration).isEqualTo(600.0)
        }
    }

    @Test
    fun anEmptyGraphHandsTheFixesBack() {
        TrailGraphIndex(emptyList(), emptyList()).use { index ->
            assertThat(index.edgeCount()).isEqualTo(0u)
            val fixes = listOf(fix(47.0, 11.0, 0.0), fix(47.0, 11.001, 10.0))
            assertThat(index.matchRecording(fixes, emptyList()).points).isEqualTo(fixes)
        }
    }

    @Test
    fun graphAndMatchingErrorPaths() {
        val (nodes, edges) = graph()
        val nanNode = nodes.toMutableList().also { it[1] = it[1].copy(lat = Double.NaN) }
        assertThrows(CoreException.GraphNonFiniteNode::class.java) { TrailGraphIndex(nanNode, edges) }
        val negative = edges.toMutableList().also { it[2] = it[2].copy(lengthMeters = -1.0) }
        assertThrows(CoreException.GraphInvalidLength::class.java) { TrailGraphIndex(nodes, negative) }

        TrailGraphIndex(nodes, edges).use { index ->
            assertThrows(CoreException.LengthMismatch::class.java) { index.nearestEdges(listOf(47.0, 11.0, 47.0), listOf(5.0)) }
            assertThrows(CoreException.LengthMismatch::class.java) { index.nearestEdges(flat(47.0 to 11.0), emptyList()) }
            val withNan = listOf(fix(47.0, 11.0, 0.0), fix(Double.NaN, 11.0, 5.0), fix(47.0, 11.0002, 10.0))
            assertThrows(CoreException.InvalidParameter::class.java) { index.matchRecording(withNan, emptyList()) }
        }
    }

    // endregion

    // region concurrency

    @Test
    fun oneIndexServesManyThreads() {
        val (nodes, edges) = graph()
        TrailGraphIndex(nodes, edges).use { index ->
            val pool = Executors.newFixedThreadPool(4)
            try {
                val jobs = (0 until 4).map {
                    pool.submit(
                        Callable {
                            repeat(50) {
                                check(index.nearestEdges(flat(47.0 to 11.0004), listOf(5.0)).single().isNotEmpty())
                            }
                        },
                    )
                }
                jobs.forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    // endregion
}
