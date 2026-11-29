package com.idupi.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.idupi.app.data.xiaomi.cloud.XiaomiDiag
import com.idupi.app.data.xiaomi.cloud.XiaomiWebCookies
import com.idupi.app.data.xiaomi.cloud.XiaomiWebLoginCookies
import com.idupi.app.data.xiaomi.cloud.XiaomiWebNavigation
import com.idupi.app.data.xiaomi.cloud.XiaomiWebNavigationPolicy
import com.idupi.app.ui.theme.AppSpacing
import com.idupi.app.ui.theme.AppTypography
import com.idupi.app.ui.theme.PrimaryIndigo
import com.idupi.app.ui.theme.SlateCard
import com.idupi.app.ui.theme.TextPrimary
import com.idupi.app.ui.theme.TextSecondary
import kotlinx.coroutines.delay

/**
 * In-app WebView for Xiaomi's own login page (T8), kept as the experimental
 * route after T9 made the PC-assisted link primary.
 *
 * Xiaomi's page handles whatever verification it wants (password, Google, SMS
 * or email code, captcha). When it finishes it leaves `passToken` and `userId`
 * cookies on `account.xiaomi.com`; those are polled here and the sheet closes.
 * The WebView never gets file or content access, and every cookie and storage
 * entry is cleared when the sheet goes away.
 *
 * The page loaded but rendered black on 2.04. The cheap rendering fixes below
 * (opaque background, hardware layer, DOM storage, no forced dark and no mixed
 * content) cannot be verified without the owner's device, which is why this
 * route is labeled experimental and the PC link is the recommended one.
 *
 * Google refuses OAuth inside WebViews, so a navigation to its login hosts is
 * intercepted: the owner can finish in the browser (the QR session keeps the
 * long poll open) or retry here with a desktop user agent, explicitly labeled
 * as a risky alternative.
 */
