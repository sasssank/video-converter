package com.sasank.videoconverter

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import androidx.core.widget.TextViewCompat
import android.view.Gravity
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.*
import android.provider.Settings as SystemSettings
import android.util.Size
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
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
class Tile(
    private val card: View, private val title: String, private val onChange: () -> Unit,
    private val whenDisabled: (() -> Unit)? = null
) {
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
            if (!enabled) { whenDisabled?.invoke(); return@setOnClickListener }
            MaterialAlertDialogBuilder(card.context).setTitle(title)
                .setSingleChoiceItems(list.toTypedArray(), index) { d, which ->
                    index = which; value.text = shown[which]; d.dismiss(); onChange()
                }.show()
        }
    }

    fun show(text: String) { value.text = text }

    fun select(i: Int) { index = i; value.text = shown[i] }

    fun items(l: List<String>, selected: Int = 0, short: List<String> = l) {
        list = l; shown = short; index = selected; value.text = short[selected]
    }
}

/** A row of equal-width glass pills where exactly one is selected. Text shrinks to fit, never wraps. */
class Pills(
    private val row: LinearLayout, private val labels: List<String>, selected: Int,
    private val tall: Boolean, private val onChange: () -> Unit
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
                maxLines = 1; isClickable = true
                setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 12, if (tall) 19 else 16, 1, TypedValue.COMPLEX_UNIT_SP)
                layoutParams = LinearLayout.LayoutParams(0, ((if (tall) 54 else 48) * d).toInt(), 1f)
                    .apply { if (i < labels.lastIndex) marginEnd = (8 * d).toInt() }
                setOnClickListener { index = i; paint(); onChange() }
            }.also { row.addView(it) })
        }
        paint()
    }

    fun select(i: Int) { index = i; paint() }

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
    private lateinit var upmix: Tile
    private lateinit var bass: Tile
    private lateinit var vPct: Tile
    private lateinit var updater: Updater
    private lateinit var colour: Tile
    private lateinit var aPct: Tile
    private lateinit var compressSwitch: android.widget.CompoundButton
    private lateinit var hqBox: android.widget.CompoundButton
    private val pcts = listOf(100, 90, 80, 70, 60, 50, 40, 30)

    private val videoRates = listOf(0, 4000, 6000, 8000, 12000, 16000, 20000)
    private val heights = listOf(0, 2160, 1440, 1080, 720, 480)
    private val rates = listOf(0, 24, 25, 30, 50, 60)
    private val channelChoices = listOf(0, 8, 6, 2)
    private val audioRates = listOf(128, 192, 256, 384, 448, 640, 768, 1024, 1509)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        edgeToEdge()

        updater = Updater(this)
        findViewById<TextView>(R.id.version).apply {
            text = "Build ${updater.current}  ·  Check for updates"
            setOnClickListener { updater.check(true) }
        }
        if (state == null) updater.check(false)

        container = Pills(findViewById(R.id.pills_container), Container.values().map { it.label }, 0, true) { refresh() }
        channels = Pills(findViewById(R.id.pills_channels), listOf("Original", "7.1", "5.1", "Stereo"), 0, false) { refresh() }
        colour = Tile(findViewById(R.id.t_colour), "Colour", {
            if (colour.index == C_DV) video.select(0)
            refresh()
        })
        colour.items(COLOUR_LABELS, 0, COLOUR_SHORT)
        video = Tile(findViewById(R.id.t_video), "Codec", {
            if (video.index != 0 && colour.index == C_DV) colour.select(0)
            refresh()
        })
        videoRate = Tile(findViewById(R.id.t_bitrate), "Bitrate", { refresh() })
        height = Tile(findViewById(R.id.t_res), "Resolution", { refresh() })
        fps = Tile(findViewById(R.id.t_fps), "FPS", { refresh() })
        speed = Tile(findViewById(R.id.t_speed), "Speed", { refresh() })
        track = Tile(findViewById(R.id.t_track), "Tracks", { refresh() })
        audio = Tile(findViewById(R.id.t_format), "Format", { refresh() })
        audioKbps = Tile(findViewById(R.id.t_abitrate), "Bitrate", { refresh() })
        upmix = Tile(findViewById(R.id.t_upmix), "Upmix", { refresh() }) {
            Toast.makeText(this, "Choose DD (AC-3) as the audio format and a stereo track to use the upmixer", Toast.LENGTH_LONG).show()
        }

        compressSwitch = findViewById(R.id.compress_switch)
        hqBox = findViewById(R.id.hq_box)
        compressSwitch.setOnCheckedChangeListener { _, on ->
            if (on && video.index == 0) { video.items(VideoFormat.values().map { it.label }, 1, listOf("Copy", "H.264 HW", "H.265 HW", "AV1")) }
            refresh()
        }
        hqBox.setOnCheckedChangeListener { _, _ -> refresh() }
        findViewById<View>(R.id.compress_row).setOnClickListener { compressSwitch.toggle() }
        findViewById<View>(R.id.hq_row).setOnClickListener { hqBox.toggle() }
        vPct = Tile(findViewById(R.id.t_vpct), "Video bitrate", { refresh() })
        aPct = Tile(findViewById(R.id.t_apct), "Audio bitrate", { refresh() })
        vPct.items(pcts.map { "$it% of original" }, 3, pcts.map { "$it%" })
        aPct.items(pcts.map { "$it%" }, 0)
        bass = Tile(findViewById(R.id.t_bass), "Bass", { refresh() })
        bass.items(listOf("Standard (LFE + full-range speakers)", "Redirect (bass moved to LFE)", "No LFE"), 0, listOf("Standard", "Redirect", "No LFE"))

        video.items(VideoFormat.values().map { it.label }, 1, listOf("Copy", "H.264 HW", "H.265 HW", "AV1"))
        videoRate.items(videoRates.map { if (it == 0) "Keep original" else "${it / 1000} Mbps" }, 0)
        height.items(heights.map { if (it == 0) "Keep original" else "${it}p" })
        fps.items(rates.map { if (it == 0) "Keep original" else "$it fps" })
        speed.items(listOf("Fast (hardware decoding)", "Fastest (hardware, quick resize)", "Safe (software decoding)"), 0,
            listOf("Fast HW", "Fastest HW", "Safe (CPU)"))
        track.items(listOf("All tracks"))
        audio.items(AudioFormat.values().map { it.label })
        audioKbps.items(audioRates.map { "$it kbps" }, audioRates.indexOf(640))
        upmix.items(listOf("Off", "Stereo to 5.1 (Dolby Digital)"), 0, listOf("Off", "Stereo → 5.1"))

        findViewById<View>(R.id.monitor).setOnClickListener { ConvertService.lastOutput?.let { showMonitor(it) } }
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
        if (hqBox.isChecked && compressSwitch.isChecked) 2 else speed.index,
        upmix.enabled && upmix.index == 1,
        bass.index,
        compressSwitch.isChecked,
        hqBox.isChecked,
        pcts[vPct.index],
        pcts[aPct.index],
        colour.index
    )

    private fun refresh() {
        // The upmix tile's availability depends on the other choices, so settle it first.
        val first = settings()
        val src = info
        upmix.enabled = first.audio == AudioFormat.AC3 && (src == null || selectedTracks(first, src).any { src.audio[it].channels == 2 })
        val s = settings()
        val encodeVideo = s.video != VideoFormat.COPY
        val on = s.compress
        findViewById<View>(R.id.compress_opts).visibility = if (on) View.VISIBLE else View.GONE
        videoRate.enabled = encodeVideo && !on
        height.enabled = encodeVideo
        fps.enabled = encodeVideo
        speed.enabled = encodeVideo && !(on && s.hq)
        val i = info
        bass.enabled = upmix.enabled && upmix.index == 1
        findViewById<View>(R.id.t_bass).visibility = if (bass.enabled) View.VISIBLE else View.GONE
        val upmixAll = s.upmix && i != null && selectedTracks(s, i).all { i.audio[it].channels == 2 }
        channels.enabled = !s.audio.copies && !upmixAll && !on
        if (on && channels.index != 0) channels.select(0)
        vPct.enabled = encodeVideo
        aPct.enabled = !s.audio.copies && !s.audio.lossless
        if (i != null) vPct.show("${effectiveKbps(s, i)} kbps  ·  ${s.vPct}%") else vPct.show("${s.vPct}%")
        aPct.show("${audioKbpsFor(s)} kbps  ·  ${s.aPct}%")
        audioKbps.enabled = !s.audio.copies && !s.audio.lossless
        val est = findViewById<TextView>(R.id.estimate)
        est.text = if (i == null) "" else validate(s, i)
            ?: estimateMb(s, i)?.let { "Estimated size: about %.0f MB".format(it) }
            ?: "Size estimate not available for copied or lossless streams"
        if (s.upmix && i != null) est.text = est.text.toString() + (if (est.text.isEmpty()) "" else "\n") +
            "Upmix: stereo becomes 5.1 Dolby Digital at 384 kbps or more"
        if (i != null && s.audio.copies && s.container != Container.MKV && selectedTracks(s, i).any { i.audio[it].isDtsHdMa() })
            est.text = est.text.toString() + (if (est.text.isEmpty()) "" else "\n") + "DTS-HD MA is best kept in MKV. Many players cannot read it in MP4 or M2TS."
        if (i != null && s.video != VideoFormat.COPY) {
            val extra = mutableListOf<String>()
            val depth = targetDepth(s, i)
            if (depth == 10 && s.video != VideoFormat.AV1) extra += "10-bit uses software encoding, which is much slower than hardware"
            if (i.hdr && !targetHdr(s, i)) extra += "HDR is tone-mapped to SDR"
            if (targetHdr(s, i)) extra += "HDR is kept (10-bit)"
            if (s.video == VideoFormat.H264 && depth == 10) extra += "10-bit H.264 will not play on many TVs and phones"
            if (i.dvProfile == 5 && s.colour != C_DV) extra += "Dolby Vision profile 5 has no HDR10 base layer, colours may look wrong"
            if (extra.isNotEmpty()) est.text = est.text.toString() + (if (est.text.isEmpty()) "" else "\n") + extra.joinToString(". ") + "."
        }
        if (i != null && s.colour == C_DV && validate(s, i) == null)
            est.text = est.text.toString() + (if (est.text.isEmpty()) "" else "\n") + "Dolby Vision is kept by copying the video unchanged. Compress and resize do not apply."
        est.visibility = if (est.text.isEmpty()) View.GONE else View.VISIBLE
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
                    sub.text = "${shortSide(i)}p • ${i.videoCodec.uppercase()}" + (if (i.dvProfile > 0) " • Dolby Vision" else if (i.hdr) " • HDR" else "") + (if (i.bitDepth >= 10) " • ${i.bitDepth}-bit" else "") + " • ${i.audio.size} audio" +
                        if (paths.size > 1) "\nSettings read from the first file" else ""
                    track.items(listOf("All tracks") + i.audio.mapIndexed { n, t -> t.label(n + 1) })
                }.onFailure { sub.text = it.message }
                refresh()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updater.resume()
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
            // Ask once, with the system's own prompt, and start converting straight away.
            prefs.edit().putBoolean("asked_battery", true).apply()
            try {
                startActivity(Intent(SystemSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) { }
        }
        begin()
    }

    private fun showMonitor(path: String) {
        val tv = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE; textSize = 14f; setPadding(48, 24, 48, 0)
            text = "Analysing the first minute of audio…"
        }
        val d = MaterialAlertDialogBuilder(this).setTitle("Audio monitor").setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Close", null).show()
        Thread {
            val r = try { analyse(this, path) } catch (e: Exception) { "Could not analyse: ${e.message}" }
            runOnUiThread { if (d.isShowing) tv.text = r }
        }.start()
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
            findViewById<View>(R.id.monitor).visibility = if (text.isNotEmpty() && ConvertService.lastOutput != null) View.VISIBLE else View.GONE
            findViewById<View>(R.id.result_card).visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            handler.postDelayed(this, 500)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
}
