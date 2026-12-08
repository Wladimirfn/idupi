package com.idupi.app.ui.iducar

import android.annotation.SuppressLint
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.vehicle.IduCarWebPolicy
import com.idupi.app.data.vehicle.VideoConsent
import com.idupi.app.data.vehicle.VideoConsentPurpose
import java.io.ByteArrayInputStream
import java.net.InetAddress
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Hardened in-car web & video panel.
 *
 * Public HTTPS-only navigation (including POST/form requests and DNS-rebind
 * protection against private/loopback/CGNAT targets), tuned Chrome Mobile UA,
 * and a clean-room JS bridge over the page's active <video>/<audio>.
 *
 * The WebView is never detached or paused for the audio-only driving state:
 * an opaque Compose overlay covers it while the native transport controls keep
 * the audio alive.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun IduCarParkedWebPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    compact: Boolean,
    projectedCarDisplay: Boolean,
    videoAccess: VideoAccess,
    activeConsent: VideoConsent?,
    webMediaState: WebMediaState,
    pendingWebUrl: String?,
    onConsumePendingWebUrl: () -> Unit,
    onSignVideoConsent: (VideoConsentPurpose, String) -> Unit,
    onWebMediaStateChanged: (WebMediaState) -> Unit,
    onWebControllerChanged: (IduCarWebMediaController?) -> Unit,
    onAddCurrentSite: (String) -> Unit,
    immersive: Boolean,
    chromeOverlayVisible: Boolean,
    onEnterImmersive: () -> Unit,
    onConsentSheetVisibilityChanged: (Boolean) -> Unit,
    onMediaToggle: () -> Unit,
    onMediaSeek: (Long) -> Unit,
    onMediaNext: () -> Unit,
    onMediaPrevious: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestStateCallback = rememberUpdatedState(onWebMediaStateChanged)

    var currentUrl by remember { mutableStateOf(IduCarWebPolicy.DEFAULT_URL) }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var blockedNotice by remember { mutableStateOf<String?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var showConsentSheet by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var consentPurpose by remember { mutableStateOf<VideoConsentPurpose?>(null) }
    var consentAccepted by remember { mutableStateOf(false) }

    val dnsHostCache = remember { LruCache<String, Boolean>(64) }

    fun isPublicResolvedHost(url: String): Boolean {
        val host = IduCarWebPolicy.extractNormalizedHost(url) ?: return false
        synchronized(dnsHostCache) { dnsHostCache.get(host) }?.let { return it }
        val safe = runCatching {
            val addrs = InetAddress.getAllByName(host)
            addrs.isNotEmpty() && addrs.none { IduCarWebPolicy.isPrivateResolvedAddress(it) }
        }.getOrNull() ?: return false
        synchronized(dnsHostCache) { dnsHostCache.put(host, safe) }
        return safe
    }

    fun injectMediaBridge(view: WebView) {
        runCatching { view.evaluateJavascript(IduCarWebMediaJs.BRIDGE, null) }
    }

    val webView = remember(context) {
        WebView(context).apply {
            val webViewRef = this
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.BLACK)
            addJavascriptInterface(
                object : Any() {
                    @JavascriptInterface
                    fun onState(json: String) {
                        val parsed = runCatching {
                            val obj = JSONObject(json)
                            WebMediaState(
                                hasMedia = obj.optBoolean("hasMedia"),
                                playing = obj.optBoolean("playing"),
                                title = obj.optString("title"),
                                positionMs = obj.optLong("positionMs"),
                                durationMs = obj.optLong("durationMs"),
                            )
                        }.getOrNull() ?: return
                        webViewRef.post { latestStateCallback.value(parsed) }
                    }
                },
                IduCarWebMediaJs.BRIDGE_NAME,
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                userAgentString = IduCarWebMediaPolicy.tunedUserAgent(userAgentString ?: "")
            }
            // The phone sign-in (T4h) and the car panel share CookieManager;
            // accepting the same cookies keeps the Google/YouTube session
            // available on the car surface.
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    if (IduCarWebPolicy.isSafeNavigationUrl(target)) {
                        blockedNotice = null
                        return false
                    }
                    blockedNotice = "Enlace bloqueado por seguridad."
                    return true
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val target = request?.url?.toString().orEmpty()
                    val blocked = (request?.isForMainFrame == true && !IduCarWebPolicy.isSafeNavigationUrl(target)) ||
                        IduCarWebPolicy.isBlockedLocalTarget(target) ||
                        (target.startsWith("https://", ignoreCase = true) && !isPublicResolvedHost(target))
                    if (blocked) {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) currentUrl = url
                    canGoBack = view?.canGoBack() == true
                    canGoForward = view?.canGoForward() == true
                    view?.let(::injectMediaBridge)
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress = newProgress
                }

                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (fullscreenView != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    fullscreenView = view
                    fullscreenCallback = callback
                }

                override fun onHideCustomView() {
                    fullscreenView = null
                    fullscreenCallback?.onCustomViewHidden()
                    fullscreenCallback = null
                }
            }
            loadUrl(IduCarWebPolicy.DEFAULT_URL)
        }
    }

    val controller = remember(webView) {
        object : IduCarWebMediaController {
            override fun toggle() = eval("window.__idupiMedia&&window.__idupiMedia.toggle()")
            override fun play() = eval("window.__idupiMedia&&window.__idupiMedia.play()")
            override fun pause() = eval("window.__idupiMedia&&window.__idupiMedia.pause()")
            override fun seekBy(deltaMs: Long) =
                eval("window.__idupiMedia&&window.__idupiMedia.seekBy(" + deltaMs + ")")
            override fun next() = eval("window.__idupiMedia&&window.__idupiMedia.next()")
            override fun previous() = eval("window.__idupiMedia&&window.__idupiMedia.previous()")
            override fun loadUrl(url: String) {
                webView.loadUrl(url)
            }

            private fun eval(script: String) {
                runCatching { webView.evaluateJavascript(script, null) }
            }
        }
    }

    DisposableEffect(webView, controller) {
        onWebControllerChanged(controller)
        onDispose { onWebControllerChanged(null) }
    }

    // YouTube is an SPA; re-inject periodically in addition to onPageFinished.
    LaunchedEffect(webView) {
        while (true) {
            delay(4_000L)
            injectMediaBridge(webView)
        }
    }

    LaunchedEffect(pendingWebUrl) {
        val url = pendingWebUrl ?: return@LaunchedEffect
        if (IduCarWebPolicy.isSafeNavigationUrl(url)) {
            currentUrl = url
            webView.loadUrl(url)
        }
        onConsumePendingWebUrl()
    }

    LaunchedEffect(showConsentSheet) {
        onConsentSheetVisibilityChanged(showConsentSheet)
    }

    BackHandler(enabled = fullscreenView != null || canGoBack) {
        if (fullscreenView != null) {
            fullscreenView = null
            fullscreenCallback?.onCustomViewHidden()
            fullscreenCallback = null
        } else if (webView.canGoBack()) {
            webView.goBack()
        }
    }

    // Driving must hide any fullscreen video surface immediately; the WebView
    // itself stays attached and keeps playing audio underneath the overlay.
    LaunchedEffect(videoAccess) {
        if (videoAccess == VideoAccess.AUDIO_ONLY && fullscreenView != null) {
            fullscreenView = null
            fullscreenCallback?.onCustomViewHidden()
            fullscreenCallback = null
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                // Only pause/resume this WebView instance; never pauseTimers() globally.
                Lifecycle.Event.ON_PAUSE -> webView.onPause()
                Lifecycle.Event.ON_RESUME -> webView.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            fullscreenCallback?.onCustomViewHidden()
            fullscreenView = null
            fullscreenCallback = null
        }
    }

    val projectedChrome: @Composable () -> Unit = {
        IduCarProjectedWebChrome(
            palette = palette,
            currentUrl = currentUrl,
            canGoBack = canGoBack,
            canGoForward = canGoForward,
            playing = webMediaState.playing,
            onBack = { if (webView.canGoBack()) webView.goBack() },
            onForward = { if (webView.canGoForward()) webView.goForward() },
            onToggle = onMediaToggle,
            onNext = onMediaNext,
            onPrevious = onMediaPrevious,
            onOverflow = { showOverflow = true },
        )
    }

    Card(
        modifier = modifier,
        shape = if (immersive) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (projectedCarDisplay) {
                    // Keep the chrome slot even when immersive so the WebView
                    // below keeps its composition identity.
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (immersive) 0.dp else 56.dp),
                    ) {
                        if (!immersive) projectedChrome()
                    }
                } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 6.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val navBtnSize = if (projectedCarDisplay) 56.dp else if (compact) 34.dp else 40.dp
                    IconButton(
                        onClick = { if (webView.canGoBack()) webView.goBack() },
                        enabled = canGoBack,
                        modifier = Modifier
                            .size(navBtnSize)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceElevated),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Atrás",
                            tint = if (canGoBack) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                        )
                    }
                    IconButton(
                        onClick = { if (webView.canGoForward()) webView.goForward() },
                        enabled = canGoForward,
                        modifier = Modifier
                            .size(navBtnSize)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceElevated),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Adelante",
                            tint = if (canGoForward) palette.textPrimary else palette.textSecondary.copy(alpha = 0.4f),
                        )
                    }
                    IconButton(
                        onClick = { webView.reload() },
                        modifier = Modifier
                            .size(navBtnSize)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceElevated),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Recargar", tint = palette.textPrimary)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IduCarWebPolicy.BOOKMARKS.forEach { bm ->
                            val selected = currentUrl.startsWith(bm.url, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) palette.accent else palette.surfaceElevated)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) palette.accent else palette.border,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    .clickable {
                                        blockedNotice = null
                                        currentUrl = bm.url
                                        webView.loadUrl(bm.url)
                                    }
                                    .padding(horizontal = if (compact) 9.dp else 12.dp, vertical = if (compact) 5.dp else 7.dp),
                            ) {
                                Text(
                                    text = bm.label,
                                    color = if (selected) Color.White else palette.textPrimary,
                                    fontSize = if (compact) 12.sp else 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { onAddCurrentSite(webView.url ?: currentUrl) },
                        modifier = Modifier
                            .size(navBtnSize)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.surfaceElevated),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Agregar este sitio a las apps",
                            tint = palette.accentSecondary,
                        )
                    }

                    if (!compact) {
                        Text(
                            text = IduCarWebPolicy.displayHost(currentUrl),
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                }

                if (activeConsent != null) {
                    Text(
                        text = "Video habilitado por consentimiento (pasajero)",
                        color = palette.success,
                        fontSize = if (compact) 11.sp else 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(horizontal = if (compact) 10.dp else 14.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.success.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = palette.accentSecondary,
                    )
                }

                if (!blockedNotice.isNullOrBlank()) {
                    Text(
                        text = blockedNotice!!,
                        color = palette.warning,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                    )
                }

                if (!projectedCarDisplay) {
                    IduCarWebTransportBar(
                        palette = palette,
                        projected = false,
                        playing = webMediaState.playing,
                        onToggle = onMediaToggle,
                        onSeek = onMediaSeek,
                        onNext = onMediaNext,
                        onPrevious = onMediaPrevious,
                    )
                }

                AndroidView(
                    factory = { webView },
                    onRelease = { view ->
                        runCatching {
                            view.stopLoading()
                            view.loadUrl("about:blank")
                            view.onPause()
                            view.removeAllViews()
                            view.destroy()
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (immersive) {
                                Modifier
                            } else {
                                Modifier.clip(
                                    RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp),
                                )
                            },
                        ),
                )
            }

            if (immersive && chromeOverlayVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(palette.surface.copy(alpha = 0.94f)),
                ) {
                    projectedChrome()
                }
            }

            if (showOverflow) {
                IduCarWebOverflowMenu(
                    palette = palette,
                    onDismiss = { showOverflow = false },
                    onAddSite = {
                        onAddCurrentSite(webView.url ?: currentUrl)
                        showOverflow = false
                    },
                    onEnterImmersive = if (!immersive) onEnterImmersive else null,
                    onReload = {
                        webView.reload()
                        showOverflow = false
                    },
                    onSeek = { delta ->
                        onMediaSeek(delta)
                        showOverflow = false
                    },
                )
            }

            if (videoAccess == VideoAccess.AUDIO_ONLY) {
                IduCarAudioOnlyOverlay(
                    palette = palette,
                    webMediaState = webMediaState,
                    projectedCarDisplay = projectedCarDisplay,
                    onToggle = onMediaToggle,
                    onSeek = onMediaSeek,
                    onNext = onMediaNext,
                    onPrevious = onMediaPrevious,
                    onEnableVideo = { showConsentSheet = true },
                )
            }

            val custom = fullscreenView
            if (custom != null && videoAccess == VideoAccess.SHOW_VIDEO) {
                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    AndroidView(
                        factory = { ctx ->
                            FrameLayout(ctx).apply {
                                (custom.parent as? ViewGroup)?.removeView(custom)
                                addView(
                                    custom,
                                    FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    IconButton(
                        onClick = {
                            fullscreenView = null
                            fullscreenCallback?.onCustomViewHidden()
                            fullscreenCallback = null
                        },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.65f)),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Salir de pantalla completa", tint = Color.White)
                    }
                }
            }

            if (showConsentSheet) {
                IduCarVideoConsentSheet(
                    palette = palette,
                    purpose = consentPurpose,
                    accepted = consentAccepted,
                    onPurposeChange = { consentPurpose = it },
                    onAcceptedChange = { consentAccepted = it },
                    onCancel = { showConsentSheet = false },
                    onSign = {
                        val selected = consentPurpose
                        if (selected != null) {
                            onSignVideoConsent(selected, webView.url ?: currentUrl)
                            showConsentSheet = false
                            consentPurpose = null
                            consentAccepted = false
                        }
                    },
                    signEnabled = consentPurpose != null && consentAccepted,
                )
            }
        }
    }
}

