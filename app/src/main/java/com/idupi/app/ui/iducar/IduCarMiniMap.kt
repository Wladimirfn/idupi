package com.idupi.app.ui.iducar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.nav.IduCarActiveRoute
import com.idupi.app.data.vehicle.nav.IduCarRouteSession
import kotlinx.coroutines.delay

/**
 * R6 live mini map for the projected IDUCar home. Renders a Leaflet /
 * OpenStreetMap page in a WebView, follows the phone's GPS fixes by pushing
 * JavaScript into the already loaded page, and keeps the small map view-only
 * while the car moves.
 *
 * R9f: a tap on the map toggles the home's focus mode instead of opening the
 * navigation app. Repeated taps inside [IduCarMapFocusPolicy.TAP_DEBOUNCE_MS]
 * are ignored (one physical tap fired twice in the drive log). The map also
 * zooms in by itself after the car really starts moving, and returns to the
 * overview when the route ends or the car stays parked; both decisions live in
 * the pure [IduCarMapZoomPolicy].
 *
 * R9g: in focus mode the transparent tap layer is gone, so Leaflet receives
 * drags and pinches even while moving. A plain Leaflet click (suppressed after
 * a drag) leaves focus through a JavaScript bridge. A manual pan or zoom pauses
 * follow and auto zoom ([IduCarMapFollowPolicy]); the round "Recentrar" control
 * returns to the car at the driving zoom, and 20 s without a gesture recenters
 * by itself while moving. The auto zoom now also centres the car.
 *
 * Lifecycle: the WebView is destroyed on dispose (projected display going
 * away), and location updates are removed at the same time.
 */
