package dev.moth.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from GitHub Releases (the repo is still the home of builds;
 * the app just stops sending users there).
 *
 * Flow: check latest release (throttled to once per 12h unless forced) ->
 * if newer, show the update card -> download the APK asset with progress ->
 * hand it to the system installer via FileProvider. On Android 8+ the user
 * may need to grant "install unknown apps" for Moth once; we open that
 * settings page for them when needed.
 */
object UpdateManager {

    private const val REPO = "murphys-l4w/moth"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PREFS = "moth_updates"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val CHECK_INTERVAL_MS = 12L * 60 * 60 * 1000

    data class Update(
        val version: String,
        val apkUrl: String,
        val sizeBytes: Long,
        val releaseUrl: String
    )

    fun currentVersion(context: Context): String =
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }

    /** "2.5.0" vs "2.5" vs "v2.5.0" — numeric dot comparison. */
    fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V")
                .split('.')
                .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(candidate)
        val b = parts(current)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * Checks GitHub for the latest release. Callback on a background thread —
     * hop to the UI thread yourself. Null means "no update" (or check failed).
     */
    fun checkLatest(context: Context, force: Boolean = false, callback: (Update?) -> Unit) {
        val appCtx = context.applicationContext
        Thread {
            var result: Update? = null
            try {
                val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val last = prefs.getLong(KEY_LAST_CHECK, 0L)
                val now = System.currentTimeMillis()
                if (force || now - last >= CHECK_INTERVAL_MS) {
                    prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
                    result = fetchLatest(appCtx)
                }
            } catch (e: Exception) {
                Log.w("Moth", "update check failed", e)
            }
            callback(result)
        }.apply { name = "moth-update-check"; isDaemon = true }.start()
    }

    private fun fetchLatest(context: Context): Update? {
        val conn = URL(API_URL).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "Moth/${currentVersion(context)} (Android update checker)")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        if (conn.responseCode !in 200..299) {
            Log.w("Moth", "update check HTTP ${conn.responseCode}")
            return null
        }
        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        val tag = json.optString("tag_name").trim()
        if (tag.isEmpty() || !isNewer(tag, currentVersion(context))) return null

        val assets = json.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase = true)) {
                return Update(
                    version = tag.removePrefix("v").removePrefix("V"),
                    apkUrl = asset.optString("browser_download_url"),
                    sizeBytes = asset.optLong("size"),
                    releaseUrl = json.optString("html_url")
                )
            }
        }
        return null
    }

    /**
     * Downloads the APK (progress 0..100, -1 on error) then opens the system
     * installer. All callbacks are posted to the activity's UI thread when
     * [activity] is available; otherwise they arrive on the download thread.
     */
    fun downloadAndInstall(
        activity: Activity,
        update: Update,
        onProgress: (percent: Int) -> Unit,
        onError: (String) -> Unit
    ) {
        Thread {
            try {
                val dir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val dest = File(dir, "moth-update.apk")
                download(update.apkUrl, dest) { pct ->
                    activity.runOnUiThread { onProgress(pct) }
                }
                activity.runOnUiThread { openInstaller(activity, dest) }
            } catch (e: Exception) {
                Log.e("Moth", "update download failed", e)
                activity.runOnUiThread { onError(e.message ?: e.toString()) }
            }
        }.apply { name = "moth-update-download" }.start()
    }

    private fun download(url: String, dest: File, onProgress: (Int) -> Unit) {
        dest.delete()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.setRequestProperty("User-Agent", "Moth (Android update downloader)")
        val code = conn.responseCode
        if (code !in 200..299) throw java.io.IOException("HTTP $code downloading update")
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(256 * 1024)
                var downloaded = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    output.write(buf, 0, n)
                    downloaded += n
                    if (total > 0) {
                        val pct = (downloaded * 100 / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(pct)
                        }
                    }
                }
            }
        }
    }

    /** Hands [file] to the Android package installer (prompting for the unknown-sources grant if needed). */
    fun openInstaller(activity: Activity, file: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !activity.packageManager.canRequestPackageInstalls()
            ) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(intent)
                return
            }
            val uri = FileProvider.getUriForFile(
                activity, "${activity.packageName}.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.e("Moth", "could not open installer", e)
        }
    }
}