@Composable
private fun IduCarProjectedWebChrome(
    palette: CockpitPalette,
    currentUrl: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
    playing: Boolean,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOverflow: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChromeIcon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás", canGoBack, palette, onBack)
        ChromeIcon(Icons.AutoMirrored.Filled.ArrowForward, "Adelante", canGoForward, palette, onForward)
        Text(
            text = IduCarWebPolicy.displayHost(currentUrl),
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
        )
        ChromeIcon(Icons.Default.SkipPrevious, "Anterior", true, palette, onPrevious)
        ChromeIcon(
            if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            "Reproducir o pausar",
            true,
            palette,
            onToggle,
            accent = true,
        )
        ChromeIcon(Icons.Default.SkipNext, "Siguiente", true, palette, onNext)
        ChromeIcon(Icons.Default.MoreVert, "Más opciones", true, palette, onOverflow)
    }
}

@Composable
private fun ChromeIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    palette: CockpitPalette,
    onClick: () -> Unit,
    accent: Boolean = false,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) palette.accent else palette.surfaceElevated),
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = when {
                !enabled -> palette.textSecondary.copy(alpha = 0.4f)
                accent -> Color.White
                else -> palette.textPrimary
            },
        )
    }
}

@Composable
private fun IduCarWebOverflowMenu(
    palette: CockpitPalette,
    onDismiss: () -> Unit,
    onAddSite: () -> Unit,
    onEnterImmersive: (() -> Unit)?,
    onReload: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) {
        Card(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .width(280.dp)
                .pointerInput(Unit) { detectTapGestures { } },
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = palette.surface),
        ) {
            Column(
                modifier = Modifier.padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                OverflowAction(Icons.Default.Add, "Agregar este sitio", palette, onAddSite)
                if (onEnterImmersive != null) {
                    OverflowAction(
                        Icons.Default.Fullscreen,
                        "Pantalla completa",
                        palette,
                        onEnterImmersive,
                    )
                }
                OverflowAction(Icons.Default.Refresh, "Recargar", palette, onReload)
                OverflowAction(Icons.Default.FastRewind, "Retroceder 10 s", palette) { onSeek(-10_000L) }
                OverflowAction(Icons.Default.FastForward, "Avanzar 10 s", palette) { onSeek(10_000L) }
            }
        }
    }
}