@Composable
internal fun IduCarMiniMap(
    modifier: Modifier = Modifier,
    bus: IduCarSignalBus,
    palette: CockpitPalette,
    nightMode: Boolean,
    drivingState: IduCarDrivingState,
    onRequestLocationPermission: () -> Unit,
    focused: Boolean = false,
    onMapTap: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // R9f: the whole map is one tap target; no ripple across the map tile.
    val mapTapInteraction = remember { MutableInteractionSource() }
    var lastMapTapElapsedMs by remember { mutableLongStateOf(NO_MAP_TAP) }
    val currentOnMapTap by rememberUpdatedState(onMapTap)

    var fineGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)) }
    var coarseGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    // Re-read the grant when the owner comes back from the phone permission screen.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                fineGranted = hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                coarseGranted = hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val access = IduCarMiniMapPolicy.access(fineGranted, coarseGranted)

    // Ask once when the map first appears without any location grant. The
    // projected surface cannot show a dialog, so the platform seam routes this
    // to the phone (same as the microphone request).
    var requestedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(access) {
        if (IduCarMiniMapPolicy.shouldRequestOnFirstShow(access) && !requestedOnce) {
            requestedOnce = true
            onRequestLocationPermission()
        }
    }

    val snapshot by bus.snapshot.collectAsState()
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMillis = System.currentTimeMillis()
        }
    }
    val speedKmh = snapshot.fresh(IduCarSignal.SPEED_KMH, nowMillis)?.value
    val moving = IduCarMiniMapPolicy.isMoving(speedKmh, drivingState)
    // R9f: the own route decides one auto-zoom exit; the policy owns the
    // hysteresis between the overview and the street zoom.
    val activeRoute by IduCarRouteSession.active.collectAsState()
    val routeActive = activeRoute != null
    var zoomState by remember { mutableStateOf(IduCarMapZoomState()) }
    // R9g: follow pauses on a manual pan/zoom and resumes with the recenter
    // control or after 20 s idle while moving.
    var followState by remember { mutableStateOf(IduCarMapFollowPolicy.reset()) }
    var recenterRequestId by remember { mutableLongStateOf(0L) }
    var recenterZoom by remember { mutableStateOf(IduCarMapZoomPolicy.NORMAL_ZOOM) }

    LaunchedEffect(focused) {
        followState = IduCarMapFollowPolicy.reset()
    }
    LaunchedEffect(nowMillis, focused, moving) {
        if (!focused || !moving) return@LaunchedEffect
        val decision = IduCarMapFollowPolicy.step(
            state = followState,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            moving = true,
        )
        if (decision.state != followState) followState = decision.state
        if (decision.recenter) {
            recenterZoom = IduCarMapZoomPolicy.STREETS_ZOOM
            recenterRequestId += 1L
        }
    }
    LaunchedEffect(nowMillis, speedKmh, routeActive, followState.following) {
        // R9g: a manual pan/zoom pauses the auto zoom as well as position
        // follow; the recenter control resumes both.
        if (!followState.following) return@LaunchedEffect
        zoomState = IduCarMapZoomPolicy.step(
            state = zoomState,
            nowElapsedMs = SystemClock.elapsedRealtime(),
            speedKmh = speedKmh,
            routeActive = routeActive,
        )
    }

    val handleMapTap: () -> Unit = {
        val now = SystemClock.elapsedRealtime()
        val last = lastMapTapElapsedMs.takeIf { it != NO_MAP_TAP }
        if (IduCarMapFocusPolicy.shouldHandleTap(last, now)) {
            lastMapTapElapsedMs = now
            currentOnMapTap()
        }
    }
    val handleMapInteraction: () -> Unit = {
        followState = IduCarMapFollowPolicy.onUserInteraction(
            state = followState,
            nowElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (access != IduCarMiniMapAccess.MISSING) {
            MapSurface(
                nightMode = nightMode,
                focused = focused,
                moving = moving,
                following = followState.following,
                activeRoute = activeRoute,
                streetsZoomed = zoomState.streetsZoomed,
                recenterRequestId = recenterRequestId,
                recenterZoom = recenterZoom,
                onMapTap = handleMapTap,
                onMapInteraction = handleMapInteraction,
            )
            // R9f: outside focus, the transparent layer takes every gesture
            // and a tap toggles the focus mode. In focus mode it is gone, so
            // Leaflet receives drags and pinches; a plain click leaves focus
            // through the JavaScript bridge. A repeated tap inside 600 ms is
            // ignored: one physical tap fired twice.
            if (!focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = mapTapInteraction,
                            indication = null,
                            onClick = handleMapTap,
                        ),
                )
            }
        }

        when (access) {
            IduCarMiniMapAccess.MISSING -> PermissionCard(
                palette = palette,
                onRequest = onRequestLocationPermission,
            )

            IduCarMiniMapAccess.COARSE_ONLY -> CoarseHint(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
                palette = palette,
                onOpenAppSettings = { openAppLocationSettings(context) },
            )

            IduCarMiniMapAccess.PRECISE -> Unit
        }

        if (access != IduCarMiniMapAccess.MISSING) {
            if (focused && !followState.following) {
                // The speed chip takes the bottom-end corner while focused,
                // so the recenter control lives in the top-end corner.
                RecenterButton(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                    palette = palette,
                    onClick = {
                        followState = IduCarMapFollowPolicy.recenter(followState)
                        recenterZoom = if (moving) {
                            IduCarMapZoomPolicy.STREETS_ZOOM
                        } else {
                            IduCarMapZoomPolicy.NORMAL_ZOOM
                        }
                        recenterRequestId += 1L
                    },
                )
            } else if (!focused && moving) {
                // View-only small map: the tap opens the focus view, never the
                // navigation app while driving.
                MapChip(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    text = "Toca para ampliar el mapa",
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun MapSurface(
    nightMode: Boolean,
    focused: Boolean,
    moving: Boolean,
    following: Boolean,
    activeRoute: IduCarActiveRoute?,
    streetsZoomed: Boolean,
    recenterRequestId: Long,
    recenterZoom: Int,
    onMapTap: () -> Unit,
    onMapInteraction: () -> Unit,
) {
    val context = LocalContext.current
    var pageReady by remember { mutableStateOf(false) }
    var point by remember { mutableStateOf<IduCarMiniMapPoint?>(null) }
    var headingDeg by remember { mutableStateOf<Float?>(null) }
    var positionedOnce by remember { mutableStateOf(false) }
    // R8: last position actually pushed into the page, for the throttle.
    var lastPush by remember { mutableStateOf<IduCarPositionPush?>(null) }
    // R9f: Leaflet must re-measure after the focus animation resizes the view.
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val latestPoint = rememberUpdatedState(point)
    val latestTap = rememberUpdatedState(onMapTap)
    val latestInteraction = rememberUpdatedState(onMapInteraction)
    // R7c: the own route from "llévame a X", drawn GTA style once it arrives.

    // Open the page on the freshest fix the phone already has, so the map never
    // flashes the built-in default city before GPS answers.
    val start = remember(context) { freshestLastKnown(context) }
    val webView = remember(context) {
        createMapWebView(
            context = context,
            nightMode = nightMode,
            start = start,
            onPageReady = { pageReady = true },
            onMapTap = { latestTap.value() },
            onMapInteraction = { latestInteraction.value() },
        )
    }
    val released = remember(webView) { mutableStateOf(false) }

    // Location updates feed the page directly; the WebView never asks the
    // browser for geolocation (a car surface cannot grant it).
    DisposableEffect(context, webView) {
        val manager = context.getSystemService(LocationManager::class.java)
        var lastFix: Location? = null
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!IduCarMiniMapPolicy.isValidFix(location.latitude, location.longitude)) return
                val previous = lastFix
                val distance = previous?.let {
                    IduCarMiniMapPolicy.distanceMeters(
                        it.latitude,
                        it.longitude,
                        location.latitude,
                        location.longitude,
                    )
                }
                val computed = if (
                    previous != null &&
                    distance != null &&
                    distance >= IduCarMiniMapPolicy.BEARING_MIN_DISTANCE_M
                ) {
                    IduCarMiniMapPolicy.bearingBetween(
                        previous.latitude,
                        previous.longitude,
                        location.latitude,
                        location.longitude,
                    )
                } else {
                    null
                }
                val locationSpeedKmh = if (location.hasSpeed()) location.speed * 3.6f else null
                val heading = IduCarMiniMapPolicy.resolveHeading(
                    locationBearingDeg = if (location.hasBearing()) location.bearing else null,
                    computedBearingDeg = computed,
                    speedKmh = locationSpeedKmh,
                )
                if (lastFix == null) {
                    // Rounded: enough to tell the city apart in a bug report.
                    Log.i(
                        TAG,
                        "first fix provider=${location.provider} " +
                            "lat=%.2f lon=%.2f acc=%.0fm".format(location.latitude, location.longitude, location.accuracy),
                    )
                }
                lastFix = location
                webView.post {
                    point = IduCarMiniMapPoint(location.latitude, location.longitude)
                    headingDeg = heading
                }
            }

            override fun onProviderEnabled(provider: String) = Unit

            override fun onProviderDisabled(provider: String) = Unit

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }

        runCatching {
            if (manager != null) {
                // Start from the freshest fix any provider has, then follow GPS
                // (or the network when GPS is off).
                val providers = listOf(
                    LocationManager.FUSED_PROVIDER,
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                ).filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
                providers
                    .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                    .maxByOrNull { it.elapsedRealtimeNanos }
                    ?.let(listener::onLocationChanged)
                val follow = if (LocationManager.GPS_PROVIDER in providers) {
                    LocationManager.GPS_PROVIDER
                } else {
                    providers.firstOrNull()
                }
                if (follow != null) {
                    manager.requestLocationUpdates(follow, 1_000L, 2f, listener, Looper.getMainLooper())
                }
                Log.i(TAG, "location providers=$providers following=$follow")
            }
        }.onFailure { Log.w(TAG, "location updates unavailable", it) }

        onDispose {
            runCatching { manager?.removeUpdates(listener) }
            lastFix = null
        }
    }

    DisposableEffect(webView) {
        onDispose { releaseWebView(webView, released) }
    }

    LaunchedEffect(webView, pageReady, nightMode) {
        if (!pageReady) return@LaunchedEffect
        runCatching { webView.evaluateJavascript(IduCarMiniMapWeb.nightJs(nightMode), null) }
    }

    LaunchedEffect(webView, pageReady, focused) {
        if (!pageReady) return@LaunchedEffect
        // R9g: only the focused map lets touches reach Leaflet.
        runCatching { webView.evaluateJavascript(IduCarMiniMapWeb.interactionJs(focused), null) }
    }

    LaunchedEffect(webView, pageReady, activeRoute) {
        if (!pageReady) return@LaunchedEffect
        val points = activeRoute?.route?.points.orEmpty().map {
            IduCarMiniMapPoint(it.latitude, it.longitude)
        }
        val script = if (points.isNotEmpty()) {
            IduCarMiniMapWeb.routeJs(points)
        } else {
            IduCarMiniMapWeb.clearRouteJs()
        }
        runCatching { webView.evaluateJavascript(script, null) }
        // A new route fits its own overview; when the car is already moving,
        // the street zoom must win again over that fit, centred on the car.
        if (streetsZoomed) {
            val current = latestPoint.value
            val zoomScript = if (current != null) {
                IduCarMiniMapWeb.recenterJs(current, IduCarMapZoomPolicy.STREETS_ZOOM)
            } else {
                IduCarMiniMapWeb.zoomJs(IduCarMapZoomPolicy.STREETS_ZOOM)
            }
            runCatching { webView.evaluateJavascript(zoomScript, null) }
        }
    }

    LaunchedEffect(webView, pageReady, streetsZoomed, activeRoute) {
        if (!pageReady) return@LaunchedEffect
        // No route uses the resting overview. A live route keeps its overview
        // fit until the car moves; once the route ends, the overview returns.
        // R9g: both zoom changes centre the car, so "come close to me" brings
        // the car to the middle of the map.
        val current = latestPoint.value
        val script = when {
            streetsZoomed -> if (current != null) {
                IduCarMiniMapWeb.recenterJs(current, IduCarMapZoomPolicy.STREETS_ZOOM)
            } else {
                IduCarMiniMapWeb.zoomJs(IduCarMapZoomPolicy.STREETS_ZOOM)
            }
            activeRoute == null -> if (current != null) {
                IduCarMiniMapWeb.recenterJs(current, IduCarMapZoomPolicy.NORMAL_ZOOM)
            } else {
                IduCarMiniMapWeb.zoomJs(IduCarMapZoomPolicy.NORMAL_ZOOM)
            }
            else -> ""
        }
        if (script.isNotEmpty()) {
            runCatching { webView.evaluateJavascript(script, null) }
        }
    }

    LaunchedEffect(webView, pageReady, recenterRequestId) {
        if (!pageReady || recenterRequestId == 0L) return@LaunchedEffect
        // A manual recenter always overrides the owner's pan, at the zoom the
        // caller chose (driving zoom while moving, overview otherwise).
        val current = latestPoint.value ?: return@LaunchedEffect
        runCatching {
            webView.evaluateJavascript(
                IduCarMiniMapWeb.recenterJs(current, recenterZoom),
                null,
            )
        }
    }

    LaunchedEffect(webView, pageReady, containerSize) {
        if (!pageReady || containerSize.width == 0 || containerSize.height == 0) {
            return@LaunchedEffect
        }
        // The focus mode resizes the container under Leaflet. Wait for the
        // 250 ms animation plus a small margin, then re-measure once.
        delay(IduCarMiniMapPolicy.RESIZE_SETTLE_MS)
        runCatching {
            webView.evaluateJavascript(IduCarMiniMapWeb.invalidateSizeJs(), null)
        }
    }

    LaunchedEffect(webView, pageReady, point, headingDeg, focused, following, moving) {
        if (!pageReady) return@LaunchedEffect
        val current = point ?: return@LaunchedEffect
        // R8: at most one JS push per second, and while parked only after a
        // real 5 m move. A static map must not keep Leaflet redrawing.
        val nowMs = SystemClock.elapsedRealtime()
        val previous = lastPush
        val distance = if (previous == null) {
            0.0
        } else {
            IduCarMiniMapPolicy.distanceMeters(
                previous.point.latitude,
                previous.point.longitude,
                current.latitude,
                current.longitude,
            )
        }
        if (
            !IduCarMiniMapPolicy.shouldPushPosition(
                lastPushElapsedMs = previous?.elapsedMs,
                nowElapsedMs = nowMs,
                distanceSinceLastPushM = distance,
                moving = moving,
            )
        ) {
            return@LaunchedEffect
        }
        // R9g: the focused map follows only while the owner has not panned;
        // outside focus the moving map follows and the parked one recentres on
        // the first fix only.
        val recenter = when {
            focused -> following
            moving -> true
            else -> !positionedOnce
        }
        val script = IduCarMiniMapWeb.positionJs(
            point = current,
            headingDeg = headingDeg,
            interactive = focused,
            recenter = recenter,
        )
        if (script.isNotEmpty()) {
            runCatching { webView.evaluateJavascript(script, null) }
            if (recenter) positionedOnce = true
            lastPush = IduCarPositionPush(nowMs, current)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it },
    ) {
        AndroidView(
            factory = { webView },
            modifier = Modifier.fillMaxSize(),
            onRelease = { releaseWebView(webView, released) },
        )
        if (start == null && point == null) {
            // No fix yet: cover the default view instead of showing a wrong place.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (nightMode) androidx.compose.ui.graphics.Color(0xFF0B1220) else androidx.compose.ui.graphics.Color(0xFFE2E8F0)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Buscando tu ubicación…",
                    color = if (nightMode) androidx.compose.ui.graphics.Color(0xFFCBD5E1) else androidx.compose.ui.graphics.Color(0xFF475569),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/** The newest last-known fix across providers, or null without one or without permission. */
@SuppressLint("MissingPermission")
internal fun freshestLastKnown(context: Context): IduCarMiniMapPoint? {
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    return listOf(
        LocationManager.FUSED_PROVIDER,
        LocationManager.GPS_PROVIDER,
        LocationManager.NETWORK_PROVIDER,
    ).mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
        .maxByOrNull { it.elapsedRealtimeNanos }
        ?.takeIf { IduCarMiniMapPolicy.isValidFix(it.latitude, it.longitude) }
        ?.let { IduCarMiniMapPoint(it.latitude, it.longitude) }
}

@Composable
private fun PermissionCard(
    palette: CockpitPalette,
    onRequest: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.surface)
            .padding(8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Permite la ubicación para ver el mapa",
            color = palette.textSecondary,
            fontSize = 10.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MapChip(
            modifier = Modifier
                .padding(top = 6.dp)
                .clickable(onClick = onRequest),
            text = "Permitir ubicación",
            palette = palette,
            highlighted = true,
        )
    }
}

@Composable
private fun CoarseHint(
    modifier: Modifier,
    palette: CockpitPalette,
    onOpenAppSettings: () -> Unit,
) {
    MapChip(
        modifier = modifier.clickable(onClick = onOpenAppSettings),
        text = "Activa la ubicación precisa",
        palette = palette,
        highlighted = true,
    )
}

@Composable
private fun MapChip(
    modifier: Modifier,
    text: String,
    palette: CockpitPalette,
    highlighted: Boolean = false,
) {
    Box(
        modifier = modifier
            .heightIn(min = 22.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (highlighted) palette.accent else palette.bg.copy(alpha = 0.72f))
            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (highlighted) palette.textPrimary else palette.textSecondary,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RecenterButton(
    modifier: Modifier,
    palette: CockpitPalette,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .size(IduCarMapFocusPolicy.RECENTER_BUTTON_SIZE_DP.dp)
            .clip(CircleShape)
            .background(palette.surface.copy(alpha = 0.88f))
            .border(1.dp, palette.border, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.MyLocation,
            contentDescription = "Recentrar",
            tint = palette.accent,
            modifier = Modifier.size(22.dp),
        )
    }
}

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun openAppLocationSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

@SuppressLint("SetJavaScriptEnabled")
private fun createMapWebView(
    context: Context,
    nightMode: Boolean,
    start: IduCarMiniMapPoint?,
    onPageReady: () -> Unit,
    onMapTap: () -> Unit,
    onMapInteraction: () -> Unit,
): WebView {
    val webView = WebView(context)
    webView.layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )
    webView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    webView.isFocusable = false
    webView.isFocusableInTouchMode = false
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = false
        allowFileAccess = false
        allowContentAccess = false
        setSupportMultipleWindows(false)
        mediaPlaybackRequiresUserGesture = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        safeBrowsingEnabled = true
    }
    // R9g: the page calls back on a plain tap (leave focus) and on a drag or
    // pinch (pause follow). The callbacks are posted to the WebView's thread,
    // which is the UI thread, so Compose state is only touched there.
    webView.addJavascriptInterface(
        object {
            @JavascriptInterface
            fun onTap() {
                webView.post { onMapTap() }
            }

            @JavascriptInterface
            fun onInteraction() {
                webView.post { onMapInteraction() }
            }
        },
        IduCarMiniMapWeb.BRIDGE_NAME,
    )
    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
            // The page has no navigation of its own; anything else is blocked.
            val target = request?.url?.toString().orEmpty()
            return !target.startsWith(IduCarMiniMapWeb.BASE_URL)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            onPageReady()
        }
    }
    webView.webChromeClient = object : android.webkit.WebChromeClient() {
        override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
            if (message != null) Log.i(TAG, "page: ${message.message().take(200)}")
            return true
        }
    }
    webView.loadDataWithBaseURL(
        IduCarMiniMapWeb.BASE_URL,
        IduCarMiniMapWeb.buildHtml(nightMode, start),
        "text/html",
        "utf-8",
        null,
    )
    return webView
}

private fun releaseWebView(webView: WebView, released: androidx.compose.runtime.MutableState<Boolean>) {
    if (released.value) return
    released.value = true
    runCatching {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.onPause()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.removeAllViews()
        webView.destroy()
    }
}

/** R8: one position already pushed into the Leaflet page, for the throttle. */
private data class IduCarPositionPush(
    val elapsedMs: Long,
    val point: IduCarMiniMapPoint,
)

private const val TAG = "IduCarMiniMap"

/** R9f: no map tap has happened yet in this composition. */
private const val NO_MAP_TAP = Long.MIN_VALUE
