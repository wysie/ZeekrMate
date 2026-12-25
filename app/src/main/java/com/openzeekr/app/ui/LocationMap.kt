package com.openzeekr.app.ui

import android.content.Context
import android.content.Intent
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.openzeekr.app.Deps
import com.openzeekr.app.R
import com.openzeekr.app.net.model.VehicleMapPosition
import com.openzeekr.app.ui.theme.Brand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Free, key-less map (MapLibre GL + OpenFreeMap vector tiles). Two uses:
 *  - [CarMap]: a vehicle marker with optional pan and zoom. Small previews are fixed.
 *  - [ZonePickerMap]: an INTERACTIVE picker - the pin is a fixed centre crosshair and you pan the map under
 *    it to choose a spot, with a live radius circle. Used to add or move a saved location.
 */
private const val OPENFREEMAP_STYLE = "https://tiles.openfreemap.org/styles/liberty"
private const val OPENFREEMAP_DARK_STYLE = "https://tiles.openfreemap.org/styles/dark"
private const val CAR_MARKER_SOURCE = "zeekr-car-marker-source"
private const val CAR_MARKER_HALO_LAYER = "zeekr-car-marker-halo"
private const val CAR_MARKER_DOT_LAYER = "zeekr-car-marker-dot"

private fun syncCarMarker(style: Style, point: LatLng?, visible: Boolean, accentArgb: Int) {
    if (!style.isFullyLoaded) return
    val geoJson = if (visible && point != null) {
        FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)))
    } else {
        FeatureCollection.fromFeatures(emptyArray())
    }
    val existing = style.getSourceAs<GeoJsonSource>(CAR_MARKER_SOURCE)
    if (existing != null) {
        existing.setGeoJson(geoJson)
    } else {
        style.addSource(GeoJsonSource(CAR_MARKER_SOURCE, geoJson))
    }
    if (style.getLayer(CAR_MARKER_HALO_LAYER) == null) {
        style.addLayer(
            CircleLayer(CAR_MARKER_HALO_LAYER, CAR_MARKER_SOURCE).withProperties(
                PropertyFactory.circleRadius(18f),
                PropertyFactory.circleColor(accentArgb),
                PropertyFactory.circleOpacity(0.26f),
            ),
        )
    } else {
        style.getLayerAs<CircleLayer>(CAR_MARKER_HALO_LAYER)
            ?.setProperties(PropertyFactory.circleColor(accentArgb))
    }
    if (style.getLayer(CAR_MARKER_DOT_LAYER) == null) {
        style.addLayer(
            CircleLayer(CAR_MARKER_DOT_LAYER, CAR_MARKER_SOURCE).withProperties(
                PropertyFactory.circleRadius(8.5f),
                PropertyFactory.circleColor(accentArgb),
                PropertyFactory.circleStrokeWidth(2.8f),
                PropertyFactory.circleStrokeColor(android.graphics.Color.WHITE),
            ),
        )
    } else {
        style.getLayerAs<CircleLayer>(CAR_MARKER_DOT_LAYER)
            ?.setProperties(PropertyFactory.circleColor(accentArgb))
    }
}

/** Keep the enclosing page from stealing a map gesture. MapLibre still dispatches its
 * own clicks, multi-touch and accessibility events, including touches on child views. */
