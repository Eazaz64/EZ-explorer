package com.eazaz.ezexplorer

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.FileObserver
import android.text.Editable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot

val io = Executors.newCachedThreadPool { r -> Thread(r, "io").apply { isDaemon = true } }

/** Ready-coloured drawings shared by all rows. */
object Art {
    private val map = HashMap<Long, Drawable>()
    fun clear() = map.clear()
    fun get(c: Context, res: Int, color: Int): Drawable = map.getOrPut(res.toLong() shl 32 or (color.toLong() and 0xFFFFFFFFL)) { c.icon(res, color) }
    fun color(k: FileKind) = when (k) {
        FileKind.PDF -> 0xFFD8412F; FileKind.IMAGE -> 0xFFB06A00; FileKind.VIDEO -> 0xFF8A45B5; FileKind.AUDIO -> 0xFFC2376F
        FileKind.ARCHIVE -> 0xFF3565C4; FileKind.DOC -> 0xFF0F7C6E; FileKind.TEXT -> 0xFF566270; FileKind.APK -> 0xFF23804A
        else -> 0xFF5E6E80
    }.toInt()
    fun glyph(e: Entry): Int = if (Vols.all.none { it.first == e.dir }) 0 else when (e.name) {
        "DCIM" -> R.drawable.ic_camera; "Download" -> R.drawable.ic_download; "Movies" -> R.drawable.ic_video
        "Music", "Ringtones" -> R.drawable.ic_music; "Pictures" -> R.drawable.ic_image; "Documents" -> R.drawable.ic_doc
        else -> 0
    }
}

/** Draws a folder, a file type badge or a thumbnail. */
class IconPainter(private val c: Context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val m = Matrix()
    private val r = RectF()
    fun draw(cv: Canvas, e: Entry, b: Bitmap?, x: Float, y: Float, w: Float, h: Float, corner: Float) {
        if (b != null) {
            val apk = Kinds.of(false, e.name) == FileKind.APK
            val bw = if (apk) h else w
            r.set(x + (w - bw) / 2, y, x + (w + bw) / 2, y + h)
            val k = maxOf(r.width() / b.width, r.height() / b.height)
            m.setScale(k, k); m.postTranslate(r.centerX() - b.width * k / 2, r.centerY() - b.height * k / 2)
            p.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
            cv.drawRoundRect(r, corner, corner, p); p.shader = null
            if (Kinds.of(false, e.name) == FileKind.VIDEO) {
                p.color = 0x99000000.toInt(); cv.drawCircle(r.centerX(), r.centerY(), h * .2f, p)
                val d = Art.get(c, R.drawable.ic_play, Color.WHITE); val s = (h * .14f).toInt()
                d.setBounds(r.centerX().toInt() - s, r.centerY().toInt() - s, r.centerX().toInt() + s, r.centerY().toInt() + s); d.draw(cv)
            }
            return
        }
        // Drawn on a 60 x 50 sheet: folder back, paper, front, or a page with a coloured label.
        val k = minOf(w / 60f, h / 50f)
        val l = x + (w - 60 * k) / 2; val tp = y + (h - 50 * k) / 2
        fun put(res: Int, color: Int) { val d = Art.get(c, res, color); d.setBounds(l.toInt(), tp.toInt(), (l + 60 * k).toInt(), (tp + 50 * k).toInt()); d.draw(cv) }
        if (e.isDir) {
            put(R.drawable.folder_back, C.folderBack); put(R.drawable.folder_paper, 0xFFFDFAF6.toInt()); put(R.drawable.folder_front, C.folder)
            val g = Art.glyph(e)
            if (g != 0) { val q = Art.get(c, g, C.glyph); val s = 9.5f * k; val cx = l + 30 * k; val cy = tp + 31 * k; q.setBounds((cx - s).toInt(), (cy - s).toInt(), (cx + s).toInt(), (cy + s).toInt()); q.draw(cv) }
        } else {
            val color = Art.color(Kinds.of(false, e.name)); val page = if (C.dark) 0xFFF4F1EE.toInt() else Color.WHITE
            put(R.drawable.file_page, page); if (!C.dark) put(R.drawable.file_edge, 0xFFCFC8C1.toInt())
            put(R.drawable.file_fold, C.mix(page, color, .45f)); put(R.drawable.file_lines, 0xFFC4BDB6.toInt())
            val s = e.ext.uppercase().take(4)
            if (s.isNotEmpty()) {
                r.set(l + 8 * k, tp + 25 * k, l + 41 * k, tp + 40 * k); p.color = color; cv.drawRoundRect(r, 4 * k, 4 * k, p)
                t.textSize = k * if (s.length > 3) 9f else 10.5f
                cv.drawText(s, l + 24.5f * k, tp + 32.5f * k - (t.ascent() + t.descent()) / 2, t)
            }
        }
    }
}

/** One item. Everything is painted by hand in a single view, which keeps scrolling smooth. */
@SuppressLint("ViewConstructor")
class FileCell(c: Context) : View(c) {
    companion object {
        const val GRID = 0; const val LIST = 1; const val SIZE = 2
        /** Row heights in pixels. 0 = the normal height. Set from the rows chosen in Settings. */
        var gridH = 0; var listH = 0
    }
    private val art = IconPainter(c)
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var e: Entry? = null
    private var mode = GRID
    private var choosing = false
    private var on = false
    private var bmp: Bitmap? = null
    private var text: StaticLayout? = null
    private var textW = 0
    private var sub = ""
    private var right = ""
    private var shared = 0
    private var shownName = ""

