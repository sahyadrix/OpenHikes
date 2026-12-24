package app.openhikes.feature.map

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import org.maplibre.android.maps.MapView

/**
 * Holds the MapLibre saved-state bundle (camera position, etc.) outside of the composition.
 *
 * - It survives MapView re-creation caused by composition changes (e.g. the phone/tablet layout
 *   switch in MainActivity), because the ViewModel is Activity-scoped.
 * - It survives Activity recreation and process death, because the bundle is stored in the
 *   [SavedStateHandle], and is written at Activity save time via a saved-state provider (on API < 28
 *   onSaveInstanceState runs before onStop, so ON_STOP cannot be relied on).
 */
internal class MapStateViewModel(private val handle: SavedStateHandle) : ViewModel() {
    private var liveMapView: MapView? = null

    /** Bundle to pass to [MapView.onCreate]; null when there is nothing to restore. */
    val restoredMapState: Bundle?
        get() = handle.get<Bundle>(KEY)

    init {
        handle.setSavedStateProvider(KEY) {
            liveMapView?.let(::snapshot) ?: restoredMapState ?: Bundle()
        }
    }

    fun attach(mapView: MapView) {
        liveMapView = mapView
    }

    /** Stores the current map state; must be called before [MapView.onDestroy]. */
    fun detach(mapView: MapView) {
        if (liveMapView === mapView) {
            capture(mapView)
            liveMapView = null
        }
    }

    fun capture(mapView: MapView) {
        snapshot(mapView)?.let { handle[KEY] = it }
    }

    private fun snapshot(mapView: MapView): Bundle? {
        if (mapView.isDestroyed) return null
        // MapView only writes into the bundle once its MapLibreMap exists.
        return Bundle().also(mapView::onSaveInstanceState).takeUnless { it.isEmpty }
    }

    private companion object {
        const val KEY = "maplibre_map_state"
    }
}
