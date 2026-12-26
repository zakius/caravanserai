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
                    while (cause != null && seen.add(cause)) {
                        if (cause !== error) append("Caused by: ")
                        appendLine(cause.javaClass.name)
                        for (frame in cause.stackTrace) appendLine("  at $frame")
                        cause = cause.cause
                    }
                }
                save(app, time, report)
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
        if (Build.VERSION.SDK_INT >= 30) {
            val since = saved?.substringBefore('\n')?.toLongOrNull() ?: 0L
            runCatching { latestExit(app, since) }.getOrNull()?.let { return it }
        }
        return saved?.substringAfter('\n')
    }

    @androidx.annotation.RequiresApi(30)
    private fun latestExit(app: Context, since: Long): String? {
        val manager = app.getSystemService(ActivityManager::class.java)
        // Newest first. The saved event time also keeps an old exit from replacing a newer Java crash.
        for (exit in manager.getHistoricalProcessExitReasons(app.packageName, 0, 0)) {
            if (exit.timestamp <= since) break
            val date = Date(exit.timestamp)
            val report = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> {
                    val signal = if (exit.status > 0) " · ${Os.strsignal(exit.status)} (${exit.status})" else ""
                    "Native crash · $date$signal"
                }
                ApplicationExitInfo.REASON_ANR -> {
                    val stack = runCatching { mainStack(exit) }.getOrNull()
                    "App not responding · $date\n${stack ?: "Main thread stack unavailable"}"
                }
                else -> continue
            }
            save(app, exit.timestamp, report)
            return report
        }
        return null
    }

    @androidx.annotation.RequiresApi(30)
    private fun mainStack(exit: ApplicationExitInfo): String? {
        // A dump can include other processes, arbitrary thread names and application data.
        val frame = Regex("""  at [\w.$<>-]+\([\w.$ :<>-]*\)""")
        return exit.traceInputStream?.bufferedReader()?.useLines { lines ->
            lines.dropWhile { !it.startsWith("\"main\" ") }.drop(1)
                .takeWhile { it.isNotBlank() && !it.startsWith('"') }
                .filter { frame.matches(it) }.take(100).joinToString("\n").ifEmpty { null }
        }
    }

    @Synchronized
    private fun save(app: Context, time: Long, report: String) {
        val target = file(app)
        // A thread may have crashed while we were reading Android's trace.
        if (target.exists() && target.bufferedReader().use { it.readLine().toLong() } >= time) return
        val temp = File(app.noBackupFilesDir, "last-crash.tmp")
        temp.writeText("$time\n${report.take(32_000)}")
        temp.renameTo(target)
    }
}
