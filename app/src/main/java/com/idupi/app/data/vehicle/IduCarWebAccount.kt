package com.idupi.app.data.vehicle

import android.util.Log
import android.webkit.CookieManager
import java.net.URI

/**
 * Pure rules for the phone-side Google/YouTube session used by the car web apps.
 *
 * The car and the phone share this process and android.webkit.CookieManager, so
 * signing in once on the phone is enough if these auth cookies exist.
 */
object IduCarGoogleSessionPolicy {

    /** The required auth-cookie names plus the common Google session names. */
    val AUTH_COOKIE_NAMES: Set<String> = setOf(
        "SAPISID",
        "SID",
        "__Secure-3PSID",
        "HSID",
        "SSID",
        "APISID",
        "__Secure-1PSID",
        "__Secure-1PAPISID",
        "__Secure-3PAPISID",
        "SIDCC",
        "__Secure-1PSIDCC",
        "__Secure-3PSIDCC",
    )

    /** Domains cleared by "Cerrar sesión"; no other site is touched. */
    val COOKIE_DOMAINS: List<String> = listOf(
        ".google.com",
        ".youtube.com",
        "accounts.google.com",
        "m.youtube.com",
    )

    fun cookieNames(rawCookie: String?): Set<String> =
        rawCookie
            .orEmpty()
            .split(';')
            .mapNotNull { part ->
                part.substringBefore('=').trim().takeIf { it.isNotEmpty() }
            }
            .toSet()

    fun hasAuthCookies(rawCookie: String?): Boolean =
        cookieNames(rawCookie).any { it in AUTH_COOKIE_NAMES }

    fun isBlockedUrl(url: String): Boolean =
        url.contains("/signin/rejected", ignoreCase = true) ||
            url.contains("disallowed_useragent", ignoreCase = true)

    fun isBlockedPageText(text: String): Boolean =
        text.contains("This browser or app may not be secure", ignoreCase = true) ||
            text.contains("Este navegador o esta app podrían no ser seguros", ignoreCase = true)

    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "m.youtube.com" || host == "www.youtube.com" || host == "youtube.com"
    }

    fun cookieUrl(domain: String): String = when (domain) {
        ".google.com" -> "https://www.google.com/"
        ".youtube.com" -> "https://www.youtube.com/"
        else -> "https://$domain/"
    }

    fun expiredCookieHeader(name: String, domain: String): String =
        "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=$domain; Secure"

    fun expiredHostOnlyHeader(name: String): String =
        "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Secure"
}

/** Android CookieManager glue; the policy above stays pure and tested. */
object IduCarWebAccountManager {

    private const val TAG = "IduCarWebAccount"
    private val CHECK_URLS = listOf("https://www.youtube.com/", "https://accounts.google.com/")

    fun isConnected(): Boolean = runCatching {
        val cookieManager = CookieManager.getInstance()
        CHECK_URLS.any { url ->
            IduCarGoogleSessionPolicy.hasAuthCookies(cookieManager.getCookie(url))
        }
    }.getOrElse {
        Log.w(TAG, "could not read Google cookies", it)
        false
    }

    /**
     * Expires the Google/YouTube cookies only (never removeAllCookies, so other
     * sites stay signed in) and flushes the shared cookie store.
     */
    fun clearGoogleAndYouTubeCookies() {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            val names = IduCarGoogleSessionPolicy.AUTH_COOKIE_NAMES.toMutableSet()
            CHECK_URLS.forEach { url ->
                IduCarGoogleSessionPolicy.cookieNames(cookieManager.getCookie(url)).forEach { name ->
                    names += name
                }
            }
            IduCarGoogleSessionPolicy.COOKIE_DOMAINS.forEach { domain ->
                val url = IduCarGoogleSessionPolicy.cookieUrl(domain)
                names.forEach { name ->
                    cookieManager.setCookie(
                        url,
                        IduCarGoogleSessionPolicy.expiredCookieHeader(name, domain),
                    )
                }
                // Host-only cookies on the two host domains need the header
                // without a Domain attribute.
                if (domain == "accounts.google.com" || domain == "m.youtube.com") {
                    names.forEach { name ->
                        cookieManager.setCookie(
                            url,
                            IduCarGoogleSessionPolicy.expiredHostOnlyHeader(name),
                        )
                    }
                }
            }
            cookieManager.flush()
        }.onFailure {
            Log.w(TAG, "could not clear Google cookies", it)
        }
    }
}
