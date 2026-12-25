package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class GpxImporterTest {

    private var idCounter = 0

    private fun importer(parser: GpxParser, store: GpxImportStore) = GpxImporter(
        parser = parser,
        store = store,
        nowMs = { 1_000_000L },
        newId = { "id-${++idCounter}" },
    )

    private fun failureOf(importer: GpxImporter, source: GpxSource): GpxImportFailure =
        assertThrows(GpxImportException::class.java) { runBlocking { importer.import(source) } }.failure

    @Test
    fun aSingleTrackBecomesOneHikeAndIsWrittenOnce() = runBlocking {
        val store = FakeStore()
        val parser = FakeParser { ImportedGpx(listOf(track(name = "Loop", startTime = 1_700_000_000.0, duration = 3600.0)), 0) }
        val summary = importer(parser, store).import(FakeSource())

        assertThat(store.calls).isEqualTo(1)
        val draft = store.written.single()
        assertThat(draft.id).isEqualTo("id-1")
        assertThat(draft.name).isEqualTo("Loop")
        assertThat(draft.createdAtMs).isEqualTo(1_700_000_000_000L)
        assertThat(draft.route).hasSize(3)
        assertThat(summary.hikes.single().id).isEqualTo("id-1")
        assertThat(summary.hikes.single().pointCount).isEqualTo(3)
        assertThat(summary.hikes.single().durationSeconds).isEqualTo(3600.0)
    }

    @Test
    fun aTrackWithoutTimestampsHasNoInventedDuration() = runBlocking {
        val store = FakeStore()
        val parser = FakeParser { ImportedGpx(listOf(track(duration = null)), 0) }
        val summary = importer(parser, store).import(FakeSource())

        assertThat(summary.hikes.single().durationSeconds).isNull()
        assertThat(store.written.single().durationSeconds).isEqualTo(0.0)
        // No <time>: the date is the moment of import, as in Swift.
        assertThat(store.written.single().createdAtMs).isEqualTo(1_000_000L)
        assertThat(store.written.single().route.all { it.timestampSeconds == null }).isTrue()
    }

    @Test
    fun everyTrackOfAMultiTrackFileBecomesItsOwnHikeInOrderInOneWrite() = runBlocking {
        val store = FakeStore()
        val parser = FakeParser {
            ImportedGpx(listOf(track(name = "First"), track(name = null), track(name = "Third")), 1)
        }
        val summary = importer(parser, store).import(FakeSource(name = "trip.gpx"))

        assertThat(store.calls).isEqualTo(1)
        assertThat(store.written.map { it.name }).containsExactly("First", "trip, Track 2", "Third").inOrder()
        assertThat(store.written.map { it.id }.toSet()).hasSize(3)
        assertThat(summary.unplacedWaypoints).isEqualTo(1)
    }

    @Test
    fun placesAndPhotographsReachTheStore() = runBlocking {
        val store = FakeStore()
        val place = ImportedPlace(47.0, 11.0, "Summit", "Summit", "windy")
        val photo = ImportedPhotograph(47.0, 11.0, 1_700_000_000.0)
        val parser = FakeParser { ImportedGpx(listOf(track(places = listOf(place), photographs = listOf(photo))), 0) }
        val summary = importer(parser, store).import(FakeSource())

        assertThat(store.written.single().places).containsExactly(place)
        assertThat(store.written.single().photographs).containsExactly(photo)
        assertThat(summary.hikes.single().placeCount).isEqualTo(1)
        assertThat(summary.hikes.single().photographCount).isEqualTo(1)
    }

    @Test
    fun theStreamIsClosedAndTheParserGetsTheExactBytes() = runBlocking {
        val source = FakeSource(bytes = "<gpx>x</gpx>".toByteArray())
        val parser = FakeParser { ImportedGpx(listOf(track()), 0) }
        importer(parser, FakeStore()).import(source)

        assertThat(source.closed).isTrue()
        assertThat(parser.lastBytes).isEqualTo("<gpx>x</gpx>".toByteArray())
    }

    @Test
    fun anOversizedFileIsRefusedBeforeTheParserAndTheStreamIsClosed() {
        val big = FakeSource(bytes = ByteArray(GpxImportLimits.MAX_FILE_SIZE_BYTES + 1))
        val parser = FakeParser { error("must not parse") }
        val store = FakeStore()

        assertThat(failureOf(importer(parser, store), big)).isEqualTo(GpxImportFailure.TOO_LARGE)
        assertThat(parser.calls).isEqualTo(0)
        assertThat(store.calls).isEqualTo(0)
        assertThat(big.closed).isTrue()
    }

    @Test
    fun aDeclaredOversizeIsRefusedBeforeAnyByteIsRead() {
        val source = FakeSource(declared = GpxImportLimits.MAX_FILE_SIZE_BYTES + 1L)
        assertThat(failureOf(importer(FakeParser { error("no") }, FakeStore()), source))
            .isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun aRevokedUriIsAccessDenied() {
        val source = FakeSource(openFailure = SecurityException("revoked"))
        assertThat(failureOf(importer(FakeParser { error("no") }, FakeStore()), source))
            .isEqualTo(GpxImportFailure.ACCESS_DENIED)
    }

    @Test
    fun anUnopenableOrVanishedDocumentIsUnreadable() {
        for (failure in listOf(FileNotFoundException("gone"), IOException("io"))) {
            val source = FakeSource(openFailure = failure)
            assertThat(failureOf(importer(FakeParser { error("no") }, FakeStore()), source))
                .isEqualTo(GpxImportFailure.UNREADABLE)
        }
    }

    @Test
    fun aParserFailureKeepsItsType() {
        val parser = FakeParser { throw GpxImportException(GpxImportFailure.NO_USABLE_POINTS) }
        val store = FakeStore()
        assertThat(failureOf(importer(parser, store), FakeSource())).isEqualTo(GpxImportFailure.NO_USABLE_POINTS)
        assertThat(store.calls).isEqualTo(0)
    }

    @Test
    fun anUnexpectedParserExceptionIsUnreadableNotACrash() {
        val parser = FakeParser { throw IllegalStateException("boom with <gpx> private data") }
        val failure = assertThrows(GpxImportException::class.java) {
            runBlocking { importer(parser, FakeStore()).import(FakeSource()) }
        }
        assertThat(failure.failure).isEqualTo(GpxImportFailure.UNREADABLE)
        // The typed message never carries what the underlying exception said.
        assertThat(failure.message).doesNotContain("private data")
    }

    @Test
    fun aParserOutOfMemoryIsTooLarge() {
        val parser = FakeParser { throw OutOfMemoryError() }
        assertThat(failureOf(importer(parser, FakeStore()), FakeSource())).isEqualTo(GpxImportFailure.TOO_LARGE)
    }

    @Test
    fun aFileWithNoRouteIsRejectedByValidationAndNothingIsStored() {
        val parser = FakeParser { ImportedGpx(emptyList(), 3) }
        val store = FakeStore()
        assertThat(failureOf(importer(parser, store), FakeSource())).isEqualTo(GpxImportFailure.NO_USABLE_POINTS)
        assertThat(store.calls).isEqualTo(0)
    }

    @Test
    fun aStoreFailureIsNotSavedAndLeavesNothing() {
        val store = FakeStore(failure = IllegalStateException("disk full"))
        val parser = FakeParser { ImportedGpx(listOf(track()), 0) }
        assertThat(failureOf(importer(parser, store), FakeSource())).isEqualTo(GpxImportFailure.NOT_SAVED)
        assertThat(store.written).isEmpty()
    }

    @Test
    fun cancellingBeforeThePersistStageWritesNothing() {
        val store = FakeStore()
        val parser = FakeParser { ImportedGpx(listOf(track()), 0) }
        val observer = GpxImportObserver { stage ->
            if (stage == GpxImportStage.PERSISTING) throw CancellationException("cancelled")
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { importer(parser, store).import(FakeSource(), observer) }
        }
        assertThat(store.calls).isEqualTo(0)
    }

    @Test
    fun stagesAreReportedInOrder() = runBlocking {
        val stages = mutableListOf<GpxImportStage>()
        val parser = FakeParser { ImportedGpx(listOf(track()), 0) }
        importer(parser, FakeStore()).import(FakeSource()) { stages += it }
        assertThat(stages).containsExactly(
            GpxImportStage.READING,
            GpxImportStage.PARSING,
            GpxImportStage.VALIDATING,
            GpxImportStage.PERSISTING,
        ).inOrder()
    }
}
