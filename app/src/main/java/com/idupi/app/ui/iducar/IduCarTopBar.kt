package com.idupi.app.ui.iducar

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.idupi.app.data.phone.PhoneStatusCollectors
import com.idupi.app.data.vehicle.nav.IduCarManeuver
import com.idupi.app.data.vehicle.nav.IduCarNavGuidanceBus
import com.idupi.app.data.vehicle.nav.IduCarNavSource
import com.idupi.app.data.vehicle.nav.IduCarNextTurn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Phone readings shown at the right end of the R3 pill. */
private data class CockpitPhoneStrip(
    val batteryPercent: Int? = null,
    val signalLevel: Int? = null,
    val online: Boolean = false,
)

/**
 * R3 top bar: the clock, one long pill and the close action. The pill holds
 * the browser's now-playing transport, the Open-Meteo temperature and wind at
 * the last known location, and the phone battery and signal. R9c: while Waze,
 * Google Maps or the own route has a next turn, the pill also shares its space
 * with the maneuver arrow, the distance and the street, and the transport
 * compacts. The vehicle, driving-status, theme and steering controls moved to
 * the side panel and to Ajustes.
 */
@Composable
internal fun CockpitTopBar(
    palette: CockpitPalette,
    clockText: String,
    webMediaState: WebMediaState,
    location: IduCarSolarLocation?,
    projectedCarDisplay: Boolean,
    compact: Boolean,
    onWebMediaToggle: () -> Unit,
    onWebMediaNext: () -> Unit,
    onWebMediaPrevious: () -> Unit,
    onExit: () -> Unit,
) {
    val phoneStrip = rememberPhoneStrip()
    val weather = rememberCockpitWeather(location, phoneStrip.online)
    val stableMedia = rememberStableMedia(webMediaState)
    // R9c: turn guidance moved into the media pill. The freshness ticker only
    // runs while a reading exists, so a parked cockpit keeps no idle timer for
    // it (R8 rule).
    val guidance by IduCarNavGuidanceBus.current.collectAsState()
    LaunchedEffect(guidance != null) {
        if (guidance == null) return@LaunchedEffect
        while (IduCarNavGuidanceBus.current.value != null) {
            delay(1_000L)
            IduCarNavGuidanceBus.refresh(SystemClock.elapsedRealtime())
        }
    }
    CockpitTopBarContent(
        palette = palette,
        clockText = clockText,
        webMediaState = stableMedia,
        guidance = guidance,
        weather = weather,
        showWeather = IduCarTopBarSlotPolicy.weatherVisible(
            location = location,
            weather = weather,
            online = phoneStrip.online,
        ),
        batteryPercent = phoneStrip.batteryPercent,
        signalLevel = phoneStrip.signalLevel,
        projectedCarDisplay = projectedCarDisplay,
        compact = compact,
        onWebMediaToggle = onWebMediaToggle,
        onWebMediaNext = onWebMediaNext,
        onWebMediaPrevious = onWebMediaPrevious,
        onExit = onExit,
    )
}

