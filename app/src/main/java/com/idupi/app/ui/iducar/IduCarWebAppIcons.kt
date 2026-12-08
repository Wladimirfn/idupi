package com.idupi.app.ui.iducar

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import com.idupi.app.data.vehicle.CarWebApp
import com.idupi.app.data.vehicle.IduCarWebAppIconMap
import com.idupi.app.data.vehicle.IduCarWebApps
import com.idupi.app.data.vehicle.IduCarWebPolicy
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Icon resolver for web app tiles (T4i), in priority order:
 *
 * 1. the installed native app icon for the mapped hosts (`IduCarWebAppIconMap`);
 * 2. for custom sites only, the site's own `/favicon.ico` or
 *    `/apple-touch-icon.png`, fetched over HTTPS and disk-cached in cacheDir;
 * 3. null, so the caller draws the existing brand mark.
 */
internal object IduCarWebAppIcons {

    fun cached(app: CarWebApp): ImageBitmap? {
        val packageName = IduCarWebAppIconMap.nativePackageFor(app.url)
        if (packageName != null) return IduCarIconCache.get(packageName)
        return IduCarSiteIconCache.peek(hostOf(app))
    }

    fun load(context: Context, app: CarWebApp, sizePx: Int): ImageBitmap? {
        val packageName = IduCarWebAppIconMap.nativePackageFor(app.url)
        if (packageName != null) {
            IduCarIconCache.load(context, packageName, sizePx)?.let { return it }
        }
        if (IduCarWebApps.isBuiltIn(app.id)) return null
        return IduCarSiteIconCache.load(context, hostOf(app), sizePx)
    }

    private fun hostOf(app: CarWebApp): String =
        IduCarWebPolicy.extractNormalizedHost(app.url).orEmpty()
}

/** Loads the icon off the main thread; null while it resolves or when absent. */
@Composable
internal fun rememberWebAppIcon(app: CarWebApp?, sizePx: Int = 96): ImageBitmap? {
    if (app == null) return null
    val context = LocalContext.current
    var icon by remember(app.id, app.url) {
        mutableStateOf(IduCarWebAppIcons.cached(app))
    }
    LaunchedEffect(app.id, app.url) {
        if (icon == null) {
            icon = withContext(Dispatchers.IO) { IduCarWebAppIcons.load(context, app, sizePx) }
        }
    }
    return icon
}

/**
 * Custom-site icon cache. Only the site itself is fetched (no third-party
 * favicon service), HTTPS only, and the result is kept in memory and on disk
 * under cacheDir so a car start does not refetch it.
 */
private object IduCarSiteIconCache {

    private val memory = LruCache<String, ImageBitmap>(32)
    private val attempted = mutableSetOf<String>()

    fun peek(host: String): ImageBitmap? =
        if (host.isBlank()) null else synchronized(memory) { memory.get(host) }

    fun load(context: Context, host: String, sizePx: Int): ImageBitmap? {
        if (host.isBlank()) return null
        peek(host)?.let { return it }

        val file = cacheFile(context, host)
        decodeFile(file, sizePx)?.let { image ->
            synchronized(memory) { memory.put(host, image) }
            return image
        }

        synchronized(attempted) { if (!attempted.add(host)) return null }
        val decoded = fetchHttps(host, "/favicon.ico")
            ?: fetchHttps(host, "/apple-touch-icon.png")
            ?: return null
        val scaled = runCatching {
            Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
        }.getOrDefault(decoded)
        writeCache(file, scaled)
        val image = scaled.asImageBitmap()
        synchronized(memory) { memory.put(host, image) }
        return image
    }

    private fun decodeFile(file: File, sizePx: Int): ImageBitmap? {
        if (!file.exists()) return null
        val bitmap = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() ?: return null
        val scaled = runCatching {
            Bitmap.createScaledBitmap(bitmap, sizePx, sizePx, true)
        }.getOrDefault(bitmap)
        return scaled.asImageBitmap()
    }

    private fun writeCache(file: File, bitmap: Bitmap) {
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
        }
    }

    private fun fetchHttps(host: String, path: String): Bitmap? = runCatching {
        val connection = URL("https://$host$path").openConnection() as HttpsURLConnection
        connection.connectTimeout = 3_000
        connection.readTimeout = 3_000
        connection.instanceFollowRedirects = true
        connection.useCaches = true
        connection.setRequestProperty("User-Agent", IduCarWebMediaPolicy.tunedUserAgent(""))
        connection.connect()
        if (connection.url?.protocol != "https") return@runCatching null
        connection.inputStream.use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    private fun cacheFile(context: Context, host: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(host.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return File(File(context.cacheDir, "iducar-web-icons"), "$digest.png")
    }
}
