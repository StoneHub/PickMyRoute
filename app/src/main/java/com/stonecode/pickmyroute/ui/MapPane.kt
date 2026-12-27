package com.stonecode.pickmyroute.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.stonecode.pickmyroute.core.Box
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.ROAD_CLASSES
import com.stonecode.pickmyroute.core.RoadLine
import com.stonecode.pickmyroute.core.Roads
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.Stretch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory as P
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

fun styleUrl(dark: Boolean) = "https://tiles.openfreemap.org/styles/" + if (dark) "fiord" else "liberty"

/** What should be on the map right now. */
data class Drawn(
    val route: Route? = null,
    val roads: List<Stretch> = emptyList(),
    val selected: Stretch? = null,
    val start: LatLon? = null,
    val finish: LatLon? = null,
    val pin: LatLon? = null,
    val here: LatLon? = null,
    /** Set while driving: which way the arrow points. */
    val heading: Double? = null,
    val wayBack: List<LatLon> = emptyList(),
)

/** The one map, shared by planning and driving. */
@Stable
class MapHandle {
    internal var map by mutableStateOf<MapLibreMap?>(null)
    internal var style by mutableStateOf<Style?>(null)

    /** Goes up whenever the camera moves, so overlays know to redraw. */
    var moves by mutableIntStateOf(0)
        internal set
    var touched by mutableIntStateOf(0)
        internal set
    internal var density = 1f
    internal var width = 0
    internal var height = 0

    /** In the truck: the part of the map its cards leave open, in pixels. */
    internal var open by mutableStateOf<Rect?>(null)

    val ready get() = style != null
    val center: LatLon? get() = map?.cameraPosition?.target?.let { LatLon(it.latitude, it.longitude) }

    fun metersPerDp(): Double = (map?.let { it.projection.getMetersPerPixelAtLatitude(it.cameraPosition.target?.latitude ?: 0.0) } ?: 1.0) * density

    fun screen(p: LatLon): Offset? = map?.projection?.toScreenLocation(LatLng(p.lat, p.lon))?.let { Offset(it.x, it.y) }

    fun ground(o: Offset): LatLon? = map?.projection?.fromScreenLocation(PointF(o.x, o.y))?.let { LatLon(it.latitude, it.longitude) }

    /** How far a road picked at [at] may run: the open part of the map, or the whole screen for a spot outside that. */
    fun viewFor(at: LatLon): Box? = openView()?.takeIf { at in it } ?: openView(0, 0, 0)

    /** The part of the map the driver can see and reach, between the search bar and the sheet. */
    private fun openView(topDp: Int = 90, bottomDp: Int = 230, sideDp: Int = 28): Box? {
        val corners = listOf(
            Offset(sideDp * density, topDp * density), Offset(width - sideDp * density, topDp * density),
            Offset(sideDp * density, height - bottomDp * density), Offset(width - sideDp * density, height - bottomDp * density),
        ).map { ground(it) ?: return null }
        return Box(corners.minOf { it.lat }, corners.minOf { it.lon }, corners.maxOf { it.lat }, corners.maxOf { it.lon })
    }

    /** The road pieces the map has loaded, straight from its own data. */
    fun roads(): Roads {
        val m = map ?: return Roads(emptyList(), emptyList(), 1.0)
        val source = style?.getSourceAs<VectorSource>("openmaptiles")
        val zoom = floor(m.cameraPosition.zoom).coerceIn(0.0, 14.0)
        val detail = 40_075_016.0 * cos((m.cameraPosition.target?.latitude ?: 0.0) * PI / 180) / 2.0.pow(zoom) / 4096
        fun read(layer: String) = source?.querySourceFeatures(arrayOf(layer), null).orEmpty().flatMap { it.toRoadLines() }
        return Roads(read("transportation"), read("transportation_name").filter { it.label != null }, detail)
    }

    /** Shows all of [points], north up, clear of the search bar and the card. */
    fun fit(points: List<LatLon>, topDp: Int = 150, bottomDp: Int = 310) {
        if (points.isEmpty()) return
        if (points.size == 1) return look(points[0], 13.0)
        val m = map ?: return
        val bounds = LatLngBounds.Builder().includes(points.map { LatLng(it.lat, it.lon) }).build()
        fun px(dp: Int) = (dp * density).toInt()
        val clear = open?.let { intArrayOf(it.left + px(30), it.top + px(30), width - it.right + px(30), height - it.bottom + px(30)) }
            ?: intArrayOf(px(40), px(topDp), px(40), px(bottomDp))
        val zoom = m.getCameraForLatLngBounds(bounds, clear, 0.0, 0.0)?.zoom ?: return
        val camera = CameraPosition.Builder().target(bounds.center).zoom(minOf(zoom, 16.0)).bearing(0.0).tilt(0.0)
            .padding(clear.map(Int::toDouble).toDoubleArray()).build()
        m.animateCamera(CameraUpdateFactory.newCameraPosition(camera), 600)
    }

