package com.idupi.app.data.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import com.idupi.app.R

/**
 * R10d: one original water-drop sound shared by IDUPI's audible notification
 * channels.
 *
 * Android freezes a channel's sound once the channel exists, so every audible
 * channel is created twice: `<base>_v2` with the water drop and
 * `<base>_v2_silent` with no sound. Notifications pick the twin that matches
 * the owner's "Sonido de gota en notificaciones" switch. The pre-R10d channel
 * id is deleted after the twins exist; Android keeps already-posted
 * notifications visible, only the old channel definition goes away.
 */
object IduPiWaterDropSound {

    /** Suffix of the channel that plays [R.raw.idupi_water_drop]. */
    const val SOUND_SUFFIX = "_v2"

    /** Suffix of the silent twin used while the owner switch is off. */
    const val SILENT_SUFFIX = "_v2_silent"

    /**
     * Cached value of [com.idupi.app.domain.model.InboxSettings.waterDropNotificationsEnabled].
     * Defaults to ON until the DataStore flow emits; [com.idupi.app.IduPiApp]
     * keeps it in sync, so notification builders need no blocking read.
     */
    @Volatile
    var enabled: Boolean = true
        private set

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun soundUri(context: Context): Uri =
        Uri.parse("android.resource://${context.packageName}/${R.raw.idupi_water_drop}")

    /** The channel id to post on right now, honoring the owner switch. */
    fun channelId(baseId: String): String =
        baseId + if (enabled) SOUND_SUFFIX else SILENT_SUFFIX

    /** True for either R10d twin of [baseId], including the old base channel. */
    fun isManagedChannel(baseId: String, channelId: String?): Boolean =
        channelId == baseId || channelId == baseId + SOUND_SUFFIX || channelId == baseId + SILENT_SUFFIX

    /**
     * Creates the sound/silent twins and retires the legacy channel id. Safe to
     * call repeatedly; Android ignores an existing channel definition.
     */
    fun ensureChannels(
        context: Context,
        baseId: String,
        name: String,
        importance: Int,
        description: String,
        showBadge: Boolean = true,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        manager.createNotificationChannel(
            NotificationChannel(baseId + SOUND_SUFFIX, name, importance).apply {
                this.description = description
                setShowBadge(showBadge)
                setSound(soundUri(context), attributes)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(baseId + SILENT_SUFFIX, "$name (sin sonido)", importance).apply {
                this.description = description
                setShowBadge(showBadge)
                setSound(null, null)
            },
        )
        if (manager.getNotificationChannel(baseId) != null) {
            runCatching { manager.deleteNotificationChannel(baseId) }
        }
    }
}
