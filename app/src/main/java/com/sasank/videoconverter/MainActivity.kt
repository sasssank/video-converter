package com.sasank.videoconverter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings as SystemSettings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.progressindicator.LoadingIndicator
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import kotlin.concurrent.thread

/** A dropdown menu that remembers which entry is selected. */
class Dropdown(private val layout: TextInputLayout, private val onChange: () -> Unit) {
    private val view = layout.editText as MaterialAutoCompleteTextView
    var index = 0
        private set
    var enabled: Boolean
        get() = layout.isEnabled
        set(v) { layout.isEnabled = v }

    init {
        view.setOnItemClickListener { _, _, position, _ -> index = position; onChange() }
    }

    fun items(list: List<String>, selected: Int = 0) {
        view.setAdapter(ArrayAdapter(view.context, android.R.layout.simple_list_item_1, list))
        index = selected
        view.setText(list[selected], false)
    }
}

/** A row of connected buttons where exactly one is selected. */
class Segmented(private val group: MaterialButtonToggleGroup, labels: List<String>, selected: Int, private val onChange: () -> Unit) {
    var index = selected
        private set
    private val ids = labels.map { View.generateViewId() }
    var enabled: Boolean = true
        set(v) { field = v; for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = v }

    init {
        labels.forEachIndexed { i, label ->
            group.addView(MaterialButton(group.context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                id = ids[i]; text = label; isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        group.check(ids[selected])
        group.addOnButtonCheckedListener { _, id, checked -> if (checked) { index = ids.indexOf(id); onChange() } }
    }
}

class MainActivity : AppCompatActivity() {
    private val files = ArrayList<String>()
    private var info: MediaInfo? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var container: Segmented
    private lateinit var video: Dropdown
    private lateinit var height: Dropdown
    private lateinit var fps: Dropdown
    private lateinit var track: Dropdown
    private lateinit var audio: Dropdown
    private lateinit var channels: Segmented
    private lateinit var audioKbps: Dropdown
    private lateinit var kbpsLayout: TextInputLayout

    private val heights = listOf(0, 2160, 1440, 1080, 720, 480)
    private val rates = listOf(0, 24, 25, 30, 50, 60)
    private val channelChoices = listOf(0, 8, 6, 2)
    private val audioRates = listOf(128, 192, 256, 384, 448, 640, 768, 1024, 1509)

    private val videoTypes = setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "ts", "m2ts", "mts", "wmv",
        "flv", "3gp", "mpg", "mpeg", "vob", "ogv", "mxf")

    override fun onCreate(state: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        edgeToEdge()

        container = Segmented(findViewById(R.id.tg_container), Container.values().map { it.label }, 0) { refresh() }
        video = Dropdown(findViewById(R.id.dd_video)) { refresh() }
        height = Dropdown(findViewById(R.id.dd_height)) { refresh() }
        fps = Dropdown(findViewById(R.id.dd_fps)) { refresh() }
        track = Dropdown(findViewById(R.id.dd_track)) { refresh() }
        audio = Dropdown(findViewById(R.id.dd_audio)) { refresh() }
        channels = Segmented(findViewById(R.id.tg_channels), listOf("Original", "7.1", "5.1", "Stereo"), 0) { refresh() }
        audioKbps = Dropdown(findViewById(R.id.dd_audio_kbps)) { refresh() }
        kbpsLayout = findViewById(R.id.kbps_layout)

        video.items(VideoFormat.values().map { it.label }, 1)
        height.items(heights.map { if (it == 0) "Keep original" else "${it}p" })
        fps.items(rates.map { if (it == 0) "Keep original" else "$it fps" })
        track.items(listOf("All tracks"))
        audio.items(AudioFormat.values().map { it.label })
        audioKbps.items(audioRates.map { "$it kbps" }, 3)

        findViewById<android.widget.EditText>(R.id.video_kbps).addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        findViewById<View>(R.id.choose).setOnClickListener { chooseVideos() }
        findViewById<View>(R.id.start).setOnClickListener { startOrCancel() }

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        refresh()
    }

    private fun edgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION") run { window.statusBarColor = 0; window.navigationBarColor = 0 }
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night; isAppearanceLightNavigationBars = !night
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
        (findViewById<android.widget.EditText>(R.id.video_kbps).text.toString().toIntOrNull() ?: 6000).coerceIn(100, 200_000),
        heights[height.index],
        rates[fps.index],
        AudioFormat.values()[audio.index],
        track.index - 1,
        channelChoices[channels.index],
        audioRates[audioKbps.index]
    )

    private fun refresh() {
        val s = settings()
        val encodeVideo = s.video != VideoFormat.COPY
        kbpsLayout.isEnabled = encodeVideo
        height.enabled = encodeVideo
        fps.enabled = encodeVideo
        channels.enabled = s.audio != AudioFormat.COPY
        audioKbps.enabled = s.audio != AudioFormat.COPY && !s.audio.lossless
        val i = info
        findViewById<TextView>(R.id.estimate).text = if (i == null) "" else validate(s, i)
            ?: estimateMb(s, i)?.let { "Estimated size: about %.0f MB".format(it) }
            ?: "Size estimate not available for copied or lossless streams"
    }

    private fun hasStorage() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun chooseVideos() {
        if (hasStorage()) return browse(Environment.getExternalStorageDirectory(), false)
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(this, "Allow file access, then come back", Toast.LENGTH_LONG).show()
            startActivity(Intent(SystemSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
    }

    /** Folder browser. Tap a folder to open it; tick videos for batch conversion. "All files" shows every file type. */
    private fun browse(dir: File, showAll: Boolean) {
        val all = dir.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
        val folders = all.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val videos = all.filter { it.isFile && (showAll || it.extension.lowercase() in videoTypes) }
            .sortedBy { it.name.lowercase() }
        val top = Environment.getExternalStorageDirectory()
        val entries = (if (dir != top) listOf(dir.parentFile!!) else emptyList()) + folders + videos
        val picked = linkedSetOf<String>()

        val list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, entries.map {
            when { it == dir.parentFile -> "⬆ Up"; it.isDirectory -> "📁 ${it.name}"; else -> it.name }
        })
        val dialog = MaterialAlertDialogBuilder(this).setTitle(if (dir != top) dir.name else "Phone storage")
            .setView(list)
            .setNegativeButton("Cancel", null)
            .setNeutralButton(if (showAll) "Videos only" else "All files", null)
            .setPositiveButton("Add") { _, _ -> if (picked.isNotEmpty()) select(picked.toList()) }
            .create()
        list.setOnItemClickListener { _, _, pos, _ ->
            val f = entries[pos]
            if (f.isDirectory) { dialog.dismiss(); browse(f, showAll) }
            else if (list.isItemChecked(pos)) picked.add(f.absolutePath) else picked.remove(f.absolutePath)
        }
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { dialog.dismiss(); browse(dir, !showAll) }
    }

    private fun select(paths: List<String>) {
        files.clear(); files.addAll(paths); info = null
        val filesText = findViewById<TextView>(R.id.files)
        filesText.text = "Reading file…"
        thread {
            val result = runCatching { probe(this, paths[0]) }
            handler.post {
                if (files.firstOrNull() != paths[0]) return@post
                val names = paths.joinToString("\n") { File(it).name }
                result.onSuccess { i ->
                    info = i
                    filesText.text = "$names\n\nFirst file: ${i.videoCodec.uppercase()} ${i.width}x${i.height}, ${i.audio.size} audio track(s)"
                    track.items(listOf("All tracks") + i.audio.mapIndexed { n, t -> t.label(n + 1) })
                }.onFailure { filesText.text = "$names\n\n${it.message}" }
                refresh()
            }
        }
    }

    private fun startOrCancel() {
        val intent = Intent(this, ConvertService::class.java)
        if (ConvertService.running) { startService(intent.setAction("cancel")); return }
        if (files.isEmpty()) { Toast.makeText(this, "Choose a video first", Toast.LENGTH_SHORT).show(); return }
        startForegroundService(intent.putStringArrayListExtra("files", files).putExtra("settings", settings()))
    }

    private val tick = object : Runnable {
        override fun run() {
            val running = ConvertService.running
            findViewById<MaterialButton>(R.id.start).text = if (running) "Cancel" else "Convert"
            findViewById<LinearProgressIndicator>(R.id.progress).apply {
                visibility = if (running) View.VISIBLE else View.GONE
                setProgressCompat(ConvertService.percent, true)
            }
            val text = if (running) ConvertService.status
            else if (ConvertService.status.isNotEmpty()) "${ConvertService.status}\n\nSaved in Movies/VideoConverter" else ""
            findViewById<TextView>(R.id.percent).text = if (running) "${ConvertService.percent}%" else if (text.isNotEmpty()) "Done" else ""
            findViewById<LoadingIndicator>(R.id.loader).visibility = if (running) View.VISIBLE else View.GONE
            findViewById<TextView>(R.id.result).text = text
            findViewById<View>(R.id.result_card).visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            handler.postDelayed(this, 500)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
}