    fun look(at: LatLon, zoom: Double? = null) {
        val m = map ?: return
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder(m.cameraPosition).target(LatLng(at.lat, at.lon)).tilt(0.0).bearing(0.0)
                    .padding(0.0, 0.0, 0.0, 0.0).zoom(zoom ?: maxOf(m.cameraPosition.zoom, 12.0)).build(),
            ),
            600,
        )
    }

    /** Behind the car, looking ahead, with the car low on the screen. */
    fun follow(at: LatLon, heading: Double, speed: Double) {
        val zoom = (17.2 - speed / 14).coerceIn(15.0, 17.0)
        val open = open ?: Rect(0, 0, width, height)
        map?.easeCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(LatLng(at.lat, at.lon)).bearing(heading).tilt(50.0).zoom(zoom)
                    .padding(open.left.toDouble(), open.top + open.height() * 0.35, (width - open.right).toDouble(), (height - open.bottom).toDouble()).build(),
            ),
            950, false,
        )
    }
}

private val DRIVABLE = ROAD_CLASSES.toSet()

private fun Feature.toRoadLines(): List<RoadLine> {
    fun text(key: String) = if (hasNonNullValueForProperty(key)) getProperty(key).asString else null
    val roadClass = text("class")?.takeIf { it in DRIVABLE } ?: return emptyList()
    val lines = when (val g = geometry()) {
        is LineString -> listOf(g.coordinates())
        is MultiLineString -> g.coordinates()
        else -> emptyList()
    }
    return lines.filter { it.size > 1 }.map { line ->
        RoadLine(
            line.map { LatLon(it.latitude(), it.longitude()) }, roadClass,
            text("name"), text("ref"), text("network"), text("brunnel") == "bridge",
        )
    }
}

@Composable
fun MapPane(
    handle: MapHandle,
    drawn: Drawn,
    modifier: Modifier = Modifier,
    dark: Boolean = isSystemInDarkTheme(),
    /** Draws into the window itself. The truck's screen can't show a map that has a layer of its own. */
    flat: Boolean = false,
    onTap: (LatLon) -> Unit = {},
    onHold: (LatLon) -> Unit = {},
) {
    val context = LocalContext.current
    val view = remember { MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(flat)).apply { onCreate(null) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    handle.density = LocalDensity.current.density
    val taps = remember { arrayOf(onTap, onHold) }
    taps[0] = onTap
    taps[1] = onHold

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        view.getMapAsync { map ->
            handle.map = map
            map.prefetchZoomDelta = 0 // Its rough far-out shapes would come back from roads() too.
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isTiltGesturesEnabled = false
            map.uiSettings.isCompassEnabled = false
            map.uiSettings.isLogoEnabled = false
            map.uiSettings.isAttributionEnabled = false
            map.addOnCameraMoveListener { handle.moves++ }
            map.addOnCameraIdleListener { handle.moves++ }
            map.addOnCameraMoveStartedListener { if (it == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) handle.touched++ }
            map.addOnMapClickListener { taps[0](LatLon(it.latitude, it.longitude)); true }
            map.addOnMapLongClickListener { taps[1](LatLon(it.latitude, it.longitude)); true }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            view.onPause()
            view.onStop()
            handle.map = null
            handle.style = null
            view.onDestroy()
        }
    }

    LaunchedEffect(handle.map, dark) {
        val map = handle.map ?: return@LaunchedEffect
        handle.style = null
        map.setStyle(styleUrl(dark)) { style ->
            style.addDriveLayers(dark, handle.density)
            handle.style = style
        }
    }
    LaunchedEffect(handle.style, drawn) { handle.style?.show(drawn) }

    AndroidView(
        factory = { view },
        modifier = modifier,
        update = { },
        onRelease = { },
    )
    DisposableEffect(view) {
        val listener = android.view.View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            handle.width = v.width
            handle.height = v.height
            handle.moves++
        }
        view.addOnLayoutChangeListener(listener)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
}