    /** shared = how many letters at the start are the same as in the item before or after. */
    fun bind(x: Entry, m: Int, choosing: Boolean, on: Boolean, shared: Int) {
        if (alpha != 1f || translationX != 0f || translationY != 0f || scaleX != 1f && e !== x) { animate().cancel(); alpha = 1f; translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f }
        val same = e === x && mode == m && shownName == x.shown && this.shared == shared
        this.shared = shared; shownName = x.shown
        if (mode != m) requestLayout()
        e = x; mode = m; this.choosing = choosing; this.on = on
        contentDescription = x.shown; isSelected = on
        if (!same) { text = null; bmp = null }
        val sp = resources.displayMetrics.scaledDensity
        name.textSize = (if (m == GRID) 13 else 15) * sp; name.color = C.text; small.textSize = 13 * sp; small.color = C.sub
        right = if (m == SIZE) Fmt.size(x.size) else ""
        sub = x.note ?: if (m == GRID) "" else listOf(Fmt.size(x.size), if (x.time > 0) date(x.time) else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
        if (Thumbs.wants(x)) {
            val b = Thumbs.cached(x)
            if (b != null) bmp = b
            else if (!Thumbs.failed(x)) Thumbs.load(x, { e === x && isAttachedToWindow }) { if (e === x) { bmp = it; invalidate() } }
        }
        invalidate()
    }
    private fun date(t: Long) = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t))
    fun mark(choosing: Boolean, on: Boolean) { if (this.choosing != choosing || this.on != on) { if (this.on != on && Motion.on) popAt = android.os.SystemClock.uptimeMillis(); this.choosing = choosing; this.on = on; text = if (mode == GRID) text else null; isSelected = on; invalidate() } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), if (mode == GRID) (if (gridH > 0) gridH else context.dp(98)) else if (listH > 0) listH else context.dp(64))

    private var popAt = 0L

    /** A folder or file gives way slightly under your finger. */
    override fun setPressed(pressed: Boolean) {
        val was = isPressed; super.setPressed(pressed)
        if (was != pressed && Motion.on) animate().scaleX(if (pressed) .94f else 1f).scaleY(if (pressed) .94f else 1f).setDuration(Motion.ms(80)).start()
    }

    private fun dot(cv: Canvas, cx: Float, cy: Float) {
        val t = (android.os.SystemClock.uptimeMillis() - popAt) / Motion.ms(130).coerceAtLeast(1).toFloat()
        val k0 = if (popAt == 0L || t >= 1f) { popAt = 0; 1f } else { postInvalidateOnAnimation(); .55f + .45f * Motion.curve.getInterpolation(t) }
        val s = context.dp(12) * k0
        p.style = Paint.Style.FILL; p.color = if (on) C.accent else C.card; cv.drawCircle(cx, cy, s, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = context.dp(2).toFloat(); p.color = if (on) C.card else C.sub; cv.drawCircle(cx, cy, s - p.strokeWidth / 2, p)
        p.style = Paint.Style.FILL
        if (on) { val d = Art.get(context, R.drawable.ic_check, C.onAccent); val k = context.dp(8) * k0; d.setBounds((cx - k).toInt(), (cy - k).toInt(), (cx + k).toInt(), (cy + k).toInt()); d.draw(cv) }
    }

    private fun fit(w: Int, lines: Int, align: Layout.Alignment): StaticLayout {
        val t = text
        if (t != null && textW == w) return t
        textW = w
        fun make(s: String) = StaticLayout.Builder.obtain(s, 0, s.length, name, w).setAlignment(align).setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build()
        fun cut(l: StaticLayout) = l.getEllipsisCount(l.lineCount - 1) > 0
        val full = shownName
        var l = make(full)
        if (cut(l)) {
            // Long names: leave out the part that's the same as the neighbour's name, so "S02E05" stays visible.
            var from = shared
            while (from > 0 && full[from - 1] !in " ._-()[]") from--
            if (from >= 10) l = make(full.take(4).trimEnd() + "…" + full.substring(from))
            else {
                var room = l.getLineStart(l.lineCount - 1) + l.getEllipsisStart(l.lineCount - 1)
                var n = 0
                while (n++ < 6) { room -= 2; if (room < 14) break; val t2 = make(full.take(room - 9) + "…" + full.takeLast(9)); l = t2; if (!cut(t2)) break }
            }
        }
        text = l
        return l
    }

    override fun onDraw(cv: Canvas) {
        val e = e ?: return
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        if (on) { p.color = C.sel; r.set(d, d, w - d, h - d); cv.drawRoundRect(r, 12 * d, 12 * d, p) }
        val layer = if (e.hidden) cv.saveLayerAlpha(0f, 0f, w, h, 130) else -1
        if (mode == GRID) {
            val lines = if (h >= 88 * d) 2 else 1
            val lh = name.fontSpacing
            val ih = minOf(h - lines * lh - 14 * d, (w - 14 * d) / 1.12f).coerceAtLeast(18 * d); val iw = ih * 1.12f; val x = (w - iw) / 2
            val top = ((h - ih - lines * lh - 5 * d) / 2).coerceAtLeast(3 * d)
            art.draw(cv, e, bmp, x, top, iw, ih, 9 * d)
            cv.save(); cv.translate(3 * d, top + ih + 5 * d); fit((w - 6 * d).toInt(), lines, Layout.Alignment.ALIGN_CENTER).draw(cv); cv.restore()
            if (layer >= 0) cv.restoreToCount(layer)
            if (choosing) dot(cv, x + iw - 3 * d, top + ih - 6 * d)
            return
        }
        cv.save(); cv.translate(0f, (h - 64 * d) / 2)
        art.draw(cv, e, bmp, 12 * d, 9 * d, 50 * d, 46 * d, 9 * d)
        val end = w - (if (choosing) 48 else 14) * d
        val x = 74 * d
        val rw = if (right.isEmpty()) 0f else name.measureText(right) + 12 * d
        cv.save(); cv.translate(x, 11 * d); fit((end - x - rw).toInt().coerceAtLeast(10), 1, Layout.Alignment.ALIGN_NORMAL).draw(cv); cv.restore()
        if (mode == SIZE) {
            cv.drawText(right, end - name.measureText(right), 11 * d - name.ascent(), name)
            val sw = small.measureText(sub)
            cv.drawText(sub, end - sw, 47 * d, small)
            p.color = C.line; r.set(x, 40 * d, end - 90 * d, 46 * d); cv.drawRoundRect(r, 3 * d, 3 * d, p)
            p.color = C.accent; r.right = r.left + maxOf(4 * d, r.width() * e.share.coerceIn(0f, 1f)); cv.drawRoundRect(r, 3 * d, 3 * d, p)
        } else cv.drawText(TextUtils.ellipsize(sub, small, end - x, TextUtils.TruncateAt.START).toString(), x, 48 * d, small)
        cv.restore()
        if (layer >= 0) cv.restoreToCount(layer)
        if (choosing) dot(cv, w - 26 * d, h / 2)
    }
}

