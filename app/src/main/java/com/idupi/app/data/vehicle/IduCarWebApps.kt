package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/** Native Android Auto navigation app a web map tile can hand off to. */
@Serializable
enum class IduCarNativeNavTarget(val label: String) {
    GOOGLE_MAPS("Google Maps"),
    WAZE("Waze"),
}

/** One web app tile in the projected Apps hub. */
@Serializable
data class CarWebApp(
    val id: String,
    val label: String,
    val url: String,
    val nativeNav: IduCarNativeNavTarget? = null,
)

/** Built-in web apps plus the owner's persisted custom sites. */
object IduCarWebApps {

    const val MAX_CUSTOM_WEB_APPS = 12

    val BUILT_INS: List<CarWebApp> = listOf(
        CarWebApp(
            id = "youtube",
            label = "YouTube",
            url = "https://m.youtube.com",
        ),
        CarWebApp(
            id = "youtube_music",
            label = "YouTube Music",
            url = "https://music.youtube.com",
        ),
        CarWebApp(
            id = "maps_web",
            label = "Google Maps",
            url = "https://www.google.com/maps",
            nativeNav = IduCarNativeNavTarget.GOOGLE_MAPS,
        ),
        CarWebApp(
            id = "waze_web",
            label = "Waze mapa en vivo",
            url = "https://www.waze.com/live-map",
            nativeNav = IduCarNativeNavTarget.WAZE,
        ),
        CarWebApp(
            id = "google",
            label = "Google",
            url = "https://www.google.com",
        ),
        CarWebApp(
            id = "news",
            label = "Noticias",
            url = "https://news.google.com",
        ),
    )

    fun all(custom: List<CarWebApp>): List<CarWebApp> = BUILT_INS + custom

    fun isBuiltIn(id: String): Boolean = BUILT_INS.any { it.id == id }
}
