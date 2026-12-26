package com.zakius.caravanserai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File
import java.util.Date

internal object CrashLog {
    fun install(app: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val time = System.currentTimeMillis()
                val report = buildString {
                    appendLine("Java crash · ${Date(time)}")
                    appendLine("${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}")
                    val name = thread.name.takeIf { it.matches(Regex("""[\w.-]{1,80}""")) }
                    appendLine("Thread ${name ?: thread.id}")
                    // Messages can include signed URLs, cookies or response bodies. Keep only types and frames.
                    var cause: Throwable? = error
                    val seen = HashSet<Throwable>()
                    var causes = 0
                    while (cause != null && seen.add(cause) && causes++ < 8) {
                        if (cause !== error) append("Caused by: ")
                        appendLine(cause.javaClass.name)
                        val frames = cause.stackTrace
                        val limit = minOf(frames.size, 100)
                        for (i in 0 until limit) appendLine("  at ${frames[i]}")
                        if (frames.size > limit) appendLine("  ... ${frames.size - limit} more")
                        cause = cause.cause
                    }
                }
                save(app, time, report, overwrite = true)
            } catch (_: Throwable) {
                // Even an out-of-memory crash must reach Android's handler.
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }

    private fun file(app: Context) = File(app.noBackupFilesDir, "last-crash")

    fun load(app: Context): String? {
        val saved = runCatching { file(app).readText() }.getOrNull()
        val nl = saved?.indexOf('\n') ?: -1
        val time = if (nl > 0) saved!!.substring(0, nl).toLongOrNull() else null
        val report = if (time != null && time > 0L) saved!!.substring(nl + 1).takeIf { it.isNotBlank() } else null
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { latestExit(app, if (report != null) time!! else 0L) }.getOrNull()?.let { return it }
        }
        return report
    }

    @androidx.annotation.RequiresApi(30)
    private fun latestExit(app: Context, since: Long): String? {
        val manager = app.getSystemService(ActivityManager::class.java) ?: return null
        // Newest first. The saved event time also keeps an old exit from replacing a newer Java crash.
        for (exit in manager.getHistoricalProcessExitReasons(app.packageName, 0, 0)) {
            if (exit.timestamp <= since) break
            if (exit.processName != app.packageName) continue
            if (exit.reason != ApplicationExitInfo.REASON_CRASH_NATIVE && exit.reason != ApplicationExitInfo.REASON_ANR) continue
            val date = Date(exit.timestamp)
            @Suppress("DEPRECATION")
            val updated = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
            val appLine = if (updated > 0L && exit.timestamp >= updated) {
                "${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}"
            } else {
                "${BuildConfig.APP_NAME} (read on ${BuildConfig.VERSION_NAME})"
            }
            val report = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> {
                    val signal = if (exit.status > 0) " · ${Os.strsignal(exit.status)} (${exit.status})" else ""
                    "Native crash · $date$signal\n$appLine"
                }
                else -> {
                    val stack = runCatching { mainStack(exit) }.getOrNull()
                    "App not responding · $date\n$appLine\n${stack ?: "Main thread stack unavailable"}"
                }
            }
            save(app, exit.timestamp, report)
            return report
        }
        return null
    }

    @androidx.annotation.RequiresApi(30)
    private fun mainStack(exit: ApplicationExitInfo): String? {
        if (exit.pid <= 0) return null
        // A dump can include other processes, arbitrary thread names and application data.
        val section = "----- pid ${exit.pid} "
        val frame = Regex("""  at [\w.$<>-]+\([\w.$ :<>-]*\)""")
        return exit.traceInputStream?.bufferedReader()?.useLines { lines ->
            lines.dropWhile { !it.startsWith(section) }.drop(1)
                .takeWhile { !it.startsWith("----- end ") && !it.startsWith("----- pid ") }
                .dropWhile { !it.startsWith("\"main\" ") }.drop(1)
                .takeWhile { it.isNotBlank() && !it.startsWith('"') }
                .filter { frame.matches(it) }.take(100).joinToString("\n").ifEmpty { null }
        }
    }

    @Synchronized
    private fun save(app: Context, time: Long, report: String, overwrite: Boolean = false) {
        val target = file(app)
        if (!overwrite && target.exists()) {
            // A thread may have crashed while we were reading Android's trace.
            val existing = runCatching {
                target.bufferedReader().use { r ->
                    r.readLine()?.toLongOrNull()?.takeIf { !r.readLine().isNullOrBlank() }
                }
            }.getOrNull() ?: 0L
            if (existing >= time) return
        }
        val temp = File(app.noBackupFilesDir, "last-crash.tmp")
        temp.writeText("$time\n${report.take(32_000)}")
        temp.renameTo(target)
    }
}