@Composable
private fun OverflowAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    palette: CockpitPalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(palette.surfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = palette.accentSecondary, modifier = Modifier.size(18.dp))
        Text(label, color = palette.textPrimary, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun IduCarAudioOnlyOverlay(
    palette: CockpitPalette,
    webMediaState: WebMediaState,
    projectedCarDisplay: Boolean,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onEnableVideo: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bg),
        contentAlignment = Alignment.Center,
    ) {
        val compactHeight = maxHeight < 280.dp
        Column(
            modifier = Modifier.padding(
                horizontal = 20.dp,
                vertical = if (compactHeight) 6.dp else 12.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 10.dp),
        ) {
            if (!compactHeight) {
                Icon(
                    Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    tint = palette.accentSecondary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Text(
                text = "Solo audio mientras manejas",
                color = palette.textPrimary,
                fontSize = if (compactHeight) 20.sp else 24.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
            if (webMediaState.title.isNotBlank()) {
                Text(
                    text = webMediaState.title,
                    color = palette.textSecondary,
                    fontSize = if (compactHeight) 12.sp else 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
            IduCarWebTransportBar(
                palette = palette,
                projected = projectedCarDisplay,
                playing = webMediaState.playing,
                onToggle = onToggle,
                onSeek = onSeek,
                onNext = onNext,
                onPrevious = onPrevious,
            )
            OutlinedButton(
                onClick = onEnableVideo,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = if (compactHeight) 48.dp else 56.dp),
            ) {
                Text(
                    text = "Habilitar video para un pasajero",
                    color = palette.textPrimary,
                    fontSize = if (compactHeight) 13.sp else 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun IduCarWebTransportBar(
    palette: CockpitPalette,
    projected: Boolean,
    playing: Boolean,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    val buttonSize = if (projected) 56.dp else 40.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        IconButton(
            onClick = onPrevious,
            modifier = Modifier
                .size(buttonSize)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceElevated),
        ) {
            Icon(Icons.Default.SkipPrevious, contentDescription = "Anterior", tint = palette.textPrimary)
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = { onSeek(-10_000L) },
            modifier = Modifier
                .size(buttonSize)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceElevated),
        ) {
            Icon(Icons.Default.FastRewind, contentDescription = "Retroceder 10 segundos", tint = palette.textPrimary)
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = onToggle,
            modifier = Modifier
                .size(if (projected) 64.dp else 46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.accent),
        ) {
            Icon(
                if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = "Reproducir o pausar",
                tint = Color.White,
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = { onSeek(10_000L) },
            modifier = Modifier
                .size(buttonSize)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceElevated),
        ) {
            Icon(Icons.Default.FastForward, contentDescription = "Avanzar 10 segundos", tint = palette.textPrimary)
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = onNext,
            modifier = Modifier
                .size(buttonSize)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.surfaceElevated),
        ) {
            Icon(Icons.Default.SkipNext, contentDescription = "Siguiente", tint = palette.textPrimary)
        }
    }
}

@Composable
private fun IduCarVideoConsentSheet(
    palette: CockpitPalette,
    purpose: VideoConsentPurpose?,
    accepted: Boolean,
    onPurposeChange: (VideoConsentPurpose) -> Unit,
    onAcceptedChange: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onSign: () -> Unit,
    signEnabled: Boolean,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.82f)),
        contentAlignment = Alignment.Center,
    ) {
        val compactSheet = maxHeight < 300.dp
        Card(
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(if (compactSheet) 0.97f else 0.9f),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = palette.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (compactSheet) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactSheet) 6.dp else 8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(if (compactSheet) 10.dp else 14.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.15f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(if (compactSheet) 4.dp else 6.dp),
                    ) {
                        Text(
                            text = "Habilitar video para un pasajero",
                            color = palette.textPrimary,
                            fontSize = if (compactSheet) 16.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Declaro que el video será visto por un pasajero y no por quien conduce. " +
                                "Entiendo que mirar video mientras conduces es peligroso e infringe la Ley de Tránsito.",
                            color = palette.textSecondary,
                            fontSize = if (compactSheet) 10.sp else 12.sp,
                            lineHeight = if (compactSheet) 13.sp else 16.sp,
                            maxLines = if (compactSheet) 7 else 9,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(if (compactSheet) 4.dp else 6.dp),
                    ) {
                        VideoConsentPurpose.entries.forEach { option ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = if (compactSheet) 36.dp else 44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (purpose == option) {
                                            palette.accent.copy(alpha = 0.16f)
                                        } else {
                                            Color.Transparent
                                        },
                                    )
                                    .clickable { onPurposeChange(option) }
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = purpose == option,
                                    onClick = { onPurposeChange(option) },
                                    modifier = Modifier.size(if (compactSheet) 32.dp else 40.dp),
                                )
                                Text(
                                    text = option.label,
                                    color = palette.textPrimary,
                                    fontSize = if (compactSheet) 12.sp else 14.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = if (compactSheet) 36.dp else 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onAcceptedChange(!accepted) }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = accepted,
                                onCheckedChange = onAcceptedChange,
                                modifier = Modifier.size(if (compactSheet) 30.dp else 36.dp),
                            )
                            Text(
                                text = "Acepto y asumo la responsabilidad",
                                color = palette.textPrimary,
                                fontSize = if (compactSheet) 11.sp else 13.sp,
                                maxLines = 2,
                            )
                        }
                    }
                }

                // Pinned footer: the primary action never scrolls off a short
                // landscape car surface.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (compactSheet) 44.dp else 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = if (compactSheet) 44.dp else 48.dp),
                    ) {
                        Text(
                            text = "Cancelar",
                            color = palette.textSecondary,
                            fontSize = if (compactSheet) 12.sp else 13.sp,
                        )
                    }
                    Button(
                        onClick = onSign,
                        enabled = signEnabled,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1.45f)
                            .heightIn(min = if (compactSheet) 44.dp else 48.dp),
                    ) {
                        Text(
                            text = "Firmar consentimiento",
                            fontWeight = FontWeight.Bold,
                            fontSize = if (compactSheet) 12.sp else 13.sp,
                        )
                    }
                }
            }
        }
    }
}

