package com.rkvisuals.dynamicisland

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.system.exitProcess

object CrashLogger {

    private const val TAG = "CrashLogger"
    private const val CRASH_FILE = "last_crash.txt"
    private const val HANDLED_FILE = "handled_errors.txt"
    private const val MAX_HANDLED_CHARS = 20000

    @Volatile
    private var installed = false

    /** Safe to call many times, from any component. Only the first call installs the handler. */
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val report = buildReport(app, "FATAL CRASH", thread.name, throwable)
                    File(app.filesDir, CRASH_FILE).writeText(report)
                } catch (_: Throwable) {
                    // Nothing more we can do while crashing.
                }
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    Process.killProcess(Process.myPid())
                    exitProcess(10)
                }
            }
            installed = true
        }
    }

    /** Records an error that was caught (app did not crash) so it can still be copied from Settings. */
    fun record(context: Context, label: String, throwable: Throwable) {
        Log.e(TAG, label, throwable)
        try {
            val app = context.applicationContext
            val file = File(app.filesDir, HANDLED_FILE)
            val report = buildReport(app, "HANDLED ERROR: $label", Thread.currentThread().name, throwable)
            var existing = if (file.exists()) file.readText() else ""
            if (existing.length > MAX_HANDLED_CHARS) {
                existing = existing.takeLast(MAX_HANDLED_CHARS / 2)
            }
            file.writeText(existing + report + "\n")
        } catch (t: Throwable) {
            Log.e(TAG, "Could not write handled error", t)
        }
    }

    /** Returns the full text to copy. Empty string when nothing has been recorded. */
    fun getLastReport(context: Context): String {
        val app = context.applicationContext
        val crash = readFile(app, CRASH_FILE)
        val handled = readFile(app, HANDLED_FILE)
        if (crash.isBlank() && handled.isBlank()) return ""
        val sb = StringBuilder()
        if (crash.isNotBlank()) sb.append(crash)
        if (handled.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append("\n")
            sb.append(handled)
        }
        return sb.toString()
    }

    fun hasReport(context: Context): Boolean = getLastReport(context).isNotBlank()

    fun clear(context: Context) {
        val app = context.applicationContext
        try {
            File(app.filesDir, CRASH_FILE).delete()
            File(app.filesDir, HANDLED_FILE).delete()
        } catch (t: Throwable) {
            Log.e(TAG, "Could not clear logs", t)
        }
    }

    private fun readFile(context: Context, name: String): String {
        return try {
            val file = File(context.filesDir, name)
            if (file.exists()) file.readText() else ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun buildReport(
        context: Context,
        title: String,
        threadName: String,
        throwable: Throwable
    ): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
        val sb = StringBuilder()
        sb.append("===== ").append(title).append(" =====\n")
        sb.append("Time: ").append(time).append("\n")
        sb.append("App version: ").append(version).append("\n")
        sb.append("Device: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL).append("\n")
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("Thread: ").append(threadName).append("\n\n")
        sb.append(Log.getStackTraceString(throwable))
        sb.append("\n")
        return sb.toString()
    }
}