@Composable
private fun CockpitTopBarContent(
    palette: CockpitPalette,
    clockText: String,
    webMediaState: WebMediaState,
    weather: IduCarWeather?,
    showWeather: Boolean,
    batteryPercent: Int?,
    signalLevel: Int?,
    projectedCarDisplay: Boolean,
    compact: Boolean,
    guidance: IduCarNextTurn? = null,
    onWebMediaToggle: () -> Unit,
    onWebMediaNext: () -> Unit,
    onWebMediaPrevious: () -> Unit,
    onExit: () -> Unit,
) {
    val nowPlaying = IduCarTopBarSlotPolicy.nowPlaying(webMediaState)
    // The buttons sit inside the pill: the pill is the button height plus a
    // small inset, so nothing pokes out above or below it.
    val mediaButtonSize = when {
        !projectedCarDisplay -> 36.dp
        compact -> 48.dp
        else -> 48.dp
    }
    // R9c: while guidance shares the pill, the transport compacts to leave the
    // turn arrow, the distance and the street their own side.
    val compactMediaSize = if (projectedCarDisplay) 40.dp else 32.dp
    val buttonSize = if (guidance != null) compactMediaSize else mediaButtonSize
    val pillHeight = mediaButtonSize + 8.dp
    val exitSize = if (projectedCarDisplay && !compact) 56.dp else if (projectedCarDisplay) 48.dp else if (compact) 38.dp else 44.dp
    val pillShape = CircleShape

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        Text(
            text = clockText,
            color = palette.textPrimary,
            fontSize = if (compact) 20.sp else 26.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .height(pillHeight)
                .cockpitGlass(palette, pillShape)
                .padding(horizontal = if (compact) 6.dp else 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (guidance != null) {
                TurnGuidanceSlot(
                    modifier = Modifier.weight(1f),
                    guidance = guidance,
                    palette = palette,
                    compact = compact,
                )
                PillDivider(palette = palette)
            } else {
                Text(
                    text = nowPlaying.label,
                    color = if (nowPlaying.controlsEnabled) palette.textPrimary else palette.textSecondary,
                    fontSize = if (compact) 11.sp else 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 2.dp),
                )
            }
            MediaPillButton(
                icon = Icons.Default.SkipPrevious,
                description = "Pista anterior",
                enabled = nowPlaying.controlsEnabled,
                size = buttonSize,
                palette = palette,
                onClick = onWebMediaPrevious,
            )
            MediaPillButton(
                icon = if (nowPlaying.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                description = if (nowPlaying.playing) "Pausar" else "Reproducir",
                enabled = nowPlaying.controlsEnabled,
                size = buttonSize,
                palette = palette,
                highlighted = true,
                onClick = onWebMediaToggle,
            )
            MediaPillButton(
                icon = Icons.Default.SkipNext,
                description = "Pista siguiente",
                enabled = nowPlaying.controlsEnabled,
                size = buttonSize,
                palette = palette,
                onClick = onWebMediaNext,
            )

            if (guidance == null && showWeather && weather != null) {
                PillDivider(palette = palette)
                WeatherSlot(palette = palette, weather = weather, compact = compact)
            }
            PillDivider(palette = palette)
            PhoneStripSlot(
                palette = palette,
                batteryPercent = batteryPercent,
                signalLevel = signalLevel,
                compact = compact,
            )
        }

        val exitInteraction = remember { MutableInteractionSource() }
        val exitShape = if (projectedCarDisplay) CircleShape else RoundedCornerShape(12.dp)
        IconButton(
            onClick = onExit,
            modifier = Modifier
                .size(exitSize)
                .clip(exitShape)
                .background(palette.danger.copy(alpha = 0.16f))
                .then(Modifier.carFocusRing(exitInteraction, exitShape, palette.danger)),
            interactionSource = exitInteraction,
        ) {
            Icon(Icons.Default.Close, contentDescription = "Salir de IDUCar", tint = palette.danger)
        }
    }
}

