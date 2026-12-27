package com.hallan.hotmanager

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-first local crash recorder. Saves up to 10 uncaught exception logs in app-private
 * storage (`filesDir/crash_logs`). Nothing is ever uploaded automatically.
 */
object CrashHandler {
    private const val MAX_LOGS = 10
    @Volatile private var installed = false

    fun dir(c: Context): File = File(c.filesDir, "crash_logs").apply { mkdirs() }

    fun install(c: Context) {
        if (installed) return
        installed = true
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { record(app, thread, throwable) }
            prev?.uncaughtException(thread, throwable)
        }
    }

    fun record(c: Context, thread: Thread, t: Throwable) {
        val ts = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        val body = buildString {
            appendLine("Time: $ts")
            appendLine("App: Hallan Hot Manager 7.0")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
            appendLine("Thread: ${thread.name}")
            appendLine()
            append(sw.toString())
        }
        val d = dir(c)
        File(d, "crash_$ts.log").writeText(body)
        val old = d.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        if (old.size > MAX_LOGS) old.drop(MAX_LOGS).forEach { it.delete() }
    }

    fun logs(c: Context): List<File> =
        dir(c).listFiles()?.filter { it.isFile && it.name.endsWith(".log") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun clear(c: Context) {
        logs(c).forEach { it.delete() }
    }
}
