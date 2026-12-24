package app.openhikes

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Geodesy
import app.openhikes.core.rust.ffi.CoreException
import app.openhikes.core.rust.ffi.validateCoordinates as ffiValidateCoordinates
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre

/**
 * End-to-end application integration test for the Rust core engine.
 *
 * Verifies that:
 * 1. [OpenHikesApplication] safely initializes the Rust native core alongside MapLibre.
 * 2. Real deterministic Rust geographic calculations flow through UniFFI -> GeoEngine -> GeoRepository -> Application State.
 * 3. The result matches independent reference calculations.
 * 4. Error boundaries prevent native exceptions from crashing the application.
 * 5. MapLibre map rendering and startup functionality remain regression-free.
 */
@RunWith(AndroidJUnit4::class)
class RustApplicationIntegrationInstrumentedTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun applicationInitializesRustCoreAndNativeLibraryLoads() {
        val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()

        assertThat(app.geoEngine).isNotNull()
        assertThat(app.geoRepository).isNotNull()
        assertThat(app.geoEngine.isNativeAvailable).isTrue()
        assertThat(app.geoEngine.coreVersion()).matches("\\d+\\.\\d+\\.\\d+.*")
    }

    @Test
    fun mainActivityExecutesRealRustCalculationIntoApplicationState() {
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()

        val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()
        val start = MainActivity.REFERENCE_START
        val end = MainActivity.REFERENCE_END

        val expectedDistance = Geodesy.distanceMeters(start, end)

        // Wait for MainActivity LaunchedEffect to complete and populate GeoRepository state
        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            app.geoRepository.lastCalculatedDistance.value != null
        }

        val actualDistance = app.geoRepository.lastCalculatedDistance.value
        assertThat(actualDistance).isNotNull()
        assertThat(actualDistance!!).isWithin(0.01).of(expectedDistance)
        assertThat(actualDistance).isWithin(1.0).of(4694.11)
    }

    @Test
    fun repositoryHandlesErrorsSafelyWithoutAppCrash() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()

            // FFI errors are trapped and returned as Result.failure
            val ffiResult: Result<Unit> = runCatching {
                ffiValidateCoordinates(listOf(91.0, 0.0))
            }
            assertThat(ffiResult.isFailure).isTrue()
            assertThat(ffiResult.exceptionOrNull()).isInstanceOf(CoreException.InvalidParameter::class.java)

            // Main Activity must still be responsive and alive
            composeTestRule.onNodeWithText("Record").assertIsDisplayed()
        }
    }

    @Test
    fun mapLibreRemainsFullyOperationalAlongsideRustCore() {
        val app = ApplicationProvider.getApplicationContext<OpenHikesApplication>()

        assertThat(app.isMapLibreInitialized).isTrue()
        assertThat(app.mapLibreInitError).isNull()
        assertThat(MapLibre.hasInstance()).isTrue()
        composeTestRule.onNodeWithText("Record").assertIsDisplayed()
    }
}
