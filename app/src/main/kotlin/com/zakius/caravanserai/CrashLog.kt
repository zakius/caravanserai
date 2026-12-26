package com.zakius.caravanserai

import android.content.Context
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

    @Synchronized
    private fun save(app: Context, time: Long, report: String) {
        val target = file(app)
        val temp = File(app.noBackupFilesDir, "last-crash.tmp")
        temp.writeText("$time\n${report.take(32_000)}")
        temp.renameTo(target)
    }
}
