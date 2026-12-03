package com.idupi.app.ui.iducar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.CarWebApp
import com.idupi.app.data.vehicle.IduCarNativeNavTarget
import com.idupi.app.data.vehicle.IduCarWebApps
import com.idupi.app.data.vehicle.IduCarWebPolicy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Projected Apps hub: built-in web apps plus the owner's custom sites.
 * Tapping a tile loads it in the always-composed web panel; custom tiles are
 * removed with a long press (no dialogs: the car surface has no Activity).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IduCarWebAppsPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    apps: List<CarWebApp>,
    compact: Boolean,
    onOpenApp: (CarWebApp) -> Unit,
    onRemoveCustomApp: (String) -> Unit,
    onOpenNativeNavigation: (IduCarNativeNavTarget) -> Unit,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = palette.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (compact) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Apps en el auto",
                    color = palette.textPrimary,
                    fontSize = if (compact) 17.sp else 19.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Web apps dentro de IDUCar. Mientras manejas solo se escucha el audio, salvo un consentimiento de pasajero.",
                    color = palette.textSecondary,
                    fontSize = if (compact) 11.sp else 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (compact) 150.dp else 190.dp),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 4.dp),
            ) {
                items(apps, key = { it.id }) { app ->
                    val isCustom = !IduCarWebApps.isBuiltIn(app.id)
                    val shape = RoundedCornerShape(16.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (compact) 118.dp else 138.dp)
                            .background(palette.surfaceElevated, shape)
                            .border(1.dp, palette.border, shape)
                            .combinedClickable(
                                onClick = { onOpenApp(app) },
                                onLongClick = if (isCustom) {
                                    { onRemoveCustomApp(app.id) }
                                } else {
                                    null
                                },
                            )
                            .padding(if (compact) 10.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WebAppMark(
                                app = app,
                                palette = palette,
                                size = if (compact) 38.dp else 46.dp,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.label,
                                    color = palette.textPrimary,
                                    fontSize = if (compact) 14.sp else 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = com.idupi.app.data.vehicle.IduCarWebPolicy.displayHost(app.url),
                                    color = palette.textSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        if (isCustom) {
                            Text(
                                text = "Personalizada · mantén presionado para quitar",
                                color = palette.textSecondary,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (app.nativeNav != null) {
                            OutlinedButton(
                                onClick = { onOpenNativeNavigation(app.nativeNav) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 56.dp),
                            ) {
                                Icon(
                                    Icons.Default.Navigation,
                                    contentDescription = null,
                                    tint = palette.accentSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(modifier = Modifier.size(5.dp))
                                Text(
                                    text = "Guía por voz: abrir ${app.nativeNav.label} de Android Auto",
                                    color = palette.textPrimary,
                                    fontSize = if (compact) 11.sp else 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                text = if (isCustom) "" else "Toca para abrir",
                                color = palette.textSecondary,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WebAppMark(app: CarWebApp, palette: CockpitPalette, size: Dp) {
    val host = IduCarWebPolicy.extractNormalizedHost(app.url).orEmpty()
    val custom = !IduCarWebApps.isBuiltIn(app.id)
    val favicon by produceState<ImageBitmap?>(
        initialValue = if (custom) IduCarFaviconCache.get(host) else null,
        host,
        custom,
    ) {
        if (custom && value == null && host.isNotBlank()) {
            value = withContext(Dispatchers.IO) { IduCarFaviconCache.load(host, 96) }
        }
    }
    val brand = when (app.id) {
        "youtube" -> Color(0xFFFF1744)
        "youtube_music" -> Color(0xFFD32F2F)
        "maps_web" -> Color(0xFF34A853)
        "waze_web" -> Color(0xFF00BCD4)
        "google" -> Color(0xFF4285F4)
        "news" -> Color(0xFF1A73E8)
        else -> palette.accent
    }
    val icon = when (app.id) {
        "youtube" -> Icons.Default.PlayArrow
        "youtube_music" -> Icons.Default.MusicNote
        "maps_web" -> Icons.Default.Place
        "waze_web" -> Icons.Default.Navigation
        else -> null
    }
    Box(
        modifier = Modifier
            .size(size)
            .background(brand.copy(alpha = 0.18f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = favicon
        when {
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = app.label,
                modifier = Modifier
                    .size(size * 0.72f)
                    .clip(RoundedCornerShape(6.dp)),
            )

            icon != null -> Icon(
                icon,
                contentDescription = app.label,
                tint = brand,
                modifier = Modifier.size(size * 0.56f),
            )

            else -> Text(
                text = app.label.take(1).uppercase(),
                color = brand,
                fontSize = (size.value * 0.46f).sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * In-memory favicon cache. Only fetches https://<host>/favicon.ico from the
 * site itself; no third-party favicon service. Failures are remembered for the
 * process lifetime to avoid refetching on every recomposition.
 */
internal object IduCarFaviconCache {
    private val cache = android.util.LruCache<String, ImageBitmap>(32)
    private val attempted = mutableSetOf<String>()

    fun get(host: String): ImageBitmap? = synchronized(cache) { cache.get(host) }

    fun load(host: String, sizePx: Int): ImageBitmap? {
        if (host.isBlank()) return null
        synchronized(cache) { cache.get(host)?.let { return it } }
        synchronized(attempted) { if (!attempted.add(host)) return null }
        val decoded = runCatching {
            val connection = URL("https://" + host + "/favicon.ico").openConnection() as HttpsURLConnection
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            connection.instanceFollowRedirects = true
            connection.useCaches = true
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return null
        val scaled = runCatching {
            Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
        }.getOrDefault(decoded)
        val image = scaled.asImageBitmap()
        synchronized(cache) { cache.put(host, image) }
        return image
    }
}
