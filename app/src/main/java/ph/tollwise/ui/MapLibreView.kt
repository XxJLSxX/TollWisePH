package ph.tollwise.ui

import android.graphics.Color
import android.graphics.RectF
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
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import ph.tollwise.core.geo.Geo
import ph.tollwise.core.geo.LatLon

/** Free OpenStreetMap vector tiles, no API key needed. */
private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private const val SRC_ALT = "routes-alt"
private const val SRC_SELECTED = "route-selected"
private const val SRC_PLAZAS = "plazas"
private const val SRC_ENDS = "endpoints"
private const val SRC_ME = "my-location"
private const val SRC_ARROW = "my-heading"
/** Length of the location arrow on screen. */
private const val ARROW_DP = 34.0
private const val BLUE = "#0B5FFF"
/** Toll plaza dots. MainScreen's legend uses the same colour. */
const val PLAZA_YELLOW = "#FFC629"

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
    /** Fraction of the map height covered by the bottom panel, so a fitted route stays visible above it. */
    bottomCover: Float,
    onLongPress: (LatLon) -> Unit,
    onStopClick: (Int?) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var zoom by remember { mutableStateOf(10.0) }
    val longPress by rememberUpdatedState(onLongPress)
    val stopClick by rememberUpdatedState(onStopClick)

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
            // No compass: route overviews are always north-up, and navigation is heading-up with its own banner
            // where the compass would sit.
            m.uiSettings.isCompassEnabled = false
            m.uiSettings.isAttributionEnabled = true
            m.cameraPosition = CameraPosition.Builder().target(LatLng(14.5995, 120.9842)).zoom(10.0).build() // Manila
            m.addOnMapLongClickListener { p -> longPress(LatLon(p.latitude, p.longitude)); true }
            // Tapping a toll plaza dot opens its details. The dots are small, so accept taps a finger-width away.
            m.addOnMapClickListener { p ->
                val pt = m.projection.toScreenLocation(p)
                val r = 28f * context.resources.displayMetrics.density
                val hit = m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), "plaza-dot")
                    .firstOrNull()?.getNumberProperty("idx")?.toInt()
                stopClick(hit)
                hit != null
            }
            // The arrow is sized for the zoom: redraw it when the camera settles.
            m.addOnCameraIdleListener { zoom = m.cameraPosition.zoom }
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

    // Draw routes, plazas and endpoints whenever they change. While navigating, the part already driven is cut off
    // (redrawn every 10 m), and so are the other options and the plazas passed.
    val s = style
    val follow = state.follow
    val drivenM = follow?.let { Math.floor(it.alongM / 10.0) * 10.0 }
    LaunchedEffect(s, state.routes, state.selected, state.from, state.to, state.myLocation == null, drivenM) {
        if (s == null) return@LaunchedEffect
        val selected = state.selectedRoute
        s.getSourceAs<GeoJsonSource>(SRC_ALT)?.setGeoJson(FeatureCollection.fromFeatures(
            if (drivenM != null) emptyList()
            else state.routes.filterIndexed { i, _ -> i != state.selected }.map { Feature.fromGeometry(line(it.raw.points)) }
        ))
        val ahead = selected?.raw?.points?.let { if (drivenM != null) remaining(it, follow!!.alongM) else it }
        s.getSourceAs<GeoJsonSource>(SRC_SELECTED)?.setGeoJson(FeatureCollection.fromFeatures(
            listOfNotNull(ahead?.takeIf { it.size >= 2 }?.let { Feature.fromGeometry(line(it)) })
        ))
        // Only the plazas where the driver stops or pays, not every ramp the route drives past.
        s.getSourceAs<GeoJsonSource>(SRC_PLAZAS)?.setGeoJson(FeatureCollection.fromFeatures(
            selected?.toll?.stops.orEmpty().mapIndexedNotNull { i, stop ->
                if (drivenM != null && stop.hit.alongRouteM - selected!!.tollOffsetM < follow!!.alongM - 20) return@mapIndexedNotNull null
                Feature.fromGeometry(Point.fromLngLat(stop.hit.plaza.lon, stop.hit.plaza.lat)).apply {
                    addNumberProperty("idx", i)
                    addStringProperty("name", stop.hit.plaza.name)
                }
            }
        ))
        val ends = listOfNotNull(
            state.from?.location?.takeIf { drivenM == null }?.let { it to "from" },
            state.to?.location?.let { it to "to" },
        )
        s.getSourceAs<GeoJsonSource>(SRC_ENDS)?.setGeoJson(FeatureCollection.fromFeatures(
            ends.map { (p, kind) -> Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat)).apply { addStringProperty("kind", kind) } }
        ))
    }

    // The user's position, fed from the app's own GPS fixes: an arrow pointing the way the car goes (a dot until the
    // direction is known). While following, keep the camera on the user, heading-up. Keyed on the style too, so a fix
    // that arrived before the layers were ready still shows.
    val following = state.follow != null
    val heading: Double? = state.follow?.bearing ?: state.myBearing?.toDouble()
    LaunchedEffect(s, locationEnabled, state.myLocation, following, cameraRequest, heading, zoom) {
        val m = map ?: return@LaunchedEffect
        if (s == null) return@LaunchedEffect
        val loc = state.myLocation.takeIf { locationEnabled }
        val f = state.follow
        // While following, size the arrow for the zoom the camera is moving to.
        val arrowZoom = if (f != null) followZoom(f) else zoom
        s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(FeatureCollection.fromFeatures(
            listOfNotNull(loc?.takeIf { heading == null }?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })
        ))
        s.getSourceAs<GeoJsonSource>(SRC_ARROW)?.setGeoJson(FeatureCollection.fromFeatures(
            listOfNotNull(loc?.let { l ->
                heading?.let { Feature.fromGeometry(arrow(l, it, ARROW_DP * metresPerDp(arrowZoom, l.lat))) }
            })
        ))
        if (loc == null || f == null) return@LaunchedEffect
        // The user sits in the lower part of the screen, so more of the road ahead is visible.
        val h = mapView.height.toDouble().coerceAtLeast(1.0)
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(loc.lat, loc.lon))
                    .zoom(followZoom(f))
                    .tilt(50.0)
                    .bearing(f.bearing)
                    .padding(0.0, h * 0.35, 0.0, 0.0)
                    .build()
            ),
            900,
        )
    }

    // Camera moves: fit the selected route, or centre on the user.
    LaunchedEffect(map, cameraRequest, state.follow != null, state.selectedRoute?.raw) {
        val m = map ?: return@LaunchedEffect
        if (state.follow != null) return@LaunchedEffect
        val route = state.selectedRoute
        if (route != null && route.raw.points.size >= 2) {
            val bounds = LatLngBounds.Builder().includes(route.raw.points.map { LatLng(it.lat, it.lon) }).build()
            // Flat and north-up (follow mode leaves the map tilted), clear of the search card (top) and the
            // route panel (bottom).
            val h = mapView.height.coerceAtLeast(1)
            m.animateCamera(
                // Top: below the search card and the toll plaza legend.
                CameraUpdateFactory.newLatLngBounds(bounds, 0.0, 0.0, 80, (h * 0.27).toInt(), 80, (h * (bottomCover + 0.04f)).toInt()),
                600,
            )
        } else if (cameraRequest > 0) {
            state.myLocation?.let { m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lon), 14.0), 600) }
        }
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

