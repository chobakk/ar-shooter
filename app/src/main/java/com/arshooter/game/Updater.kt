package com.arshooter.game

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Checks GitHub Releases for a newer build at launch and installs it with the user's OK.
 * Release tags are "build-N" where N is the APK's versionCode (the CI run number).
 */
object Updater {
    // Must be public: the app reads releases without any login.
    private const val REPO = "chobakk/ar-shooter"
    const val ACTION_STATUS = "com.arshooter.game.INSTALL_STATUS"

    /** manual = the user pressed "Check for updates": also say when there is nothing new or no connection. */
    fun check(activity: Activity, manual: Boolean = false) = thread(isDaemon = true) {
        fun say(msg: String) { if (manual) activity.runOnUiThread { Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() } }
        try {
            val json = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest").bufferedReader().readText())
            val latest = json.getString("tag_name").removePrefix("build-").toIntOrNull() ?: return@thread
            if (latest <= currentVersion(activity)) return@thread say("You have the latest version (0.1.${currentVersion(activity)}).")
            val assets = json.getJSONArray("assets")
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") } ?: return@thread say("The new version is still being built. Try again in a few minutes.")
            val apkUrl = apk.getString("browser_download_url"); val size = apk.optLong("size", -1)
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle("Update available")
                    .setMessage("Version 0.1.$latest is ready. Download and install it now?")
                    .setPositiveButton("Update") { _, _ -> download(activity, apkUrl, size) }
                    .setNegativeButton("Later", null)
                    .show()
            }
        } catch (_: Exception) {
            // Offline or GitHub unreachable: the game works without updates.
            say("Couldn't reach the update server. Check your internet and try again.")
        }
    }

    private fun download(activity: Activity, url: String, size: Long) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val text = TextView(activity).apply { text = "Starting..." }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; val p = (24 * resources.displayMetrics.density).toInt(); setPadding(p, p / 2, p, 0)
            addView(bar); addView(text)
        }
        val dlg = AlertDialog.Builder(activity).setTitle("Downloading update").setView(box).setCancelable(false).show()
        var lastUi = 0L
        fun progress(done: Long) {
            val now = System.currentTimeMillis(); if (now - lastUi < 100) return; lastUi = now
            activity.runOnUiThread {
                val mb = "%.1f".format(done / 1_048_576.0)
                if (size > 0) { bar.progress = (done * 100 / size).toInt(); text.text = "${bar.progress}%  ·  $mb / ${"%.1f".format(size / 1_048_576.0)} MB" }
                else { bar.isIndeterminate = true; text.text = "$mb MB" }
            }
        }
        thread(isDaemon = true) {
            try {
                val installer = activity.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    get(url).use { input -> session.openWrite("app.apk", 0, -1).use { out ->
                        val buf = ByteArray(64 * 1024); var done = 0L
                        while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n; progress(done) }
                        session.fsync(out)
                    } }
                    activity.runOnUiThread { dlg.dismiss() }
                    val intent = Intent(activity, MenuActivity::class.java).setAction(ACTION_STATUS)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getActivity(activity, 0, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                activity.runOnUiThread { dlg.dismiss(); Toast.makeText(activity, "Update failed: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }

    /** Called from MainActivity.onNewIntent with the installer's status. */
    @Suppress("DEPRECATION")
    fun onStatus(activity: Activity, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                (intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))?.let { activity.startActivity(it) }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> Toast.makeText(activity, "Update not installed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG).show()
        }
    }

    fun currentVersion(activity: Activity): Long =
        activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 8000; readTimeout = 30000
        setRequestProperty("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "application/octet-stream")
        inputStream
    }
}
