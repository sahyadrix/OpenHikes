package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

/** The 200-place cap of one import (Swift `GPXImport.maximumPlaces` / `placesKept(of:)`). */
class GpxPlaceLimitTest {

    private fun importerOf(gpx: ImportedGpx, store: FakeStore) = GpxImporter(
        parser = FakeParser { gpx },
        store = store,
        nowMs = { 1_000_000L },
        newId = { java.util.UUID.randomUUID().toString() },
    )

    @Test
    fun theLimitIsTwoHundred() {
        assertThat(GpxPlaceLimit.MAXIMUM_PLACES).isEqualTo(200)
    }

    @Test
    fun exactlyTheLimitIsKeptWhole() {
        val tracks = listOf(track(places = places(200)))
        assertThat(GpxPlaceLimit.keptCounts(tracks)).containsExactly(200)
        val (limited, cut) = GpxPlaceLimit.apply(tracks)
        assertThat(limited.single().places).hasSize(200)
        assertThat(cut).isEqualTo(0)
    }

    @Test
    fun oneTrackPastTheLimitKeepsTheFirstTwoHundredInFileOrder() {
        val (limited, cut) = GpxPlaceLimit.apply(listOf(track(places = places(250))))

        assertThat(limited.single().places.map { it.name }).containsExactlyElementsIn(List(200) { "Place $it" }).inOrder()
        assertThat(limited.single().placeOffsets).containsExactlyElementsIn(List(200) { it }).inOrder()
        assertThat(cut).isEqualTo(50)
    }

    @Test
    fun theLimitIsSpentPerImportAndNotPerTrackInTheOrderOfTheFile() {
        // The file has 300 places: the even offsets lie on track A, the odd ones on track B.
        val a = track(name = "A", places = places(150), placeOffsets = List(150) { it * 2 })
        val b = track(name = "B", places = places(150), placeOffsets = List(150) { it * 2 + 1 })

        val kept = GpxPlaceLimit.keptCounts(listOf(a, b))

        // The file's first 200 places are offsets 0..199: 100 of A's, 100 of B's.
        assertThat(kept).containsExactly(100, 100).inOrder()
        val (limited, cut) = GpxPlaceLimit.apply(listOf(a, b))
        assertThat(limited.sumOf { it.places.size }).isEqualTo(200)
        assertThat(cut).isEqualTo(100)
        assertThat(limited[0].placeOffsets.last()).isEqualTo(198)
        assertThat(limited[1].placeOffsets.last()).isEqualTo(199)
    }

    @Test
    fun aTrackWhosePlacesComeLaterInTheFileCanKeepNone() {
        val early = track(name = "Early", places = places(200), placeOffsets = List(200) { it })
        val late = track(name = "Late", places = places(10), placeOffsets = List(10) { 200 + it })

        assertThat(GpxPlaceLimit.keptCounts(listOf(early, late))).containsExactly(200, 0).inOrder()
    }

    @Test
    fun placesAreNeverCutWhileThereAreFewerThanTheLimit() {
        val tracks = listOf(track(places = places(3)), track(places = places(4), placeOffsets = listOf(3, 4, 5, 6)))
        assertThat(GpxPlaceLimit.keptCounts(tracks)).containsExactly(3, 4).inOrder()
    }

    @Test
    fun aTrackWithoutPlacesIsUntouched() {
        assertThat(GpxPlaceLimit.keptCounts(listOf(track(places = emptyList())))).containsExactly(0)
    }

    @Test
    fun placeOffsetsMustMatchThePlaces() {
        assertThrows(IllegalArgumentException::class.java) { track(places = places(2), placeOffsets = listOf(0)) }
    }

    @Test
    fun theImporterWritesAtMostTwoHundredPlacesAndReportsWhatItLeftOut() = runBlocking {
        val store = FakeStore()
        val gpx = ImportedGpx(listOf(track(places = places(230))), unplacedWaypoints = 0)

        val summary = importerOf(gpx, store).import(FakeSource())

        assertThat(store.written.single().places).hasSize(200)
        assertThat(summary.hikes.single().placeCount).isEqualTo(200)
        assertThat(summary.placesPastLimit).isEqualTo(30)
    }

    @Test
    fun theLineOfAHikeIsNotTouchedByThePlaceLimit() = runBlocking {
        val store = FakeStore()
        val gpx = ImportedGpx(listOf(track(points = 7, places = places(300))), unplacedWaypoints = 0)

        importerOf(gpx, store).import(FakeSource())

        assertThat(store.written.single().route).hasSize(7)
    }

    @Test
    fun anImportWithinTheLimitReportsNothingLeftOut() = runBlocking {
        val store = FakeStore()
        val summary = importerOf(ImportedGpx(listOf(track(places = places(5))), 0), store).import(FakeSource())

        assertThat(summary.placesPastLimit).isEqualTo(0)
    }

    @Test
    fun openStreetMapProvenanceReachesTheStoreAndIsNotInvented() = runBlocking {
        val store = FakeStore()
        val fromOsm = ImportedPlace(47.0, 11.0, "Hut", "Shelter", "", osmElementType = "node", osmElementId = 1234L)
        val own = ImportedPlace(47.1, 11.0, "Mine", null, "")

        importerOf(ImportedGpx(listOf(track(places = listOf(fromOsm, own))), 0), store).import(FakeSource())

        val stored = store.written.single().places
        assertThat(stored[0].osmElementType).isEqualTo("node")
        assertThat(stored[0].osmElementId).isEqualTo(1234L)
        assertThat(stored[1].osmElementType).isNull()
        assertThat(stored[1].osmElementId).isNull()
    }
}
