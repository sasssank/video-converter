package com.sasank.videoconverter

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as M
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Full-screen file picker: newest files first, breadcrumb path, search, sort, video thumbnails. */
class PickerActivity : AppCompatActivity() {
    private class Entry(val file: File, val isDir: Boolean, val size: Long, val modified: Long, val subtitle: String)

    private val videoTypes = setOf("mp4", "mkv", "mov", "avi", "webm", "m4v", "ts", "m2ts", "mts", "wmv",
        "flv", "3gp", "mpg", "mpeg", "vob", "ogv", "mxf")
    private val storageTop: File = Environment.getExternalStorageDirectory()
    private val handler = Handler(Looper.getMainLooper())
    private val picked = linkedSetOf<String>()
    private lateinit var prefs: SharedPreferences
    private lateinit var dir: File
    private var all: List<Entry> = emptyList()
    private var showAll = false
    private var sort = 0          // 0 newest, 1 oldest, 2 name, 3 largest
    private var query = ""
    private var loadId = 0
    private val adapter = FileAdapter()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_picker)
        edgeToEdge()
        prefs = getSharedPreferences("picker", MODE_PRIVATE)

        findViewById<RecyclerView>(R.id.list).apply { layoutManager = LinearLayoutManager(context); this.adapter = this@PickerActivity.adapter }
        findViewById<View>(R.id.close).setOnClickListener { finish() }
        findViewById<View>(R.id.add).setOnClickListener {
            setResult(RESULT_OK, Intent().putStringArrayListExtra("files", ArrayList(picked)))
            finish()
        }
        findViewById<View>(R.id.sort).setOnClickListener { sortMenu(it) }
        findViewById<View>(R.id.search).setOnClickListener { toggleSearch() }
        findViewById<EditText>(R.id.query).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty(); show() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    findViewById<View>(R.id.search_box).visibility == View.VISIBLE -> toggleSearch()
                    dir != storageTop && dir.parentFile != null -> open(dir.parentFile!!)
                    else -> finish()
                }
            }
        })

        val saved = prefs.getString("dir", null)?.let { File(it) }
        val start = if (saved != null && saved.isDirectory && saved.canRead() && saved.path.startsWith(storageTop.path)) saved else storageTop
        updateTypes()
        updateBar()
        open(start)
    }

    private fun edgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION") run { window.statusBarColor = 0; window.navigationBarColor = 0 }
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false; isAppearanceLightNavigationBars = false
        }
        val topView = findViewById<View>(R.id.top)
        val bar = findViewById<View>(R.id.bar)
        val topPad = topView.paddingTop
        val bottomPad = bar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topView.setPadding(topView.paddingLeft, topPad + b.top, topView.paddingRight, topView.paddingBottom)
            bar.setPadding(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bottomPad + b.bottom)
            insets
        }
    }

    private fun open(d: File) {
        dir = d
        prefs.edit().putString("dir", d.absolutePath).apply()
        buildCrumbs()
        val id = ++loadId
        val date = SimpleDateFormat("dd.MM.yyyy, h:mm a", Locale.getDefault())
        thread {
            val items = (d.listFiles() ?: emptyArray()).filter { !it.name.startsWith(".") }.map { f ->
                if (f.isDirectory) {
                    val kids = f.listFiles()?.filter { !it.name.startsWith(".") } ?: emptyList()
                    val n = kids.size
                    // A folder counts as changed when it, or anything directly inside it, changed.
                    val changed = maxOf(f.lastModified(), kids.maxOfOrNull { it.lastModified() } ?: 0L)
                    Entry(f, true, 0, changed, (if (n == 1) "1 item" else "$n items") + " · " + date.format(Date(changed)))
                } else {
                    Entry(f, false, f.length(), f.lastModified(),
                        Formatter.formatShortFileSize(this, f.length()) + " · " + date.format(Date(f.lastModified())))
                }
            }
            handler.post { if (id == loadId) { all = items; show(); findViewById<RecyclerView>(R.id.list).scrollToPosition(0) } }
        }
    }

    /** Folders first, then files, both in the chosen order (newest first by default). */
    private fun show() {
        val q = query.trim()
        val items = all.filter { q.isEmpty() || it.file.name.contains(q, true) }
        val folders = items.filter { it.isDir }.let { l ->
            when (sort) {
                0 -> l.sortedByDescending { it.modified }
                1 -> l.sortedBy { it.modified }
                else -> l.sortedBy { it.file.name.lowercase() }
            }
        }
        val files = items.filter { !it.isDir && (showAll || it.file.extension.lowercase() in videoTypes) }.let { l ->
            when (sort) {
                0 -> l.sortedByDescending { it.modified }
                1 -> l.sortedBy { it.modified }
                2 -> l.sortedBy { it.file.name.lowercase() }
                else -> l.sortedByDescending { it.size }
            }
        }
        val list = folders + files
        adapter.items = list
        adapter.notifyDataSetChanged()
        findViewById<View>(R.id.empty).visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateTypes() {
        findViewById<TextView>(R.id.types).text = if (showAll) "All file types" else "MKV · MP4 · M2TS · MOV · AVI · TS"
    }

    private fun updateBar() {
        findViewById<MaterialButton>(R.id.add).apply {
            isEnabled = picked.isNotEmpty()
            text = if (picked.isEmpty()) "Add" else "Add ${picked.size} ${if (picked.size == 1) "file" else "files"}"
        }
    }

    private fun sortMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        listOf("Newest first", "Oldest first", "Name A to Z", "Largest first").forEachIndexed { i, t -> m.menu.add(0, i, i, t).isChecked = i == sort }
        m.menu.setGroupCheckable(0, true, true)
        m.menu.add(1, 10, 10, "Show all file types").apply { isCheckable = true; isChecked = showAll }
        m.setOnMenuItemClickListener {
            if (it.itemId == 10) { showAll = !showAll; updateTypes() } else sort = it.itemId
            show(); true
        }
        m.show()
    }

    private fun toggleSearch() {
        val box = findViewById<View>(R.id.search_box)
        val edit = findViewById<EditText>(R.id.query)
        val imm = getSystemService(InputMethodManager::class.java)
        if (box.visibility == View.VISIBLE) {
            edit.setText(""); box.visibility = View.GONE; imm.hideSoftInputFromWindow(edit.windowToken, 0)
        } else {
            box.visibility = View.VISIBLE; edit.requestFocus(); imm.showSoftInput(edit, 0)
        }
    }

    private fun buildCrumbs() {
        val row = findViewById<LinearLayout>(R.id.crumbs)
        row.removeAllViews()
        val parts = ArrayList<File>()
        var f: File? = dir
        while (f != null && f.path.length >= storageTop.path.length) { parts.add(0, f); if (f == storageTop) break; f = f.parentFile }
        parts.forEachIndexed { i, p ->
            if (i > 0) row.addView(TextView(this).apply { text = "›"; textSize = 22f; setPadding(14, 0, 14, 0); alpha = 0.6f })
            val last = i == parts.lastIndex
            row.addView(MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
                text = if (p == storageTop) "Internal storage" else p.name
                isAllCaps = false; textSize = 16f
                minimumHeight = (48 * resources.displayMetrics.density).toInt()
                if (last) {
                    val bg = MaterialColors.getColor(this, M.attr.colorSecondaryContainer)
                    val fg = MaterialColors.getColor(this, M.attr.colorOnSecondaryContainer)
                    backgroundTintList = ColorStateList.valueOf(bg)
                    setTextColor(fg)
                    setIconResource(R.drawable.ic_folder_plain); iconTint = ColorStateList.valueOf(fg)
                    strokeColor = ColorStateList.valueOf(fg)
                }
                setOnClickListener { if (!last) open(p) }
            })
        }
        findViewById<HorizontalScrollView>(R.id.crumb_scroll).post { findViewById<HorizontalScrollView>(R.id.crumb_scroll).fullScroll(View.FOCUS_RIGHT) }
    }

    private inner class FileAdapter : RecyclerView.Adapter<FileAdapter.VH>() {
        var items: List<Entry> = emptyList()
        private val pool = Executors.newFixedThreadPool(3)
        private val cache = android.util.LruCache<String, Bitmap>(80)

        inner class VH(val card: MaterialCardView) : RecyclerView.ViewHolder(card) {
            val thumb: ImageView = card.findViewById(R.id.thumb)
            val name: TextView = card.findViewById(R.id.name)
            val sub: TextView = card.findViewById(R.id.sub)
        }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false) as MaterialCardView)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val e = items[pos]
            val path = e.file.absolutePath
            h.name.text = e.file.name
            h.sub.text = e.subtitle
            h.card.isChecked = path in picked
            h.thumb.tag = path
            h.thumb.setBackgroundResource(if (e.isDir) R.drawable.bg_square_primary else R.drawable.bg_square_secondary)
            h.thumb.clipToOutline = true
            icon(h, e.isDir)
            if (!e.isDir) {
                cache.get(path)?.let { thumb(h, it); return@let }
                if (cache.get(path) == null) pool.execute {
                    val bmp = runCatching { ThumbnailUtils.createVideoThumbnail(e.file, Size(240, 240), null) }.getOrNull()
                    if (bmp != null) { cache.put(path, bmp); handler.post { if (h.thumb.tag == path) thumb(h, bmp) } }
                }
            }
            h.card.setOnClickListener {
                if (e.isDir) open(e.file)
                else {
                    if (!picked.add(path)) picked.remove(path)
                    h.card.isChecked = path in picked
                    updateBar()
                }
            }
        }

        private fun icon(h: VH, dir: Boolean) {
            val pad = (16 * h.thumb.resources.displayMetrics.density).toInt()
            h.thumb.setPadding(pad, pad, pad, pad)
            h.thumb.scaleType = ImageView.ScaleType.FIT_CENTER
            h.thumb.setImageResource(if (dir) R.drawable.ic_folder_plain else R.drawable.ic_video)
            h.thumb.imageTintList = ColorStateList.valueOf(MaterialColors.getColor(h.thumb,
                if (dir) M.attr.colorOnPrimaryContainer else M.attr.colorOnSecondaryContainer))
        }

        private fun thumb(h: VH, bmp: Bitmap) {
            h.thumb.setPadding(0, 0, 0, 0)
            h.thumb.imageTintList = null
            h.thumb.scaleType = ImageView.ScaleType.CENTER_CROP
            h.thumb.setImageBitmap(bmp)
        }
    }
}