/** Clean-room media bridge: finds the page's active media and controls it. */
internal object IduCarWebMediaJs {

    const val BRIDGE_NAME = "IdupiMediaBridge"

    const val BRIDGE: String = """
(function() {
  if (window.__idupiMediaInstalled) {
    if (window.__idupiMediaScan) window.__idupiMediaScan();
    return;
  }
  window.__idupiMediaInstalled = true;
  function activeMedia() {
    var all = Array.prototype.slice.call(document.querySelectorAll('video,audio'));
    if (!all.length) return null;
    var playing = all.filter(function(m) { return !m.paused && !m.ended && m.readyState > 2; });
    if (playing.length) return playing[0];
    return all.sort(function(a, b) { return (b.clientWidth * b.clientHeight) - (a.clientWidth * a.clientHeight); })[0];
  }
  function titleOf(m) {
    try {
      var meta = navigator.mediaSession && navigator.mediaSession.metadata;
      if (meta && meta.title) return meta.title;
    } catch (e) {}
    var metaTag = document.querySelector('meta[name="title"]');
    if (metaTag && metaTag.content) return metaTag.content;
    var h1 = document.querySelector('h1');
    if (h1 && h1.innerText) return h1.innerText.trim();
    if (m && m.title) return m.title;
    return document.title || '';
  }
  function publish() {
    var m = activeMedia();
    var payload = {
      hasMedia: !!m,
      playing: m ? (!m.paused && !m.ended) : false,
      title: titleOf(m),
      positionMs: m ? Math.round((m.currentTime || 0) * 1000) : 0,
      durationMs: m ? Math.round((m.duration || 0) * 1000) : 0
    };
    try { window.IdupiMediaBridge.onState(JSON.stringify(payload)); } catch (e) {}
  }
  function clickFirst(selectors) {
    for (var i = 0; i < selectors.length; i++) {
      var el = document.querySelector(selectors[i]);
      if (el) { try { el.click(); return true; } catch (e) {} }
    }
    return false;
  }
  window.__idupiMedia = {
    play: function() { var m = activeMedia(); if (m) { try { m.play(); } catch (e) {} } publish(); },
    pause: function() { var m = activeMedia(); if (m) { try { m.pause(); } catch (e) {} } publish(); },
    toggle: function() {
      var m = activeMedia();
      if (!m) return;
      try { if (m.paused) m.play(); else m.pause(); } catch (e) {}
      publish();
    },
    seekBy: function(ms) {
      var m = activeMedia();
      if (!m) return;
      try {
        var max = isFinite(m.duration) ? m.duration : 1000000000;
        m.currentTime = Math.max(0, Math.min(max, (m.currentTime || 0) + ms / 1000));
      } catch (e) {}
      publish();
    },
    next: function() {
      if (!clickFirst(['.ytp-next-button', 'a.ytp-next-button', 'button[aria-label="Next"]', 'button[aria-label="Siguiente"]'])) {
        try { history.forward(); } catch (e) {}
      }
      publish();
    },
    previous: function() {
      if (!clickFirst(['.ytp-prev-button', 'a.ytp-prev-button', 'button[aria-label="Previous"]', 'button[aria-label="Anterior"]'])) {
        try { history.back(); } catch (e) {}
      }
      publish();
    }
  };
  window.__idupiMediaScan = publish;
  setInterval(publish, 1000);
  ['play', 'pause', 'ended', 'timeupdate', 'loadedmetadata', 'durationchange'].forEach(function(evt) {
    document.addEventListener(evt, publish, true);
  });
  publish();
})();
"""
}

