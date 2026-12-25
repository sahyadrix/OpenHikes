package app.openhikes.core.rust

import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportSource
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.gpx.GpxExporter
import app.openhikes.core.gpx.GpxParseContext
import app.openhikes.core.gpx.GpxSink
import app.openhikes.core.gpx.ImportedPhotograph
import app.openhikes.core.gpx.ImportedPlace
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.GpxPlaceSymbol
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneOffset

/**
 * [RustGpxExporter] on the host JVM.
 *
 * The first group needs no native code: it checks the mapping onto the FFI records and the error
 * mapping. The second group runs the **real** Rust writer, through the host build of the same
 * `openhikes-ffi` crate (`native/target/debug`, `cargo build -p openhikes-ffi`), and reads the result
 * back with the real Rust parser. If that host library has not been built, the second group is
 * skipped (not passed): it is then covered only by the instrumented test on a device.
 */
class RustGpxExporterTest {

    private val exporter = RustGpxExporter()

    // ---- no native code ------------------------------------------------------------------------

    @Test
    fun theTrackIsMappedFieldForFieldWithoutInventingValues() {
        val ffi = exporter.toFfi(
            GpxExportTrack(
                hikeId = "h",
                name = "Loop",
                description = null,
                author = "me",
                keywords = null,
                dateMs = 1_718_181_000_500L,
                route = listOf(
                    RouteCoordinate(47.0, 11.0, altitudeMeters = null, timestampSeconds = null),
                    RouteCoordinate(47.1, 11.1, altitudeMeters = 512.5, timestampSeconds = 1_718_181_010.0, isPauseBoundary = true),
                ),
                photographs = listOf(ImportedPhotograph(47.05, 11.05, 1_718_181_005.0)),
                places = listOf(ImportedPlace(47.06, 11.06, "Spring", "Water", "cold", "node", 42L)),
            ),
        )

        assertThat(ffi.name).isEqualTo("Loop")
        assertThat(ffi.description).isNull()
        assertThat(ffi.author).isEqualTo("me")
        assertThat(ffi.keywords).isNull()
        assertThat(ffi.date).isEqualTo(1_718_181_000.5)
        assertThat(ffi.route.map { it.elevation }).containsExactly(null, 512.5).inOrder()
        assertThat(ffi.route.map { it.timestamp }).containsExactly(null, 1_718_181_010.0).inOrder()
        assertThat(ffi.route.map { it.paused }).containsExactly(false, true).inOrder()
        assertThat(ffi.route.any { it.inferred || it.nonPedestrian }).isFalse()
        assertThat(ffi.photographs.single().capturedAt).isEqualTo(1_718_181_005.0)
        val place = ffi.places.single()
        assertThat(place.symbol).isEqualTo(GpxPlaceSymbol.WATER)
        assertThat(place.osmElementType).isEqualTo("node")
        assertThat(place.osmElementId).isEqualTo(42L)
    }

    @Test
    fun aSymbolIsOneOfTheEightOrNothing() {
        assertThat(GpxPlaceSymbol.entries.map { exporter.symbolOf(it.name.lowercase().replaceFirstChar(Char::uppercase)) })
            .containsExactlyElementsIn(GpxPlaceSymbol.entries)
        assertThat(exporter.symbolOf("SUMMIT")).isEqualTo(GpxPlaceSymbol.SUMMIT)
        assertThat(exporter.symbolOf("Flag")).isNull()
        assertThat(exporter.symbolOf("")).isNull()
        assertThat(exporter.symbolOf(null)).isNull()
    }

    @Test
    fun writerErrorsAreMappedToTypedFailures() {
        assertThat(exporter.failureOf(CoreException.InvalidParameter("osm_element"))).isEqualTo(GpxExportFailure.INVALID_DATA)
        assertThat(exporter.failureOf(CoreException.InputTooLarge("route"))).isEqualTo(GpxExportFailure.TOO_LARGE)
        assertThat(exporter.failureOf(CoreException.GpxUnreadable())).isEqualTo(GpxExportFailure.SERIALIZATION_FAILED)
    }