@Composable
internal fun XiaomiWebLoginSheet(
    initialUrl: String,
    onCookies: (XiaomiWebLoginCookies) -> Unit,
    onBrowserLogin: () -> Unit,
    onDismiss: () -> Unit,
    onExternalUrl: (String) -> Unit,
    seedCookies: Map<String, String> = emptyMap(),
) {
    val context = LocalContext.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Challenge URLs carry tokens in their query: remember, never saveable.
    var blockedGoogleUrl by remember { mutableStateOf<String?>(null) }
    var desktopUserAgent by rememberSaveable { mutableStateOf(false) }
    var delivered by remember { mutableStateOf(false) }

    // A notificationUrl (or any redirect) is checked before its first load.
    val initialNavigation = remember(initialUrl) {
        XiaomiWebNavigationPolicy.decide(initialUrl, desktopUserAgent = false)
    }
    LaunchedEffect(initialNavigation, initialUrl) {
        when (initialNavigation) {
            XiaomiWebNavigation.LOAD -> Unit
            XiaomiWebNavigation.BLOCKED_GOOGLE -> blockedGoogleUrl = initialUrl
            XiaomiWebNavigation.EXTERNAL -> {
                XiaomiDiag.webviewPage(initialUrl)
                onExternalUrl(initialUrl)
                onDismiss()
            }
        }
    }

    fun deliverCookies(header: String?, logPresence: Boolean = false) {
        if (delivered) return
        val parsed = XiaomiWebCookies.parse(header)
        val passTokenPresent = !parsed["passToken"].orEmpty().isBlank()
        val userIdPresent = !parsed["userId"].orEmpty().isBlank()
        if (logPresence || (passTokenPresent && userIdPresent)) {
            XiaomiDiag.cookiePresent("passToken", passTokenPresent)
            XiaomiDiag.cookiePresent("userId", userIdPresent)
        }
        val cookies = XiaomiWebCookies.loginCookies(parsed) ?: return
        delivered = true
        XiaomiDiag.step("webview_login_complete")
        onCookies(cookies)
    }

    // onPageFinished can fire before Xiaomi writes the last cookie, so the
    // manager is polled while the sheet is open as well.
    LaunchedEffect(webView) {
        while (webView != null && !delivered) {
            deliverCookies(CookieManager.getInstance().getCookie(XIAOMI_ACCOUNT))
            delay(COOKIE_POLL_MILLIS)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val view = webView
            clearWebViewData(context)
            view?.let {
                it.stopLoading()
                it.loadUrl("about:blank")
                it.clearHistory()
                it.clearCache(true)
                it.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(AppSpacing.screenPadding),
            verticalArrangement = Arrangement.spacedBy(AppSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Iniciar sesión en Xiaomi",
                    style = AppTypography.bodyLarge,
                    color = TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) {
                    Text("Cerrar", style = AppTypography.labelSmall, color = PrimaryIndigo)
                }
            }
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { viewContext ->
                    WebView(viewContext).apply {
                        configureXiaomiWebView()
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                url?.let { XiaomiDiag.webviewPage(it) }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                url?.let { XiaomiDiag.webviewPage(it) }
                                deliverCookies(
                                    CookieManager.getInstance().getCookie(XIAOMI_ACCOUNT),
                                    logPresence = true,
                                )
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val url = request?.url?.toString() ?: return false
                                return intercept(url, isMainFrame = request.isForMainFrame)
                            }

                            @Deprecated("Kept for WebViews before API 24")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                                url != null && intercept(url, isMainFrame = true)

                            private fun intercept(url: String, isMainFrame: Boolean): Boolean {
                                XiaomiDiag.webviewPage(url)
                                return when (
                                    XiaomiWebNavigationPolicy.decide(url, desktopUserAgent)
                                ) {
                                    XiaomiWebNavigation.LOAD -> false
                                    XiaomiWebNavigation.BLOCKED_GOOGLE -> {
                                        if (isMainFrame) blockedGoogleUrl = url
                                        true
                                    }
                                    XiaomiWebNavigation.EXTERNAL -> {
                                        // Main frames go to the owner's browser;
                                        // a foreign iframe is simply not loaded.
                                        if (isMainFrame) onExternalUrl(url)
                                        true
                                    }
                                }
                            }
                        }
                        webChromeClient = WebChromeClient()
                        // The verification page Xiaomi returns needs the cookie
                        // the password attempt obtained; it stays in memory and
                        // the whole jar is cleared when the sheet closes.
                        for ((name, value) in seedCookies) {
                            CookieManager.getInstance()
                                .setCookie(XIAOMI_ACCOUNT, "$name=$value")
                        }
                        CookieManager.getInstance().flush()
                        if (initialNavigation == XiaomiWebNavigation.LOAD) {
                            loadUrl(initialUrl)
                        }
                        webView = this
                    }
                },
                update = { view -> webView = view },
            )
        }
    }

    blockedGoogleUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { blockedGoogleUrl = null },
            title = {
                Text(
                    text = "Google no permite iniciar sesión dentro de apps",
                    style = AppTypography.titleSmall,
                    color = TextPrimary,
                )
            },
            text = {
                Text(
                    text = "Google no permite iniciar sesión dentro de apps. Usa el botón " +
                        "«Continuar en el navegador»: terminas el acceso en tu navegador y " +
                        "IDUPI sigue esperando para terminar la importación sola.",
                    style = AppTypography.bodySmall,
                    color = TextSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        blockedGoogleUrl = null
                        onBrowserLogin()
                    },
                ) {
                    Text("Continuar en el navegador", style = AppTypography.bodySmall)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.xs)) {
                    TextButton(
                        onClick = {
                            blockedGoogleUrl = null
                            desktopUserAgent = true
                            webView?.let { view ->
                                view.settings.userAgentString =
                                    XiaomiWebNavigationPolicy.DESKTOP_USER_AGENT
                                view.loadUrl(url)
                            }
                        },
                    ) {
                        Text("Intentar aquí de todos modos", style = AppTypography.labelSmall)
                    }
                    TextButton(onClick = { blockedGoogleUrl = null }) {
                        Text("Cancelar", style = AppTypography.labelSmall)
                    }
                }
            },
            containerColor = SlateCard,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureXiaomiWebView() {
    // The black page (2.04) is a rendering symptom: an opaque surface and an
    // explicit hardware layer rule out a transparent/software-composited view.
    setBackgroundColor(Color.WHITE)
    setLayerType(View.LAYER_TYPE_HARDWARE, null)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    // Xiaomi's page is light; forced dark turned it black-on-black on 2.04.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        settings.setAlgorithmicDarkeningAllowed(false)
    } else {
        @Suppress("DEPRECATION")
        settings.forceDark = WebSettings.FORCE_DARK_OFF
    }
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    @Suppress("DEPRECATION")
    settings.allowFileAccessFromFileURLs = false
    @Suppress("DEPRECATION")
    settings.allowUniversalAccessFromFileURLs = false
    settings.javaScriptCanOpenWindowsAutomatically = false
    settings.setSupportMultipleWindows(false)
    settings.mediaPlaybackRequiresUserGesture = true
    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    settings.cacheMode = WebSettings.LOAD_DEFAULT
    CookieManager.getInstance().setAcceptCookie(true)
    // The login page is first-party; Google is handed to the external browser,
    // so the WebView never needs a third-party cookie jar.
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
    setDownloadListener { _, _, _, _, _ -> }
}

/** Drops every trace of the Xiaomi login: cookies, web storage and form data. */
private fun clearWebViewData(context: Context) {
    runCatching {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
    runCatching { WebStorage.getInstance().deleteAllData() }
    runCatching {
        val database = WebViewDatabase.getInstance(context)
        database.clearFormData()
        database.clearHttpAuthUsernamePassword()
    }
}

private const val XIAOMI_ACCOUNT = "https://account.xiaomi.com"
private const val COOKIE_POLL_MILLIS = 1_500L
