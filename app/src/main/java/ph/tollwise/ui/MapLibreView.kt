package ph.tollwise.ui

import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import ph.tollwise.core.geo.LatLon

/** Free OpenStreetMap vector tiles, no API key needed. */
private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private const val SRC_ALT = "routes-alt"
private const val SRC_SELECTED = "route-selected"
private const val SRC_PLAZAS = "plazas"
private const val SRC_ENDS = "endpoints"
private const val SRC_ME = "my-location"
private const val BLUE = "#0B5FFF"

/**
 * MapLibre map that draws the route options, the selected route, its toll plazas and the trip endpoints.
 * [cameraRequest] changes to move the camera: to fit the selected route, or to follow the user.
 */
@Composable
fun MapLibreView(
    modifier: Modifier,
    state: UiState,
    locationEnabled: Boolean,
    cameraRequest: Int,
    onLongPress: (LatLon) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val longPress by rememberUpdatedState(onLongPress)

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isCompassEnabled = true
            m.uiSettings.isAttributionEnabled = true
            m.cameraPosition = CameraPosition.Builder().target(LatLng(14.5995, 120.9842)).zoom(10.0).build() // Manila
            m.addOnMapLongClickListener { p -> longPress(LatLon(p.latitude, p.longitude)); true }
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                addRouteLayers(s)
                style = s
            }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    // Draw routes, plazas and endpoints whenever they change.
    val s = style
    LaunchedEffect(s, state.routes, state.selected, state.from, state.to, state.myLocation == null) {
        if (s == null) return@LaunchedEffect
        val selected = state.selectedRoute
        s.getSourceAs<GeoJsonSource>(SRC_ALT)?.setGeoJson(FeatureCollection.fromFeatures(
            state.routes.filterIndexed { i, _ -> i != state.selected }.map { Feature.fromGeometry(line(it.raw.points)) }
        ))
        s.getSourceAs<GeoJsonSource>(SRC_SELECTED)?.setGeoJson(FeatureCollection.fromFeatures(
            listOfNotNull(selected?.let { Feature.fromGeometry(line(it.raw.points)) })
        ))
        s.getSourceAs<GeoJsonSource>(SRC_PLAZAS)?.setGeoJson(FeatureCollection.fromFeatures(
            selected?.toll?.plazas.orEmpty().map { hit ->
                Feature.fromGeometry(Point.fromLngLat(hit.plaza.lon, hit.plaza.lat)).apply {
                    addStringProperty("name", "${hit.system.expressway} ${hit.plaza.name}")
                }
            }
        ))
        val ends = listOfNotNull(
            state.from?.location?.let { it to "from" },
            state.to?.location?.let { it to "to" },
        )
        s.getSourceAs<GeoJsonSource>(SRC_ENDS)?.setGeoJson(FeatureCollection.fromFeatures(
            ends.map { (p, kind) -> Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat)).apply { addStringProperty("kind", kind) } }
        ))
    }

    // Blue dot for the user's position, fed from the app's own GPS fixes; while following, keep the
    // camera on the user. Keyed on the style too, so a fix that arrived before the dot was ready still shows.
    LaunchedEffect(s, locationEnabled, state.myLocation, state.follow != null) {
        val m = map ?: return@LaunchedEffect
        if (s == null) return@LaunchedEffect
        val loc = state.myLocation.takeIf { locationEnabled }
        s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(FeatureCollection.fromFeatures(
            listOfNotNull(loc?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })
        ))
        if (loc == null) return@LaunchedEffect
        if (state.follow != null) {
            m.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder().target(LatLng(loc.lat, loc.lon)).zoom(16.0).tilt(45.0).build()
                ),
                800,
            )
        }
    }

    // Camera moves: fit the selected route, or centre on the user.
    LaunchedEffect(map, cameraRequest, state.follow != null, state.selectedRoute?.raw) {
        val m = map ?: return@LaunchedEffect
        if (state.follow != null) return@LaunchedEffect
        val route = state.selectedRoute
        if (route != null && route.raw.points.size >= 2) {
            val bounds = LatLngBounds.Builder().includes(route.raw.points.map { LatLng(it.lat, it.lon) }).build()
            // Keep the route clear of the search card (top) and the route cards (bottom half).
            val h = mapView.height.coerceAtLeast(1)
            // Flat and north-up (follow mode leaves the map tilted), clear of the cards.
            m.animateCamera(
                CameraUpdateFactory.newLatLngBounds(bounds, 0.0, 0.0, 80, (h * 0.2).toInt(), 80, (h * 0.55).toInt()),
                600,
            )
        } else if (cameraRequest > 0) {
            state.myLocation?.let { m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lon), 14.0), 600) }
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