private class VehicleMapView(context: android.content.Context) : MapView(context) {
    var interactiveMap = false

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        val action = event.actionMasked
        if (interactiveMap && action == android.view.MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        val handled = super.dispatchTouchEvent(event)
        if (!handled || action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }
}

@Composable
fun CarMap(
    lat: Double?,
    lng: Double?,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    darkMap: Boolean = false,
    showLoadStatus: Boolean = false,
    previewHeight: Dp? = null,
) {
    val style = if (darkMap) OPENFREEMAP_DARK_STYLE else OPENFREEMAP_STYLE
    val ctx = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(ctx)
        VehicleMapView(ctx).apply { onCreate(null) }
    }
    val styled = remember { arrayOfNulls<String>(1) }
    var mapReady by remember(style) { mutableStateOf(false) }
    var mapUnavailable by remember(style) { mutableStateOf(false) }
    var reload by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(style, reload, mapReady, showLoadStatus) {
        if (showLoadStatus && !mapReady) {
            delay(6_000)
            mapUnavailable = true
        }
    }
    DisposableEffect(mapView, style) {
        val loaded = MapView.OnDidFinishLoadingMapListener { mapReady = true; mapUnavailable = false }
        val failed = MapView.OnDidFailLoadingMapListener { mapReady = false; mapUnavailable = true }
        mapView.addOnDidFinishLoadingMapListener(loaded)
        mapView.addOnDidFailLoadingMapListener(failed)
        onDispose {
            mapView.removeOnDidFinishLoadingMapListener(loaded)
            mapView.removeOnDidFailLoadingMapListener(failed)
        }
    }
    BindMapLifecycle(mapView)
    DisposableEffect(mapView, interactive) {
        mapView.interactiveMap = interactive
        onDispose { mapView.parent?.requestDisallowInterceptTouchEvent(false) }
    }
    val lastPosition = remember(mapView) { arrayOfNulls<LatLng>(1) }
    val latestPoint = remember(mapView) { arrayOfNulls<LatLng>(1) }
    val latestInteractive = remember(mapView) { booleanArrayOf(interactive) }
    val accentArgb = Brand.accent.toArgb()
    val latestAccent = remember(mapView) { intArrayOf(accentArgb) }
    val preview = if (previewHeight == null) Modifier else {
        Modifier.height(previewHeight)
    }
    Box(modifier.then(preview)) {
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize()) { mv ->
            val currentPoint = if (lat != null && lng != null) LatLng(lat, lng) else null
            latestPoint[0] = currentPoint
            latestInteractive[0] = interactive
            latestAccent[0] = accentArgb
            mv.getMapAsync { map ->
                // The full location page allows panning; small previews stay fixed on the vehicle.
                map.uiSettings.setAllGesturesEnabled(interactive)
                val targetStyleKey = "$style/$reload"
                if (styled[0] != targetStyleKey) {
                    styled[0] = targetStyleKey
                    map.setStyle(style) { loadedStyle ->
                        syncCarMarker(loadedStyle, latestPoint[0], latestInteractive[0], latestAccent[0])
                    }
                } else {
                    map.getStyle { loadedStyle ->
                        syncCarMarker(loadedStyle, latestPoint[0], latestInteractive[0], latestAccent[0])
                    }
                }
                // Recomposition alone should never undo a pan.
                if (currentPoint != null && lastPosition[0] != currentPoint) {
                    lastPosition[0] = currentPoint
                    map.moveCamera(CameraUpdateFactory.newLatLngZoom(currentPoint, 15.5))
                }
            }
        }
        if (showLoadStatus && !mapReady) {
            Box(Modifier.matchParentSize().background(Brand.surface2)) {
                if (lat != null && lng != null) {
                    if (mapUnavailable) androidx.compose.material3.TextButton(
                        onClick = { mapUnavailable = false; reload++ },
                        modifier = Modifier.align(if (previewHeight != null) Alignment.Center else Alignment.BottomCenter)
                            .padding(4.dp),
                    ) { Text(stringResource(R.string.location_retry_map)) } else if (previewHeight != null) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center).size(22.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
        if (interactive && mapReady && lat != null && lng != null) {
            androidx.compose.material3.FilledIconButton(
                onClick = { mapView.getMapAsync { it.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), 15.5)) } },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            ) { Icon(Icons.Filled.MyLocation, stringResource(R.string.location_recenter)) }
        }
        if (!interactive && lat != null && lng != null && (previewHeight == null || mapReady)) {
            // Pin: tip sits at the map centre (offset up by half its height).
            Icon(
                Icons.Filled.LocationOn, contentDescription = stringResource(R.string.map_cd_car_location),
                tint = Brand.accent,
                modifier = Modifier.align(Alignment.Center).size(38.dp).offset(y = (-19).dp),
            )
        }
    }
}

/**
 * Interactive zone picker. The crosshair is FIXED at the centre; you pan the map under it to position it.
 * [onCenterChange] reports the LatLng under the crosshair as you move, and a circle shows [radiusMeters]
 * (sized from the map's metres-per-pixel at the current latitude/zoom, so it stays geographically honest).
 */
