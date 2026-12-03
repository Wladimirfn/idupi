package com.idupi.app.ui.iducar

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.idupi.app.data.vehicle.IduCarGoogleSessionPolicy
import com.idupi.app.data.vehicle.IduCarWebAccountManager
import java.io.ByteArrayInputStream

/**
 * Phone-side Google/YouTube sign-in for the projected web apps.
 *
 * It uses the same tuned Chrome-Mobile UA as the car panel and the shared
 * CookieManager, so a successful session is immediately available to the car
 * WebView. Google's embedded-browser block is detected and explained; nothing
 * attempts to bypass it.
 */
class IduCarWebAccountActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            IduCarWebAccountScreen(onClose = { finish() })
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun IduCarWebAccountScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val latestOnClose = rememberUpdatedState(onClose)
    var blocked by remember { mutableStateOf(false) }

    val webView = remember(context) {
        WebView(context).apply {
            val view = this
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = true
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
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val url = request?.url?.toString().orEmpty()
                    if (!url.startsWith("https://", ignoreCase = true)) return true
                    if (IduCarGoogleSessionPolicy.isBlockedUrl(url)) {
                        blocked = true
                        view?.stopLoading()
                        return true
                    }
                    return false
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val url = request?.url?.toString().orEmpty()
                    if (request?.isForMainFrame == true &&
                        !url.startsWith("https://", ignoreCase = true)
                    ) {
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    if (!url.isNullOrBlank() && IduCarGoogleSessionPolicy.isBlockedUrl(url)) {
                        blocked = true
                        view?.stopLoading()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url.isNullOrBlank()) return
                    if (IduCarGoogleSessionPolicy.isBlockedUrl(url)) {
                        blocked = true
                        view?.stopLoading()
                        return
                    }
                    view?.evaluateJavascript(BLOCKED_PAGE_TEXT_JS) { result ->
                        if (result == "true") {
                            blocked = true
                            view?.stopLoading()
                        }
                    }
                    if (IduCarGoogleSessionPolicy.isYouTubeUrl(url)) {
                        checkConnected(view, attempt = 0)
                    }
                }

                private fun checkConnected(view: WebView?, attempt: Int) {
                    if (view == null) return
                    if (IduCarWebAccountManager.isConnected()) {
                        CookieManager.getInstance().flush()
                        Toast.makeText(context, "Cuenta conectada", Toast.LENGTH_SHORT).show()
                        latestOnClose.value()
                        return
                    }
                    if (attempt < 4) {
                        view.postDelayed({ checkConnected(view, attempt + 1) }, 500L)
                    }
                }
            }
            loadUrl(SIGN_IN_URL)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            runCatching { webView.destroy() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFEFF3F8)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Conectar cuenta",
                color = Color(0xFF0F172A),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { latestOnClose.value() }) {
                Text("Cancelar", color = Color(0xFF475569))
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            AndroidView(
                factory = { webView },
                modifier = Modifier.fillMaxSize(),
            )

            if (blocked) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFEFF3F8)),
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                    ) {
                        Column(
                            modifier = Modifier.padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Text(
                                text = "Google bloqueó el inicio de sesión dentro de la app. " +
                                    "Puedes usar YouTube sin cuenta o intentar de nuevo más tarde.",
                                color = Color(0xFF0F172A),
                                fontSize = 15.sp,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.padding(2.dp))
                            Button(onClick = { latestOnClose.value() }) {
                                Text("Volver")
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val SIGN_IN_URL =
    "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://m.youtube.com/"

private const val BLOCKED_PAGE_TEXT_JS = """
(function() {
  var text = (document.body && document.body.innerText) || '';
  return text.indexOf('This browser or app may not be secure') >= 0 ||
         text.indexOf('Este navegador o esta app podrían no ser seguros') >= 0;
})();
"""
