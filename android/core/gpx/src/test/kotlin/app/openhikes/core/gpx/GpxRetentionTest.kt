package app.openhikes.core.gpx

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpxRetentionTest {

    private class FakeStore(var stored: GpxRetention = GpxRetention.DEFAULT) : GpxRetentionStore {
        var writes = 0
        override fun read() = stored
        override fun write(retention: GpxRetention) {
            stored = retention
            writes++
        }
    }

    @Test
    fun theDefaultIsOneHourAndTheMaximumIsEight() {
        assertThat(GpxRetention.DEFAULT).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(GpxRetention.DEFAULT.ttlMs).isEqualTo(60L * 60L * 1000L)
        assertThat(GpxRetention.MAXIMUM.hours).isEqualTo(8)
        assertThat(GpxRetention.entries.map { it.hours }).containsExactly(1, 2, 4, 8).inOrder()
    }

    @Test
    fun everyOptionIsItsHoursInMilliseconds() {
        for (option in GpxRetention.entries) {
            assertThat(option.ttlMs).isEqualTo(option.hours * 3_600_000L)
        }
        assertThat(GpxShareStaging.DEFAULT_TTL_MS).isEqualTo(GpxRetention.ONE_HOUR.ttlMs)
    }

    @Test
    fun onlyTheFourSupportedValuesAreAccepted() {
        for (hours in listOf(1, 2, 4, 8)) assertThat(GpxRetention.fromHours(hours)?.hours).isEqualTo(hours)
        for (hours in listOf(Int.MIN_VALUE, -1, 0, 3, 5, 6, 7, 9, 12, 24, 72, Int.MAX_VALUE)) {
            assertThat(GpxRetention.fromHours(hours)).isNull()
        }
    }

    @Test
    fun aMissingOrDamagedStoredValueIsCoercedSafely() {
        assertThat(GpxRetention.coerce(null)).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(GpxRetention.coerce(0)).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(GpxRetention.coerce(-5)).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(GpxRetention.coerce(Int.MIN_VALUE)).isEqualTo(GpxRetention.ONE_HOUR)
        // Above the maximum is clamped to the maximum, never beyond it.
        assertThat(GpxRetention.coerce(9)).isEqualTo(GpxRetention.EIGHT_HOURS)
        assertThat(GpxRetention.coerce(24)).isEqualTo(GpxRetention.EIGHT_HOURS)
        assertThat(GpxRetention.coerce(Int.MAX_VALUE)).isEqualTo(GpxRetention.EIGHT_HOURS)
        // Between two options it rounds down: a damaged value never keeps a file longer than asked.
        assertThat(GpxRetention.coerce(3)).isEqualTo(GpxRetention.TWO_HOURS)
        assertThat(GpxRetention.coerce(5)).isEqualTo(GpxRetention.FOUR_HOURS)
        assertThat(GpxRetention.coerce(7)).isEqualTo(GpxRetention.FOUR_HOURS)
        for (option in GpxRetention.entries) assertThat(GpxRetention.coerce(option.hours)).isEqualTo(option)
    }

    @Test
    fun theSettingStartsFromTheStoredChoice() {
        assertThat(GpxShareSettings(FakeStore()).current).isEqualTo(GpxRetention.ONE_HOUR)
        assertThat(GpxShareSettings(FakeStore(GpxRetention.FOUR_HOURS)).current).isEqualTo(GpxRetention.FOUR_HOURS)
    }

    @Test
    fun aChoiceIsPersistedAndSurvivesARestart() {
        val store = FakeStore()
        val settings = GpxShareSettings(store)

        settings.select(GpxRetention.EIGHT_HOURS)

        assertThat(settings.current).isEqualTo(GpxRetention.EIGHT_HOURS)
        assertThat(settings.retention.value).isEqualTo(GpxRetention.EIGHT_HOURS)
        assertThat(store.stored).isEqualTo(GpxRetention.EIGHT_HOURS)
        // A new settings object over the same storage is what a process restart looks like.
        assertThat(GpxShareSettings(store).current).isEqualTo(GpxRetention.EIGHT_HOURS)
    }

    @Test
    fun everyOptionCanBeSelectedAndReadBack() {
        val settings = GpxShareSettings(FakeStore())
        for (option in GpxRetention.entries) {
            settings.select(option)
            assertThat(settings.current).isEqualTo(option)
        }
    }

    @Test
    fun theStagingSeesTheChoiceAtTheMomentAFileIsCreated() {
        val settings = GpxShareSettings(FakeStore())
        val tmp = kotlin.io.path.createTempDirectory("gpx-retention").toFile()
        try {
            val staging = GpxShareStaging(java.io.File(tmp, "gpx-exports"), retention = { settings.current })
            val first = staging.reserve("A-2024-06-12.gpx", 1L)
            settings.select(GpxRetention.EIGHT_HOURS)
            val second = staging.reserve("B-2024-06-12.gpx", 1L)

            assertThat(first.directoryName).matches("s\\d+-1-.+")
            assertThat(second.directoryName).matches("s\\d+-8-.+")
        } finally {
            tmp.deleteRecursively()
        }
    }

}

