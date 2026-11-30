package com.owlynights.mihonlift.logging

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.owlynights.mihonlift.BuildConfig
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps this app's own log (Kotlin and native engine messages) in a small rotating file, so it
 * survives restarts and phones whose system log buffer only holds a few seconds. A daemon thread
 * follows `logcat --pid=<this process>`: apps may read their own log without any permission.
 */
object AppLog {
    private const val TAG = "AppLog"
    private const val MAX_BYTES = 1L * 1024 * 1024 // per file; app.log + app.log.1 = 2 MB at most

    @Volatile private var started = false

    private fun dir(context: Context) = File(context.filesDir, "logs").apply { mkdirs() }
    private fun current(context: Context) = File(dir(context), "app.log")
    private fun previous(context: Context) = File(dir(context), "app.log.1")

    /** Starts recording; call once from Application.onCreate. */
    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        Thread({ record(app) }, "AppLog").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun record(context: Context) {
        try {
            val proc = ProcessBuilder("logcat", "-v", "threadtime", "--pid=${Process.myPid()}")
                .redirectErrorStream(true)
                .start()
            var file = current(context)
            var out = FileWriter(file, true)
            out.write("\n===== MihonLift ${BuildConfig.VERSION_NAME} started ${stamp()} (pid ${Process.myPid()}) =====\n")
            out.flush()
            proc.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    out.write(line)
                    out.write("\n")
                    // Flush every line: the most useful lines are the ones right before a crash.
                    out.flush()
                    if (file.length() > MAX_BYTES) {
                        out.close()
                        previous(context).delete()
                        file.renameTo(previous(context))
                        file = current(context)
                        out = FileWriter(file, true)
                    }
                }
            }
            out.close()
        } catch (e: Exception) {
            Log.w(TAG, "Log recording stopped", e)
        }
    }

    /** The recorded log, oldest first. */
    fun read(context: Context): String = buildString {
        previous(context).takeIf { it.exists() }?.let { append(it.readText()) }
        current(context).takeIf { it.exists() }?.let { append(it.readText()) }
    }

    /** Deletes the recorded log; recording continues into a fresh file. */
    fun clear(context: Context) {
        previous(context).delete()
        runCatching { FileWriter(current(context), false).use { it.write("===== Log cleared ${stamp()} =====\n") } }
    }

    /** Device, app and recent-exit summary placed at the top of exports and bug reports. */
    fun deviceSummary(context: Context, extra: List<Pair<String, String>> = emptyList()): List<Pair<String, String>> = buildList {
        add("App" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
        add("Device" to "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        if (Build.VERSION.SDK_INT >= 31) add("SoC" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
        add("Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.firstOrNull()}")
        addAll(extra)
    }

    /** The last few times this app's process ended (crash, low memory, killed...), newest first. */
    fun recentExits(context: Context, max: Int = 5): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        return runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, max).map { e ->
                val reason = when (e.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                    ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
                    ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${e.status}"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
                    ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
                    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
                    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
                    ApplicationExitInfo.REASON_FREEZER -> "frozen"
                    15 -> "app state changed" // REASON_PACKAGE_STATE_CHANGE (API 34)
                    16 -> "app updated" // REASON_PACKAGE_UPDATED (API 34)
                    else -> "other (${e.reason})"
                }
                "${stamp(e.timestamp)}  $reason" + (e.description?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            }
        }.getOrDefault(emptyList())
    }

    /** Writes a shareable text file: summary, recent exits, then the log. */
    fun exportFile(context: Context, summary: List<Pair<String, String>>): File {
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val name = "mihonlift-log-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        return File(dir, name).apply { writeText(exportText(context, summary)) }
    }

    fun exportText(context: Context, summary: List<Pair<String, String>>): String = buildString {
        appendLine("MihonLift log, exported ${stamp()}")
        summary.forEach { (k, v) -> appendLine("$k: $v") }
        val exits = recentExits(context)
        if (exits.isNotEmpty()) {
            appendLine()
            appendLine("Recent app exits:")
            exits.forEach { appendLine("  $it") }
        }
        appendLine()
        append(read(context))
    }

    private fun stamp(millis: Long = System.currentTimeMillis()) =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))
}
