package com.idupi.app.ui.iducar

import android.annotation.SuppressLint
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.idupi.app.data.vehicle.IduCarWebPolicy
import java.io.ByteArrayInputStream
import java.net.InetAddress

/**
 * Hardened automotive parked-mode web & video panel.
 *
 * When launched via Android Auto's official `CAR_LAUNCHER` parked entry point
 * (Android 15+), Android Auto itself enforces the parking lock and closes this
 * activity automatically when the vehicle moves. Enforces public HTTPS-only
 * navigation (including POST/form requests and DNS-rebind protection against
 * private/loopback/CGNAT targets) and never touches process-wide WebView timers.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun IduCarParkedWebPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    compact: Boolean,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var currentUrl by remember { mutableStateOf(IduCarWebPolicy.DEFAULT_URL) }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var blockedNotice by remember { mutableStateOf<String?>(null) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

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

    val webView = remember(context) {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(android.graphics.Color.BLACK)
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
            }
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

    BackHandler(enabled = fullscreenView != null || canGoBack) {
        if (fullscreenView != null) {
            fullscreenView = null
            fullscreenCallback?.onCustomViewHidden()
            fullscreenCallback = null
        } else if (webView.canGoBack()) {
            webView.goBack()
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

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 6.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val navBtnSize = if (compact) 34.dp else 40.dp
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
                        .clip(RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)),
                )
            }

            val custom = fullscreenView
            if (custom != null) {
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
        }
    }
}
