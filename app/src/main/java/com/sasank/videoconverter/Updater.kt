package com.sasank.videoconverter

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Checks the GitHub releases of this app and installs a newer build with its changelog. */
class Updater(private val a: Activity) {
    private val api = "https://api.github.com/repos/sasssank/video-converter/releases/latest"
    private var downloaded: File? = null

    val current: Int get() = a.packageManager.getPackageInfo(a.packageName, 0).longVersionCode.toInt()

    /** manual = the person tapped "check"; otherwise stay quiet unless there is an update. */
    fun check(manual: Boolean) {
        thread {
            try {
                val c = URL(api).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.setRequestProperty("User-Agent", "VideoConverter"); c.setRequestProperty("Accept", "application/vnd.github+json")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                val build = j.getString("tag_name").removePrefix("build-").toInt()
                val notes = j.optString("body").trim()
                var url = ""
                val assets = j.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val o = assets.getJSONObject(i)
                    if (o.getString("name").endsWith(".apk")) url = o.getString("browser_download_url")
                }
                a.runOnUiThread {
                    if (a.isFinishing) return@runOnUiThread
                    if (build > current && url.isNotEmpty()) offer(build, notes, url)
                    else if (manual) Toast.makeText(a, "You have the latest version (build $current)", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                if (manual) a.runOnUiThread { Toast.makeText(a, "Could not check for updates", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun offer(build: Int, notes: String, url: String) {
        val tv = TextView(a).apply {
            text = if (notes.isEmpty()) "Improvements and fixes." else notes
            textSize = 16f; setPadding(64, 24, 64, 0)
        }
        MaterialAlertDialogBuilder(a).setTitle("Update available: build $build")
            .setView(android.widget.ScrollView(a).apply { addView(tv) })
            .setPositiveButton("Update") { _, _ -> download(url) }
            .setNegativeButton("Later", null).show()
    }

    private fun download(url: String) {
        val tv = TextView(a).apply { text = "Starting download..."; textSize = 16f; setPadding(64, 32, 64, 8) }
        val d = MaterialAlertDialogBuilder(a).setTitle("Downloading update").setView(tv).setCancelable(false).show()
        thread {
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val out = File(dir, "VideoConverter.apk")
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
                val total = c.contentLengthLong
                var done = 0L; var shown = 0L
                c.inputStream.use { ins -> out.outputStream().use { os ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        os.write(buf, 0, n); done += n
                        if (done - shown > 1_000_000) { shown = done
                            a.runOnUiThread { tv.text = if (total > 0) "${done * 100 / total}%  (${done / 1_000_000} of ${total / 1_000_000} MB)" else "${done / 1_000_000} MB" } }
                    }
                } }
                downloaded = out
                a.runOnUiThread { d.dismiss(); install() }
            } catch (e: Exception) {
                a.runOnUiThread { d.dismiss(); Toast.makeText(a, "Download failed. Check the connection and try again.", Toast.LENGTH_LONG).show() }
            }
        }
    }

    /** Opens the system installer; if installs from this app are not allowed yet, opens that setting first. */
    fun install() {
        val f = downloaded ?: return
        if (!a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Allow installs from this app, then come back", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
        a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        downloaded = null
    }

    /** Called when the app comes back to the front, e.g. after the person allowed installs. */
    fun resume() { if (downloaded != null && a.packageManager.canRequestPackageInstalls()) install() }
}
