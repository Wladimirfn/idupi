package com.idupi.app.ui.iducar

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Fetches the Open-Meteo current weather for the last known location. No API
 * key is needed. Any failure (offline, timeout, bad payload) returns null and
 * the caller keeps the slot hidden instead of showing stale numbers.
 */
internal object IduCarWeatherClient {

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetch(location: IduCarSolarLocation): IduCarWeather? =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(IduCarWeatherPolicy.requestUrl(location))
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string() ?: return@use null
                    IduCarWeatherPolicy.parse(body)
                }
            }.getOrNull()
        }
}
