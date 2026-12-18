package com.arshooter.game

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import java.io.File

/** Saves the stack trace of a crash, and shows it on the next launch so the player can copy and send it. */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        if (prev is Saver) return
        Thread.setDefaultUncaughtExceptionHandler(Saver(app, prev))
    }

    private class Saver(val app: Context, val prev: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                file(app).writeText("AR Shooter ${app.packageManager.getPackageInfo(app.packageName, 0).versionName}, " +
                    "${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}, thread ${t.name}\n\n${e.stackTraceToString()}")
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** If the last run crashed, show what happened once. */
    fun showIfAny(a: Activity) {
        val f = file(a)
        if (!f.exists()) return
        val text = f.readText(); f.delete()
        AlertDialog.Builder(a)
            .setTitle("The game crashed last time")
            .setMessage("Tap Copy and paste it to Claude so it can be fixed.\n\n" + text.take(3000))
            .setPositiveButton("Copy") { _, _ ->
                (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("crash", text))
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
