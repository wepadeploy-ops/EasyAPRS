package com.easyaprs.ui

import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.easyaprs.aprs.Position
import com.easyaprs.data.Station
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Marker
import kotlin.math.max

/** A request to move the map; [nonce] makes repeated requests for the same place distinct. */
data class FocusRequest(val position: Position, val nonce: Long = System.nanoTime())

/** Keeps the camera while the map leaves the screen (switching tabs). */
private object MapCamera {
    var center: GeoPoint? = null
    var zoom = 3.0
}

@Composable
fun StationMap(
    stations: List<Station>,
    myPosition: Position?,
    myCall: String,
    mySymbolTable: Char,
    mySymbolCode: Char,
    labelFor: (String) -> String,
    focus: FocusRequest?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember {
        MapView(context).apply {
            // Keep drawing inside the view as well as in the Compose layer.
            clipToOutline = true
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 2.0
            overlays.add(CopyrightOverlay(context))
            controller.setZoom(MapCamera.zoom)
            controller.setCenter(MapCamera.center ?: GeoPoint(20.0, 0.0))
        }
    }
    val markers = remember { HashMap<String, Marker>() }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            val c = mapView.mapCenter
            MapCamera.center = GeoPoint(c.latitude, c.longitude)
            MapCamera.zoom = mapView.zoomLevelDouble
            mapView.onPause()
            mapView.onDetach()
        }
    }

    // First fix: centre on our own position once.
    LaunchedEffect(myPosition != null) {
        if (myPosition != null && MapCamera.center == null) {
            val p = GeoPoint(myPosition.lat, myPosition.lon)
            mapView.controller.setZoom(12.0)
            mapView.controller.setCenter(p)
            MapCamera.center = p
        }
    }

    LaunchedEffect(focus) {
        focus?.let {
            mapView.controller.animateTo(GeoPoint(it.position.lat, it.position.lon), max(mapView.zoomLevelDouble, 13.0), 600L)
        }
    }

    AndroidView(
        factory = { mapView },
        modifier = modifier,
        update = { mv -> syncMarkers(mv, markers, stations, labelFor, myPosition, myCall, mySymbolTable, mySymbolCode) },
    )
}

private fun syncMarkers(
    mv: MapView,
    markers: HashMap<String, Marker>,
    stations: List<Station>,
    labelFor: (String) -> String,
    me: Position?,
    myCall: String,
    myTable: Char,
    myCode: Char,
) {
    val res = mv.context.resources
    val wanted = HashSet<String>()

    fun place(key: String, pos: Position, table: Char, code: Char, label: String, isMe: Boolean, snippet: String) {
        wanted += key
        val m = markers.getOrPut(key) { Marker(mv).also { mv.overlays.add(it) } }
        m.position = GeoPoint(pos.lat, pos.lon)
        m.title = label
        m.snippet = snippet
        val iconKey = "$table$code|$label|$isMe"
        if (m.relatedObject != iconKey) {
            val bmp = Symbols.markerBitmap(res, table, code, label, isMe)
            m.icon = BitmapDrawable(res, bmp)
            m.setAnchor(Marker.ANCHOR_CENTER, Symbols.markerAnchorY(res, bmp.height))
            m.relatedObject = iconKey
        }
    }

    stations.forEach { st ->
        val label = if (st.isObject) st.name else labelFor(st.name)
        st.position?.let { place(st.name, it, st.symbolTable, st.symbolCode, label, false, st.comment) }
    }
    me?.let { place(ME_KEY, it, myTable, myCode, myCall.ifEmpty { "Me" }, true, "My position") }
    markers.keys.filter { it !in wanted }.forEach { key -> markers.remove(key)?.let { mv.overlays.remove(it) } }
    mv.invalidate()
}

private const val ME_KEY = "\u0000me"
