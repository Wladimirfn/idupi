package com.idupi.app.ui.iducar

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class AppDrawerFilter(val label: String) {
    ALL("Todas"),
    CAR_SYSTEM("Auto y sistema"),
    NAV_MEDIA("Navegación y media"),
}

/**
 * Full automotive app drawer inside IDUCar Launcher so every factory car app
 * (Radio, Camera/360, Bluetooth, Car Settings, AutoKit/ZLink) plus YouTube,
 * Waze, Maps, and Spotify stay 1 tap away.
 *
 * Uses an explicit "Fijar" edit mode instead of a tiny nested star corner
 * button so driving taps on compact 800x480 screens never mis-tap.
 */
@Composable
internal fun IduCarAppDrawerPanel(
    modifier: Modifier,
    palette: CockpitPalette,
    installedApps: List<CarQuickApp>,
    pinnedPackages: Set<String>,
    launcherEnabled: Boolean,
    compact: Boolean,
    onLaunchApp: (CarQuickApp) -> Unit,
    onTogglePinApp: (CarQuickApp) -> Unit,
    onRefreshApps: () -> Unit,
    onOpenMainApp: () -> Unit,
    onOpenAndroidSettings: () -> Unit,
    onOpenHomeSettings: () -> Unit,
) {
    var filter by remember { mutableStateOf(AppDrawerFilter.ALL) }
    var pinEditMode by remember { mutableStateOf(false) }

    val visibleApps = remember(installedApps, filter) {
        when (filter) {
            AppDrawerFilter.ALL -> installedApps
            AppDrawerFilter.CAR_SYSTEM -> installedApps.filter { VehicleMaintenancePolicy.isCarOrSystemApp(it) }
            AppDrawerFilter.NAV_MEDIA -> installedApps.filter { VehicleMaintenancePolicy.isNavOrMediaApp(it) }
        }
    }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Apps (${visibleApps.size})",
                        color = palette.textPrimary,
                        fontSize = if (compact) 16.sp else 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (pinEditMode) {
                        Text(
                            text = "Toca una app para fijarla en la barra (${pinnedPackages.size}/${VehicleMaintenancePolicy.MAX_QUICK_APPS})",
                            color = palette.warning,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                DrawerUtilityButton(
                    icon = if (pinEditMode) Icons.Default.Star else Icons.Default.StarBorder,
                    label = if (pinEditMode) "Listo" else "Fijar",
                    palette = palette,
                    highlight = pinEditMode,
                    compact = compact,
                    onClick = { pinEditMode = !pinEditMode },
                )
                DrawerUtilityButton(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    label = "IDUPI",
                    palette = palette,
                    highlight = false,
                    compact = compact,
                    onClick = onOpenMainApp,
                )
                DrawerUtilityButton(
                    icon = Icons.Default.Settings,
                    label = "Ajustes",
                    palette = palette,
                    highlight = false,
                    compact = compact,
                    onClick = onOpenAndroidSettings,
                )
                if (launcherEnabled) {
                    DrawerUtilityButton(
                        icon = Icons.Default.Home,
                        label = "Inicio",
                        palette = palette,
                        highlight = false,
                        compact = compact,
                        onClick = onOpenHomeSettings,
                    )
                }
                IconButton(
                    onClick = onRefreshApps,
                    modifier = Modifier
                        .size(if (compact) 34.dp else 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.surfaceElevated),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualizar apps", tint = palette.textSecondary)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppDrawerFilter.entries.forEach { tab ->
                    val selected = filter == tab
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) palette.accent else palette.surfaceElevated)
                            .border(
                                width = 1.dp,
                                color = if (selected) palette.accent else palette.border,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { filter = tab }
                            .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 6.dp else 8.dp),
                    ) {
                        Text(
                            text = tab.label,
                            color = if (selected) Color.White else palette.textPrimary,
                            fontSize = if (compact) 12.sp else 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }

            if (visibleApps.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (installedApps.isEmpty()) {
                            "Cargando aplicaciones instaladas…"
                        } else {
                            "No hay aplicaciones en esta categoría."
                        },
                        color = palette.textSecondary,
                        fontSize = 15.sp,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = if (compact) 114.dp else 140.dp),
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(visibleApps, key = { it.packageName }) { app ->
                        AppDrawerTile(
                            app = app,
                            palette = palette,
                            pinned = app.packageName in pinnedPackages,
                            pinEditMode = pinEditMode,
                            compact = compact,
                            onClick = {
                                if (pinEditMode) onTogglePinApp(app) else onLaunchApp(app)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerUtilityButton(
    icon: ImageVector,
    label: String,
    palette: CockpitPalette,
    highlight: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 10.dp, vertical = 4.dp),
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (highlight) palette.warning else palette.accentSecondary,
            modifier = Modifier.size(15.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            label,
            color = if (highlight) palette.warning else palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun AppDrawerTile(
    app: CarQuickApp,
    palette: CockpitPalette,
    pinned: Boolean,
    pinEditMode: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val iconBitmap by produceState<ImageBitmap?>(
        initialValue = IduCarIconCache.get(app.packageName),
        app.packageName,
    ) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                IduCarIconCache.load(context, app.packageName, 112)
            }
        }
    }

    val borderColor = when {
        pinEditMode && pinned -> palette.warning
        pinEditMode -> palette.accent.copy(alpha = 0.6f)
        pinned -> palette.accent.copy(alpha = 0.7f)
        else -> palette.border
    }

    Box(
        modifier = Modifier
            .height(if (compact) 94.dp else 110.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surfaceElevated)
            .border(width = if (pinEditMode && pinned) 2.dp else 1.dp, color = borderColor, shape = RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(if (compact) 8.dp else 10.dp),
    ) {
        if (pinned || pinEditMode) {
            Icon(
                imageVector = if (pinned) Icons.Default.Star else Icons.Default.StarBorder,
                contentDescription = null,
                tint = if (pinned) palette.warning else palette.textSecondary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(16.dp),
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            val bmp = iconBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = app.label,
                    modifier = Modifier
                        .size(if (compact) 38.dp else 46.dp)
                        .clip(RoundedCornerShape(12.dp)),
                )
            } else {
                Icon(
                    Icons.Default.Apps,
                    contentDescription = app.label,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(if (compact) 32.dp else 38.dp),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = app.label,
                color = palette.textPrimary,
                fontSize = if (compact) 12.sp else 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (app.isSystemApp) {
                Text(
                    text = "Sistema",
                    color = palette.textSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
        }
    }
}
