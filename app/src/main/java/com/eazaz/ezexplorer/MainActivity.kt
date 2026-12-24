package com.eazaz.ezexplorer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/** Long jobs run one after another, away from the screen, so the app never freezes. */
object Jobs {
    private val pool = Executors.newSingleThreadExecutor()
    @Volatile var current: Progress? = null
    @Volatile var waiting = 0
    fun run(p: Progress, body: () -> Unit) {
        waiting++
        pool.execute {
            current = p
            try { body() } catch (e: Throwable) { main.post { MainActivity.now?.toast(e.message ?: "Something went wrong") } }
            p.finished = true; current = null; waiting--
        }
    }
    fun percent(p: Progress) = if (p.part < 0) "" else "${(p.part * 100).toInt()}%"
}

class MainActivity : Activity() {
    companion object {
        @SuppressLint("StaticFieldLeak") var now: MainActivity? = null
        var clip: List<String> = emptyList()
        var clipMove = false
        var reopenSettings = false
    }

    private lateinit var root: FrameLayout
    private lateinit var top: FrameLayout
    private lateinit var pager: Pager
    private lateinit var strip: LinearLayout
    private lateinit var bottom: FrameLayout
    private lateinit var tabs: LinearLayout
    private var tabScroll: HorizontalScrollView? = null
    private var drawer: View? = null
    private var ready = false
    private var barState = ""
    private var stripText: TextView? = null
    private var stripBar: BarView? = null
    private var hiddenJob: Progress? = null

    fun panes(): List<FolderPane> = (0 until pager.childCount).mapNotNull { pager.getChildAt(it) as? FolderPane }
    private val pane get() = pager.getChildAt(pager.at) as Pane
    val files get() = pane as? FolderPane

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        now = this
        Prefs.init(this); C.init(this); Art.clear(); Vols.init(this); Thumbs.init(this)
        window.statusBarColor = C.bar; window.navigationBarColor = C.bar
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (C.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (b == null) { clip = emptyList(); Vault.lock(); Locked.map.clear() }      // opened fresh
        kept = b?.getStringArrayList("tabs"); keptAt = b?.getInt("at") ?: 0
        if (allowed()) build() else askAccess()
    }
    private var kept: List<String>? = null
    private var keptAt = 0
    private var left = 0L

    /** Android keeps this only while the app is still in the background list. Closing the app gives a fresh start. */
    override fun onSaveInstanceState(o: Bundle) {
        super.onSaveInstanceState(o)
        if (ready) { o.putStringArrayList("tabs", ArrayList(panes().map { it.folder ?: Vols.main })); o.putInt("at", pager.at) }
    }

    /** Height between the top bar and the bottom of the screen. */
    fun space(): Int = if (ready && root.height > 0) root.height - dp(53) else resources.displayMetrics.heightPixels - dp(100)
    fun home() = pager.show(0, true)

    // ---- permission