/** Closer in town, where turns come quickly; further out on expressways and long stretches. */
private fun followZoom(f: FollowState): Double = if (f.next?.onExpressway == true || f.nextInM > 2000) 15.0 else 16.5

private fun line(points: List<LatLon>) = LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) })

/** The route from [alongM] metres to its end: the part still to drive, starting exactly at the car. */
private fun remaining(points: List<LatLon>, alongM: Double): List<LatLon> {
    if (alongM <= 0.0) return points
    var walked = 0.0
    for (i in 0 until points.size - 1) {
        val d = Geo.distanceM(points[i], points[i + 1])
        if (walked + d >= alongM) {
            val f = if (d > 0) (alongM - walked) / d else 0.0
            val a = points[i]
            val b = points[i + 1]
            val cut = LatLon(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
            return listOf(cut) + points.subList(i + 1, points.size)
        }
        walked += d
    }
    return points.takeLast(1)
}

/**
 * A navigation arrow at [at], pointing to [bearing] (degrees clockwise from north), [lengthM] long, as a map polygon.
 * Drawn as geometry rather than an icon: icons need the symbol renderer, which some emulator GPUs don't draw.
 */
private fun arrow(at: LatLon, bearing: Double, lengthM: Double): Polygon {
    val b = Math.toRadians(bearing)
    val cosLat = Math.cos(Math.toRadians(at.lat))
    // Arrow pointing north in metres around its centre: tip, right wing, notch, left wing.
    val shape = listOf(0.0 to 0.5, 0.38 to -0.5, 0.0 to -0.22, -0.38 to -0.5, 0.0 to 0.5)
    val ring = shape.map { (x0, y0) ->
        val x = x0 * lengthM
        val y = y0 * lengthM
        val east = x * Math.cos(b) + y * Math.sin(b)
        val north = -x * Math.sin(b) + y * Math.cos(b)
        Point.fromLngLat(at.lon + east / (111_320.0 * cosLat), at.lat + north / 110_540.0)
    }
    return Polygon.fromLngLats(listOf(ring))
}

/** Metres per screen dp at [zoom] and [lat] (MapLibre tiles are 512 dp wide). */
private fun metresPerDp(zoom: Double, lat: Double): Double =
    78_271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, zoom)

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
        PropertyFactory.circleColor(PLAZA_YELLOW),
        PropertyFactory.circleRadius(8f),
        PropertyFactory.circleStrokeColor("#1F2937"),
        PropertyFactory.circleStrokeWidth(2f),
    ))
    // Plaza names, always drawn: there are only a few, and without them the dots mean nothing.
    s.addLayer(SymbolLayer("plaza-label", SRC_PLAZAS).withProperties(
        PropertyFactory.textAllowOverlap(true),
        PropertyFactory.textIgnorePlacement(true),
        PropertyFactory.textField(Expression.get("name")),
        PropertyFactory.textSize(12f),
        // A font the OpenFreeMap style serves glyphs for; any other name draws empty boxes.
        PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
        PropertyFactory.textOffset(arrayOf(0f, 1.5f)),
        PropertyFactory.textColor("#1F2937"),
        PropertyFactory.textHaloColor("#FFFFFF"),
        PropertyFactory.textHaloWidth(2f),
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
    // A dot until the direction of travel is known (SRC_ME is empty then), then an arrow lying on the road.
    s.addLayer(CircleLayer("me-dot", SRC_ME).withProperties(
        PropertyFactory.circleRadius(8f),
        PropertyFactory.circleColor(BLUE),
        PropertyFactory.circleStrokeColor("#FFFFFF"),
        PropertyFactory.circleStrokeWidth(3f),
        PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
    ))
    s.addSource(GeoJsonSource(SRC_ARROW))
    s.addLayer(FillLayer("me-arrow", SRC_ARROW).withProperties(
        PropertyFactory.fillColor(BLUE),
        PropertyFactory.fillAntialias(true),
    ))
    s.addLayer(LineLayer("me-arrow-edge", SRC_ARROW).withProperties(
        PropertyFactory.lineColor("#FFFFFF"),
        PropertyFactory.lineWidth(2.5f),
        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
    ))
}
