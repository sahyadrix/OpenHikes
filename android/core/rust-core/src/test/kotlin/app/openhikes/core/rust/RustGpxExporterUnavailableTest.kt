package app.openhikes.core.rust

import app.openhikes.core.gpx.GpxExportException
import app.openhikes.core.gpx.GpxExportFailure
import app.openhikes.core.gpx.GpxExportTrack
import app.openhikes.core.model.RouteCoordinate
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Without the native library there is no writer, and nothing stands in for it. Kept apart from
 * [RustGpxExporterTest], which points JNA at the host library: this class never does, and runs in its
 * own JVM (`setForkEvery(1)` in build.gradle.kts).
 */
class RustGpxExporterUnavailableTest {

    @Test
    fun withoutTheNativeLibraryTheExportFailsAsEngineUnavailableAndWritesNothing() {
        val track = GpxExportTrack(
            hikeId = "h",
            name = "Loop",
            description = null,
            author = null,
            keywords = null,
            dateMs = 0L,
            route = listOf(RouteCoordinate(47.0, 11.0), RouteCoordinate(47.1, 11.1)),
        )

        val error = assertThrows(GpxExportException::class.java) { RustGpxExporter().serialize(track) }

        assertThat(error.failure).isEqualTo(GpxExportFailure.ENGINE_UNAVAILABLE)
        assertThat(error.cause).isInstanceOf(LinkageError::class.java)
    }
}