    // ---- the real Rust writer, on the host ------------------------------------------------------

    private fun hostLibrary(): Boolean = HostNative.available

    private fun route(vararg paused: Int, count: Int = 6, withEle: Boolean = true, withTime: Boolean = true) = List(count) {
        RouteCoordinate(
            latitude = 47.700000 + it * 0.001,
            longitude = 12.800000 + it * 0.0005,
            altitudeMeters = if (withEle) 800.0 + it * 2.5 else null,
            timestampSeconds = if (withTime) 1_718_181_000.0 + it * 30 else null,
            isPauseBoundary = it in paused,
        )
    }

    private fun track(
        name: String = "Thumsee Loop",
        route: List<RouteCoordinate> = route(),
        places: List<ImportedPlace> = emptyList(),
        photographs: List<ImportedPhotograph> = emptyList(),
        description: String? = "A short loop",
    ) = GpxExportTrack("h1", name, description, "Swapnil", "lake, loop", 1_718_181_000_000L, route, photographs, places)

    private fun write(track: GpxExportTrack): String {
        assumeTrue("host openhikes_ffi library not built; see the class comment", hostLibrary())
        return String(exporter.serialize(track), Charsets.UTF_8)
    }

    private fun parseBack(text: String) =
        RustGpxParser().parse(text.toByteArray(Charsets.UTF_8), GpxParseContext(1_900_000_000.0, 0)).tracks.single()

    @Test
    fun aRecordedStyleHikeIsAClosedGpx11DocumentAndRoundTripsExactly() {
        val original = track()
        val text = write(original)

        assertThat(text).startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        assertThat(text).contains("version=\"1.1\"")
        assertThat(text).endsWith("</gpx>\n")
        assertThat(text).doesNotContain("<extensions")
        assertThat(text).doesNotContain("<rte>")

        val back = parseBack(text)
        assertThat(back.name).isEqualTo("Thumsee Loop")
        assertThat(back.description).isEqualTo("A short loop")
        assertThat(back.author).isEqualTo("Swapnil")
        assertThat(back.keywords).isEqualTo("lake, loop")
        assertThat(back.route).hasSize(original.route.size)
        original.route.zip(back.route).forEach { (want, got) ->
            assertThat(got.latitude).isWithin(1e-6).of(want.latitude)
            assertThat(got.longitude).isWithin(1e-6).of(want.longitude)
            assertThat(got.altitudeMeters!!).isWithin(0.01).of(want.altitudeMeters!!)
            assertThat(got.timestampSeconds!!).isWithin(0.01).of(want.timestampSeconds!!)
        }
    }

    @Test
    fun pointOrderIsKeptAndEveryPauseBoundaryOpensItsOwnSegment() {
        val original = route(2, 4)
        val text = write(track(route = original))

        assertThat(Regex("<trkseg>").findAll(text).count()).isEqualTo(3)
        assertThat(Regex("<trk>").findAll(text).count()).isEqualTo(1)
        val back = parseBack(text)
        assertThat(back.route.map { it.latitude }).isInOrder()
        assertThat(back.route.map { it.isPauseBoundary }).isEqualTo(original.map { it.isPauseBoundary })
    }

    @Test
    fun anImportedStyleHikeWithoutElevationOrTimesWritesNeitherAndKeepsNull() {
        val text = write(track(route = route(withEle = false, withTime = false)))

        assertThat(text).doesNotContain("<ele>")
        val back = parseBack(text)
        assertThat(back.route.all { it.altitudeMeters == null }).isTrue()
        assertThat(back.route.all { it.timestampSeconds == null }).isTrue()
    }

