package com.sasank.videoconverter

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.*
import android.provider.Settings as SystemSettings
import android.util.Size
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/** A tappable field that opens a list of choices and shows the current one. */
class Tile(private val card: View, private val title: String, private val onChange: () -> Unit) {
    private val value: TextView = card.findViewById(R.id.tile_value)
    private var list: List<String> = emptyList()
    private var shown: List<String> = emptyList()
    var index = 0
        private set
    var enabled: Boolean = true
        set(v) { field = v; card.isEnabled = v; card.alpha = if (v) 1f else 0.4f }

    init {
        card.findViewById<TextView>(R.id.tile_label).text = title
        card.setOnClickListener {
            if (!enabled) return@setOnClickListener
            MaterialAlertDialogBuilder(card.context).setTitle(title)
                .setSingleChoiceItems(list.toTypedArray(), index) { d, which ->
                    index = which; value.text = shown[which]; d.dismiss(); onChange()
                }.show()
        }
    }

    fun items(l: List<String>, selected: Int = 0, short: List<String> = l) {
        list = l; shown = short; index = selected; value.text = short[selected]
    }
}

/** A row of glass pills where exactly one is selected. [compact] pills hug their text; otherwise they share the row. */
class Pills(
    private val row: LinearLayout, private val labels: List<String>, selected: Int,
    private val compact: Boolean, private val onChange: () -> Unit
) {
    var index = selected
        private set
    private val views = ArrayList<TextView>()
    var enabled: Boolean = true
        set(v) { field = v; views.forEach { it.isEnabled = v }; row.alpha = if (v) 1f else 0.4f }

    init {
        val d = row.resources.displayMetrics.density
        labels.forEachIndexed { i, label ->
            views.add(TextView(row.context).apply {
                text = label; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                textSize = if (compact) 18f else 15f
                minHeight = (if (compact) 52 else 44).times(d).toInt()
                val h = ((if (compact) 26 else 8) * d).toInt()
                setPadding(h, 0, h, 0)
                isClickable = true
                layoutParams = if (compact) LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = (10 * d).toInt() }
                else LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f + label.length * 0.15f)
                    .apply { marginEnd = (6 * d).toInt() }
                setOnClickListener { index = i; paint(); onChange() }
            }.also { row.addView(it) })
        }
        paint()
    }

    private fun paint() {
        val d = row.resources.displayMetrics.density
        views.forEachIndexed { i, v ->
            v.background = GlassDrawable(40 * d, i == index, d)
            v.setTypeface(null, if (i == index) Typeface.BOLD else Typeface.NORMAL)
        }
    }
}

class MainActivity : AppCompatActivity() {
    private val files = ArrayList<String>()
    private var info: MediaInfo? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var container: Pills
    private lateinit var channels: Pills
    private lateinit var video: Tile
    private lateinit var videoRate: Tile
    private lateinit var height: Tile
    private lateinit var fps: Tile
    private lateinit var speed: Tile
    private lateinit var track: Tile
    private lateinit var audio: Tile
    private lateinit var audioKbps: Tile

    private val videoRates = listOf(0, 4000, 6000, 8000, 12000, 16000, 20000)
    private val heights = listOf(0, 2160, 1440, 1080, 720, 480)
    private val rates = listOf(0, 24, 25, 30, 50, 60)
    private val channelChoices = listOf(0, 8, 6, 2)
    private val audioRates = listOf(128, 192, 256, 384, 448, 640, 768, 1024, 1509)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        edgeToEdge()

        container = Pills(findViewById(R.id.pills_container), Container.values().map { it.label }, 0, true) { refresh() }
        channels = Pills(findViewById(R.id.pills_channels), listOf("Original", "7.1", "5.1", "Stereo"), 0, false) { refresh() }
        video = Tile(findViewById(R.id.t_video), "Codec", { refresh() })
        videoRate = Tile(findViewById(R.id.t_bitrate), "Bitrate", { refresh() })
        height = Tile(findViewById(R.id.t_res), "Resolution", { refresh() })
        fps = Tile(findViewById(R.id.t_fps), "FPS", { refresh() })
        speed = Tile(findViewById(R.id.t_speed), "Speed", { refresh() })
        track = Tile(findViewById(R.id.t_track), "Tracks", { refresh() })
        audio = Tile(findViewById(R.id.t_format), "Format", { refresh() })
        audioKbps = Tile(findViewById(R.id.t_abitrate), "Bitrate", { refresh() })

        video.items(VideoFormat.values().map { it.label }, 1, listOf("Copy", "H.264 HW", "H.265 HW", "AV1"))
        videoRate.items(videoRates.map { if (it == 0) "Keep original" else "${it / 1000} Mbps" }, 4)
        height.items(heights.map { if (it == 0) "Keep original" else "${it}p" })
        fps.items(rates.map { if (it == 0) "Keep original" else "$it fps" })
        speed.items(listOf("Fast (hardware decoding)", "Fastest (hardware, quick resize)", "Safe (software decoding)"), 0,
            listOf("Fast HW", "Fastest HW", "Safe (CPU)"))
        track.items(listOf("All tracks"))
        audio.items(AudioFormat.values().map { it.label })
        audioKbps.items(audioRates.map { "$it kbps" }, 3)