/** Grid with "hold, then drag to select". While dragging, the list stays still unless the thumb is at the very top or bottom. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class FilesGrid(c: Context) : GridView(c) {
    var onPass: ((Int) -> Unit)? = null
    private var dragging = false
    private var x0 = 0f; private var y0 = 0f; private var x = 0f; private var y = 0f
    private val roll = object : Runnable {
        override fun run() {
            if (!dragging) return
            val zone = context.dp(48)
            val push = if (y < zone) y - zone else if (y > height - zone) y - (height - zone) else 0f
            if (push != 0f) { scrollListBy((push.coerceIn(-zone.toFloat(), zone.toFloat()) / 5).toInt()); touch(x, y) }
            postOnAnimation(this)
        }
    }
    fun startDrag() { dragging = true; x0 = -1f; requestDisallowInterceptTouchEvent(true); parent?.requestDisallowInterceptTouchEvent(true); postOnAnimation(roll) }
    private fun touch(px: Float, py: Float) { val p = pointToPosition(px.toInt(), py.toInt().coerceIn(1, height - 1)); if (p >= 0) onPass?.invoke(p) }
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) { x = ev.x; y = ev.y; return super.onTouchEvent(ev) }
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                x = ev.x; y = ev.y
                if (x0 < 0) { x0 = x; y0 = y }
                // A fast thumb can jump over items between two readings, so check the points in between too.
                val n = (hypot(x - x0, y - y0) / context.dp(20)).toInt() + 1
                for (i in 1..n) touch(x0 + (x - x0) * i / n, y0 + (y - y0) * i / n)
                x0 = x; y0 = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false; removeCallbacks(roll)
                val c = MotionEvent.obtain(ev); c.action = MotionEvent.ACTION_CANCEL; super.onTouchEvent(c); c.recycle()
            }
        }
        return true
    }
}

abstract class Pane(val act: MainActivity) : LinearLayout(act) {
    abstract val title: String
    open fun shown() {}
    open fun hidden() {}
    open fun back() = false
    open fun reload() {}
}

/** A window showing one place: a folder, search results, a category, the recycle bin or the storage analyzer. */
@SuppressLint("ViewConstructor")
class FolderPane(act: MainActivity, start: String) : Pane(act) {
    companion object {
        private val cache = object : LruCache<String, List<Entry>>(200_000) { override fun sizeOf(k: String, v: List<Entry>) = v.size + 1 }
        fun forget() = cache.evictAll()
        const val MAX = 20_000
    }
    var loc = start; private set
    private val stack = ArrayList<String>()
    private val place = HashMap<String, Int>()
    var items: List<Entry> = emptyList(); private set
    private val sel = HashSet<String>()
    @Volatile private var token = 0
    private var stamp = 0L
    private val info = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
    private var watch: FileObserver? = null
    private val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
    /** A soft copy of the last list, shown for a moment while the new one comes in. */
    private val ghost = android.widget.ImageView(act).apply { visibility = GONE; scaleType = android.widget.ImageView.ScaleType.FIT_XY }
    private var entering = 0
    private val empty = act.label("", 15, false, C.sub).apply { gravity = Gravity.CENTER; setPadding(act.dp(32), 0, act.dp(32), 0) }
    private val grid = FilesGrid(act)
    private var counter: TextView? = null
    private var query = ""
    private var everywhere = true
    private var typing: Runnable? = null
    private var tall = 0 to 0

