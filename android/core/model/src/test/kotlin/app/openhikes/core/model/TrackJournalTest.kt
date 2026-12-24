package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackJournalTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testAppendAndReadAllCoordinates() {
        val file = tempFolder.newFile("test_journal.bin")
        val journal = TrackJournal(file)

        val coord1 = RouteCoordinate(
            latitude = 37.7749,
            longitude = -122.4194,
            altitudeMeters = 50.0,
            timestampSeconds = 1700000000.0,
            speedMps = 1.2f,
            isPauseBoundary = false
        )
        val coord2 = RouteCoordinate(
            latitude = 37.7750,
            longitude = -122.4195,
            altitudeMeters = 52.0,
            timestampSeconds = 1700000005.0,
            speedMps = 0.0f,
            isPauseBoundary = true
        )

        journal.appendFix(coord1)
        journal.appendFix(coord2)

        val read = journal.readAll()
        assertThat(read).hasSize(2)
        assertThat(read[0].latitude).isWithin(0.00001).of(37.7749)
        assertThat(read[0].isPauseBoundary).isFalse()
        assertThat(read[1].isPauseBoundary).isTrue()
    }
}