@Composable
private fun TurnGuidanceSlot(
    modifier: Modifier,
    guidance: IduCarNextTurn,
    palette: CockpitPalette,
    compact: Boolean,
) {
    val distance = IduCarNavTextFormatter.distanceText(guidance.distanceMeters)
    val caption = IduCarNavTextFormatter.maneuverCaption(
        maneuver = guidance.maneuver,
        roundaboutExit = guidance.roundaboutExit,
    )
    val detail = guidance.street?.takeIf { it.isNotBlank() } ?: caption
    val urgent = (guidance.distanceMeters ?: Int.MAX_VALUE) < 100
    val description = listOfNotNull(caption, distance, guidance.street).joinToString(", ")
    Row(
        modifier = modifier.semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
    ) {
        IduCarManeuverArrow(
            maneuver = guidance.maneuver,
            roundaboutExit = guidance.roundaboutExit,
            color = palette.accent,
            modifier = Modifier.size(if (compact) 36.dp else 42.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = distance ?: caption,
                color = if (urgent) palette.warning else palette.textPrimary,
                fontSize = if (compact) 15.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                color = palette.textSecondary,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MediaPillButton(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    size: Dp,
    palette: CockpitPalette,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(size / 2)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .then(
                // The play button keeps its fill when disabled (only dimmer),
                // so the pill never changes shape when media comes and goes.
                if (highlighted) {
                    Modifier.background(palette.accent.copy(alpha = if (enabled) 1f else 0.35f))
                } else {
                    Modifier
                },
            )
            .then(Modifier.carFocusRing(interaction, shape, palette.accentSecondary)),
        interactionSource = interaction,
    ) {
        val tint = when {
            highlighted -> Color.White.copy(alpha = if (enabled) 1f else 0.7f)
            !enabled -> palette.textSecondary.copy(alpha = 0.45f)
            else -> palette.textPrimary
        }
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(if (size >= 48.dp) 22.dp else 20.dp),
        )
    }
}

@Composable
private fun PillDivider(palette: CockpitPalette) {
    Spacer(modifier = Modifier.width(4.dp))
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(26.dp)
            .background(palette.border.copy(alpha = 0.55f)),
    )
    Spacer(modifier = Modifier.width(4.dp))
}

@Composable
private fun WeatherSlot(
    palette: CockpitPalette,
    weather: IduCarWeather,
    compact: Boolean,
) {
    // Icons tell temperature and wind apart: "8 km/h" alone read as speed.
    val iconSize = if (compact) 13.dp else 15.dp
    val fontSize = if (compact) 11.sp else 12.sp
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            Icons.Default.Thermostat,
            contentDescription = "Temperatura",
            tint = palette.textSecondary,
            modifier = Modifier.size(iconSize),
        )
        Text(
            text = IduCarWeatherPolicy.formatTemperature(weather.temperatureC),
            color = palette.textPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            Icons.Default.Air,
            contentDescription = "Viento",
            tint = palette.textSecondary,
            modifier = Modifier.size(iconSize),
        )
        Text(
            text = IduCarWeatherPolicy.formatWind(weather.windSpeedKmh),
            color = palette.textPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun PhoneStripSlot(
    palette: CockpitPalette,
    batteryPercent: Int?,
    signalLevel: Int?,
    compact: Boolean,
) {
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BatteryGlyph(
                palette = palette,
                percent = batteryPercent,
                compact = compact,
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = IduCarTopBarSlotPolicy.batteryLabel(batteryPercent),
                color = palette.textPrimary,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        SignalBars(palette = palette, level = signalLevel, compact = compact)
    }
}

@Composable
private fun BatteryGlyph(
    palette: CockpitPalette,
    percent: Int?,
    compact: Boolean,
) {
    val color = when {
        percent == null -> palette.textSecondary
        IduCarTopBarSlotPolicy.batteryLow(percent) -> palette.danger
        else -> palette.success
    }
    val ratio = ((percent ?: 0).coerceIn(0, 100)) / 100f
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .width(if (compact) 14.dp else 16.dp)
                .height(if (compact) 7.dp else 8.dp)
                .border(1.dp, color, RoundedCornerShape(2.dp))
                .padding(1.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(ratio)
                    .background(color),
            )
        }
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(4.dp)
                .background(color),
        )
    }
}

@Composable
private fun SignalBars(
    palette: CockpitPalette,
    level: Int?,
    compact: Boolean,
) {
    val filled = IduCarTopBarSlotPolicy.signalBars(level)
    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        repeat(4) { index ->
            val height = (if (compact) 3 else 4) + index * 2
            Box(
                modifier = Modifier
                    .width(if (compact) 2.dp else 3.dp)
                    .height(height.dp)
                    .background(if (index < filled) palette.textPrimary else palette.border),
            )
        }
    }
}

@Composable
private fun rememberPhoneStrip(): CockpitPhoneStrip {
    val context = LocalContext.current
    val collectors = remember(context) { PhoneStatusCollectors(context) }
    var strip by remember { mutableStateOf(CockpitPhoneStrip()) }
    LaunchedEffect(collectors) {
        while (true) {
            strip = withContext(Dispatchers.Default) {
                CockpitPhoneStrip(
                    batteryPercent = collectors.battery()?.percent,
                    signalLevel = collectors.signal()?.level,
                    online = collectors.isOnline(),
                )
            }
            delay(30_000L)
        }
    }
    return strip
}

@Composable
private fun rememberCockpitWeather(
    location: IduCarSolarLocation?,
    online: Boolean,
): IduCarWeather? {
    var weather by remember { mutableStateOf<IduCarWeather?>(null) }
    val target = location?.takeIf { it.isValid }
    // Keep the last reading through network drops: clearing it on every
    // online flip made the slot vanish and the pill jump.
    LaunchedEffect(target?.latitude, target?.longitude, online) {
        if (target == null || !online) return@LaunchedEffect
        while (true) {
            IduCarWeatherClient.fetch(target)?.let { weather = it }
            delay(IduCarWeatherPolicy.REFRESH_MILLIS)
        }
    }
    return weather
}

