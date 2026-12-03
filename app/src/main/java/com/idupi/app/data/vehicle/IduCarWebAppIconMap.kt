package com.idupi.app.data.vehicle

import java.net.URI

/**
 * Pure rules for the web-app icons (T4i).
 *
 * [nativePackageFor] maps a web app URL to the installed Android app whose icon
 * should represent it. Android 11+ package visibility for these packages is
 * declared in the manifest `<queries>` block.
 */
object IduCarWebAppIconMap {

    const val YOUTUBE = "com.google.android.youtube"
    const val YOUTUBE_MUSIC = "com.google.android.apps.youtube.music"
    const val GOOGLE_MAPS = "com.google.android.apps.maps"
    const val WAZE = "com.waze"
    const val GOOGLE_SEARCH = "com.google.android.googlequicksearchbox"
    const val GOOGLE_NEWS = "com.google.android.apps.magazines"

    /** Package whose icon represents [url], or null when there is no mapping. */
    fun nativePackageFor(url: String): String? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val rawHost = uri.host?.lowercase()?.removeSuffix(".") ?: return null
        val host = rawHost.removePrefix("www.")
        val path = uri.path.orEmpty().lowercase()

        return when {
            host == "music.youtube.com" -> YOUTUBE_MUSIC
            host == "youtube.com" || host.endsWith(".youtube.com") -> YOUTUBE
            host == "waze.com" || host.endsWith(".waze.com") -> WAZE
            host == "news.google.com" -> GOOGLE_NEWS
            host == "maps.google.com" -> GOOGLE_MAPS
            isGoogleHost(host) && path.startsWith("/maps") -> GOOGLE_MAPS
            isGoogleHost(host) && (path.isEmpty() || path == "/" || path.startsWith("/search")) ->
                GOOGLE_SEARCH
            else -> null
        }
    }

    /**
     * Short caption for the 68-80 dp rail button; the full labels do not fit
     * under a 24 dp icon.
     */
    fun railLabel(app: CarWebApp): String = when (app.id) {
        "youtube" -> "YouTube"
        "youtube_music" -> "YT Music"
        "maps_web" -> "Maps"
        "waze_web" -> "Waze"
        "google" -> "Google"
        "news" -> "Noticias"
        else -> app.label.take(9)
    }

    private fun isGoogleHost(host: String): Boolean =
        host == "google.com" || host.endsWith(".google.com")
}