private fun line(points: List<LatLon>) = LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) })

private fun addRouteLayers(s: Style) {
    s.addSource(GeoJsonSource(SRC_ALT))
    s.addSource(GeoJsonSource(SRC_SELECTED))
    s.addSource(GeoJsonSource(SRC_PLAZAS))
    s.addSource(GeoJsonSource(SRC_ENDS))
    s.addLayer(LineLayer("routes-alt-line", SRC_ALT).withProperties(
        PropertyFactory.lineColor("#8A94A6"),
        PropertyFactory.lineWidth(6f),
        PropertyFactory.lineOpacity(0.8f),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    ))
    s.addLayer(LineLayer("route-casing", SRC_SELECTED).withProperties(
        PropertyFactory.lineColor("#FFFFFF"),
        PropertyFactory.lineWidth(10f),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    ))
    s.addLayer(LineLayer("route-line", SRC_SELECTED).withProperties(
        PropertyFactory.lineColor(BLUE),
        PropertyFactory.lineWidth(6.5f),
        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    ))
    s.addLayer(CircleLayer("plaza-dot", SRC_PLAZAS).withProperties(
        PropertyFactory.circleColor("#FFC629"),
        PropertyFactory.circleRadius(7f),
        PropertyFactory.circleStrokeColor("#1F2937"),
        PropertyFactory.circleStrokeWidth(2f),
    ))
    s.addLayer(SymbolLayer("plaza-label", SRC_PLAZAS).withProperties(
        PropertyFactory.textField(Expression.get("name")),
        PropertyFactory.textSize(12f),
        PropertyFactory.textOffset(arrayOf(0f, 1.4f)),
        PropertyFactory.textColor("#1F2937"),
        PropertyFactory.textHaloColor("#FFFFFF"),
        PropertyFactory.textHaloWidth(1.5f),
        PropertyFactory.textOptional(true),
    ))
    s.addLayer(CircleLayer("endpoint-dot", SRC_ENDS).withProperties(
        PropertyFactory.circleRadius(8f),
        PropertyFactory.circleColor(
            Expression.match(Expression.get("kind"), Expression.color(Color.parseColor(BLUE)),
                Expression.stop("to", Expression.color(Color.parseColor("#E5484D"))))
        ),
        PropertyFactory.circleStrokeColor("#FFFFFF"),
        PropertyFactory.circleStrokeWidth(3f),
    ))
    // The user's position, drawn last so it sits on top of the route.
    s.addSource(GeoJsonSource(SRC_ME))
    s.addLayer(CircleLayer("me-halo", SRC_ME).withProperties(
        PropertyFactory.circleRadius(16f),
        PropertyFactory.circleColor(BLUE),
        PropertyFactory.circleOpacity(0.18f),
    ))
    s.addLayer(CircleLayer("me-dot", SRC_ME).withProperties(
        PropertyFactory.circleRadius(8f),
        PropertyFactory.circleColor(BLUE),
        PropertyFactory.circleStrokeColor("#FFFFFF"),
        PropertyFactory.circleStrokeWidth(3f),
        PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
    ))
}
