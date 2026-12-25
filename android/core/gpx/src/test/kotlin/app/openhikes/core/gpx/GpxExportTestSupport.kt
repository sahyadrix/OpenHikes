package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate

internal val VALID_DOCUMENT: ByteArray =
    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx version=\"1.1\" creator=\"OpenHikes\">\n</gpx>\n".toByteArray()

internal fun exportTrack(
    id: String = "h1",
    name: String = "Thumsee Loop",
    dateMs: Long = 1_718_181_000_000L,
    points: Int = 3,
    places: List<ImportedPlace> = emptyList(),
    photographs: List<ImportedPhotograph> = emptyList(),
    route: List<RouteCoordinate> = List(points) { point(47.0 + it * 0.001, 11.0, ele = 1000.0 + it, time = 1_718_181_000.0 + it) },
) = GpxExportTrack(
    hikeId = id,
    name = name,
    description = "desc",
    author = "me",
    keywords = "a, b",
    dateMs = dateMs,
    route = route,
    photographs = photographs,
    places = places,
)

internal class FakeExportSource(private val result: () -> GpxExportTrack = { exportTrack() }) : GpxExportSource {
    var calls = 0
        private set

    override suspend fun load(hikeId: String): GpxExportTrack {
        calls++
        return result()
    }
}

internal class FakeSerializer(private val result: (GpxExportTrack) -> ByteArray = { VALID_DOCUMENT }) : GpxSerializer {
    var calls = 0
        private set
    var last: GpxExportTrack? = null
        private set

    override fun serialize(track: GpxExportTrack): ByteArray {
        calls++
        last = track
        return result(track)
    }
}

internal class RecordingSink(private val behavior: suspend (String, ByteArray) -> Unit = { _, _ -> }) : GpxSink {
    val written = mutableListOf<Pair<String, ByteArray>>()
    var calls = 0
        private set

    override suspend fun write(fileName: String, bytes: ByteArray) {
        calls++
        behavior(fileName, bytes)
        written += fileName to bytes
    }
}
