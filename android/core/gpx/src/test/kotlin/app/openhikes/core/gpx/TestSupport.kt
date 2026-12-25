package app.openhikes.core.gpx

import app.openhikes.core.model.RouteCoordinate
import java.io.ByteArrayInputStream
import java.io.InputStream

internal fun point(lat: Double, lon: Double, ele: Double? = null, time: Double? = null, pause: Boolean = false) =
    RouteCoordinate(
        latitude = lat,
        longitude = lon,
        altitudeMeters = ele,
        timestampSeconds = time,
        isPauseBoundary = pause,
    )

internal fun track(
    name: String? = "Loop",
    points: Int = 3,
    startTime: Double? = null,
    distance: Double = 1234.5,
    duration: Double? = null,
    places: List<ImportedPlace> = emptyList(),
    photographs: List<ImportedPhotograph> = emptyList(),
    placeOffsets: List<Int> = places.indices.toList(),
) = ImportedTrack(
    name = name,
    description = "desc",
    author = "me",
    keywords = "a, b",
    startTimeSeconds = startTime,
    route = List(points) { point(47.0 + it * 0.001, 11.0, ele = 1000.0 + it) },
    distanceMeters = distance,
    durationSeconds = duration,
    photographs = photographs,
    places = places,
    placeOffsets = placeOffsets,
)

internal fun places(count: Int) = List(count) { ImportedPlace(47.0 + it * 1e-5, 11.0, "Place $it", null, "") }

internal class FakeSource(
    private val bytes: ByteArray = "<gpx/>".toByteArray(),
    private val name: String? = "walk.gpx",
    private val declared: Long? = null,
    private val openFailure: Exception? = null,
    private val stream: (() -> InputStream)? = null,
) : GpxSource {
    var closed = false
        private set

    override fun displayName() = name
    override fun declaredSizeBytes() = declared
    override fun open(): InputStream {
        openFailure?.let { throw it }
        val inner = stream?.invoke() ?: ByteArrayInputStream(bytes)
        return object : InputStream() {
            override fun read() = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, len)
            override fun close() {
                closed = true
                inner.close()
            }
        }
    }
}

internal class FakeParser(private val result: () -> ImportedGpx) : GpxParser {
    var calls = 0
        private set
    var lastBytes: ByteArray? = null
        private set

    override fun parse(bytes: ByteArray, context: GpxParseContext): ImportedGpx {
        calls++
        lastBytes = bytes
        return result()
    }
}

internal class FakeStore(private val failure: Exception? = null) : GpxImportStore {
    val written = mutableListOf<GpxHikeDraft>()
    var calls = 0
        private set

    override suspend fun insertAll(drafts: List<GpxHikeDraft>) {
        calls++
        failure?.let { throw it }
        written += drafts
    }
}
