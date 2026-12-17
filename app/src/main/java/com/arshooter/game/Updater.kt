package com.arshooter.game

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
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
    // Public, APKs-only repository; the code repository stays private.
    private const val REPO = "chobakk/ar-shooter-releases"
    const val ACTION_STATUS = "com.arshooter.game.INSTALL_STATUS"

    fun check(activity: Activity) = thread(isDaemon = true) {
        try {
            val json = JSONObject(get("https://api.github.com/repos/$REPO/releases/latest").bufferedReader().readText())
            val latest = json.getString("tag_name").removePrefix("build-").toIntOrNull() ?: return@thread
            if (latest <= currentVersion(activity)) return@thread
            val assets = json.getJSONArray("assets")
            val apkUrl = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk") }?.getString("browser_download_url") ?: return@thread
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                AlertDialog.Builder(activity)
                    .setTitle("Update available")
                    .setMessage("Version 0.1.$latest is ready. Download and install it now?")
                    .setPositiveButton("Update") { _, _ -> download(activity, apkUrl) }
                    .setNegativeButton("Later", null)
                    .show()
            }
        } catch (_: Exception) {
            // Offline or GitHub unreachable: the game works without updates.
        }
    }

    private fun download(activity: Activity, url: String) {
        Toast.makeText(activity, "Downloading update...", Toast.LENGTH_LONG).show()
        thread(isDaemon = true) {
            try {
                val installer = activity.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    get(url).use { input -> session.openWrite("app.apk", 0, -1).use { out -> input.copyTo(out); session.fsync(out) } }
                    val intent = Intent(activity, MainActivity::class.java).setAction(ACTION_STATUS)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    session.commit(PendingIntent.getActivity(activity, 0, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                activity.runOnUiThread { Toast.makeText(activity, "Update failed: ${e.message}", Toast.LENGTH_LONG).show() }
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

    private fun currentVersion(activity: Activity): Long =
        activity.packageManager.getPackageInfo(activity.packageName, 0).longVersionCode

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 8000; readTimeout = 30000
        setRequestProperty("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "application/octet-stream")
        inputStream
    }
}
