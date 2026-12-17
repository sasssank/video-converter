package com.sasank.videoconverter

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.provider.Settings as SystemSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.*
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val files = ArrayList<String>()
    private var info: MediaInfo? = null
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var filesText: TextView
    private lateinit var container: Spinner
    private lateinit var video: Spinner
    private lateinit var videoKbps: EditText
    private lateinit var height: Spinner
    private lateinit var fps: Spinner
    private lateinit var track: Spinner
    private lateinit var audio: Spinner
    private lateinit var channels: Spinner
    private lateinit var audioKbps: Spinner
    private lateinit var estimate: TextView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var start: Button

    private val heights = listOf(0, 2160, 1440, 1080, 720, 480)
    private val rates = listOf(0, 24, 25, 30, 50, 60)
    private val channelChoices = listOf(0, 8, 6, 2)
    private val audioRates = listOf(128, 192, 256, 384, 448, 640, 768, 1024, 1509)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pad = (16 * resources.displayMetrics.density).toInt()
        root.setPadding(pad, pad, pad, pad)
        fun <T : View> add(v: T): T { root.addView(v); return v }
        fun label(t: String) = add(TextView(this).apply { text = t; setPadding(0, pad, 0, 0) })
        fun spinner(title: String, items: List<String>, selected: Int = 0): Spinner {
            label(title)
            return add(Spinner(this).apply { setItems(items); setSelection(selected) })
        }

        add(Button(this).apply { text = "Choose videos"; setOnClickListener { chooseVideos() } })
        filesText = add(TextView(this).apply { text = "No files selected" })
        container = spinner("File type", Container.values().map { it.label })
        video = spinner("Video format", VideoFormat.values().map { it.label }, 1)
        label("Video bitrate (kbps)")
        videoKbps = add(EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("6000") })
        height = spinner("Resolution", heights.map { if (it == 0) "Keep original" else "${it}p" })
        fps = spinner("Frame rate", rates.map { if (it == 0) "Keep original" else "$it fps" })
        track = spinner("Audio track", listOf("All tracks"))
        audio = spinner("Audio format", AudioFormat.values().map { it.label })
        channels = spinner("Audio channels", listOf("Keep original", "7.1", "5.1", "Stereo"))
        audioKbps = spinner("Audio bitrate (per track)", audioRates.map { "$it kbps" }, 3)
        estimate = label("")
        start = add(Button(this).apply { setOnClickListener { startOrCancel() } })
        progress = add(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal))
        status = add(TextView(this).apply { setTextIsSelectable(true) })

        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })

        val listener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = refresh()
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        listOf(container, video, height, fps, track, audio, channels, audioKbps).forEach { it.onItemSelectedListener = listener }
        videoKbps.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    private fun Spinner.setItems(items: List<String>) {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items)
    }

    private fun settings() = Settings(
        Container.values()[container.selectedItemPosition],
        VideoFormat.values()[video.selectedItemPosition],
        (videoKbps.text.toString().toIntOrNull() ?: 6000).coerceIn(100, 200_000),
        heights[height.selectedItemPosition],
        rates[fps.selectedItemPosition],
        AudioFormat.values()[audio.selectedItemPosition],
        track.selectedItemPosition - 1,
        channelChoices[channels.selectedItemPosition],
        audioRates[audioKbps.selectedItemPosition]
    )

    private fun refresh() {
        val s = settings()
        val encodeVideo = s.video != VideoFormat.COPY
        listOf<View>(videoKbps, height, fps).forEach { it.isEnabled = encodeVideo }
        channels.isEnabled = s.audio != AudioFormat.COPY
        audioKbps.isEnabled = s.audio != AudioFormat.COPY && !s.audio.lossless
        val i = info
        estimate.text = if (i == null) "" else validate(s, i)
            ?: estimateMb(s, i)?.let { "Estimated size: about %.0f MB".format(it) }
            ?: "Size estimate not available for copied or lossless streams"
    }

    private fun hasStorage() =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun chooseVideos() {
        if (hasStorage()) return browse(Environment.getExternalStorageDirectory())
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(this, "Allow file access, then come back", Toast.LENGTH_LONG).show()
            startActivity(Intent(SystemSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        } else requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
    }

    /** Folder browser. Tap a folder to open it; tick videos for batch conversion. */
    private fun browse(dir: File) {
        val types = setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "ts", "m2ts", "mts", "wmv", "flv", "3gp", "mpg", "vob")
        val all = dir.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
        val folders = all.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val videos = all.filter { it.isFile && it.extension.lowercase() in types }.sortedBy { it.name.lowercase() }
        val top = Environment.getExternalStorageDirectory()
        val entries = (if (dir != top) listOf(dir.parentFile!!) else emptyList()) + folders + videos
        val picked = linkedSetOf<String>()

        val list = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, entries.map {
            when { it == dir.parentFile -> "⬆ Up"; it.isDirectory -> "📁 ${it.name}"; else -> it.name }
        })
        val dialog = AlertDialog.Builder(this).setTitle(dir.name.takeIf { dir != top } ?: "Phone storage")
            .setView(list)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ -> if (picked.isNotEmpty()) select(picked.toList()) }
            .create()
        list.setOnItemClickListener { _, _, pos, _ ->
            val f = entries[pos]
            if (f.isDirectory) { dialog.dismiss(); browse(f) }
            else if (list.isItemChecked(pos)) picked.add(f.absolutePath) else picked.remove(f.absolutePath)
        }
        dialog.show()
    }

    private fun select(paths: List<String>) {
        files.clear(); files.addAll(paths); info = null
        filesText.text = "Reading file…"
        thread {
            val result = runCatching { probe(this, paths[0]) }
            handler.post {
                if (files.firstOrNull() != paths[0]) return@post
                val names = paths.joinToString("\n") { File(it).name }
                result.onSuccess { i ->
                    info = i
                    filesText.text = "$names\n\nFirst file: ${i.videoCodec.uppercase()} ${i.width}x${i.height}, ${i.audio.size} audio track(s)"
                    track.setItems(listOf("All tracks") + i.audio.mapIndexed { n, t -> t.label(n + 1) })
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
            start.text = if (ConvertService.running) "Cancel" else "Convert"
            progress.progress = ConvertService.percent
            status.text = if (ConvertService.running) "${ConvertService.status}\n${ConvertService.percent}%"
            else if (ConvertService.status.isNotEmpty()) "${ConvertService.status}\nSaved in Movies/VideoConverter" else ""
            handler.postDelayed(this, 500)
        }
    }

    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }
}