@Composable
fun ZonePickerMap(
    initialLat: Double?,
    initialLng: Double?,
    radiusMeters: Double,
    onCenterChange: (lat: Double, lng: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(ctx)
        VehicleMapView(ctx).apply { interactiveMap = true; onCreate(null) }
    }
    val style = if (Brand.isDark) OPENFREEMAP_DARK_STYLE else OPENFREEMAP_STYLE
    val centerChanged by androidx.compose.runtime.rememberUpdatedState(onCenterChange)
    val appliedStyle = remember { arrayOfNulls<String>(1) }
    val inited = remember { booleanArrayOf(false) }
    var metersPerPixel by remember { mutableStateOf(0.0) }
    BindMapLifecycle(mapView)
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize()) { mv ->
            mv.getMapAsync { map ->
                if (appliedStyle[0] != style) {
                    appliedStyle[0] = style
                    map.setStyle(style)
                }
                if (inited[0]) return@getMapAsync
                inited[0] = true
                map.uiSettings.setAllGesturesEnabled(true)
                val hasStart = initialLat != null && initialLng != null
                map.moveCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(initialLat ?: 0.0, initialLng ?: 0.0), if (hasStart) 16.0 else 2.0,
                    ),
                )
                map.addOnCameraIdleListener {
                    val c = map.cameraPosition.target ?: return@addOnCameraIdleListener
                    metersPerPixel = runCatching { map.projection.getMetersPerPixelAtLatitude(c.latitude) }.getOrDefault(0.0)
                    // MapLibre can emit idle for its initial world view before the user pans.
                    if (hasStart || c.latitude != 0.0 || c.longitude != 0.0) {
                        centerChanged(c.latitude, c.longitude)
                    }
                }
            }
        }
        // Radius circle around the centre (behind the crosshair).
        val px = if (metersPerPixel > 0.0) (radiusMeters / metersPerPixel).toFloat() else 0f
        if (px > 1f) Canvas(Modifier.matchParentSize()) {
            drawCircle(color = Brand.accent.copy(alpha = 0.12f), radius = px, center = center)
            drawCircle(color = Brand.accent, radius = px, center = center, style = Stroke(width = 2.dp.toPx()))
        }
        // Fixed centre crosshair = the chosen location.
        Icon(
            Icons.Filled.LocationOn, contentDescription = stringResource(R.string.map_cd_zone_centre),
            tint = Brand.accent,
            modifier = Modifier.align(Alignment.Center).size(38.dp).offset(y = (-19).dp),
        )
    }
}

/**
 * Hand off turn-by-turn navigation to the phone's nav app (free): Google Maps
 * navigation intent first, plain geo: fallback otherwise.
 */
fun navigateToCar(context: Context, lat: Double, lng: Double, label: String = context.getString(R.string.map_my_zeekr)) {
    val nav = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lng"))
        .setPackage("com.google.android.apps.maps")
    val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$lat,$lng(${Uri.encode(label)})"))
    runCatching { context.startActivity(nav) }
        .recoverCatching { context.startActivity(geo) }
}

/** Where the car last reported itself: [pos] is latitude to longitude, [updatedAt] the snapshot's epoch ms. */
internal val com.openzeekr.app.net.model.VehicleLocationIssue.label: Int get() = when (this) {
    com.openzeekr.app.net.model.VehicleLocationIssue.PRIVACY -> R.string.location_privacy
    com.openzeekr.app.net.model.VehicleLocationIssue.SERVICES_OFF -> R.string.location_services_off
    com.openzeekr.app.net.model.VehicleLocationIssue.LOCATOR_OFF -> R.string.location_locator_off
    com.openzeekr.app.net.model.VehicleLocationIssue.PHONE_LOCATION_OFF -> R.string.location_phone_off
    com.openzeekr.app.net.model.VehicleLocationIssue.SERVICE -> R.string.location_service_failure
}

internal class CarLocation(val position: VehicleMapPosition?, val updatedAt: Long?, val issue: com.openzeekr.app.net.model.VehicleLocationIssue?) {
    val pos get() = position?.coordinates
}

/** Show the last reported position and request a new report when the map opens. */
@Composable
internal fun rememberCarLocation(deps: Deps): CarLocation {
    val cfg by deps.config.config.collectAsState()
    val snapshot by deps.vehicleState.snapshot.collectAsState()
    val reading = snapshot?.takeIf { it.vin == cfg.vin }
    val status = reading?.status
    val ctx = LocalContext.current
    val selection = com.openzeekr.app.widget.WidgetSelection.from(cfg)
    val revision by com.openzeekr.app.widget.WidgetVehicle.revision.collectAsState()
    val restriction = remember(selection, revision) { selection?.let { com.openzeekr.app.widget.WidgetVehicle.locationRestriction(ctx, it) } }
    val issue = restriction ?: com.openzeekr.app.net.model.VehicleLocationIssue.fromService(reading?.error)
    LaunchedEffect(selection) {
        if (selection != null) {
            val state = (deps.control.controlState(selection.vin) as? com.openzeekr.app.remote.CallResult.Ok)?.value
            if (state != null && selection == com.openzeekr.app.widget.WidgetSelection.from(deps.config.current())) {
                com.openzeekr.app.widget.WidgetVehicle.rememberControlState(ctx, selection, state)
                com.openzeekr.app.widget.QuickActionWidget.refreshAll(ctx)
            }
        }
    }
    LaunchedEffect(cfg.vin) { deps.vehicleState.foregroundRefresh.request(com.openzeekr.app.remote.VehicleReading.STATUS) }
    val position = if (issue?.suppressCachedPosition == true) null else VehicleMapPosition.fromReport(status?.basicVehicleStatus?.position)
    return CarLocation(position, status?.updateTime, issue)
}

/** Reverse-geocode cache (rounded lat,lon -> address line), kept for the life of the process. */
private val carAddressCache = ConcurrentHashMap<String, String>()

