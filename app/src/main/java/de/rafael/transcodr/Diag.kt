package de.rafael.transcodr

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalTime

/**
 * A plain-text run log in filesDir, written line by line (so it survives a
 * native crash), plus the reason Android recorded when the process died last.
 * Shown in the app after a crash, with a Copy button.
 */
object Diag {
    private lateinit var file: File
    private lateinit var prefs: android.content.SharedPreferences

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "run.log")
        prefs = context.getSharedPreferences("diag", Context.MODE_PRIVATE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            log("UNCAUGHT on ${t.name}: ${stack(e)}")
            // Any crash (not only during a conversion) is reported on the next start.
            prefs.edit().putBoolean("open", true).commit()
            previous?.uncaughtException(t, e)
        }
    }

    @Synchronized
    fun log(line: String) {
        if (!::file.isInitialized) return
        if (file.length() > 512 * 1024) file.writeText("(log truncated)\n")
        file.appendText("${LocalTime.now().withNano(0)} $line\n")
    }

    /** Called when a conversion starts: fresh log, mark the run as open. */
    fun beginRun() {
        if (!::file.isInitialized) return
        file.writeText("")
        prefs.edit().putBoolean("open", true).apply()
    }

    fun currentLog(): String =
        if (::file.isInitialized && file.exists()) file.readText().takeLast(20000) else ""

    fun endRun() = prefs.edit().putBoolean("open", false).apply()

    /**
     * If the last run never ended cleanly, returns its log plus Android's exit
     * reason; null otherwise. Closes the run so it's reported once.
     */
    fun crashReport(context: Context): String? {
        if (!prefs.getBoolean("open", false)) return null
        endRun()
        val exit = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
        val reason = exit?.let {
            "Exit: ${reasonName(it.reason)} (status ${it.status}) ${it.description ?: ""}"
        } ?: "Exit: unknown"
        return reason + "\n" + file.takeIf { it.exists() }?.readText().orEmpty().takeLast(6000)
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH (Java)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "reason $r"
    }

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
}