    @Test
    fun placesKeepTheirOrderSymbolNoteAndOpenStreetMapProvenance() {
        val places = listOf(
            ImportedPlace(47.7005, 12.8003, "Spring", "Water", "cold & clear", "node", 123L),
            ImportedPlace(47.7010, 12.8004, "Hut", "Shelter", "", "way", 456L),
            ImportedPlace(47.7015, 12.8005, "Viewpoint?", null, "", null, null),
        )
        val text = write(track(places = places))

        assertThat(text).contains("<link href=\"https://www.openstreetmap.org/node/123\"/>")
        assertThat(text).contains("<link href=\"https://www.openstreetmap.org/way/456\"/>")
        assertThat(Regex("openstreetmap\\.org").findAll(text).count()).isEqualTo(2)

        val back = parseBack(text).places
        assertThat(back.map { it.name }).containsExactly("Spring", "Hut", "Viewpoint?").inOrder()
        assertThat(back.map { it.symbol }).containsExactly("Water", "Shelter", null).inOrder()
        assertThat(back.map { it.osmElementType }).containsExactly("node", "way", null).inOrder()
        assertThat(back.map { it.osmElementId }).containsExactly(123L, 456L, null).inOrder()
        assertThat(back[0].note).isEqualTo("cold & clear")
    }

    @Test
    fun aPhotographWaypointRoundTripsAsAPhotograph() {
        val photo = ImportedPhotograph(47.7004, 12.8002, 1_718_181_045.0)
        val back = parseBack(write(track(photographs = listOf(photo))))

        assertThat(back.photographs).hasSize(1)
        assertThat(back.photographs.single().latitude).isWithin(1e-6).of(photo.latitude)
        assertThat(back.photographs.single().capturedAtSeconds).isWithin(0.01).of(photo.capturedAtSeconds)
    }

    @Test
    fun xmlSpecialCharactersAreEscapedByTheWriterAndComeBackIntact() {
        val nasty = "A & B <c> \"q\" 'a' Ã¼ å±±"
        val text = write(track(name = nasty, description = "x < y && y > z"))

        assertThat(text).contains("A &amp; B &lt;c&gt;")
        assertThat(text).doesNotContain("A & B")
        val back = parseBack(text)
        assertThat(back.name).isEqualTo(nasty)
        assertThat(back.description).isEqualTo("x < y && y > z")
    }

    @Test
    fun anInvalidOrHalfOpenStreetMapElementIsRefusedAsInvalidData() {
        listOf("poi" to 5L, "node" to 0L, "node" to null, null to 5L).forEach { (type, id) ->
            val bad = track(places = listOf(ImportedPlace(47.7, 12.8, "P", null, "", type, id)))
            val error = assertThrows(GpxExportException::class.java) { write(bad) }
            assertThat(error.failure).isEqualTo(GpxExportFailure.INVALID_DATA)
        }
    }

    @Test
    fun theWholePipelineWritesAFileNamedAfterTheHikeFromTheRealWriter() = runBlocking<Unit> {
        assumeTrue("host openhikes_ffi library not built; see the class comment", hostLibrary())
        val written = mutableListOf<Pair<String, ByteArray>>()
        val pipeline = GpxExporter(
            source = object : GpxExportSource {
                override suspend fun load(hikeId: String) = track()
            },
            serializer = exporter,
            zone = { ZoneOffset.UTC },
        )

        val result = pipeline.export("h1", GpxSink { name, bytes -> written += name to bytes })

        assertThat(result.fileName).isEqualTo("Thumsee Loop-2024-06-12.gpx")
        assertThat(result.pointCount).isEqualTo(6)
        assertThat(written.single().first).isEqualTo(result.fileName)
        assertThat(written.single().second.size).isEqualTo(result.byteCount)
    }
}

/** Points JNA at the host build of `openhikes-ffi`, if there is one, before any binding is touched. */
private object HostNative {
    val available: Boolean = run {
        val dir = File(System.getProperty("user.dir"), "native/target/debug")
        val library = listOf("openhikes_ffi.dll", "libopenhikes_ffi.so", "libopenhikes_ffi.dylib")
            .map { File(dir, it) }.firstOrNull { it.isFile }
        if (library != null) System.setProperty("jna.library.path", dir.absolutePath)
        library != null
    }
}