    val isFolder get() = loc.startsWith("/")
    /** The real folder being shown, also inside the analyzer. */
    val folder: String? get() = if (isFolder) loc else if (loc.startsWith("size:")) path else null
    val isBin get() = loc == "bin:"
    val path get() = loc.substringAfter(':', loc)
    val choosing get() = sel.isNotEmpty()
    val count get() = sel.size
    fun selected() = items.filter { it.path in sel }
    override val title get() = when {
        isFolder -> name(loc); isBin -> "Recycle bin"; loc == "big:" -> "Biggest files"; loc == "recent:" -> "Recent files"
        loc == "dup:" -> "Duplicates"; loc.startsWith("size:") -> "Analyzer"; loc.startsWith("search:") -> "Search"; else -> path
    }
    private fun name(p: String) = Vols.all.firstOrNull { it.first == p }?.second?.replace("Internal storage", "Storage") ?: p.substringAfterLast('/')
    private val mode get() = when {
        loc.startsWith("size:") || loc == "big:" -> FileCell.SIZE
        isBin || loc == "dup:" || loc.startsWith("search:") || loc == "recent:" || Prefs.list -> FileCell.LIST
        else -> FileCell.GRID
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val v = old as? FileCell ?: FileCell(context)
            val e = items[i]
            v.bind(e, mode, choosing, e.path in sel, maxOf(same(i, i - 1), same(i, i + 1)))
            return v
        }
    }

    private fun same(i: Int, k: Int): Int {
        val a = items[i].shown; val b = items.getOrNull(k)?.shown ?: return 0
        var n = 0; while (n < a.length && n < b.length && a[n] == b[n]) n++
        return n
    }

    init {
        orientation = VERTICAL; setBackgroundColor(C.pane)
        put(head, h = 40); put(info, h = 38)
        val f = FrameLayout(act)
        grid.apply {
            selector = act.press(null, 12); isFastScrollEnabled = true; clipToPadding = false; stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(act.dp(6), 0, act.dp(6), act.dp(12)); adapter = this@FolderPane.adapter; overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setOnItemClickListener { _, _, i, _ -> items.getOrNull(i)?.let { tap(it) } }
            setOnItemLongClickListener { _, v, i, _ ->
                items.getOrNull(i)?.let { sel += it.path; v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); marks(); startDrag() }
                true
            }
            onPass = { i -> items.getOrNull(i)?.let { if (sel.add(it.path)) marks() } }
        }
        f.addView(ghost, FrameLayout.LayoutParams(FILL, FILL)); f.addView(grid, FrameLayout.LayoutParams(FILL, FILL)); f.addView(empty, FrameLayout.LayoutParams(FILL, FILL))
        put(f, h = 0, weight = 1f)
        header(); load()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { columns() } }
    private fun columns() {
        if (width == 0) return
        val full = act.space() - act.dp(78)          // the same whether or not a bar is open at the bottom
        val wide = width > full + act.dp(78)
        val long = if (wide) width else full
        val gh = if (Prefs.rows == 0) 0 else maxOf(act.dp(60), long / Prefs.rows)
        val lh = if (Prefs.listRows == 0) 0 else maxOf(act.dp(50), long / Prefs.listRows)
        val n = when {
            mode != FileCell.GRID -> 1
            Prefs.cols == 0 -> maxOf(3, (width - act.dp(12)) / act.dp(92))
            wide -> Prefs.cols * width / maxOf(1, full)
            else -> Prefs.cols
        }
        if (grid.numColumns != n) grid.numColumns = n
        if (tall != gh to lh) { tall = gh to lh; FileCell.gridH = gh; FileCell.listH = lh; val p = grid.firstVisiblePosition; grid.adapter = adapter; grid.setSelection(p) }
    }

    // ---- moving around

    fun go(to: String, remember: Boolean = true) {
        if (to == loc) { load(); return }
        leave(remember && !loc.startsWith("$to/"))
        if (remember) stack += loc
        place[loc] = grid.firstVisiblePosition
        loc = to; stamp = 0; sel.clear(); empty.text = ""; query = if (to.startsWith("search:")) query else ""
        unwatch(); items = emptyList(); adapter.notifyDataSetChanged(); empty.text = ""
        header(); columns(); load(); watch(); act.sync()
    }

    // ---- movement. Loading starts at the tap and never waits for any of this.

    private fun leave(deeper: Boolean) {
        if (!Motion.on || visibility != VISIBLE || !isShown || grid.width == 0 || grid.childCount == 0) return
        try {
            // Half size is enough for something that fades away, and it's four times quicker to make.
            val b = Bitmap.createBitmap(maxOf(1, grid.width / 2), maxOf(1, grid.height / 2), Bitmap.Config.ARGB_8888)
            Canvas(b).apply { scale(.5f, .5f); grid.draw(this) }
            ghost.animate().cancel(); ghost.setImageBitmap(b); ghost.visibility = VISIBLE; ghost.alpha = 1f; ghost.scaleX = 1f; ghost.scaleY = 1f
            val k = if (deeper) 1.07f else .94f
            ghost.animate().alpha(0f).scaleX(k).scaleY(k).setDuration(Motion.ms(130)).withEndAction { ghost.visibility = GONE; ghost.setImageDrawable(null) }.start()
        } catch (_: Throwable) { ghost.visibility = GONE; return }
        entering = if (deeper) 1 else -1
        grid.animate().cancel(); grid.alpha = 0f
        grid.postDelayed({ arrive() }, 400)          // never stay invisible, whatever happens
    }
    private fun arrive() {
        if (entering == 0) return
        val k = if (entering > 0) .93f else 1.06f
        entering = 0
        grid.scaleX = k; grid.scaleY = k
        grid.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.ms(200)).setInterpolator(Motion.curve).withLayer().start()
    }
    private fun cells() = (0 until grid.childCount).mapNotNull { i -> (grid.getChildAt(i) as? FileCell)?.let { c -> items.getOrNull(grid.firstVisiblePosition + i)?.let { it.path to c } } }

    /** The ticked items fade away while they're being deleted. */
    fun vanish() { if (Motion.on) cells().forEach { (p, c) -> if (p in sel) c.animate().alpha(0f).scaleX(.85f).scaleY(.85f).setDuration(Motion.ms(160)).start() } }

    /** After something was added or removed, the others slide to their new places. */
    private fun slide(change: () -> Unit) {
        if (!Motion.on || !isShown || entering != 0 || items.size > 3000 || grid.childCount == 0) { change(); return }
        val old = HashMap<String, FloatArray>(); cells().forEach { (p, c) -> old[p] = floatArrayOf(c.x, c.y) }
        val had = items.mapTo(HashSet()) { it.path }
        change()
        grid.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                grid.viewTreeObserver.removeOnPreDrawListener(this)
                cells().forEach { (p, c) ->
                    val o = old[p]
                    if (o != null) { c.translationX = o[0] - c.left; c.translationY = o[1] - c.top } else if (p !in had) c.alpha = 0f else return@forEach
                    if (c.translationX != 0f || c.translationY != 0f || c.alpha < 1f) c.animate().translationX(0f).translationY(0f).alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.ms(200)).setInterpolator(Motion.curve).start()
                }
                return true
            }
        })
    }

    override fun back(): Boolean {
        if (choosing) { clear(); return true }
        if (stack.isNotEmpty()) { go(stack.removeAt(stack.size - 1), false); return true }
        if (isFolder && Vols.all.none { it.first == loc }) { File(loc).parent?.let { go(it, false); return true } }
        return false
    }

    private fun tap(e: Entry) {
        if (choosing) { if (!sel.remove(e.path)) sel += e.path; marks(); return }
        when {
            isBin -> { sel += e.path; marks() }
            !e.isDir && e.name.endsWith(Vault.EXT) -> act.openLocked(e)
            !e.isDir && Packs.canOpen(e.name) -> act.extractBox(listOf(e), e.dir)
            !e.isDir && (e.ext == "txt" || e.ext == "md" || e.ext == "log") -> act.edit(e.file)
            e.isDir -> go(if (loc.startsWith("size:")) "size:${e.path}" else e.path)
            else -> Media.open(act, e.file, false)
        }
    }

    // ---- selection

    private fun marks() {
        for (i in 0 until grid.childCount) (grid.getChildAt(i) as? FileCell)?.let { c -> items.getOrNull(grid.firstVisiblePosition + i)?.let { c.mark(choosing, it.path in sel) } }
        act.sync()
    }
    fun clear() { sel.clear(); marks() }
    fun all() { if (sel.size == items.size) sel.clear() else items.forEach { sel += it.path }; marks() }
    fun range() {
        val a = items.indexOfFirst { it.path in sel }; val b = items.indexOfLast { it.path in sel }
        if (a == b) act.toast("Tick the first and the last item, then tap Range")
        else { for (i in a..b) sel += items[i].path; marks() }
    }
    fun choose(l: List<Entry>) { sel.clear(); l.forEach { sel += it.path }; marks() }

    // ---- header

    private fun header() {
        head.removeAllViews(); info.removeAllViews()
        info.setPadding(act.dp(16), 0, act.dp(6), act.dp(2))
        counter = info.put(act.label("", 14, false, C.sub).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }, 0, WRAP, 1f)
        if (loc.startsWith("search:")) { searchBar(); return }
        head.setPadding(act.dp(12), 0, act.dp(4), 0)
        val sc = HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(act.dp(28)) }
        val row = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val size = loc.startsWith("size:")
        fun crumb(s: String, last: Boolean, to: String?) {
            row.put(act.label(s, 14, last, if (last) C.text else C.sub).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(act.dp(4), 0, act.dp(4), 0)
                if (to != null && !last) { background = act.press(null, 8); setOnClickListener { go(to) } }
            }, WRAP, FILL)
            if (!last) row.put(android.widget.ImageView(act).apply { setImageDrawable(act.icon(R.drawable.ic_right, C.sub)) }, 14, 14)
        }
        if (isFolder || size) {
            val root = Vols.of(path)?.first ?: "/"
            val parts = path.removePrefix(root).split("/").filter { it.isNotEmpty() }
            var p = root
            crumb(name(root).ifEmpty { "/" }, parts.isEmpty(), if (size) "size:$p" else p)
            parts.forEachIndexed { i, s -> p = "$p/$s"; crumb(s, i == parts.size - 1, if (size) "size:$p" else p) }
        } else crumb(title, true, null)
        sc.addView(row, ViewGroup.LayoutParams(WRAP, FILL)); head.put(sc, 0, FILL, 1f); sc.post { sc.fullScroll(View.FOCUS_RIGHT) }
        when {
            size -> { info.put(act.pill("Biggest files", false) { go("big:") }, WRAP, 32, r = 6) }
            isBin -> info.put(act.pill("Empty bin", false) { act.emptyBin() }, WRAP, 32, r = 6)
            loc == "dup:" -> info.put(act.pill("Scan again", false) { Dups.ready = false; load() }, WRAP, 32, r = 6)
            mode != FileCell.LIST || Prefs.list && !loc.startsWith("recent:") -> if (loc != "big:") {
                if (isFolder) {
                    val b = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; background = act.press(act.round(if (C.photo != null) C.card else C.soft, 16), 16); setPadding(act.dp(12), 0, act.dp(12), 0); contentDescription = "Sort by"; setOnClickListener { act.sortBox(this@FolderPane) } }
                    b.put(android.widget.ImageView(act).apply { setImageDrawable(act.icon(R.drawable.ic_sort, C.accent)) }, 18, 18, r = 6); b.put(act.label(sortName(), 14, true), WRAP)
                    info.put(b, WRAP, 32)
                }
                info.put(act.iconButton(if (Prefs.list) R.drawable.ic_grid else R.drawable.ic_list, if (Prefs.list) "Grid view" else "List view") { toggleView() }, 44, 38)
            }
        }
    }
    private fun sortName(): String { val s = Prefs.sort(loc); return when (s.key) { SortKey.NAME -> if (s.desc) "Name Z–A" else "Name A–Z"; SortKey.DATE -> if (s.desc) "Newest" else "Oldest"; SortKey.SIZE -> if (s.desc) "Largest" else "Smallest"; SortKey.TYPE -> "Type" } }
    fun toggleView() { Prefs.list = !Prefs.list; act.panes().forEach { it.layoutChanged() } }
    fun layoutChanged() { val p = grid.firstVisiblePosition; header(); columns(); grid.adapter = adapter; grid.setSelection(p); showCount() }

    private fun searchBar() {
        head.setPadding(act.dp(12), 0, act.dp(8), 0)
        val f = EditText(act).apply {
            setText(query); hint = "Type a name"; textSize = 16f; setTextColor(C.text); setHintTextColor(C.sub); isSingleLine = true
            background = act.round(C.soft, 12); setPadding(act.dp(12), 0, act.dp(12), 0); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        f.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { query = s.toString().trim(); typing?.let { main.removeCallbacks(it) }; typing = Runnable { sel.clear(); act.sync(); load() }.also { main.postDelayed(it, 220) } }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        head.put(f, 0, 38, 1f)
        lateinit var pill: TextView
        pill = act.pill(if (everywhere) "All storage" else "This folder", !everywhere) { everywhere = !everywhere; pill.text = if (everywhere) "All storage" else "This folder"; pill.lit(!everywhere); load() }
        head.put(pill, WRAP, 38, l = 8)
        if (query.isEmpty()) f.post { f.requestFocus(); (act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(f, 0) }
    }

    // ---- loading

    private fun show(l: List<Entry>, note: String = "This folder is empty") {
        val first = items.isEmpty()
        if (!first && l.size != items.size && l.isNotEmpty() && !choosing) { slide { items = l; adapter.notifyDataSetChanged() }; empty.text = ""; showCount(); act.sync(); return }
        items = l
        if (sel.isNotEmpty()) { val now = l.mapTo(HashSet()) { it.path }; sel.retainAll(now) }
        adapter.notifyDataSetChanged()
        empty.text = if (l.isEmpty()) note else ""
        if (first) place.remove(loc)?.let { grid.setSelection(it) }
        arrive()
        showCount(); act.sync()
    }
    private fun showCount() { counter?.text = if (loc.startsWith("size:")) Fmt.size(Sizes.dirs[path]?.bytes ?: 0) + ", largest first" else if (loc == "dup:") Fmt.count(items.size, "copy").replace("copys", "copies") else Fmt.count(items.size) + if (items.size >= MAX && !isFolder) " (newest)" else "" }

    /** The analyzer only refreshes while you're looking at it, because it may need a new scan. */
    override fun reload() { if (isFolder || visibility == VISIBLE) load() }

    fun load() {
        val t = ++token
        val here = loc
        val hid = Prefs.hidden
        fun post(l: List<Entry>, note: String = "This folder is empty") = main.post { if (t == token) show(l, note) }
        when {
            isFolder -> {
                val key = "$here|$hid"
                val old = items.ifEmpty { cache.get(key) ?: emptyList() }
                if (items.isEmpty() && old.isNotEmpty()) show(old)
                val s = Prefs.sort(here)
                io.execute {
                    try {
                        val time = File(here).lastModified()
                        val l = Lister.names(here, hid)
                        if (old.isNotEmpty()) { val m = old.associateBy { it.name }; l.forEach { e -> m[e.name]?.let { o -> if (!e.known) { e.size = o.size; e.time = o.time } } } }
                        val quick = s.key == SortKey.NAME || s.key == SortKey.TYPE
                        if (quick) { Lister.sort(l, s); if (old.isEmpty()) post(l) }
                        val dirs = l.count { it.isDir }
                        Lister.statAll(l) { t != token }
                        if (t != token) return@execute
                        names(l)
                        if (s.key == SortKey.SIZE) {
                            // Android gives folders no size, so add them up. The list shows first and reorders when it's ready.
                            val todo = l.filter { it.isDir }
                            todo.forEach { it.size = Sizes.quick[it.path] ?: -1 }
                            if (todo.any { it.size < 0 }) {
                                if (old.isEmpty()) { val first = ArrayList(l); Lister.sort(first, s); post(first); main.post { if (t == token) counter?.text = "Adding up folder sizes…" } }
                                for (e in todo) if (e.size < 0) { val n = Sizes.of(e.file) { t != token }; if (t != token) return@execute; e.size = n; Sizes.quick[e.path] = n }
                            }
                        }
                        val done = if (quick && dirs == l.count { it.isDir }) l else ArrayList(l).also { Lister.sort(it, s) }
                        cache.put(key, done)
                        main.post { if (t == token) { stamp = time; show(done) } }
                    } catch (e: Exception) {
                        val android = here.contains("/Android/data") || here.contains("/Android/obb")
                        post(emptyList(), if (android) "Android doesn't let apps open this folder" else e.message ?: "This folder can't be opened")
                    }
                }
            }
            loc.startsWith("size:") -> {
                if (Sizes.root == null || !(path + "/").startsWith(Sizes.root + "/")) {
                    empty.text = ""
                    act.scan(Vols.of(path)?.first ?: path) { if (Sizes.root != null) load() else if (!back()) go(path, false) }
                    return
                }
                io.execute {
                    val l = try { Lister.names(path, true) } catch (e: Exception) { ArrayList() }
                    Lister.statAll(l) { false }; names(l)
                    l.forEach { e -> if (e.isDir) Sizes.dirs[e.path].let { d -> e.size = d?.bytes ?: 0; e.note = Fmt.count(d?.files ?: 0, "file") } else e.note = e.ext.uppercase().ifEmpty { "File" } }
                    l.sortByDescending { it.size }
                    val top = maxOf(1L, l.firstOrNull()?.size ?: 1L)
                    l.forEach { it.share = it.size.toFloat() / top }
                    post(l)
                }
            }
            loc == "big:" -> {
                val l = Sizes.biggest.filter { Ops.exists(it.file) }
                val top = maxOf(1L, l.firstOrNull()?.size ?: 1L)
                l.forEach { it.share = it.size.toFloat() / top; it.note = it.ext.uppercase().ifEmpty { "File" } }
                show(l, "Nothing here")
            }
            loc == "dup:" -> {
                if (!Dups.ready) { act.scanDups { if (Dups.ready) { load(); extras() } else if (!back()) act.home() }; return }
                io.execute {
                    val g = Dups.groups.map { x -> x.filter { Ops.exists(it.file) } }.filter { it.size > 1 }
                    g.forEach { x -> x.forEachIndexed { i, e -> e.note = "Copy ${i + 1} of ${x.size}  ·  ${Fmt.size(e.size)}  ·  ${where(e.dir)}" } }
                    post(g.flatten(), "No duplicates found")
                }
            }
            isBin -> io.execute {
                val now = System.currentTimeMillis()
                val l = Bin.list(Vols.roots()).map { i ->
                    Entry(i.content.parent!!, i.content.name, i.content.isDirectory).apply { stat(); tag = i; note = "${where(File(i.from).parent ?: "")}  ·  ${Bin.daysLeft(i, Prefs.binDays, now)} days left" }
                }
                post(l, "The recycle bin is empty")
            }
            loc.startsWith("search:") -> search(t)
            else -> {
                if (items.isEmpty()) empty.text = "Loading…"
                io.execute {
                    val l = if (here == "recent:") Media.recent(act, 500).onEach { it.note = where(it.dir) + "  ·  " + Fmt.ago(it.time, System.currentTimeMillis()) }
                    else Media.category(act, here.substringAfter(':'), MAX) { t != token }
                    post(l, "Nothing found")
                }
            }
        }
    }
    private fun where(d: String): String { val v = Vols.of(d) ?: return d; return (name(v.first) + d.removePrefix(v.first)).replace("/", " / ") }

    /** Ticks every copy except the oldest one in each group. */
    fun extras() { main.postDelayed({ if (loc == "dup:") choose(Dups.groups.flatMap { it.drop(1) }.filter { e -> items.any { it === e } }) }, 400) }

    /** Shows the real names of locked items while the vault is open. */
    private fun names(l: List<Entry>) {
        if (!Vault.unlocked) return
        l.forEach { e -> try { if (!e.isDir && e.name.endsWith(Vault.EXT)) e.label = Vault.nameOf(e.file) else if (e.isDir && e.hidden) e.label = Vault.folderName(e.file) } catch (_: Exception) {} }
    }

    private fun search(t: Int) {
        val q = query
        if (q.isEmpty()) { show(emptyList(), "Type part of a file or folder name"); return }
        val roots = if (everywhere) Vols.all.map { it.first } else listOf(path)
        val hid = Prefs.hidden
        if (items.isEmpty()) empty.text = "Searching…"
        io.execute {
            val seen = HashSet<String>()
            val out = ArrayList<Entry>()
            fun add(e: Entry) { if (seen.add(e.path)) { if (!e.known || !Kinds.looksLikeFile(e.name)) e.stat(); e.note = where(e.dir); out += e } }
            val like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            // First the phone's own index, which answers at once. Then look through the folders for anything it missed.
            Media.find(act, "_data LIKE ? ESCAPE '\\'", arrayOf(like), 5000) { t != token }
                .filter { e -> e.name.contains(q, true) && roots.any { e.path.startsWith("$it/") } }.take(1000).forEach { if (t == token && File(it.path).exists()) add(it) }
            fun push(end: Boolean) { val l = ArrayList(out); Lister.sort(l, Sort()); main.post { if (t == token) show(l, if (end) "Nothing found" else "Searching…") } }
            push(false)
            var last = System.currentTimeMillis()
            val todo = ArrayDeque(roots)
            while (todo.isNotEmpty() && t == token && out.size < 2000) {
                val d = todo.removeFirst()
                val names = File(d).list() ?: continue
                for (n in names) {
                    if (n == Lister.BIN_DIR || !hid && n.startsWith(".")) continue
                    val e = Entry(d, n, false)
                    val hit = n.contains(q, true)
                    if (hit) add(e)
                    if (!Kinds.looksLikeFile(n)) { if (!e.known) e.stat(); if (e.isDir) todo.addLast(e.path) }
                }
                if (System.currentTimeMillis() - last > 400) { last = System.currentTimeMillis(); push(false) }
            }
            if (t == token) push(true)
        }
    }

    // ---- noticing changes made by other apps

    override fun shown() { if (isFolder && stamp != 0L) { val here = loc; io.execute { if (File(here).lastModified() != stamp) main.post { if (loc == here) load() } } } else if (!isFolder && !loc.startsWith("search:") && items.isNotEmpty() && !choosing) load(); watch() }
    override fun hidden() = unwatch()
    private val later = Runnable { if (isFolder) load() }
    private fun unwatch() { watch?.stopWatching(); watch = null; main.removeCallbacks(later) }
    private fun watch() {
        if (!isFolder || watch != null) return
        val what = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE
        @Suppress("DEPRECATION")
        watch = object : FileObserver(loc, what) {
            override fun onEvent(event: Int, p: String?) { if (p?.startsWith(Ops.TMP) != true) { main.removeCallbacks(later); main.postDelayed(later, 500) } }
        }.apply { startWatching() }
    }
}

/** Swipe left or right between windows. */
@SuppressLint("ClickableViewAccessibility")
class Pager(c: Context) : FrameLayout(c) {
    var at = 0; private set
    var onPage: ((Int) -> Unit)? = null
    private var dx0 = 0f; private var dy0 = 0f; private var moving = false
    private val slop = ViewConfiguration.get(c).scaledPagingTouchSlop
    private var vel: VelocityTracker? = null

    fun show(i: Int, smooth: Boolean) {
        val from = at; at = i.coerceIn(0, childCount - 1)
        val time = Motion.ms(220)
        val a = getChildAt(from); val b = getChildAt(at)
        for (k in 0 until childCount) getChildAt(k).let { v -> v.animate().cancel(); if (v !== a && v !== b) v.visibility = INVISIBLE }
        b.visibility = VISIBLE
        if (!smooth || time == 0L || a === b || width == 0) { b.translationX = 0f; if (a !== b) a?.let { it.translationX = 0f; it.visibility = INVISIBLE } }
        else {
            val dir = if (at > from) 1 else -1
            if (b.translationX * dir <= 0f || abs(b.translationX) > width) b.translationX = (dir * width).toFloat()
            b.animate().translationX(0f).setDuration(time).setInterpolator(Motion.curve).withEndAction(null).start()
            a.animate().translationX((-dir * width).toFloat()).setDuration(time).setInterpolator(Motion.curve).withEndAction { if (getChildAt(at) !== a) a.visibility = INVISIBLE }.start()
        }
        onPage?.invoke(at)
    }
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dx0 = e.x; dy0 = e.y; moving = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - dx0; val dy = e.y - dy0
                if (e.pointerCount == 1 && abs(dx) > slop && abs(dx) > 1.7f * abs(dy) && getChildAt(at + if (dx < 0) 1 else -1) != null) { moving = true; dx0 = e.x; vel = VelocityTracker.obtain(); return true }
            }
        }
        return moving
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!moving) return super.onTouchEvent(e)
        vel?.addMovement(e)
        val dx = e.x - dx0
        val me = getChildAt(at)
        val next = getChildAt(at + if (dx < 0) 1 else -1)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                for (k in 0 until childCount) getChildAt(k).let { if (it !== me && it !== next) it.visibility = INVISIBLE }
                me.translationX = if (next == null) dx / 4 else dx
                next?.let { it.visibility = VISIBLE; it.translationX = dx + if (dx < 0) width else -width }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                moving = false
                vel?.computeCurrentVelocity(1000); val v = vel?.xVelocity ?: 0f; vel?.recycle(); vel = null
                val far = abs(dx) > width * .35f || abs(v) > context.dp(500) && v * dx > 0
                if (next != null && far && e.actionMasked == MotionEvent.ACTION_UP) show(at + if (dx < 0) 1 else -1, true)
                else {
                    me.animate().translationX(0f).setDuration(Motion.ms(150)).start()
                    next?.animate()?.translationX((if (dx < 0) width else -width).toFloat())?.setDuration(Motion.ms(150))?.withEndAction { if (getChildAt(at) !== next) next.visibility = INVISIBLE }?.start()
                }
            }
        }
        return true
    }
}

