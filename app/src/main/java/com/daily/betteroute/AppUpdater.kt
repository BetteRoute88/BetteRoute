package com.daily.betteroute

import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object AppUpdater {

    private const val GITHUB_OWNER = "BetteRoute88"
    private const val GITHUB_REPO = "BetteRoute"

    private const val PREFS_NAME = "RouteUpdatePrefs"
    private const val KEY_LAST_SEEN_VERSION = "last_seen_version"
    private const val KEY_PENDING_VERSION = "pending_update_version"
    private const val KEY_PENDING_NOTES = "pending_update_notes"

    private val mainHandler = Handler(Looper.getMainLooper())

    fun showWhatsNewIfUpdated(context: Context, currentVersionCode: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSeenVersion = prefs.getInt(KEY_LAST_SEEN_VERSION, -1)

        if (lastSeenVersion == -1) {
            prefs.edit().putInt(KEY_LAST_SEEN_VERSION, currentVersionCode).apply()
            return
        }

        if (currentVersionCode > lastSeenVersion) {
            val pendingVersion = prefs.getInt(KEY_PENDING_VERSION, -1)
            val savedNotes = if (pendingVersion == currentVersionCode) {
                prefs.getString(KEY_PENDING_NOTES, "") ?: ""
            } else {
                ""
            }

            prefs.edit()
                .putInt(KEY_LAST_SEEN_VERSION, currentVersionCode)
                .remove(KEY_PENDING_VERSION)
                .remove(KEY_PENDING_NOTES)
                .apply()

            val displayNotes = savedNotes.trim().ifEmpty { "• Performance improvements and rule updates" }

            val messageView = TextView(context).apply {
                text = displayNotes
                setPadding(60, 32, 60, 16)
                textSize = 14.5f
                setLineSpacing(6f, 1.0f)
                setTextColor(Color.parseColor("#202124"))
            }

            val scrollView = ScrollView(context).apply {
                addView(messageView)
            }

            AlertDialog.Builder(context)
                .setTitle("🎉 What's New in v$currentVersionCode")
                .setView(scrollView)
                .setPositiveButton("Got It", null)
                .show()
        }
    }

    fun checkForUpdate(context: Context, currentVersionCode: Int, silent: Boolean = false) {
        if (!silent) {
            Toast.makeText(context, "Checking for updates...", Toast.LENGTH_SHORT).show()
        }

        thread {
            try {
                val apiUrl = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
                val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github.v3+json")
                    connectTimeout = 8000
                    readTimeout = 8000
                }

                if (conn.responseCode != 200) {
                    if (!silent) {
                        mainHandler.post {
                            Toast.makeText(context, "Update check failed (HTTP ${conn.responseCode})", Toast.LENGTH_LONG).show()
                        }
                    }
                    return@thread
                }

                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(responseText)

                val tagName = json.optString("tag_name", "v1")
                val remoteVersionCode = Regex("""\d+""").find(tagName)?.value?.toIntOrNull() ?: 1
                val releaseNotes = json.optString("body", "Routine optimization & rule updates")

                val assets = json.optJSONArray("assets")
                var apkDownloadUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkDownloadUrl = asset.optString("browser_download_url", "")
                            break
                        }
                    }
                }

                mainHandler.post {
                    if (remoteVersionCode > currentVersionCode && apkDownloadUrl.isNotEmpty()) {
                        showUpdateDialog(context, tagName, remoteVersionCode, releaseNotes, apkDownloadUrl)
                    } else if (!silent) {
                        Toast.makeText(context, "✅ Already up to date ($tagName)", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                if (!silent) {
                    mainHandler.post {
                        Toast.makeText(context, "Network error: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(
        context: Context,
        versionName: String,
        remoteVersionCode: Int,
        notes: String,
        downloadUrl: String
    ) {
        val cleanNotes = notes.trim().ifEmpty { "• General improvements and bug fixes" }

        val messageView = TextView(context).apply {
            text = "What's New:\n$cleanNotes\n\nAll your saved VIP lists, store filters, and presets will be kept."
            setPadding(60, 32, 60, 16)
            textSize = 14.5f
            setLineSpacing(6f, 1.0f)
            setTextColor(Color.parseColor("#202124"))
        }

        val scrollView = ScrollView(context).apply {
            addView(messageView)
        }

        AlertDialog.Builder(context)
            .setTitle("🚀 Update Available ($versionName)")
            .setView(scrollView)
            .setCancelable(false)
            .setPositiveButton("Update Now") { _, _ ->
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putInt(KEY_PENDING_VERSION, remoteVersionCode)
                    .putString(KEY_PENDING_NOTES, cleanNotes)
                    .apply()

                downloadAndInstallApk(context, downloadUrl)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    @Suppress("DEPRECATION")
    private fun downloadAndInstallApk(context: Context, downloadUrl: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Please allow 'Install unknown apps' first, then reopen the app to update.", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
            return
        }

        val progressDialog = ProgressDialog(context).apply {
            setTitle("Downloading Update")
            setMessage("Please wait...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            show()
        }

        thread {
            try {
                val url = URL(downloadUrl)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 15000
                }
                val fileLength = conn.contentLength
                val apkFile = File(context.externalCacheDir ?: context.cacheDir, "BetteRoute_update.apk")
                if (apkFile.exists()) apkFile.delete()

                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(4096)
                        var total = 0L
                        var count: Int
                        while (input.read(buffer).also { count = it } != -1) {
                            total += count
                            output.write(buffer, 0, count)
                            if (fileLength > 0) {
                                val progress = (total * 100 / fileLength).toInt()
                                mainHandler.post { progressDialog.progress = progress }
                            }
                        }
                    }
                }

                mainHandler.post {
                    progressDialog.dismiss()
                    installApkFile(context, apkFile)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    progressDialog.dismiss()
                    Toast.makeText(context, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun installApkFile(context: Context, apkFile: File) {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