private fun Style.addDriveLayers(dark: Boolean, density: Float) {
    // The night map hides its roads, and roads are what you're here to pick.
    if (dark) {
        layers.filterIsInstance<LineLayer>()
            .filter { it.sourceLayer == "transportation" && it.id.startsWith("highway") && "casing" !in it.id && "path" !in it.id }
            .forEach { it.setProperties(P.lineColor(NightRoad.toArgb()), P.lineOpacity(1f)) }
    }
    // Over every road and field, under the labels. Some styles start their labels in the middle of the roads.
    val underLabels = layers.drop(layers.indexOfLast { it is LineLayer || it is FillLayer } + 1).firstOrNull { it is SymbolLayer }?.id
    fun line(id: String, color: Color, width: Float, opacity: Float = 1f, dash: Array<Float>? = null) {
        addSource(GeoJsonSource(id))
        val layer = LineLayer(id, id).withProperties(
            P.lineColor(color.toArgb()), P.lineWidth(width), P.lineOpacity(opacity),
            P.lineCap(Property.LINE_CAP_ROUND), P.lineJoin(Property.LINE_JOIN_ROUND),
        )
        dash?.let { layer.setProperties(P.lineDasharray(it)) }
        if (underLabels != null) addLayerBelow(layer, underLabels) else addLayer(layer)
    }
    line("links", if (dark) LinkedDark else Linked, 5f)
    line("glow", Picked, 18f, 0.3f)
    line("edge", if (dark) Color(0xFF171A1E) else Color.White, 11f)
    line("roads", Picked, 7.5f)
    line("back", if (dark) Color(0xFFB9A5FF) else Ink, 5f, dash = arrayOf(0.1f, 2f))

    fun dot(id: String, fill: Color, ring: Color, radius: Float) {
        addSource(GeoJsonSource(id))
        addLayer(
            CircleLayer(id, id).withProperties(
                P.circleRadius(radius), P.circleColor(fill.toArgb()), P.circleStrokeColor(ring.toArgb()), P.circleStrokeWidth(3f),
            ),
        )
    }
    dot("start", Color.White, Linked, 6f)
    dot("finish", Color(0xFF1B1F24), Color.White, 8f)
    dot("pin", Ink, Color.White, 9f)
    dot("here", Here, Color.White, 8f)

    addImage("pickmyroute-car", arrow(density)) // The map style has its own "arrow".
    addSource(GeoJsonSource("car"))
    addLayer(
        SymbolLayer("car", "car").withProperties(
            P.iconImage("pickmyroute-car"), P.iconAllowOverlap(true), P.iconIgnorePlacement(true),
            P.iconRotate(org.maplibre.android.style.expressions.Expression.get("heading")),
            P.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), P.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
        ),
    )
}

private fun arrow(density: Float): Bitmap {
    val size = (52 * density).toInt()
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val s = size / 52f
    val shape = Path().apply {
        moveTo(26 * s, 5 * s); lineTo(43 * s, 45 * s); lineTo(26 * s, 36 * s); lineTo(9 * s, 45 * s); close()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    Canvas(bitmap).apply {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 7 * s
        paint.color = android.graphics.Color.WHITE
        drawPath(shape, paint)
        paint.style = Paint.Style.FILL
        paint.color = Here.toArgb()
        drawPath(shape, paint)
    }
    return bitmap
}

private fun Style.show(d: Drawn) {
    fun lines(id: String, lines: List<List<LatLon>>) = getSourceAs<GeoJsonSource>(id)?.setGeoJson(
        FeatureCollection.fromFeatures(
            lines.filter { it.size > 1 }.map { l -> Feature.fromGeometry(LineString.fromLngLats(l.map { Point.fromLngLat(it.lon, it.lat) })) },
        ),
    )
    fun dot(id: String, at: LatLon?) = getSourceAs<GeoJsonSource>(id)?.setGeoJson(
        FeatureCollection.fromFeatures(listOfNotNull(at?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })),
    )
    val route = d.route
    if (route == null) {
        lines("links", emptyList())
        lines("roads", d.roads.map { it.points })
        lines("edge", d.roads.map { it.points })
    } else {
        val picked = route.roads.map { route.line.slice(it.from, it.to) }
        lines("links", listOf(route.line.points))
        lines("roads", picked)
        lines("edge", picked)
    }
    lines("glow", listOfNotNull(d.selected?.points))
    lines("back", listOf(d.wayBack))
    dot("start", d.start)
    dot("finish", d.finish)
    dot("pin", d.pin)
    dot("here", d.here.takeIf { d.heading == null })
    getSourceAs<GeoJsonSource>("car")?.setGeoJson(
        FeatureCollection.fromFeatures(
            listOfNotNull(
                d.here?.takeIf { d.heading != null }?.let {
                    Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)).apply { addNumberProperty("heading", d.heading) }
                },
            ),
        ),
    )
}