        findViewById<View>(R.id.src_change).setOnClickListener { chooseVideos() }
        findViewById<View>(R.id.convert).setOnClickListener { startConversion() }
        findViewById<View>(R.id.cancel).setOnClickListener { startService(Intent(this, ConvertService::class.java).setAction("cancel")) }

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        refresh()
    }

    private fun edgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION") run { window.statusBarColor = 0; window.navigationBarColor = 0 }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        val header = findViewById<View>(R.id.header)
        val bar = findViewById<View>(R.id.bottom_bar)
        val top = header.paddingTop
        val bottom = bar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            header.setPadding(header.paddingLeft, top + b.top, header.paddingRight, header.paddingBottom)
            bar.setPadding(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bottom + b.bottom)
            insets
        }
    }

    private fun settings() = Settings(
        Container.values()[container.index],
        VideoFormat.values()[video.index],
        videoRates[videoRate.index],
        heights[height.index],
        rates[fps.index],
        AudioFormat.values()[audio.index],
        track.index - 1,
        channelChoices[channels.index],
        audioRates[audioKbps.index],
        speed.index
    )

    private fun refresh() {
        val s = settings()
        val encodeVideo = s.video != VideoFormat.COPY
        videoRate.enabled = encodeVideo
        height.enabled = encodeVideo
        fps.enabled = encodeVideo
        speed.enabled = encodeVideo
        channels.enabled = s.audio != AudioFormat.COPY
        audioKbps.enabled = s.audio != AudioFormat.COPY && !s.audio.lossless
        val i = info
        findViewById<TextView>(R.id.estimate).text = if (i == null) "" else validate(s, i)
            ?: estimateMb(s, i)?.let { "Estimated size: about %.0f MB".format(it) }
            ?: "Size estimate not available for copied or lossless streams"
    }

    private fun hasStorage() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private val pick = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val chosen = r.data?.getStringArrayListExtra("files")
        if (r.resultCode == RESULT_OK && !chosen.isNullOrEmpty()) select(chosen)
    }

    private fun chooseVideos() {
        if (hasStorage()) return pick.launch(Intent(this, PickerActivity::class.java))
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(this, "Allow file access, then come back", Toast.LENGTH_LONG).show()
            startActivity(Intent(SystemSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
    }

    private fun select(paths: List<String>) {
        files.clear(); files.addAll(paths); info = null
        val name = findViewById<TextView>(R.id.src_name)
        val sub = findViewById<TextView>(R.id.src_sub)
        val thumb = findViewById<ImageView>(R.id.src_thumb)
        name.text = File(paths[0]).name + if (paths.size > 1) "  +${paths.size - 1} more" else ""
        sub.text = "Reading file…"
        thumb.setImageDrawable(null)
        findViewById<TextView>(R.id.src_change_text).text = "Change"
        thread {
            val result = runCatching { probe(this, paths[0]) }
            val bmp = runCatching { ThumbnailUtils.createVideoThumbnail(File(paths[0]), Size(400, 300), null) }.getOrNull()
            handler.post {
                if (files.firstOrNull() != paths[0]) return@post
                bmp?.let { thumb.setImageBitmap(it) }
                result.onSuccess { i ->
                    info = i
                    sub.text = "${i.height}p • ${i.videoCodec.uppercase()}" + (if (i.hdr) " • HDR" else "") + " • ${i.audio.size} audio" +
                        if (paths.size > 1) "\nSettings read from the first file" else ""
                    track.items(listOf("All tracks") + i.audio.mapIndexed { n, t -> t.label(n + 1) })
                }.onFailure { sub.text = it.message }
                refresh()
            }
        }
    }

    private fun startConversion() {
        if (files.isEmpty()) { Toast.makeText(this, "Choose a video first", Toast.LENGTH_SHORT).show(); return }
        val begin = {
            startForegroundService(Intent(this, ConvertService::class.java)
                .putStringArrayListExtra("files", files).putExtra("settings", settings()))
        }
        // Phones slow background work down unless the app is allowed to run unrestricted.
        val prefs = getSharedPreferences("app", MODE_PRIVATE)
        val power = getSystemService(PowerManager::class.java)
        if (!power.isIgnoringBatteryOptimizations(packageName) && !prefs.getBoolean("asked_battery", false)) {
            prefs.edit().putBoolean("asked_battery", true).apply()
            MaterialAlertDialogBuilder(this).setTitle("Keep full speed")
                .setMessage("Phones slow down apps that run in the background. Allow Video Converter to run without battery limits so long conversions keep their speed.")
                .setPositiveButton("Allow") { _, _ ->
                    startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    begin()
                }
                .setNegativeButton("Not now") { _, _ -> begin() }
                .show()
        } else begin()
    }

    private val tick = object : Runnable {
        override fun run() {
            val running = ConvertService.running
            findViewById<View>(R.id.convert).visibility = if (running) View.GONE else View.VISIBLE
            findViewById<View>(R.id.run_card).visibility = if (running) View.VISIBLE else View.GONE
            findViewById<GradientBar>(R.id.run_bar).progress = ConvertService.percent
            findViewById<TextView>(R.id.run_percent).text = "${ConvertService.percent}%"
            findViewById<TextView>(R.id.run_title).text = ConvertService.title
            findViewById<TextView>(R.id.run_detail).text = ConvertService.detail.ifEmpty { "Starting…" }
            val text = if (!running && ConvertService.status.isNotEmpty())
                "${ConvertService.status}\n\nSaved in Movies/VideoConverter" else ""
            findViewById<TextView>(R.id.result).text = text
            findViewById<View>(R.id.result_card).visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            handler.postDelayed(this, 500)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
}
