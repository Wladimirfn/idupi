package com.idupi.shell

import android.app.NotificationChannel
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.IBinder
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Locale

/** Outcome of a hidden-API channel operation; [text] is already owner-facing. */
data class ChannelOperation(val ok: Boolean, val text: String)

/**
 * Reads and changes another app's notification channels through the hidden
 * `INotificationManager` (T7a).
 *
 * The helper adopted the shell identity before reaching this code, so the
 * Binder calls carry the permissions that identity holds; the system still
 * decides whether that is enough (`enforceSystemOrSystemUI` may be UID-based,
 * which is why T7b runs a live probe). Reflection is used because the
 * interface, `ServiceManager` and `ParceledListSlice` are hidden APIs; the
 * bridge starts with `am instrument --no-hidden-api-checks` so the runtime
 * allows it.
 *
 * Every failure reports the exception class plus its message, never
 * notification content.
 */
class NotificationChannelBridge(private val context: Context) {

    /** One TAB line per channel: id, name, importance, ringtone flag. */
    fun list(packageName: String): ChannelOperation {
        val uid = packageUid(packageName)
            ?: return ChannelOperation(false, "No se encontró el paquete $packageName.")
        return try {
            val channels = channelsForPackage(manager(), packageName, uid)
            val lines = channels.mapNotNull { it.toLine() }
            ChannelOperation(true, lines.joinToString("\n"))
        } catch (error: Throwable) {
            ChannelOperation(false, failure("No se pudieron leer los canales de $packageName", error))
        }
    }

    /**
     * Sets one channel's importance and returns the importance read back from
     * the system. Importance 0 (NONE) never reaches here: the app and the
     * validator reject it because it would block listener delivery.
     */
    fun setImportance(packageName: String, channelId: String, importance: Int): ChannelOperation {
        val uid = packageUid(packageName)
            ?: return ChannelOperation(false, "No se encontró el paquete $packageName.")
        return try {
            val manager = manager()
            val channel = channelsForPackage(manager, packageName, uid)
                .firstOrNull { it.id == channelId }
                ?: return ChannelOperation(
                    false,
                    "No existe el canal $channelId en $packageName.",
                )
            channel.setImportance(importance)
            updateChannel(manager, packageName, uid, channel)
            val readBack = channelsForPackage(manager, packageName, uid)
                .firstOrNull { it.id == channelId }
                ?: return ChannelOperation(
                    false,
                    "No se pudo leer el canal $channelId después del cambio.",
                )
            ChannelOperation(true, readBack.importance.toString())
        } catch (error: Throwable) {
            ChannelOperation(
                false,
                failure("No se pudo cambiar el canal $channelId de $packageName", error),
            )
        }
    }

    // --- hidden API access ----------------------------------------------

    @Suppress("PrivateApi")
    private fun manager(): Any {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val getService = serviceManager.getMethod("getService", String::class.java)
        val binder = getService.invoke(null, NOTIFICATION_SERVICE) as? IBinder
            ?: throw IllegalStateException("servicio notification no disponible")
        val stub = Class.forName("android.app.INotificationManager\$Stub")
        val asInterface = stub.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, binder)
            ?: throw IllegalStateException("INotificationManager no disponible")
    }

    /**
     * Finds a hidden interface method by name and parameter count: the
     * interface signatures changed across Android releases.
     */
    @Suppress("PrivateApi")
    private fun findMethod(target: Any, name: String, parameterCount: Int): Method? =
        target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == parameterCount
        }

    @Suppress("PrivateApi")
    private fun channelsForPackage(
        manager: Any,
        packageName: String,
        uid: Int,
    ): List<NotificationChannel> {
        val method = findMethod(manager, GET_CHANNELS, 3)
            ?: throw NoSuchMethodException("$GET_CHANNELS/3")
        val slice = method.invoke(manager, packageName, uid, false)
        val list = asList(slice) ?: throw NoSuchMethodException("ParceledListSlice.getList")
        return list.filterIsInstance<NotificationChannel>()
    }

    @Suppress("PrivateApi")
    private fun updateChannel(
        manager: Any,
        packageName: String,
        uid: Int,
        channel: NotificationChannel,
    ) {
        findMethod(manager, UPDATE_CHANNEL, 3)?.let { method ->
            method.invoke(manager, packageName, uid, channel)
            return
        }
        // Newer interfaces add a `fromUser` flag; the system identity is not a
        // user edit, so it is false when the overload exists.
        val withFlag = findMethod(manager, UPDATE_CHANNEL, 4)
            ?: throw NoSuchMethodException("$UPDATE_CHANNEL/3")
        withFlag.invoke(manager, packageName, uid, channel, false)
    }

    /** ParceledListSlice is hidden and not a List: its getList() is read reflectively. */
    @Suppress("PrivateApi")
    private fun asList(value: Any?): List<*>? {
        if (value == null) return emptyList<Any>()
        if (value is List<*>) return value
        val getList = value.javaClass.methods.firstOrNull {
            it.name == "getList" && it.parameterCount == 0
        } ?: return null
        return getList.invoke(value) as? List<*>
    }

    private fun packageUid(packageName: String): Int? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageUid(
                packageName,
                PackageManager.PackageInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageUid(packageName, 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    // --- output ----------------------------------------------------------

    private fun NotificationChannel.toLine(): String? {
        // A channel whose id cannot be encoded in one TAB field cannot be
        // addressed back through `channel-importance`, so it is skipped.
        if (id.isEmpty() || id.any { it.isISOControl() }) return null
        val safeName = name?.toString().orEmpty()
            .map { if (it.isISOControl()) ' ' else it }
            .joinToString("")
        val ringtone = if (isRingtone()) 1 else 0
        return "$id\t$safeName\t$importance\t$ringtone"
    }

    /**
     * Ringtone channels are calls/voip (T7b never mutes them): the channel's
     * audio usage marks it, and some apps leave the usage unset and only name
     * the channel "call", "llamada", "voip" or "ring".
     */
    private fun NotificationChannel.isRingtone(): Boolean {
        val usage = runCatching { audioAttributes?.usage }.getOrNull()
        if (usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE) return true
        val haystack = "$id ${name?.toString().orEmpty()}".lowercase(Locale.ROOT)
        return RINGTONE_MARKERS.any { haystack.contains(it) }
    }

    private fun failure(prefix: String, error: Throwable): String {
        val cause = (error as? InvocationTargetException)?.targetException ?: error
        val detail = cause.message?.takeIf { it.isNotBlank() }
            ?.let { " (${short(it)})" }
            .orEmpty()
        return "$prefix: ${cause.javaClass.simpleName}$detail."
    }

    private fun short(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_ERROR_CHARS)

    private companion object {
        const val NOTIFICATION_SERVICE = "notification"
        const val GET_CHANNELS = "getNotificationChannelsForPackage"
        const val UPDATE_CHANNEL = "updateNotificationChannelForPackage"
        const val MAX_ERROR_CHARS = 240
        val RINGTONE_MARKERS = listOf("call", "llamada", "voip", "ring")
    }
}
