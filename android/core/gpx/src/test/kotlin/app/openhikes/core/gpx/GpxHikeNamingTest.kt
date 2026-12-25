package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpxHikeNamingTest {

    @Test
    fun theTracksOwnNameWins() {
        assertThat(GpxHikeNaming.name("Thumsee Loop", "file.gpx", 1, 1)).isEqualTo("Thumsee Loop")
    }

    @Test
    fun anUnnamedTrackTakesTheFileNameWithoutItsExtension() {
        assertThat(GpxHikeNaming.name(null, "Morning Walk.gpx", 1, 1)).isEqualTo("Morning Walk")
        assertThat(GpxHikeNaming.name("   ", "Morning Walk.gpx", 1, 1)).isEqualTo("Morning Walk")
    }

    @Test
    fun unnamedTracksOfAMultiTrackFileAreNumbered() {
        assertThat(GpxHikeNaming.name(null, "trip.gpx", 2, 3)).isEqualTo("trip, Track 2")
    }

    @Test
    fun aNamedTrackOfAMultiTrackFileKeepsItsName() {
        assertThat(GpxHikeNaming.name("Day 2", "trip.gpx", 2, 3)).isEqualTo("Day 2")
    }

    @Test
    fun noNameAnywhereFallsBack() {
        assertThat(GpxHikeNaming.name(null, null, 1, 1)).isEqualTo(GpxHikeNaming.FALLBACK_NAME)
        assertThat(GpxHikeNaming.name(null, ".gpx", 1, 1)).isNotEmpty()
    }

    @Test
    fun aDirectoryPrefixInTheDisplayNameIsDropped() {
        assertThat(GpxHikeNaming.name(null, "a/b/walk.gpx", 1, 1)).isEqualTo("walk")
    }

    @Test
    fun titlesAreBoundedTo128Characters() {
        val long = "x".repeat(500)
        assertThat(GpxHikeNaming.name(long, null, 1, 1)).hasLength(128)
        assertThat(GpxHikeNaming.name(null, "$long.gpx", 1, 1).length).isAtMost(128)
    }

    @Test
    fun theBoundNeverSplitsAGraphemeCluster() {
        // Each flag is two code points (4 UTF-16 chars, 8 UTF-8 bytes) and one character to a person.
        // The 512-byte bound is reached after 64 flags, and the cut falls between flags, never inside one.
        val flags = "\uD83C\uDDE9\uD83C\uDDEA".repeat(200)
        val bounded = GpxHikeNaming.name(flags, null, 1, 1)
        assertThat(bounded.length).isEqualTo(64 * 4)
        assertThat(bounded).isEqualTo("\uD83C\uDDE9\uD83C\uDDEA".repeat(64))
    }

    @Test
    fun theDraftKeepsWhatTheFileSaidAndInventsNothing() {
        val t = track(name = "n", startTime = null, duration = null, distance = 2500.0)
        val draft = GpxHikeNaming.draft("id-1", t, "n", importedAtMs = 42L)
        assertThat(draft.createdAtMs).isEqualTo(42L)
        assertThat(draft.durationSeconds).isEqualTo(0.0)
        assertThat(draft.description).isEqualTo("desc")
        assertThat(draft.author).isEqualTo("me")
        assertThat(draft.keywords).isEqualTo("a, b")
        assertThat(draft.distanceMeters).isEqualTo(2500.0)
        assertThat(draft.summary).isEqualTo("2.5 km")
    }

    @Test
    fun theDraftDateIsTheTracksOwnStart() {
        val t = track(startTime = 1_700_000_000.5, duration = 60.0)
        val draft = GpxHikeNaming.draft("id", t, "n", importedAtMs = 1L)
        assertThat(draft.createdAtMs).isEqualTo(1_700_000_000_500L)
        assertThat(draft.durationSeconds).isEqualTo(60.0)
    }
}
