package com.idupi.app.data.xiaomi.cloud

import java.net.URI
import java.util.Locale

/**
 * Pure helpers for the in-app WebView sign-in (T8).
 *
 * The WebView itself is Android-only; everything that decides whether the login
 * succeeded, whether a navigation may load, and what the diagnostics may print
 * lives here so it is covered by plain JVM tests.
 */

/** Cookies the WebView holds once Xiaomi's own login page accepted the owner. */
data class XiaomiWebLoginCookies(
    val passToken: String,
    val userId: String,
    val deviceId: String? = null,
)

/** Identity challenge Xiaomi returned instead of a session. */
enum class XiaomiWebChallengeType(val diagnostic: String) {
    NOTIFICATION("notification"),
    UNSUPPORTED("unsupported"),
}

/** What the WebView should do with a main-frame navigation. */
enum class XiaomiWebNavigation {
    LOAD,
    BLOCKED_GOOGLE,

    /** Another origin: never loaded here, opened by the external browser. */
    EXTERNAL,
}

/**
 * Reads the cookie header `CookieManager.getCookie("https://account.xiaomi.com")`
 * returns. Xiaomi's own login page sets `passToken` and `userId` there when it
 * finishes, whatever verification it asked for in between.
 */
object XiaomiWebCookies {

    fun parse(header: String?): Map<String, String> {
        if (header.isNullOrBlank()) return emptyMap()
        val cookies = linkedMapOf<String, String>()
        for (part in header.split(';')) {
            val pair = part.trim()
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            if (separator <= 0) continue
            val name = pair.substring(0, separator).trim()
            if (name.isEmpty()) continue
            cookies[name] = pair.substring(separator + 1).trim()
        }
        return cookies
    }

    fun loginCookies(header: String?): XiaomiWebLoginCookies? = loginCookies(parse(header))

    fun loginCookies(cookies: Map<String, String>): XiaomiWebLoginCookies? {
        val passToken = cookies["passToken"]?.takeIf { it.isNotBlank() } ?: return null
        val userId = cookies["userId"]?.takeIf { it.isNotBlank() } ?: return null
        return XiaomiWebLoginCookies(
            passToken = passToken,
            userId = userId,
            deviceId = cookies["deviceId"]?.takeIf { it.isNotBlank() },
        )
    }
}

/**
 * Google refuses OAuth inside a WebView (`disallowed_useragent`). The policy
 * blocks that navigation before it loads so the UI can offer the browser route
 * (the QR session's `loginUrl`) or the explicitly labeled desktop retry.
 *
 * Only Xiaomi's own https login pages load in the WebView. Any other origin,
 * plain http, `file:` and `data:` are handed to the external browser, so a
 * `notificationUrl` (or a redirect) cannot pull an arbitrary page into a
 * WebView that holds the login cookies. The check runs before every main-frame
 * navigation.
 */
object XiaomiWebNavigationPolicy {

    const val LOGIN_URL = "https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_locale=es_ES"

    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun decide(url: String, desktopUserAgent: Boolean): XiaomiWebNavigation {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return XiaomiWebNavigation.EXTERNAL
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return XiaomiWebNavigation.EXTERNAL
        if (scheme != "https") return XiaomiWebNavigation.EXTERNAL
        val host = uri.host?.lowercase(Locale.ROOT) ?: return XiaomiWebNavigation.EXTERNAL
        val path = uri.path.orEmpty()
        val googleHost = host == "consent.google.com" ||
            host == "myaccount.google.com" ||
            host == "accounts.google.com" ||
            host.startsWith("accounts.google.")
        val googleAccountsPath = (host == "google.com" || host.endsWith(".google.com")) &&
            path.startsWith("/accounts")
        if (googleHost || googleAccountsPath) {
            // Google keeps its browser hand-off; the labeled retry loads it
            // with the desktop UA instead.
            return if (desktopUserAgent) {
                XiaomiWebNavigation.LOAD
            } else {
                XiaomiWebNavigation.BLOCKED_GOOGLE
            }
        }
        return if (isXiaomiHost(host)) {
            XiaomiWebNavigation.LOAD
        } else {
            XiaomiWebNavigation.EXTERNAL
        }
    }

    /** Xiaomi's account pages plus any `mi.com` page the login flow uses. */
    private fun isXiaomiHost(host: String): Boolean =
        host == "account.xiaomi.com" ||
            host.endsWith(".account.xiaomi.com") ||
            host == "mi.com" ||
            host.endsWith(".mi.com")
}

/**
 * Non-secret step diagnostics for the Xiaomi integration, tag `IdupiXiaomi`.
 * Only step names, hosts and paths (never query strings), presence flags,
 * HTTP status, Xiaomi codes, region counts and challenge types reach logcat.
 */
internal object XiaomiDiag {

    const val TAG = "IdupiXiaomi"

    fun step(name: String) = log("step=$name")

    fun webviewPage(url: String) = log("webview_page ${sanitizeUrl(url)}")

    fun cookiePresent(name: String, present: Boolean) = log("cookie_present $name=${yesNo(present)}")

    fun serviceLogin(status: Int, code: Int?) = log("service_login status=$status code=${code ?: "none"}")

    fun locationFollowed(followed: Boolean) = log("location_followed ${yesNo(followed)}")

    fun region(code: String, devices: Int?) =
        log("region=$code devices=${devices ?: "failed"}")

    fun qrPoll(state: String) = log("qr_poll=$state")

    fun challenge(type: XiaomiWebChallengeType) = log("challenge=${type.diagnostic}")

    // PC-assisted link (T9): states and counts only. The login URL, the link id
    // and every device token/key must never reach the log.

    fun pcLinkStarted(resumed: Boolean) = log("pc_link_start resumed=${yesNo(resumed)}")

    fun pcLinkState(state: String, regionsDone: Int, regionsTotal: Int, deviceCount: Int) =
        log(
            "pc_link_state=${state.ifBlank { "unknown" }} " +
                "regions=$regionsDone/$regionsTotal devices=$deviceCount",
        )

    fun pcLinkClaimed(devices: Int) = log("pc_link_claimed devices=$devices")

    fun pcLinkCancelled() = log("pc_link_cancelled")

    /** The PC answered a QR-only build; the app opened its login page. */
    fun pcLinkLegacyQr() = log("pc_link_legacy_qr")

    /** Host and path only: query strings can carry challenge contexts and tokens. */
    internal fun sanitizeUrl(url: String): String {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return "<invalid>"
        val host = uri.host?.lowercase(Locale.ROOT) ?: return "<invalid>"
        return host + uri.rawPath.orEmpty()
    }

    private fun yesNo(value: Boolean): String = if (value) "yes" else "no"

    private fun log(message: String) {
        XiaomiLog.info(TAG, message)
    }
}
