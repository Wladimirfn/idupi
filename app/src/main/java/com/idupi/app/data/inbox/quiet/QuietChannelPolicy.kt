package com.idupi.app.data.inbox.quiet

import com.idupi.app.data.inbox.CapturedMessage
import com.idupi.app.data.inbox.InboxNotificationStack
import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.phone.shell.NotificationChannelInfo
import com.idupi.app.domain.model.InboxApp
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * "Avisos solo de IDUPI" (notification-flow T7b): IDUPI lowers the source app
 * channels to MIN (1) so Android/Samsung suppresses heads-up, sound, lockscreen
 * and status-bar icons while still delivering posts to the listener. Calls are
 * never touched and NONE (0) is never used because it would block capture.
 */
const val QUIET_MIN_IMPORTANCE = 1
const val QUIET_LOW_IMPORTANCE = 2

/**
 * One source-app channel this feature lowered, with the importance to restore.
 * Persisted before the channel is touched, so a crash mid-operation can still
 * be undone from the saved value.
 */
@Serializable
data class QuietChannelRecord(
    val packageName: String,
    val channelId: String,
    val originalImportance: Int,
)

data class QuietChannelKey(val packageName: String, val channelId: String) {
    constructor(record: QuietChannelRecord) : this(record.packageName, record.channelId)
}

/**
 * The posted notification's channel facts from [android.service.notification.Ranking],
 * reduced to plain values so the policy stays JVM-testable.
 */
data class QuietRankingChannel(
    val id: String,
    val name: String?,
    val importance: Int,
    val ringtone: Boolean,
)

/** IDUPI's own audible notice for one quiet conversation. */
data class QuietNotice(
    val conversationKey: String,
    val notificationId: Int,
    val title: String,
    val text: String,
    val appLabel: String,
)

/** Process-wide state Ajustes shows for the quiet mode. */
data class QuietChannelState(
    val bridgeReady: Boolean = true,
    val isWorking: Boolean = false,
    val recordedChannels: Int = 0,
)

/** Ajustes/ViewModel surface; the production implementation owns the bridge. */
interface QuietChannelController {
    val state: kotlinx.coroutines.flow.StateFlow<QuietChannelState>

    fun onEnabled()

    fun onDisabled()

    fun onFollowedAppsChanged()

    /** The advanced phone access became ready: retry pending work. */
    fun onBridgeReady()
}

/**
 * Pure rules for the quiet mode (T7b).
 *
 * Only channels above MIN are lowered, never a call/ringtone channel, and never
 * to NONE: importance 0 would block the listener entirely. The helper already
 * reports the ringtone flag from the channel's AudioAttributes and id/name; the
 * ranking path repeats the call markers because some apps leave the usage unset.
 */
object QuietChannelPolicy {

    const val IMPORTANCE_MIN = QUIET_MIN_IMPORTANCE
    const val IMPORTANCE_LOW = QUIET_LOW_IMPORTANCE
    const val TARGET_IMPORTANCE = IMPORTANCE_MIN
    const val CALL_CATEGORY = "call"

    private val CALL_MARKERS = listOf("call", "llamada", "voip", "ring")

    fun shouldLower(importance: Int, ringtone: Boolean): Boolean =
        importance > TARGET_IMPORTANCE && !ringtone

    fun isCallChannel(category: String?, channelId: String?, channelName: String?): Boolean {
        if (category?.equals(CALL_CATEGORY, ignoreCase = true) == true) return true
        val haystack = "${channelId.orEmpty()} ${channelName.orEmpty()}".lowercase(Locale.ROOT)
        return CALL_MARKERS.any { haystack.contains(it) }
    }

    /** Channels the enable pass lowers; ringtone/call channels never appear. */
    fun channelsToLower(channels: List<NotificationChannelInfo>): List<NotificationChannelInfo> =
        channels.filter {
            shouldLower(it.importance, it.ringtone) &&
                !isCallChannel(null, it.id, it.name)
        }

    /** The record to persist before lowering [channel], or null when it is skipped. */
    fun recordFor(packageName: String, channel: NotificationChannelInfo): QuietChannelRecord? =
        channel
            .takeIf { shouldLower(it.importance, it.ringtone) && !isCallChannel(null, it.id, it.name) }
            ?.let { QuietChannelRecord(packageName, it.id, it.importance) }

    /** Followed app ids resolve to packages; an id without a dot is not a package. */
    fun packagesOf(followedApps: Set<String>): List<String> =
        followedApps.mapNotNull { appId ->
            InboxApp.fromId(appId)?.packageName ?: appId.takeIf { it.contains('.') }
        }.distinct().sorted()

    /** Partial restore: records whose channel did not come back stay for a retry. */
    fun remainingAfterRestore(
        records: List<QuietChannelRecord>,
        restored: Set<QuietChannelKey>,
    ): List<QuietChannelRecord> =
        records.filterNot { QuietChannelKey(it) in restored }

    /**
     * A channel restore is done when the channel no longer exists or its app is
     * gone: keeping those records forever would block a clean toggle-off.
     */
    fun shouldDropUnrestorable(helperText: String?): Boolean {
        val text = helperText.orEmpty()
        return text.contains("No existe el canal") ||
            text.contains("No se encontró el paquete") ||
            text.contains("paquete protegido", ignoreCase = true)
    }
}

/**
 * IDUPI's notice for a conversation captured from a quiet package. It uses the
 * same notification id as [InboxNotificationStack], so the processed alert that
 * later arrives through the normal notifier path replaces it in place (and the
 * existing closure paths cancel it) instead of showing a second notification.
 */
object QuietNoticePolicy {

    fun build(captured: CapturedMessage): QuietNotice {
        val key = inboxConversationKey(captured.app, captured.conversation)
        val title = captured.sender.trim()
            .ifEmpty { captured.conversation.trim() }
            .ifEmpty { InboxApp.displayLabel(captured.appLabel, captured.app) }
            .ifEmpty { "Mensajes" }
        return QuietNotice(
            conversationKey = key,
            notificationId = InboxNotificationStack.notificationId(key),
            title = title,
            text = captured.text.trim(),
            appLabel = InboxApp.displayLabel(captured.appLabel, captured.app),
        )
    }
}