@Preview(name = "Consent sheet 800x400", widthDp = 800, heightDp = 400, showBackground = true)
@Preview(name = "Consent sheet 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarVideoConsentSheetPreview() {
    val palette = cockpitPalette(nightMode = true)
    Box(modifier = Modifier.fillMaxSize().background(palette.bg)) {
        IduCarVideoConsentSheet(
            palette = palette,
            purpose = VideoConsentPurpose.PASSENGER_FRONT,
            accepted = true,
            onPurposeChange = {},
            onAcceptedChange = {},
            onCancel = {},
            onSign = {},
            signEnabled = true,
        )
    }
}

@Preview(name = "Web chrome 800x400", widthDp = 800, heightDp = 400, showBackground = true)
@Preview(name = "Web chrome 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarProjectedWebChromePreview() {
    val palette = cockpitPalette(nightMode = true)
    Box(modifier = Modifier.fillMaxSize().background(palette.surface)) {
        IduCarProjectedWebChrome(
            palette = palette,
            currentUrl = "https://m.youtube.com",
            canGoBack = true,
            canGoForward = false,
            playing = true,
            onBack = {},
            onForward = {},
            onToggle = {},
            onNext = {},
            onPrevious = {},
            onOverflow = {},
        )
    }
}

@Preview(name = "Audio only 800x400", widthDp = 800, heightDp = 400, showBackground = true)
@Preview(name = "Audio only 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun IduCarAudioOnlyOverlayPreview() {
    val palette = cockpitPalette(nightMode = true)
    IduCarAudioOnlyOverlay(
        palette = palette,
        webMediaState = WebMediaState(
            hasMedia = true,
            playing = true,
            title = "Video de prueba para el auto",
        ),
        projectedCarDisplay = true,
        onToggle = {},
        onSeek = {},
        onNext = {},
        onPrevious = {},
        onEnableVideo = {},
    )
}
