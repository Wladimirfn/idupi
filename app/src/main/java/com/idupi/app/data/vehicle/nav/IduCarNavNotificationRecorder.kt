package com.idupi.app.data.vehicle.nav

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Bounding and selection rules for the navigation notification recordings.
 *
 * Pure on purpose: the listener cannot be unit-tested, so every rule that
 * decides what is written and what is deleted lives here.
 */
internal object IduCarNavRecorderPolicy {

    const val MAX_LINES_PER_FILE = 2_000
    const val MAX_FILES = 7

    const val EVENT_POSTED = "posted"
    const val EVENT_REMOVED = "removed"

    /** Matches `Notification.CATEGORY_NAVIGATION`; kept as a literal for tests. */
    const val CATEGORY_NAVIGATION = "navigation"

    val NAV_PACKAGES = setOf(
        IduCarNavNotificationParser.WAZE_PACKAGE,
        IduCarNavNotificationParser.GOOGLE_MAPS_PACKAGE,
    )

    /** Waze, Google Maps, or any notification the system marks as navigation. */
    fun shouldRecord(packageName: String?, category: String?): Boolean =
        packageName in NAV_PACKAGES || category == CATEGORY_NAVIGATION

    /** `nav-YYYYMMDD.jsonl`, sorted by name equals oldest to newest. */
    fun fileNameFor(wallMillis: Long): String = "nav-${dateKey(wallMillis)}.jsonl"

    fun dateKey(wallMillis: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(wallMillis))

    /** Keeps the newest [maxLines] lines when a file grows past the cap. */
    fun keepLastLines(
        lines: List<String>,
        maxLines: Int = MAX_LINES_PER_FILE,
    ): List<String> = if (lines.size > maxLines) lines.takeLast(maxLines) else lines

    /** File names to delete so at most [maxFiles] recordings remain. */
    fun filesToPrune(
        fileNames: List<String>,
        maxFiles: Int = MAX_FILES,
    ): List<String> = fileNames.sorted().dropLast(maxFiles)

    fun isRecordingFile(name: String): Boolean =
        Regex("nav-\\d{8}\\.jsonl").matches(name)
}

/** One JSON line per navigation notification, with no Android dependency. */
internal object IduCarNavRecorderLine {

    fun build(
        wallMillis: Long,
        notification: IduCarNavNotification,
        channelId: String?,
        hasLargeIcon: Boolean,
        turn: IduCarNextTurn?,
        event: String,
    ): String = buildString {
        append('{')
        appendField("wallMillis", wallMillis)
        append(',')
        appendField("package", notification.packageName)
        append(',')
        appendField("category", notification.category)
        append(',')
        appendField("channelId", channelId)
        append(',')
        appendField("ongoing", notification.ongoing)
        append(',')
        appendField("title", notification.title)
        append(',')
        appendField("text", notification.text)
        append(',')
        appendField("subText", notification.subText)
        append(',')
        appendField("bigText", notification.bigText)
        append(',')
        appendField("infoText", notification.infoText)
        append(',')
        appendField("hasLargeIcon", hasLargeIcon)
        append(',')
        append("\"parsed\":")
        appendParsed(turn)
        append(',')
        appendField("event", event)
        append('}')
    }

    private fun StringBuilder.appendParsed(turn: IduCarNextTurn?) {
        if (turn == null) {
            append("null")
            return
        }
        append('{')
        appendField("maneuver", turn.maneuver.name)
        append(',')
        append("\"distanceMeters\":")
        append(turn.distanceMeters?.toString() ?: "null")
        append(',')
        appendField("street", turn.street)
        append(',')
        append("\"roundaboutExit\":")
        append(turn.roundaboutExit?.toString() ?: "null")
        append(',')
        appendField("source", turn.source.name)
        append(',')
        appendField("updatedElapsedMillis", turn.updatedElapsedMillis)
        append('}')
    }

    private fun StringBuilder.appendField(name: String, value: String?) {
        append('"').append(name).append("\":")
        appendJsonString(value)
    }

    private fun StringBuilder.appendField(name: String, value: Long) {
        append('"').append(name).append("\":").append(value)
    }

    private fun StringBuilder.appendField(name: String, value: Boolean) {
        append('"').append(name).append("\":").append(value)
    }

    private fun StringBuilder.appendJsonString(value: String?) {
        if (value == null) {
            append("null")
            return
        }
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }
}

/**
 * Appends the raw navigation notifications of Waze and Google Maps to
 * `getExternalFilesDir(null)/nav-recordings/nav-YYYYMMDD.jsonl`, so the owner
 * can pull them from a PC and improve the parser with real samples.
 *
 * Bounded to 2,000 lines per file and 7 files (oldest deleted), written on a
 * single background thread. Content never reaches logcat.
 */
internal class IduCarNavNotificationRecorder private constructor(
    private val directory: () -> File?,
    private val wallClock: () -> Long,
    private val executor: Executor,
) {

    fun record(
        notification: IduCarNavNotification,
        channelId: String?,
        hasLargeIcon: Boolean,
        turn: IduCarNextTurn?,
        event: String,
    ) {
        val wallMillis = wallClock()
        val line = IduCarNavRecorderLine.build(
            wallMillis = wallMillis,
            notification = notification,
            channelId = channelId,
            hasLargeIcon = hasLargeIcon,
            turn = turn,
            event = event,
        )
        executor.execute {
            runCatching { write(wallMillis, line) }
                .onFailure { Log.w(TAG, "could not record navigation event: ${it.javaClass.simpleName}") }
        }
    }

    private fun write(wallMillis: Long, line: String) {
        val root = directory() ?: return
        if (!root.exists() && !root.mkdirs()) return
        val file = File(root, IduCarNavRecorderPolicy.fileNameFor(wallMillis))
        val existing = if (file.exists()) {
            runCatching { file.readLines() }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val merged = existing + line
        val kept = IduCarNavRecorderPolicy.keepLastLines(merged)
        if (kept.size == merged.size) {
            file.appendText(line + "\n", Charsets.UTF_8)
        } else {
            file.writeText(kept.joinToString(separator = "\n", postfix = "\n"), Charsets.UTF_8)
        }
        prune(root)
    }

    private fun prune(root: File) {
        val names = root.list()
            ?.filter(IduCarNavRecorderPolicy::isRecordingFile)
            ?: return
        IduCarNavRecorderPolicy.filesToPrune(names).forEach { name ->
            runCatching { File(root, name).delete() }
        }
    }

    companion object {

        private const val TAG = "IduCarNavRecorder"
        private const val DIRECTORY_NAME = "nav-recordings"

        @Volatile
        private var instance: IduCarNavNotificationRecorder? = null

        fun get(context: Context): IduCarNavNotificationRecorder =
            instance ?: synchronized(this) {
                instance ?: newInstance(context).also { instance = it }
            }

        private fun newInstance(context: Context): IduCarNavNotificationRecorder {
            val appContext = context.applicationContext ?: context
            return IduCarNavNotificationRecorder(
                directory = {
                    appContext.getExternalFilesDir(null)?.resolve(DIRECTORY_NAME)
                },
                wallClock = System::currentTimeMillis,
                executor = Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "iducar-nav-recorder").apply { isDaemon = true }
                },
            )
        }
    }
}
