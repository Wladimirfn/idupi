package com.idupi.app.data.vehicle

import android.content.Context
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * R9d: records IDUCar's own log lines to a rotating file while the car
 * projection runs. The phone's logcat ring is small (about 5 MiB) and a long
 * drive can evict everything before it is read, so the drive leaves its own
 * trail.
 *
 * `logcat --pid=<own pid>` reads only this process's lines, which an app may
 * do without a permission. One tag filter per IDUCar tag keeps the recorded
 * content free of other apps' data, and `*:S` silences everything else.
 *
 * The IDUCar log lines are content-free by design (decisions, outcomes,
 * shapes); this recorder never adds the owner's words, destinations or keys.
 *
 * Pull the file from the phone with:
 * `/sdcard/Android/data/com.idupi.app/files/logs/iducar-drive.log`
 */
class IduCarDriveLogRecorder(private val context: Context) {

    private val lock = Any()
    private var logcatProcess: Process? = null
    private var pumpThread: Thread? = null

    /** Starts one logcat reader; a second call while running is a no-op. */
    fun start() {
        synchronized(lock) {
            if (logcatProcess != null) return
            val directory = context.getExternalFilesDir(LOG_DIR)
            if (directory == null) {
                Log.w(TAG, "drive log: external files dir unavailable")
                return
            }
            if (!directory.exists() && !directory.mkdirs()) {
                Log.w(TAG, "drive log: could not create $LOG_DIR")
                return
            }
            val file = File(directory, LOG_FILE)
            val started = runCatching {
                ProcessBuilder(logcatCommand()).redirectErrorStream(true).start()
            }
            val logcat = started.getOrNull()
            if (logcat == null) {
                val error = started.exceptionOrNull()?.javaClass?.simpleName ?: "unknown"
                Log.w(TAG, "drive log: logcat failed to start: $error")
                return
            }
            logcatProcess = logcat
            pumpThread = Thread({ pump(logcat, file) }, "IduCarDriveLog").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "drive log: recording started")
        }
    }

    /**
     * Stops the reader and the logcat child. The process is destroyed first so
     * its closed stdout unblocks [pump]; the thread is joined and, if it is
     * still alive, the child is killed forcibly. Never leaves an orphan.
     */
    fun stop() {
        val logcat: Process?
        val worker: Thread?
        synchronized(lock) {
            logcat = logcatProcess
            worker = pumpThread
            logcatProcess = null
            pumpThread = null
        }
        if (logcat == null) return
        runCatching { logcat.destroy() }
        runCatching { worker?.join(STOP_JOIN_MILLIS) }
        if (worker != null && worker.isAlive) {
            runCatching { logcat.destroyForcibly() }
            worker.interrupt()
            runCatching { worker.join(STOP_JOIN_MILLIS) }
        }
        Log.i(TAG, "drive log: recording stopped")
    }

    private fun pump(logcat: Process, file: File) {
        val writer = runCatching { openWriter(file) }.getOrNull() ?: return
        var output = writer
        var size = file.length()
        try {
            logcat.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val bytes = line.toByteArray(StandardCharsets.UTF_8).size + 1L
                    if (IduCarDriveLogRotation.shouldRotate(size, bytes)) {
                        runCatching { output.close() }
                        rotate(file)
                        output = openWriter(file)
                        size = 0L
                    }
                    output.write(line)
                    output.newLine()
                    // Flushed per line: a drive that ends in a crash still
                    // leaves every line up to the last one on disk.
                    output.flush()
                    size += bytes
                }
            }
        } catch (_: Throwable) {
            // The child was destroyed or the storage went away; the finally
            // block still closes the file.
        } finally {
            runCatching { output.close() }
        }
    }

    private fun openWriter(file: File): BufferedWriter =
        BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), StandardCharsets.UTF_8))

    /** One `.1` backup: the current file becomes it, the previous one is dropped. */
    private fun rotate(file: File) {
        val backup = File(file.parentFile, LOG_FILE + BACKUP_SUFFIX)
        runCatching { if (backup.exists()) backup.delete() }
        val renamed = runCatching { file.exists() && file.renameTo(backup) }.getOrDefault(false)
        if (!renamed) runCatching { file.delete() }
    }

    private fun logcatCommand(): List<String> = buildList {
        add("logcat")
        add("-v")
        add("time")
        add("--pid=${android.os.Process.myPid()}")
        TAGS.forEach { tag -> add("$tag:V") }
        add("*:S")
    }

    private companion object {
        private const val TAG = "IduCarDriveLog"
        private const val LOG_DIR = "logs"
        private const val LOG_FILE = "iducar-drive.log"
        private const val BACKUP_SUFFIX = ".1"
        private const val STOP_JOIN_MILLIS = 500L

        /**
         * Every IduCar* tag the app logs under. Tags are matched by logcat
         * filter spec; anything else is silenced by `*:S`.
         */
        private val TAGS = listOf(
            "IduCar",
            "IduCarActivity",
            "IduCarBridgeClient",
            "IduCarBridgeServer",
            "IduCarBridgeService",
            "IduCarCockpit",
            "IduCarConsent",
            "IduCarDriveLog",
            "IduCarHeardAlerts",
            "IduCarLauncher",
            "IduCarMiniMap",
            "IduCarModel",
            "IduCarNav",
            "IduCarNavRecorder",
            "IduCarProjection",
            "IduCarRender",
            "IduCarSensors",
            "IduCarTypePrompt",
            // R10h: the agent turn lines ("agent turn: started/done") also land
            // under this tag, next to the existing voice decision log.
            "IduCarVoice",
            "IduCarWebAccount",
            // R10g: the shared assistant turn outcome line.
            "IdupiCarAssistant",
        )
    }
}

/**
 * Pure rotation decision for [IduCarDriveLogRecorder], separated so the JVM
 * tests cover the 1 MiB boundary without touching storage or logcat.
 */
internal object IduCarDriveLogRotation {

    /** Rotate at 1 MiB and keep one backup, per the R9d drive-log contract. */
    const val MAX_BYTES = 1024L * 1024L

    fun shouldRotate(
        currentBytes: Long,
        incomingBytes: Long,
        maxBytes: Long = MAX_BYTES,
    ): Boolean = currentBytes > 0L && currentBytes + incomingBytes > maxBytes
}