@SuppressLint("ViewConstructor")
class HomePane(act: MainActivity) : Pane(act) {
    companion object { val PANELS = listOf("storage" to "Internal storage", "categories" to "Categories", "tools" to "Tools", "bookmarks" to "Bookmarks", "recent" to "Recent files") }
    override val title = "Home"
    private val col = act.column().apply { setPadding(act.dp(16), act.dp(14), act.dp(16), act.dp(20)) }
    private val recent = act.column()
    private var last: List<Entry> = emptyList()

    init {
        orientation = VERTICAL; setBackgroundColor(C.home)
        put(ScrollView(act).apply { isVerticalScrollBarEnabled = false; addView(col) }, FILL, FILL)
        reload()
    }
    override fun shown() = reload()

    override fun reload() {
        col.removeAllViews()
        if (Prefs.panel("storage")) Vols.all.forEach { storage(it) }
        if (Prefs.panel("categories")) strip(listOf(
            Triple(R.drawable.ic_image, "Images") { act.open("cat:Images") }, Triple(R.drawable.ic_video, "Videos") { act.open("cat:Videos") },
            Triple(R.drawable.ic_doc, "Docs") { act.open("cat:Docs") }, Triple(R.drawable.ic_music, "Music") { act.open("cat:Music") },
            Triple(R.drawable.ic_apk, "APKs") { act.open("cat:APKs") }, Triple(R.drawable.ic_download, "Downloads") { act.open("${Vols.main}/Download") }))
        if (Prefs.panel("tools")) strip(listOf(
            Triple(R.drawable.ic_chart, "Analyzer") { act.open("size:${Vols.main}") }, Triple(R.drawable.ic_copy, "Duplicates") { act.open("dup:") },
            Triple(R.drawable.ic_image, "Converter") { act.converter(null) }, Triple(R.drawable.ic_trash, "Recycle bin") { act.open("bin:") }))
        if (Prefs.panel("bookmarks")) marks()
        if (Prefs.panel("recent")) {
            val h = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
            h.put(act.label("Recent files", 16, true), 0, WRAP, 1f)
            h.put(act.label("See all", 14, true, C.accent).apply { gravity = Gravity.CENTER; setPadding(act.dp(14), 0, act.dp(4), 0); setOnClickListener { act.open("recent:") } }, WRAP, 44)
            col.put(h); (recent.parent as? ViewGroup)?.removeView(recent); col.put(recent)
            tiles(last)
            io.execute { val l = Media.recent(act, 6); main.post { if (l.map { it.path + it.time } != last.map { it.path + it.time }) { last = l; tiles(l) } } }
        }
        if (PANELS.none { Prefs.panel(it.first) }) col.put(act.label("All panels are hidden.\nTap the three dots to show them again.", 15, false, C.sub).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.3f) }, t = 120)
    }

    private fun storage(v: Pair<String, String>) {
        val f = File(v.first); val total = f.totalSpace; val free = f.usableSpace; val part = if (total > 0) (total - free).toFloat() / total else 0f
        val full = part > .9f
        val c = act.column().apply { background = act.press(act.round(C.card, 18), 18); setPadding(act.dp(18), act.dp(15), act.dp(18), act.dp(15)); setOnClickListener { act.open(v.first) } }
        val top = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        top.put(act.tile(if (v.first == Vols.main) R.drawable.ic_phone else R.drawable.ic_sd, 40), 40, 40, r = 12); top.put(act.label(v.second, 16, true), 0, WRAP, 1f); top.put(android.widget.ImageView(act).apply { setImageDrawable(act.icon(R.drawable.ic_right, C.sub)) }, 20, 20)
        c.put(top); c.put(act.label("${Fmt.size(free)} free", 27, true), t = 6)
        c.put(BarView(act, if (full) C.warn else C.accent).apply { this.part = part }, h = 12, t = 11)
        val b = LinearLayout(act)
        b.put(act.label("${Fmt.size(total - free)} used of ${Fmt.size(total)}", 13, false, C.sub), 0, WRAP, 1f)
        b.put(act.label("${(part * 100).toInt()}% full", 13, true, if (full) C.warn else C.accent), WRAP)
        c.put(b, t = 9); col.put(c, b = 14)
    }

    private fun strip(l: List<Triple<Int, String, () -> Unit>>) {
        val r = LinearLayout(act).apply { background = act.round(C.card, 18); setPadding(act.dp(4), act.dp(4), act.dp(4), act.dp(4)) }
        l.forEach { (res, s, go) ->
            val i = act.column().apply { gravity = Gravity.CENTER; background = act.press(null, 14); setOnClickListener { go() } }
            i.put(act.tile(res, if (l.size > 4) 38 else 44), if (l.size > 4) 38 else 44, if (l.size > 4) 38 else 44)
            i.put(act.label(s, 11.5f).apply { isSingleLine = true }, WRAP, t = 5)
            r.put(i, 0, 82, 1f)
        }
        col.put(r, b = 14)
    }

    private fun marks() {
        col.put(act.label("Bookmarks", 16, true), b = 8, t = 2)
        val r = LinearLayout(act)
        Prefs.marks.forEach { m ->
            val c = LinearLayout(act).apply {
                gravity = Gravity.CENTER_VERTICAL; background = act.press(act.round(C.card)); setPadding(act.dp(14), 0, act.dp(14), 0)
                setOnClickListener { act.open(m) }
                setOnLongClickListener { act.menu(File(m).name, listOf(Triple(R.drawable.ic_trash, "Remove bookmark") { Prefs.marks = Prefs.marks - m; reload() })); true }
            }
            c.put(FolderIcon(act), 30, 25, r = 8)
            c.put(act.label(File(m).name, 14), WRAP); r.put(c, WRAP, 48, r = 8)
        }
        r.put(act.iconButton(R.drawable.ic_plus, "Add bookmark", C.sub) { act.toast("Hold a folder, then choose More > Add to bookmarks") }.apply { background = act.press(act.round(Color.TRANSPARENT, 14, C.line)) }, 48, 48)
        col.put(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(r) }, b = 8)
    }

    private fun tiles(l: List<Entry>) {
        recent.removeAllViews()
        if (l.isEmpty()) { recent.put(act.label("New files will show here", 14, false, C.sub)); return }
        l.chunked(3).forEach { part ->
            val r = LinearLayout(act)
            for (i in 0 until 3) {
                val e = part.getOrNull(i)
                val c = act.column()
                if (e != null) {
                    c.put(Tile(act, e), h = 92)
                    c.put(act.label(File(e.dir).name, 13).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }, t = 6)
                    c.put(act.label(Fmt.ago(e.time, System.currentTimeMillis()), 12, false, C.sub), t = 3)
                    c.setOnClickListener { Media.open(act, e.file, false) }
                    c.contentDescription = e.name
                }
                r.put(c, 0, WRAP, 1f, l = if (i == 0) 0 else 10)
            }
            recent.put(r, b = 14)
        }
    }

    private class Tile(c: Context, val e: Entry) : View(c) {
        private val art = IconPainter(c); private var b: Bitmap? = Thumbs.cached(e); private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF()
        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (b == null && Thumbs.wants(e)) Thumbs.load(e, { isAttachedToWindow }) { b = it; invalidate() } }
        override fun onDraw(cv: Canvas) {
            val w = width.toFloat(); val h = height.toFloat(); val k = context.dp(14).toFloat()
            if (b == null || Kinds.of(false, e.name) == FileKind.APK) { p.color = C.soft; r.set(0f, 0f, w, h); cv.drawRoundRect(r, k, k, p); val m = context.dp(18).toFloat(); art.draw(cv, e, b, m, m, w - 2 * m, h - 2 * m, k / 2) }
            else art.draw(cv, e, b, 0f, 0f, w, h, k)
        }
    }
}