/**
 * The street address of [pos] from the phone's own geocoder, or null while it resolves, when the phone has no
 * geocoder, or when it finds nothing. Used by the Studio Location page, which falls back to the coordinates.
 */
@Composable
internal fun rememberCarAddress(pos: Pair<Double, Double>?): String? =
    rememberCarAddress(LocalContext.current, pos)

internal fun carAddressKey(pos: Pair<Double, Double>, locale: Locale): String =
    "${locale.toLanguageTag()}|${"%.4f,%.4f".format(Locale.US, pos.first, pos.second)}"

/** The widget supplies its own context and avoids new lookups while the car is moving. */
@Composable
internal fun rememberCarAddress(
    context: Context,
    pos: Pair<Double, Double>?,
    allowLookup: Boolean = true,
): String? {
    if (pos == null) return null
    val locale = Locale.getDefault()
    val key = carAddressKey(pos, locale)
    var label by remember(key) { mutableStateOf(carAddressCache[key]) }
    LaunchedEffect(key, allowLookup) {
        if (label == null && allowLookup) label = resolveCarAddress(context, pos, locale)
    }
    return label
}

private val addressLookup = Mutex()

internal suspend fun resolveCarAddress(context: Context, pos: Pair<Double, Double>, locale: Locale): String? {
    val key = carAddressKey(pos, locale)
    carAddressCache[key]?.let { return it }
    if (!Geocoder.isPresent()) return null
    return addressLookup.withLock {
        carAddressCache[key]?.let { return@withLock it }
        val geocoder = Geocoder(context, locale)
        val address: Address? = try {
            if (Build.VERSION.SDK_INT >= 33) withTimeoutOrNull(3_000L) {
                suspendCancellableCoroutine { continuation ->
                    geocoder.getFromLocation(pos.first, pos.second, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) = continuation.resume(addresses.firstOrNull())
                        override fun onError(errorMessage: String?) = continuation.resume(null)
                    })
                }
            } else withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(pos.first, pos.second, 1)?.firstOrNull()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (address == null) return@withLock null
        val line = address.getAddressLine(0)?.trim()
        val local = address.countryName?.let { line?.removeSuffix(it)?.trimEnd(' ', ',') } ?: line
        val label = local?.takeIf { it.isNotBlank() } ?: address.thoroughfare ?: address.locality
        label?.takeIf { it.isNotBlank() }?.also { carAddressCache[key] = it }
    }
}

/** When the car's status was taken, the way the phone writes times: the time alone today, date and time otherwise. */
internal fun formatLocationTime(context: Context, epochMs: Long): String {
    val flags = if (DateUtils.isToday(epochMs)) DateUtils.FORMAT_SHOW_TIME
    else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, epochMs, flags)
}

/** "Where's my car" - the map centred on the last reported vehicle position. */
@Composable
fun CarLocationSection(deps: Deps, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val location = rememberCarLocation(deps)
    val pos = location.pos
    CockpitCard(modifier) {
        SectionHeader(stringResource(R.string.map_wheres_my_car))
        location.issue?.let { Text(stringResource(it.label)) }
        if (location.position?.approximate == true) Text(stringResource(R.string.location_approximate))
        Box(Modifier.fillMaxWidth().height(190.dp).clip(MaterialTheme.shapes.small)) {
            CarMap(pos?.first, pos?.second, Modifier.matchParentSize())
        }
        if (pos != null) PrimaryButton(stringResource(R.string.map_navigate_to_car), Modifier.fillMaxWidth(), tint = Brand.good) { navigateToCar(ctx, pos.first, pos.second) }
        else GhostButton(stringResource(R.string.map_location_unavailable), Modifier.fillMaxWidth(), enabled = false, tint = Brand.muted) {}
    }
}

/** A map can remain composed while the activity is in the background. */
@Composable
private fun BindMapLifecycle(view: MapView) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(view) {
        val app = view.context.applicationContext
        val memory = object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(config: android.content.res.Configuration) = Unit
            override fun onLowMemory() = view.onLowMemory()
            override fun onTrimMemory(level: Int) {
                if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) view.onLowMemory()
            }
        }
        app.registerComponentCallbacks(memory)
        onDispose {
            app.unregisterComponentCallbacks(memory)
            view.onDestroy()
        }
    }
    DisposableEffect(view, owner) {
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            var started = false
            var resumed = false
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                if (!started) view.onStart()
                started = true
            }
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                if (!resumed) view.onResume()
                resumed = true
            }
            override fun onPause(owner: androidx.lifecycle.LifecycleOwner) {
                if (resumed) view.onPause()
                resumed = false
            }
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                onPause(owner)
                if (started) view.onStop()
                started = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            observer.onStop(owner)
        }
    }
}