@Preview(name = "Top bar 800x400", widthDp = 800, heightDp = 400, showBackground = true)
@Composable
private fun CockpitTopBarPreviewWide() {
    val palette = cockpitPalette(nightMode = true)
    Box(modifier = Modifier.fillMaxSize().background(palette.bg).padding(14.dp)) {
        CockpitTopBarContent(
            palette = palette,
            clockText = "18:42",
            webMediaState = WebMediaState(
                hasMedia = true,
                playing = true,
                title = "Bohemian Rhapsody",
            ),
            weather = IduCarWeather(temperatureC = 21.4, windSpeedKmh = 12.3),
            showWeather = true,
            batteryPercent = 82,
            signalLevel = 3,
            projectedCarDisplay = true,
            compact = false,
            onWebMediaToggle = {},
            onWebMediaNext = {},
            onWebMediaPrevious = {},
            onExit = {},
        )
    }
}

@Preview(name = "Top bar 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun CockpitTopBarPreviewCompact() {
    val palette = cockpitPalette(nightMode = true)
    Box(modifier = Modifier.fillMaxSize().background(palette.bg).padding(8.dp)) {
        CockpitTopBarContent(
            palette = palette,
            clockText = "07:05",
            webMediaState = WebMediaState(
                hasMedia = true,
                playing = false,
                title = "Lofi para manejar de noche",
            ),
            weather = IduCarWeather(temperatureC = 8.2, windSpeedKmh = 4.0),
            showWeather = true,
            batteryPercent = 64,
            signalLevel = 2,
            projectedCarDisplay = true,
            compact = true,
            onWebMediaToggle = {},
            onWebMediaNext = {},
            onWebMediaPrevious = {},
            onExit = {},
        )
    }
}

@Preview(name = "Top bar guidance 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun CockpitTopBarPreviewGuidanceCompact() {
    val palette = cockpitPalette(nightMode = false)
    Box(modifier = Modifier.fillMaxSize().background(palette.bg).padding(8.dp)) {
        CockpitTopBarContent(
            palette = palette,
            clockText = "07:05",
            webMediaState = WebMediaState(
                hasMedia = true,
                playing = true,
                title = "Lofi para manejar de noche",
            ),
            weather = IduCarWeather(temperatureC = 8.2, windSpeedKmh = 4.0),
            showWeather = true,
            batteryPercent = 64,
            signalLevel = 2,
            projectedCarDisplay = true,
            compact = true,
            guidance = IduCarNextTurn(
                maneuver = IduCarManeuver.ROUNDABOUT,
                distanceMeters = 240,
                street = "Rotonda Av. Alemania",
                roundaboutExit = 3,
                source = IduCarNavSource.WAZE,
                updatedElapsedMillis = 0L,
            ),
            onWebMediaToggle = {},
            onWebMediaNext = {},
            onWebMediaPrevious = {},
            onExit = {},
        )
    }
}

@Preview(name = "Top bar sin reproducción 533x320", widthDp = 533, heightDp = 320, showBackground = true)
@Composable
private fun CockpitTopBarPreviewNoMedia() {
    val palette = cockpitPalette(nightMode = false)
    Box(modifier = Modifier.fillMaxSize().background(palette.bg).padding(8.dp)) {
        CockpitTopBarContent(
            palette = palette,
            clockText = "12:00",
            webMediaState = WebMediaState(),
            weather = null,
            showWeather = false,
            batteryPercent = null,
            signalLevel = null,
            projectedCarDisplay = true,
            compact = true,
            onWebMediaToggle = {},
            onWebMediaNext = {},
            onWebMediaPrevious = {},
            onExit = {},
        )
    }
}

/**
 * The media state the pill shows. Position ticks do not re-key it, and a short
 * "no media" report keeps the last track for [IduCarTopBarSlotPolicy.NO_MEDIA_HOLD_MILLIS].
 */
@Composable
private fun rememberStableMedia(state: WebMediaState): WebMediaState {
    var shown by remember { mutableStateOf(state) }
    LaunchedEffect(state.hasMedia, state.playing, state.title) {
        if (shown.hasMedia && !state.hasMedia) {
            delay(IduCarTopBarSlotPolicy.NO_MEDIA_HOLD_MILLIS)
        }
        shown = state
    }
    return shown
}
