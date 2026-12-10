package com.easyaprs

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves the stack trace of a crash (or of a caught internal error) so it can be shown and shared the
 * next time the app is opened. Before a crash goes on to kill the app, PTT is released.
 */
object CrashReporter {
    private const val FILE = "last_error.txt"
    private lateinit var appContext: Context

    fun install(context: Context) {
        appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                AppGraph.emergencyPttOff()
            } catch (t: Throwable) {
                // never let the crash handler itself fail
            }
            write("Crash in thread \"${thread.name}\"", error)
            previous?.uncaughtException(thread, error)
        }
    }

    /** Records an error that was caught (the app kept running), replacing any older report. */
    fun recordNonFatal(where: String, error: Throwable) {
        Log.e("EasyAPRS", "Error in $where", error)
        write("Error in $where (app kept running)", error)
    }

    fun lastReport(): String? = file()?.takeIf { it.exists() }?.readText()

    fun clear() {
        file()?.delete()
    }

    private fun file(): File? = if (::appContext.isInitialized) File(appContext.filesDir, FILE) else null

    private fun write(title: String, error: Throwable) {
        try {
            val version = try {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
            } catch (e: Exception) {
                "?"
            }
            val text = buildString {
                appendLine(title)
                appendLine("Time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                appendLine("EasyAPRS $version")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine()
                append(Log.getStackTraceString(error))
            }
            file()?.writeText(text)
        } catch (t: Throwable) {
            // nothing more we can do
        }
    }
}