    private fun allowed() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun askAccess() {
        val c = column().apply { gravity = Gravity.CENTER; setBackgroundColor(C.bar); setPadding(dp(32), 0, dp(32), 0) }
        c.put(ImageView(this).apply { setImageDrawable(getDrawable(applicationInfo.icon)) }, 96, 96, b = 20)
        c.put(label("Welcome to EZ Explorer", 24, true).apply { gravity = Gravity.CENTER }, b = 10)
        c.put(label("To show and manage your files, turn on \"All files access\" on the next screen. Your files never leave this phone.", 16, false, C.sub).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.25f) }, b = 24)
        c.put(button("Give access") {
            if (Build.VERSION.SDK_INT >= 30) try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            catch (e: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            else requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        }, h = 52)
        setContentView(c)
    }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { if (!ready && allowed()) build() }

    override fun onResume() {
        super.onResume()
        now = this
        if (!ready) { if (allowed()) build() } else {
            if (Vault.unlocked && left > 0 && System.currentTimeMillis() - left > 5 * 60_000) { Vault.lock(); refresh() }
            Vols.init(this); pane.shown()
        }
    }
    override fun onPause() { super.onPause(); left = System.currentTimeMillis(); if (ready) panes().forEach { it.hidden() } }
    override fun onDestroy() { if (now === this) now = null; super.onDestroy() }

    // ---- layout

    private fun build() {
        Vols.init(this)
        root = FrameLayout(this).apply { background = C.photo?.let { Look.Back(it) } ?: android.graphics.drawable.ColorDrawable(C.bar) }
        val col = column()
        top = FrameLayout(this); bottom = FrameLayout(this)
        tabs = LinearLayout(this)
        pager = Pager(this).apply { onPage = { page() } }
        strip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(C.sel); visibility = View.GONE; setOnClickListener { Jobs.current?.let { p -> hiddenJob = null; jobBox(p) } } }
        stripText = strip.put(label("", 13, true).apply { isSingleLine = true }, WRAP, 34, l = 16, r = 12).apply { gravity = Gravity.CENTER_VERTICAL }
        stripBar = strip.put(BarView(this).apply { live = true }, 0, 6, 1f, r = 16)
        col.put(top, h = 52); col.put(View(this).apply { setBackgroundColor(C.line) }, h = 1)
        col.put(pager, h = 0, weight = 1f); col.put(strip); col.put(bottom)
        root.addView(col, FrameLayout.LayoutParams(FILL, FILL))
        setContentView(root)
        pager.addView(HomePane(this))
        ready = true
        (kept ?: listOf(Vols.main)).forEach { pager.addView(FolderPane(this, it)) }
        pager.show(keptAt, false)
        if (reopenSettings) { reopenSettings = false; settings() }
        if (Jobs.current != null) tick()
        Thumbs.trim()
        io.execute { Bin.purge(Vols.roots(), Prefs.binDays, System.currentTimeMillis()) }
    }

    private fun page() {
        panes().forEach { if (it !== pane) it.hidden() }
        barState = ""; sync(); pane.shown()
    }

    /** Brings the bars at the top and bottom in line with what's on screen. */
    fun sync() {
        if (!ready || pager.childCount == 0) return
        val f = files
        val choosing = f?.choosing == true
        val state = if (choosing) "sel:${f.isBin}:${f.count == 1}" else "tabs:${pager.at}:${(1 until pager.childCount).joinToString { (pager.getChildAt(it) as Pane).title }}:${clip.size}:$clipMove"
        if (state != barState) {
            val was = barState.startsWith("sel")
            barState = state
            if (choosing) { if (!was) selectionTop(); selectionBottom(f) } else { normalTop(); pasteBar() }
        }
        if (choosing) count?.text = "${f.count} of ${f.items.size}"
    }
    private var count: TextView? = null

    private fun normalTop() {
        top.removeAllViews(); top.setBackgroundColor(C.bar); window.statusBarColor = C.bar; lightBar(!C.dark)
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        r.put(iconButton(R.drawable.ic_menu, "Menu") { openDrawer() }, 44, 44)
        (tabs.parent as? android.view.ViewGroup)?.removeView(tabs); tabs.removeAllViews()
        for (i in 0 until pager.childCount) tabs.put(tab(i), WRAP, FILL)
        tabs.put(iconButton(R.drawable.ic_plus, "New window", C.sub) { addTab(Vols.main) }, 44, 44, t = 4)
        val pill = PillView(this)
        val under = FrameLayout(this).apply { addView(pill, FrameLayout.LayoutParams(FILL, FILL)); addView(tabs, FrameLayout.LayoutParams(WRAP, FILL)) }
        val sc = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(under, FrameLayout.LayoutParams(WRAP, FILL)) }
        tabScroll = sc
        r.put(sc, 0, FILL, 1f)
        r.put(iconButton(R.drawable.ic_search, "Search") { open("search:" + (files?.takeIf { it.isFolder }?.loc ?: Vols.main)) }, 44, 44)
        r.put(iconButton(R.drawable.ic_more, "More options") { more() }, 44, 44)
        top.addView(r, FrameLayout.LayoutParams(FILL, FILL))
        sc.post { tabs.getChildAt(pager.at)?.let { pill.to(it.left.toFloat(), it.right.toFloat()); sc.smoothScrollTo(it.left - dp(60), 0) } }
    }

    private fun lightBar(light: Boolean) {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or (if (C.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
    }

    private fun tab(i: Int): View {
        val on = i == pager.at
        val box = FrameLayout(this).apply { setPadding(dp(14), 0, dp(if (on && i > 0) 4 else 14), 0); setOnClickListener { if (i != pager.at) pager.show(i, true) } }
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        r.put(label((pager.getChildAt(i) as Pane).title, 16, on, if (on) C.onAccent else C.sub).apply { isSingleLine = true; maxWidth = dp(130); ellipsize = android.text.TextUtils.TruncateAt.END }, WRAP)
        if (on && i > 0) r.put(ImageView(this).apply {
            setImageDrawable(icon(R.drawable.ic_close, C.onAccent)); setPadding(dp(7), dp(13), dp(7), dp(13)); contentDescription = "Close window"; setOnClickListener { closeTab(i) }
        }, 32, 44)
        box.addView(r, FrameLayout.LayoutParams(WRAP, FILL))
        if (on) box.addView(View(this).apply { background = round(C.accent, 2) }, FrameLayout.LayoutParams(FILL, dp(3), Gravity.BOTTOM).apply { rightMargin = if (i > 0) dp(30) else 0; bottomMargin = dp(5) })
        return box
    }

    private fun addTab(loc: String) { pager.addView(FolderPane(this, loc).apply { visibility = View.INVISIBLE }); pager.show(pager.childCount - 1, true)  }
    private fun closeTab(i: Int) { (pager.getChildAt(i) as? FolderPane)?.hidden(); pager.removeViewAt(i); pager.show(i - 1, false) }

    /** Opens a place in the current window, or in the first one when you're on Home. */
    fun open(loc: String) {
        val f = files
        if (f != null) { f.go(loc); return }
        val p = pager.getChildAt(1) as? FolderPane
        if (p == null) addTab(loc) else { p.go(loc); pager.show(1, true) }
    }
    fun refresh() { if (ready) { panes().forEach { it.reload() }; if (pane is HomePane) pane.reload() } }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            !ready -> super.onBackPressed()
            drawer != null -> closeDrawer()
            pane.back() -> {}
            pager.at > 0 -> pager.show(0, true)
            else -> super.onBackPressed()
        }
    }

    // ---- selection bars

    private fun selectionTop() {
        top.removeAllViews(); top.setBackgroundColor(C.accent); window.statusBarColor = C.accent; lightBar(C.dark)
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(4), 0) }
        r.put(iconButton(R.drawable.ic_close, "Cancel selection", C.onAccent) { files?.clear() }, 44, 44)
        count = r.put(label("", 17, true, C.onAccent).apply { isSingleLine = true }, 0, WRAP, 1f, l = 4)
        fun b(s: String, f: () -> Unit) = r.put(label(s, 15, true, C.onAccent).apply { gravity = Gravity.CENTER; background = press(null, 10); setPadding(dp(10), 0, dp(10), 0); setOnClickListener { f() } }, WRAP, 44)
        b("Select by") { files?.let { selectBy(it) } }; b("Range") { files?.range() }; b("All") { files?.all() }
        top.addView(r, FrameLayout.LayoutParams(FILL, FILL))
    }

    private fun action(res: Int, s: String, color: Int = C.text, f: () -> Unit) = column().apply {
        gravity = Gravity.CENTER; background = press(null, 14); setOnClickListener { f() }
        put(ImageView(context).apply { setImageDrawable(icon(res, color)) }, 24, 24); put(label(s, 12, false, color), WRAP, t = 5)
    }
    private fun bar(l: List<View>, note: String = "") {
        bottom.removeAllViews()
        val c = column().apply { setBackgroundColor(C.bar) }
        c.put(View(this).apply { setBackgroundColor(C.line) }, h = 1)
        if (note.isNotEmpty()) c.put(label(note, 13, true).apply { gravity = Gravity.CENTER; setBackgroundColor(C.sel) }, h = 30)
        val r = LinearLayout(this); l.forEach { r.put(it, 0, 62, 1f) }
        c.put(r); bottom.addView(c)
    }

    private fun selectionBottom(f: FolderPane) = if (f.isBin) bar(listOf(
        action(R.drawable.ic_restore, "Restore", C.accent) { restore(f) }, action(R.drawable.ic_trash, "Delete forever", C.warn) { eraseBin(f.selected()) }))
    else bar(listOfNotNull(
        action(R.drawable.ic_copy, "Copy") { pick(f, false) }, action(R.drawable.ic_move, "Move") { pick(f, true) },
        action(R.drawable.ic_trash, "Delete") { delete(f) },
        action(R.drawable.ic_rename, "Rename") { if (f.count == 1) rename(f) else batchRename(f) },
        action(R.drawable.ic_dots, "More") { moreActions(f) }))

    private fun pasteBar() {
        if (clip.isEmpty()) { bottom.removeAllViews(); return }
        bar(listOf(action(R.drawable.ic_paste, "Paste here", C.accent) { paste() }, action(R.drawable.ic_newfolder, "New folder") { newFolder() },
            action(R.drawable.ic_close, "Cancel") { clip = emptyList(); sync() }), "${Fmt.count(clip.size)} ready to ${if (clipMove) "move" else "copy"}")
    }

    private fun moreActions(f: FolderPane) {
        val l = f.selected()
        if (l.isEmpty()) return
        val one = l.singleOrNull()
        menu("", listOfNotNull(
            if (l.none { it.isDir }) Triple(R.drawable.ic_share, "Share") { Media.share(this, l.map { it.file }); f.clear() } else null,
            if (one != null && !one.isDir) Triple(R.drawable.ic_open, "Open with") { Media.open(this, one.file, true); f.clear() } else null,
            if (one != null && !f.isFolder) Triple(R.drawable.ic_folder, "Show in its folder") { f.clear(); f.go(one.dir) } else null,
            if (one?.isDir == true) Triple(R.drawable.ic_plus, "Open in a new window") { f.clear(); addTab(one.path) } else null,
            if (l.all { !it.isDir && Packs.canOpen(it.name) }) Triple(R.drawable.ic_zip, "Extract") { extractBox(l, f.folder ?: l[0].dir) } else null,
            Triple(R.drawable.ic_zip, "Zip") { zipBox(l, f.folder ?: l[0].dir) },
            if (l.any { locked(it) }) Triple(R.drawable.ic_eye, if (l.any { it.hidden }) "Unhide" else "Decrypt") { unlock(l.filter { locked(it) }) } else null,
            if (l.none { locked(it) }) Triple(R.drawable.ic_lock, "Encrypt") { lockBox(l, false) } else null,
            if (l.none { locked(it) }) Triple(R.drawable.ic_hide, "Hide") { lockBox(l, true) } else null,
            if (one != null && !one.isDir && Kinds.of(false, one.name) == FileKind.TEXT) Triple(R.drawable.ic_doc, "Edit text") { f.clear(); edit(one.file) } else null,
            if (l.all { !it.isDir && it.ext in setOf("jpg", "jpeg", "png") }) Triple(R.drawable.ic_image, "Convert to WebP") { convertBox(l.map { it.file }) } else null,
            if (one?.isDir == true) Triple(R.drawable.ic_image, "Photo Converter") { f.clear(); converter(one.path) } else null,
            if (l.all { it.isDir }) Triple(R.drawable.ic_star, "Add to bookmarks") { Prefs.marks = (Prefs.marks + l.map { it.path }).distinct(); f.clear(); toast("Added to your home screen") } else null,
            Triple(R.drawable.ic_info, "Details") { details(l) }))
    }

    // ---- three dots

    private fun more() {
        val f = files
        if (f == null) { showOnHome(); return }
        menu("", listOfNotNull(
            if (f.folder != null) Triple(R.drawable.ic_newfolder, "New folder") { newFolder() } else null,
            if (f.folder != null) Triple(R.drawable.ic_doc, "New text file") { newText() } else null,
            if (f.isFolder) Triple(R.drawable.ic_sort, "Sort by") { sortBox(f) } else null,
            Triple(R.drawable.ic_check, "Select by") { selectBy(f) },
            Triple(if (Prefs.list) R.drawable.ic_grid else R.drawable.ic_list, if (Prefs.list) "Grid view" else "List view") { f.toggleView() },
            if (f.isFolder) Triple(R.drawable.ic_chart, "Analyze this folder") { f.go("size:${f.loc}") } else null,
            if (f.isFolder) Triple(R.drawable.ic_star, "Add this folder to bookmarks") { Prefs.marks = (Prefs.marks + f.loc).distinct(); toast("Added to your home screen") } else null,
            if (f.loc.startsWith("size:") || f.loc == "big:") Triple(R.drawable.ic_restore, "Scan again") { Sizes.root = null; if (f.loc == "big:") f.go("size:${Vols.main}") else f.load() } else null))
    }

    private fun showOnHome() = box("Show on home", true, 0.12f) { d ->
        HomePane.PANELS.forEach { (k, s) ->
            put(toggle().apply {
                text = s; textSize = 16f; setTextColor(C.text); isChecked = Prefs.panel(k); minHeight = dp(50)
                setOnCheckedChangeListener { _, v -> Prefs.panel(k, v); (pager.getChildAt(0) as Pane).reload() }
            }, h = 50)
        }
        buttons(button("Done") { d.dismiss() })
    }

    fun sortBox(f: FolderPane) = box("Sort by", true) { d ->
        var s = Prefs.sort(f.loc)
        val keys = listOf(SortKey.NAME to "Name", SortKey.DATE to "Date", SortKey.SIZE to "Size", SortKey.TYPE to "Type")
        val a = LinearLayout(context); val b = LinearLayout(context)
        fun words() = when (s.key) { SortKey.NAME, SortKey.TYPE -> "A to Z" to "Z to A"; SortKey.DATE -> "Oldest first" to "Newest first"; SortKey.SIZE -> "Smallest first" to "Largest first" }
        fun draw() {
            a.removeAllViews(); b.removeAllViews()
            keys.forEachIndexed { i, (k, t) -> a.put(pill(t, s.key == k) { s = Sort(k, k == SortKey.DATE || k == SortKey.SIZE); draw() }, 0, 44, 1f, l = if (i == 0) 0 else 8) }
            b.put(pill(words().first, !s.desc) { s = s.copy(desc = false); draw() }, 0, 44, 1f); b.put(pill(words().second, s.desc) { s = s.copy(desc = true); draw() }, 0, 44, 1f, l = 8)
        }
        draw(); put(a); put(b, t = 8)
        var every = false
        put(tick("Use for all folders") { every = it }, t = 6)
        buttons(button("Sort") { Prefs.sort(f.loc, s, every); d.dismiss(); f.layoutChanged(); f.load() })
    }

    private fun selectBy(f: FolderPane) {
        val all = f.items
        if (all.isEmpty()) { toast("Nothing to select here"); return }
        box("Select by", true, 0.1f) { d ->
            var x = Filter()
            val go = button("Select") {}
            fun check() {
                val t = System.currentTimeMillis()
                val hit = if (x.empty) emptyList() else all.filter { x.match(it, t) }
                go.text = if (x.empty) "Choose something above" else if (hit.isEmpty()) "Nothing matches" else "Select ${Fmt.count(hit.size)}"
                go.alpha = if (hit.isEmpty()) .5f else 1f
                go.setOnClickListener { if (hit.isNotEmpty()) { f.choose(hit); d.dismiss() } }
            }
            fun set(n: Filter) {
                x = n
                if (x.needsStat && all.any { !it.known }) { go.text = "Reading sizes…"; io.execute { Lister.statAll(all) { false }; main.post { check() } } } else check()
            }
            fun line(name: String, build: LinearLayout.() -> Unit) {
                val r = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                r.put(label(name, 14, true, C.sub), 62); val c = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }; c.build(); r.put(c, 0, WRAP, 1f); put(r, b = 10)
            }
            fun LinearLayout.options(l: List<String>, start: Int, pick: (Int) -> Unit) {
                val v = ArrayList<TextView>()
                l.forEachIndexed { i, s -> v += put(pill(s, i == start) { v.forEachIndexed { k, w -> w.lit(k == i) }; pick(i) }.apply { setPadding(dp(4), 0, dp(4), 0) }, 0, 42, 1f, l = if (i == 0) 0 else 6) }
            }
            fun typed(hint: String, num: Boolean, on: (String) -> Unit) = field("", hint).apply {
                textSize = 15f
                if (num) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable) = on(s.toString())
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            }
            fun mb(s: String) = s.toDoubleOrNull()?.let { (it * 1048576).toLong() } ?: -1L
            line("Show") { options(listOf("All", "Files", "Folders"), 0) { set(x.copy(show = it)) } }
            line("Name") {
                val names = listOf("Starts with", "Contains", "Ends with")
                lateinit var how: TextView
                how = pill(names[0], false) { val m = (x.mode + 1) % 3; how.text = names[m]; set(x.copy(mode = m)) }
                put(how, 0, 42, 1f); put(typed("a", false) { set(x.copy(text = it.trim())) }, 0, 42, 1f, l = 6)
            }
            line("Size") { put(typed("Min MB", true) { set(x.copy(minBytes = mb(it))) }, 0, 42, 1f); put(label("to", 14), WRAP, l = 8, r = 8); put(typed("Max MB", true) { set(x.copy(maxBytes = mb(it))) }, 0, 42, 1f) }
            val exts = all.filter { !it.isDir && it.ext.isNotEmpty() }.groupingBy { it.ext }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key }
            if (exts.isNotEmpty()) line("Format") {
                val r = LinearLayout(context)
                exts.forEach { e ->
                    lateinit var v: TextView
                    v = pill(e.uppercase(), false) { val on = e !in x.formats; set(x.copy(formats = if (on) x.formats + e else x.formats - e)); v.lit(on) }
                    r.put(v, WRAP, 42, r = 6)
                }
                put(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(r) }, 0, WRAP, 1f)
            }
            line("Date") {
                val opts = listOf("Any time" to 0, "Last 7 days" to -7, "Last 30 days" to -30, "Older than 30 days" to 30, "Older than 6 months" to 182, "Older than 1 year" to 365)
                val r = LinearLayout(context); val v = ArrayList<TextView>()
                opts.forEachIndexed { i, (s, n) -> v += r.put(pill(s, i == 0) { v.forEachIndexed { k, w -> w.lit(k == i) }; set(x.copy(olderDays = n)) }, WRAP, 42, r = 6) }
                put(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(r) }, 0, WRAP, 1f)
            }
            put(go, h = 50, t = 4); check()
        }
    }

    // ---- side menu

    private fun openDrawer() {
        val wrap = FrameLayout(this)
        val shade = View(this).apply { setBackgroundColor(0x66000000); alpha = 0f; setOnClickListener { closeDrawer() } }
        wrap.addView(shade, FrameLayout.LayoutParams(FILL, FILL))
        val c = column().apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }
        fun go(res: Int, s: String, loc: String, end: String = "") = c.put(menuRow(res, s, end) { closeDrawer(); open(loc) }, h = 54)
        c.put(row(ImageView(this).apply { setImageDrawable(getDrawable(applicationInfo.icon)); layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)) }, label("EZ Explorer", 21, true).apply { setPadding(dp(14), 0, 0, 0) }), l = 3, b = 14)
        Vols.all.forEachIndexed { i, (p, s) -> val f = File(p); go(if (i == 0) R.drawable.ic_phone else R.drawable.ic_sd, s, p, if (f.totalSpace > 0) "${(f.totalSpace - f.usableSpace) * 100 / f.totalSpace}% full" else "") }
        go(R.drawable.ic_clock, "Recent files", "recent:")
        c.put(View(this).apply { setBackgroundColor(C.line) }, h = 1, t = 10, b = 14)
        c.put(label("Tools", 14, true, C.sub), l = 4, b = 4)
        go(R.drawable.ic_trash, "Recycle bin", "bin:"); go(R.drawable.ic_chart, "Storage analyzer", "size:${Vols.main}"); go(R.drawable.ic_copy, "Duplicate finder", "dup:")
        c.put(menuRow(R.drawable.ic_image, "Photo Converter") { closeDrawer(); converter(null) }, h = 54)
        c.put(menuRow(R.drawable.ic_gear, "Settings") { closeDrawer(); settings() }, h = 54)
        c.put(View(this).apply { setBackgroundColor(C.line) }, h = 1, t = 10, b = 6)
        val h = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        h.put(tile(R.drawable.ic_eye, 38), 38, 38, l = 4, r = 14)
        h.put(toggle().apply {
            text = "Show hidden files"; textSize = 16f; setTextColor(C.text); isChecked = Prefs.hidden
            setOnCheckedChangeListener { _, v -> Prefs.hidden = v; FolderPane.forget(); refresh() }
        }, 0, 54, 1f, r = 4)
        c.put(h)
        val side = android.widget.ScrollView(this).apply { background = android.graphics.drawable.GradientDrawable().apply { setColor(C.bar); val q = dp(26).toFloat(); cornerRadii = floatArrayOf(0f, 0f, q, q, q, q, 0f, 0f) }; addView(c); isClickable = true; translationX = -dp(296).toFloat() }
        wrap.addView(side, FrameLayout.LayoutParams(dp(296), FILL))
        root.addView(wrap); drawer = wrap
        shade.animate().alpha(1f).setDuration(Motion.ms(200)); side.animate().translationX(0f).setDuration(Motion.ms(220)).setInterpolator(Motion.curve)
    }
    private fun closeDrawer() {
        val w = drawer as? FrameLayout ?: return
        drawer = null
        w.getChildAt(0).animate().alpha(0f).setDuration(Motion.ms(150)); w.getChildAt(1).animate().translationX(-dp(296).toFloat()).setDuration(Motion.ms(170)).withEndAction { root.removeView(w) }
    }

    // ---- making and renaming

    private fun here(): FolderPane? = files?.takeIf { it.folder != null } ?: run { toast("Open a folder first"); null }
    private fun newFolder() { val f = here() ?: return
        ask("New folder", "New folder", "Create") { n -> Ops.badName(n) ?: File(f.folder!!, n).let { if (Ops.exists(it)) "This name is already used here" else if (!it.mkdir()) "Couldn't create the folder here" else { f.load(); null } } } }
    private fun newText() { val f = here() ?: return
        ask("New text file", "note.txt", "Create", true) { n -> Ops.badName(n) ?: File(f.folder!!, n).let { try { if (it.createNewFile()) { f.load(); edit(it); null } else "This name is already used here" } catch (e: Exception) { "Couldn't create the file here" } } } }
    private fun rename(f: FolderPane) { val e = f.selected().singleOrNull() ?: return
        ask("Rename", e.name, "Rename", !e.isDir) { n -> try { val to = Ops.rename(e.file, n); if (Sizes.root != null) { Sizes.forget(e.path, e.size); io.execute { Sizes.add(to.path); main.post { if (f.loc.startsWith("size:")) f.load() } } }; Prefs.marks = Prefs.marks.map { if (it == e.path) to.path else it }; f.clear(); f.load(); null } catch (x: Exception) { x.message } } }

    // ---- copy, move, delete

    private fun pick(f: FolderPane, move: Boolean) { clip = f.selected().map { it.path }; clipMove = move; f.clear() }

    private fun paste() {
        val f = here() ?: return
        val dest = File(f.folder!!); val src = clip.map { File(it) }; val move = clipMove
        val same = src.count { it.parent != dest.path && Ops.exists(File(dest, it.name)) }
        if (same == 0) { transfer(src, dest, Clash.KEEP, move); return }
        box("${Fmt.count(same)} already here") { d ->
            put(label("Something with the same name is already in ${dest.name.ifEmpty { "this folder" }}. What should happen?", 15, false, C.sub).apply { setLineSpacing(0f, 1.2f) }, b = 14)
            fun o(s: String, bg: Int, fg: Int, c: Clash) = put(button(s, bg, fg) { d.dismiss(); transfer(src, dest, c, move) }, h = 48, b = 8)
            o("Keep both", C.accent, C.onAccent, Clash.KEEP); o("Replace (folders are merged)", C.soft, C.text, Clash.REPLACE); o("Skip these", C.soft, C.text, Clash.SKIP)
            put(button("Cancel", Color.TRANSPARENT, C.sub) { d.dismiss() }, h = 44)
        }
    }

    private fun transfer(src: List<File>, dest: File, c: Clash, move: Boolean) {
        clip = emptyList(); sync()
        val verb = if (move) "Moving" else "Copying"
        job(Progress(if (move) Work.MOVE else Work.COPY, "$verb ${Fmt.count(src.size)}"), { p ->
            val was = src.associate { it.path to if (it.isFile) it.length() else 0L }
            val o = Ops.transfer(src, dest, c, move, p)
            // Keep the analyzer right without a new scan. After a merge the numbers are too mixed, so that one scans again.
            if (Sizes.root != null) { if (c == Clash.REPLACE || o.cancelled || o.failed.isNotEmpty()) Sizes.root = null else { was.forEach { (k, n) -> if (!Ops.exists(File(k))) Sizes.forget(k, n) }; o.touched.forEach { Sizes.add(it) } } }
            o
        }) { o ->
            finish(o, if (move) "Moved" else "Copied", true)
        }
    }

    fun finish(o: Outcome, word: String, sizesOk: Boolean = false) {
        Sizes.quick.clear()
        if (!sizesOk) Sizes.root = null
        refresh()
        if (o.failed.isNotEmpty()) box("Some items had a problem") { d ->
            put(label(o.failed.take(12).joinToString("\n") + if (o.failed.size > 12) "\n…and ${o.failed.size - 12} more" else "", 14, false, C.sub).apply { setLineSpacing(0f, 1.3f) })
            buttons(button("OK") { d.dismiss() })
        } else if (o.cancelled) toast("Stopped")
        else if (o.skipped > 0 && o.ok == 0) toast("Nothing to do, already here")
        else toast("$word ${Fmt.count(o.ok)}")
    }

    private fun delete(f: FolderPane) {
        val l = f.selected()
        if (l.isEmpty()) return
        val lost = if (f.loc == "dup:") Dups.groups.count { g -> val x = g.filter { Ops.exists(it.file) }; x.isNotEmpty() && x.all { e -> l.any { it.path == e.path } } } else 0
        box(if (l.size == 1) "Delete \"${l[0].shown}\"?" else "Delete ${Fmt.count(l.size)}?") { d ->
            var forever = false
            val note = put(label("", 15, false, C.sub).apply { setLineSpacing(0f, 1.25f) }, b = 8)
            fun say() { note.text = if (forever) "This can't be undone. The space is freed right away." else "Goes to the recycle bin, where you can restore it for ${Prefs.binDays} days." }
            if (lost > 0) put(label("Careful: for ${Fmt.count(lost, "file")} you ticked every copy, so none would be left.", 15, true, C.warn).apply { setLineSpacing(0f, 1.2f) }, b = 8)
            say(); put(tick("Delete forever") { forever = it; say() })
            buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Delete", C.RED, Color.WHITE) {
                d.dismiss(); f.vanish(); f.clear()
                val p = Progress(Work.DELETE, "Deleting ${Fmt.count(l.size)}")
                job(p, { if (forever) Ops.erase(l.map { it.file }, p) else toBin(l, p) }) { o ->
                    val sizes = l.associateBy { it.path }
                    o.touched.forEach { t -> Sizes.forget(t, sizes[t]?.size ?: 0) }
                    finish(o, if (forever) "Deleted" else "Moved to recycle bin:", true)
                }
            })
        }
    }
    fun toBin(l: List<Entry>, p: Progress): Outcome {
        val o = Outcome(); p.fileTotal = l.size
        for (e in l) {
            if (p.cancel) { o.cancelled = true; break }
            p.current = e.name
            try { Bin.put(e.file, File(Vols.of(e.path)?.first ?: throw java.io.IOException("unknown storage"))); o.ok++; o.touched += e.path } catch (x: Exception) { o.failed += "${e.name}: ${x.message}" }
            p.files++
        }
        return o
    }
    private fun restore(f: FolderPane) {
        val l = f.selected().mapNotNull { it.tag as? Bin.Item }; f.clear()
        val p = Progress(Work.MOVE, "Restoring ${Fmt.count(l.size)}").apply { fileTotal = l.size }
        job(p, { Outcome().also { o -> l.forEach { i -> try { Bin.restore(i); o.ok++ } catch (e: Exception) { o.failed += "${i.content.name}: ${e.message}" }; p.files++ } } }) { finish(it, "Restored") }
    }
    private fun eraseBin(l: List<Entry>) {
        if (l.isEmpty()) return
        box("Delete ${Fmt.count(l.size)} forever?") { d ->
            put(label("This can't be undone.", 15, false, C.sub))
            buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button("Delete forever", C.RED, Color.WHITE) {
                d.dismiss(); files?.clear()
                val p = Progress(Work.DELETE, "Deleting ${Fmt.count(l.size)}")
                job(p, { Ops.erase(l.mapNotNull { (it.tag as? Bin.Item)?.box }, p) }) { finish(it, "Deleted") }
            })
        }
    }
    fun emptyBin() { val l = files?.items ?: return; if (l.isEmpty()) toast("The recycle bin is empty") else eraseBin(l) }

    private fun details(l: List<Entry>) = box(if (l.size == 1) l[0].name else Fmt.count(l.size), true) { d ->
        fun line(k: String, v: String): TextView { put(label(k, 13, true, C.sub), b = 3); return put(label(v, 16).apply { setTextIsSelectable(true) }, b = 13) }
        val size = line("Size", "Counting…")
        if (l.size == 1) {
            val e = l[0]
            line("Folder", e.dir)
            if (e.time > 0) line("Changed", DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.time)))
        }
        buttons(button("Close") { d.dismiss() })
        io.execute {
            var n = 0; var b = 0L; var last = 0L
            fun walk(f: File) { if (!d.isShowing && n > 0) return; if (f.isDirectory) f.listFiles()?.forEach { walk(it) } else { n++; b += f.length() }
                if (System.currentTimeMillis() - last > 200) { last = System.currentTimeMillis(); val s = "${Fmt.size(b)} so far"; main.post { size.text = s } } }
            l.forEach { walk(it.file) }
            main.post { size.text = "${Fmt.size(b)}  ·  ${Fmt.count(n, "file")}" }
        }
    }

    // ---- jobs and the loading box

    fun job(p: Progress, work: (Progress) -> Outcome, after: MainActivity.(Outcome) -> Unit) {
        Jobs.run(p) { val o = work(p); main.post { now?.after(o) } }
        main.postDelayed({ if (!p.finished && !isFinishing) jobBox(p) }, 500)
    }

    fun scanDups(done: () -> Unit) {
        val p = Progress(Work.SCAN, "Looking for duplicates")
        Jobs.run(p) { try { Dups.scan(Vols.roots(), Prefs.hidden, p) } catch (e: Cancelled) {}; main.post(done) }
        main.postDelayed({ if (!p.finished && !isFinishing) jobBox(p) }, 350)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val u = data?.data
        if (code == 7 && result == RESULT_OK && u != null) {
            toast("Setting your background…")
            io.execute { val ok = Look.set(this, u); main.post { if (ok) { Prefs.photo = true; Prefs.colours.firstOrNull()?.let { Prefs.tint = it }; reopenSettings = true; recreate() } else toast("This picture couldn't be used") } }
        }
    }

    fun scan(path: String, done: () -> Unit) {
        val p = Progress(Work.SCAN, "Analyzing storage")
        Jobs.run(p) { try { Sizes.scan(path, p) } catch (e: Cancelled) {}; main.post(done) }
        main.postDelayed({ if (!p.finished && !isFinishing) jobBox(p) }, 350)
    }

    fun jobBox(p: Progress) {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        try { startForegroundService(Intent(this, JobService::class.java)) } catch (_: Exception) {}
        val percent = label("", 26, true); val amount = label("", 14, false, C.sub); val bar = BarView(this).apply { live = true }
        val name = label("", 14, false, C.sub).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE }; val left = label("", 14, false, C.sub)
        val d: Dialog = box(p.title) { d ->
            put(WorkView(context, p.work), h = 110, b = 10)
            val a = LinearLayout(context).apply { gravity = Gravity.BOTTOM }; a.put(percent, 0, WRAP, 1f); a.put(amount, WRAP); put(a, b = 10)
            put(bar, h = 10, b = 10)
            val b = LinearLayout(context); b.put(name, 0, WRAP, 1f, r = 10); b.put(left, WRAP); put(b)
            buttons(button("Cancel", C.soft, C.text) { p.cancel = true; percent.text = "Stopping…" }, button("Hide") { hiddenJob = p; d.dismiss(); tick() })
        }
        d.setCancelable(false)
        val loop = object : Runnable {
            override fun run() {
                if (p.finished || hiddenJob === p || !d.isShowing) { if (p.finished && d.isShowing && !isFinishing) d.dismiss(); return }
                val x = p.part; bar.part = x
                if (!p.cancel) percent.text = if (p.work == Work.SCAN) "${Fmt.count(p.files, "file")}" else if (x < 0) "Preparing…" else Jobs.percent(p)
                amount.text = if (p.work == Work.SCAN) Fmt.size(p.done) else if (p.total > 0) "${Fmt.size(p.done)} of ${Fmt.size(p.total)}" else if (p.fileTotal > 0) "${p.files} of ${p.fileTotal}" else ""
                name.text = p.current
                val t = System.currentTimeMillis() - p.started
                left.text = if (x > .02f && t > 2000 && p.work != Work.SCAN) Fmt.left((t / x * (1 - x)).toLong()) else ""
                main.postDelayed(this, 120)
            }
        }
        loop.run()
    }

    /** The thin line above the bottom bar while a job runs hidden. */
    private fun tick() {
        val p = Jobs.current
        if (p == null || p !== hiddenJob && hiddenJob != null) { strip.visibility = View.GONE; hiddenJob = null; return }
        hiddenJob = p; strip.visibility = View.VISIBLE
        stripText?.text = "${p.title}  ${Jobs.percent(p)}"; stripBar?.part = p.part
        main.postDelayed({ if (hiddenJob != null) tick() else strip.visibility = View.GONE }, 200)
    }
}
