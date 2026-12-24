package com.eazaz.ezexplorer

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

val main = Handler(Looper.getMainLooper())

/** Every colour in the app comes from here, so themes can change them in one place. */
object C {
    /** bar = top bar and page, card = panels and pop-ups. */
    var dark = false; var accent = 0; var onAccent = 0; var bar = 0; var card = 0; var text = 0; var sub = 0
    var line = 0; var soft = 0; var sel = 0; var folder = 0; var folderBack = 0; var glyph = 0; var warn = 0
    /** Your background picture, already softened so names stay readable. */
    var photo: android.graphics.Bitmap? = null
    fun mix(a: Int, b: Int, t: Float): Int {
        fun m(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.rgb(m(Color.red(a), Color.red(b)), m(Color.green(a), Color.green(b)), m(Color.blue(a), Color.blue(b)))
    }
    private fun contrast(a: Int, b: Int): Float { val x = Color.luminance(a) + .05f; val y = Color.luminance(b) + .05f; return if (x > y) x / y else y / x }
    /** Makes any colour strong enough to read on the current background. */
    fun readable(c: Int, on: Int, dark: Boolean): Int { var x = c; var n = 0; while (contrast(x, on) < 4.8f && n++ < 20) x = mix(x, if (dark) Color.WHITE else Color.BLACK, .1f); return x }
    fun init(c: Context) {
        dark = when (Prefs.theme) { 1 -> false; 2 -> true; else -> c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
        val p = if (Prefs.tint != 0) paletteFrom(Prefs.tint, dark) else paletteOf(Prefs.palette, dark)
        bar = p.bar.toInt(); card = p.card.toInt(); text = p.text.toInt(); sub = p.sub.toInt(); line = p.line.toInt()
        accent = readable(p.accent.toInt(), card, dark); folder = p.folder.toInt(); folderBack = p.back.toInt(); glyph = p.glyph.toInt()
        onAccent = if (contrast(accent, Color.WHITE) >= 4.5f) Color.WHITE else mix(accent, Color.BLACK, .82f)
        soft = mix(card, text, if (dark) .09f else .07f); sel = mix(card, accent, if (dark) .26f else .15f)
        warn = if (dark) 0xFFFF8A65.toInt() else 0xFFB93A12.toInt()
        photo = if (Prefs.photo) Look.load(c) else null
    }
    val pane get() = if (photo != null) Color.TRANSPARENT else bar
    val home get() = if (photo != null) Color.TRANSPARENT else bar
    const val RED = 0xFFB3261E.toInt()
}

/** The background picture and the colours found in it. */
object Look {
    private fun file(c: Context) = File(c.filesDir, "background.jpg")
    fun set(c: Context, u: android.net.Uri): Boolean = try {
        val m = c.resources.displayMetrics; val big = maxOf(m.widthPixels, m.heightPixels)
        val b = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(c.contentResolver, u)) { d, i, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val k = big.toFloat() / minOf(i.size.width, i.size.height).coerceAtLeast(1)
            if (k < 1) d.setTargetSize((i.size.width * k).toInt().coerceAtLeast(1), (i.size.height * k).toInt().coerceAtLeast(1))
        }
        file(c).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
        Prefs.colours = colours(b); true
    } catch (e: Exception) { false }
    fun clear(c: Context) { file(c).delete() }
    fun load(c: Context): android.graphics.Bitmap? = try { android.graphics.BitmapFactory.decodeFile(file(c).path) } catch (e: Throwable) { null }

    /** The three strongest different colours. Greys, near-black and near-white don't count. */
    private fun colours(src: android.graphics.Bitmap): List<Int> {
        val b = android.graphics.Bitmap.createScaledBitmap(src, 64, 64, true)
        val score = FloatArray(24); val r = FloatArray(24); val g = FloatArray(24); val bl = FloatArray(24); val hsv = FloatArray(3)
        for (y in 0 until 64) for (x in 0 until 64) {
            val c = b.getPixel(x, y); Color.colorToHSV(c, hsv)
            if (hsv[1] < .15f || hsv[2] < .15f) continue
            val i = (hsv[0] / 15).toInt().coerceIn(0, 23); val w = hsv[1] * hsv[2]
            score[i] += w; r[i] += Color.red(c) * w; g[i] += Color.green(c) * w; bl[i] += Color.blue(c) * w
        }
        val out = ArrayList<Int>()
        val near = HashSet<Int>()
        for (i in score.indices.sortedByDescending { score[it] }) {
            if (score[i] < 8f || out.size == 3) break
            if (i in near) continue
            out += Color.rgb((r[i] / score[i]).toInt(), (g[i] / score[i]).toInt(), (bl[i] / score[i]).toInt())
            near += listOf(i, (i + 1) % 24, (i + 23) % 24)
        }
        return out
    }

    class Back(private val b: android.graphics.Bitmap) : Drawable() {
        private val p = Paint(Paint.FILTER_BITMAP_FLAG)
        private val m = android.graphics.Matrix()
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
            val k = maxOf(w / b.width, h / b.height)
            m.setScale(k, k); m.postTranslate((w - b.width * k) / 2, (h - b.height * k) / 2)
            c.drawBitmap(b, m, p); c.drawColor((if (C.dark) 0xC4000000.toInt() else 0xBF000000.toInt()) or (C.bar and 0xFFFFFF))
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }
}

/** Saved choices. */
object Prefs {
    lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("ez", 0) }
    var hidden: Boolean get() = sp.getBoolean("hidden", false); set(v) = sp.edit().putBoolean("hidden", v).apply()
    var list: Boolean get() = sp.getBoolean("list", false); set(v) = sp.edit().putBoolean("list", v).apply()
    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    /** 0 means automatic. */
    var cols: Int get() = int("cols", 0); set(v) = put("cols", v)
    var rows: Int get() = int("rows", 0); set(v) = put("rows", v)
    var listRows: Int get() = int("listRows", 0); set(v) = put("listRows", v)
    var theme: Int get() = int("theme", 0); set(v) = put("theme", v)
    /** 0 Ember, 1 Midnight, 2 Graphite. A tint (your own colour) goes before it; 0 means none. */
    var palette: Int get() = int("palette", 0); set(v) = put("palette", v)
    var tint: Int get() = int("tint", 0); set(v) = put("tint", v)
    /** 0 off, 1 fast, 2 smooth */
    var motion: Int get() = int("motion", 1); set(v) = put("motion", v)
    var binDays: Int get() = int("binDays", 30); set(v) = put("binDays", v)
    var photo: Boolean get() = sp.getBoolean("photo", false); set(v) = sp.edit().putBoolean("photo", v).apply()
    var scramble: Boolean get() = sp.getBoolean("scramble", false); set(v) = sp.edit().putBoolean("scramble", v).apply()
    var colours: List<Int> get() = lines("colours", "").map { it.toInt() }; set(v) = sp.edit().putString("colours", v.joinToString("\n")).apply()
    var vault: String? get() = sp.getString("vault", null); set(v) = sp.edit().putString("vault", v).apply()
    var finger: String? get() = sp.getString("finger", null); set(v) = sp.edit().putString("finger", v).apply()
    fun panel(k: String) = sp.getBoolean("panel_$k", true)
    fun panel(k: String, v: Boolean) = sp.edit().putBoolean("panel_$k", v).apply()
    fun sort(loc: String): Sort = Sort.load(sp.getString("sort:$loc", null)) ?: Sort.load(sp.getString("sort", null)) ?: Sort()
    fun sort(loc: String, s: Sort, everywhere: Boolean) {
        val e = sp.edit()
        if (everywhere) { sp.all.keys.filter { it.startsWith("sort:") }.forEach { e.remove(it) }; e.putString("sort", s.save()) }
        else e.putString("sort:$loc", s.save())
        e.apply()
    }
    private fun lines(k: String, d: String) = sp.getString(k, d)!!.split("\n").filter { it.isNotEmpty() }
    var marks: List<String>
        get() = lines("marks", listOf("DCIM", "Pictures/Screenshots", "DCIM/Screenshots").map { "${Vols.main}/$it" }.filter { File(it).isDirectory }.joinToString("\n"))
        set(v) = sp.edit().putString("marks", v.joinToString("\n")).apply()
}

/** Phone storage plus any SD card or USB drive. */
object Vols {
    val main: String get() = Environment.getExternalStorageDirectory().path
    @Volatile var all: List<Pair<String, String>> = emptyList()
    fun init(c: Context) {
        val out = arrayListOf(main to "Internal storage")
        c.getExternalFilesDirs(null).filterNotNull().forEach {
            val p = it.path.substringBefore("/Android/")
            if (p != main && File(p).isDirectory) out += p to "SD card"
        }
        all = out
    }
    fun of(path: String): Pair<String, String>? = all.filter { path == it.first || path.startsWith(it.first + "/") }.maxByOrNull { it.first.length }
    fun roots() = all.map { File(it.first) }
}

fun Context.dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()
fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

fun Context.icon(res: Int, color: Int): Drawable = getDrawable(res)!!.mutate().apply { setTint(color) }
fun Context.round(color: Int, r: Number = 14, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
    setColor(color); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(1.5f), stroke)
}
fun Context.press(bg: Drawable?, r: Number = 14): Drawable =
    RippleDrawable(ColorStateList.valueOf(if (C.dark) 0x33FFFFFF else 0x22000000), bg, round(Color.WHITE, r))

fun Context.label(s: CharSequence, size: Number = 15, bold: Boolean = false, color: Int = C.text) = TextView(this).apply {
    text = s; textSize = size.toFloat(); setTextColor(color); includeFontPadding = false
    typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
}
fun Context.iconButton(res: Int, desc: String, color: Int = C.text, onClick: (View) -> Unit) = ImageView(this).apply {
    setImageDrawable(icon(res, color)); scaleType = ImageView.ScaleType.CENTER; contentDescription = desc
    background = press(null, 22); setOnClickListener(onClick)
}
fun Context.button(s: String, bg: Int = C.accent, fg: Int = C.onAccent, onClick: (View) -> Unit) = label(s, 16, true, fg).apply {
    gravity = Gravity.CENTER; background = press(round(bg)); setOnClickListener(onClick); isSingleLine = true
    ellipsize = TextUtils.TruncateAt.END; setPadding(dp(8), 0, dp(8), 0)
}
fun Context.row(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; v.forEach { addView(it) } }
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Sizes and margins are in dp. */
fun <T : View> LinearLayout.put(v: T, w: Int = FILL, h: Int = WRAP, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): T {
    fun s(x: Int) = if (x > 0) context.dp(x) else x
    addView(v, LinearLayout.LayoutParams(s(w), s(h), weight).apply { setMargins(context.dp(l), context.dp(t), context.dp(r), context.dp(b)) })
    return v
}

fun Context.field(value: String, hint: String = "") = EditText(this).apply {
    setText(value); this.hint = hint; textSize = 16f; setTextColor(C.text); setHintTextColor(C.sub); isSingleLine = true
    background = round(C.card, 12, C.sub); setPadding(dp(14), 0, dp(14), 0)
}
fun Context.tick(s: String, on: Boolean = false, change: (Boolean) -> Unit = {}) = CheckBox(this).apply {
    text = s; isChecked = on; textSize = 16f; setTextColor(C.text); buttonTintList = ColorStateList.valueOf(C.accent)
    setPadding(dp(8), 0, 0, 0); minHeight = dp(48); setOnCheckedChangeListener { _, v -> change(v) }
}
fun Context.pill(s: String, on: Boolean, click: (View) -> Unit) = label(s, 14, true).apply {
    gravity = Gravity.CENTER; isSingleLine = true; setOnClickListener(click); setPadding(dp(12), 0, dp(12), 0); lit(on)
}
fun TextView.lit(on: Boolean) {
    background = context.press(context.round(if (on) C.accent else C.soft, 12), 12); setTextColor(if (on) C.onAccent else C.text); isSelected = on
}

/** One look for all pop-ups. bottom = slides up from the bottom of the screen. */
fun Activity.box(title: String, bottom: Boolean = false, dim: Float = if (bottom) 0.2f else 0.45f, build: LinearLayout.(Dialog) -> Unit): Dialog {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val col = column().apply { setPadding(dp(20), dp(20), dp(20), dp(20)) }
    if (title.isNotEmpty()) col.put(label(title, 20, true), b = 12)
    col.build(d)
    val shape = GradientDrawable().apply {
        setColor(C.card); val r = dp(22).toFloat()
        cornerRadii = if (bottom) floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) else FloatArray(8) { r }
    }
    d.setContentView(ScrollView(this).apply { addView(col); background = shape; clipToOutline = true; isVerticalScrollBarEnabled = false })
    d.window!!.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)); setDimAmount(dim)
        val w = resources.displayMetrics.widthPixels
        setLayout(if (bottom) minOf(w, dp(600)) else minOf(w - dp(40), dp(420)), WRAP)
        if (bottom) setGravity(Gravity.BOTTOM)
        setWindowAnimations(if (bottom) Motion.sheet else Motion.pop)
        setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    if (!isFinishing) d.show()
    return d
}

fun LinearLayout.buttons(vararg b: View) {
    val r = LinearLayout(context)
    b.forEachIndexed { i, v -> r.put(v, 0, 48, 1f, l = if (i == 0) 0 else 10) }
    put(r, t = 14)
}

fun Activity.menu(title: String, items: List<Triple<Int, String, () -> Unit>>) = box(title, true) { d ->
    items.forEach { (res, s, act) ->
        put(menuRow(res, s) { d.dismiss(); act() }, h = 52)
    }
}
fun Context.menuRow(res: Int, s: String, end: String = "", act: () -> Unit) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL; background = press(null, 10); setPadding(dp(4), 0, dp(4), 0); setOnClickListener { act() }
    put(tile(res, 38), 38, 38, r = 14)
    put(label(s, 16), 0, WRAP, 1f)
    if (end.isNotEmpty()) put(label(end, 14, true, C.accent), WRAP)
}

fun Activity.ask(title: String, value: String, ok: String, stemOnly: Boolean = false, done: (String) -> String?) = box(title) { d ->
    val f = put(field(value), h = 50)
    val err = put(label("", 14, false, C.RED), t = 8)
    val go = { val e = done(f.text.toString().trim()); if (e == null) d.dismiss() else err.text = e }
    f.setOnEditorActionListener { _, _, _ -> go(); true }
    buttons(button("Cancel", C.soft, C.text) { d.dismiss() }, button(ok) { go() })
    f.requestFocus()
    val dot = if (stemOnly) value.lastIndexOf('.') else -1
    f.setSelection(0, if (dot > 0) dot else value.length)
    d.window!!.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
}

/** A full screen with a back arrow. leaving() can return false to stay. */
fun Activity.screen(title: String, leaving: () -> Boolean = { true }, build: LinearLayout.(Dialog) -> Unit): Dialog {
    val d = object : Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar) {
        @Deprecated("Deprecated in Java") override fun onBackPressed() { if (leaving()) dismiss() }
    }
    val col = column().apply { setBackgroundColor(C.bar) }
    val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), 0, dp(8), 0) }
    head.put(iconButton(R.drawable.ic_back, "Back") { if (leaving()) d.dismiss() }, 44, 44)
    head.put(label(title, 18, true).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.MIDDLE }, 0, WRAP, 1f, l = 6)
    col.put(head, h = 52); col.put(View(this).apply { setBackgroundColor(C.line) }, h = 1)
    col.build(d)
    d.setContentView(col)
    d.window!!.apply {
        setLayout(FILL, FILL); setBackgroundDrawable(ColorDrawable(C.bar)); statusBarColor = C.bar; navigationBarColor = C.bar; setWindowAnimations(Motion.page)
        @Suppress("DEPRECATION")
        decorView.systemUiVisibility = if (C.dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    if (!isFinishing) d.show()
    return d
}
fun LinearLayout.scroller(build: LinearLayout.() -> Unit) = put(ScrollView(context).apply { addView(context.column().apply { setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(18)); build() }) }, FILL, 0, 1f)
fun LinearLayout.name(s: String) = put(context.label(s, 14, true, C.sub), t = 12, b = 7)
/** A row of choices where one is lit. */
fun LinearLayout.choose(l: List<String>, start: Int, pick: (Int) -> Unit): List<TextView> {
    val r = LinearLayout(context); val v = ArrayList<TextView>()
    l.forEachIndexed { i, s -> v += r.put(context.pill(s, i == start) { v.forEachIndexed { k, w -> w.lit(k == i) }; pick(i) }.apply { setPadding(context.dp(4), 0, context.dp(4), 0) }, 0, 44, 1f, l = if (i == 0) 0 else 8) }
    put(r); return v
}
/** A row of choices where several can be lit. */
fun LinearLayout.several(l: List<String>, on: MutableSet<String>, change: () -> Unit) {
    val r = LinearLayout(context)
    l.forEachIndexed { i, s -> lateinit var v: TextView
        v = context.pill(s, s in on) { if (!on.add(s)) on.remove(s); v.lit(s in on); change() }.apply { setPadding(context.dp(4), 0, context.dp(4), 0) }
        r.put(v, 0, 44, 1f, l = if (i == 0) 0 else 8) }
    put(r)
}
fun EditText.changed(f: (String) -> Unit) = apply { addTextChangedListener(object : android.text.TextWatcher {
    override fun afterTextChanged(s: android.text.Editable) = f(s.toString())
    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
}) }
fun EditText.numbers() = apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
fun EditText.secret() = apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }

/** Small moving picture for the loading box: a file slides across, drops in the bin, or gets looked at. */
class WorkView(c: Context, private val work: Work) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.4f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var t = 0.5f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = if (work == Work.SCAN) 1800 else 1300; repeatCount = ValueAnimator.INFINITE; interpolator = null
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (ValueAnimator.areAnimatorsEnabled()) anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }
    private fun shape(c: Canvas, path: Path, fill: Int, alpha: Int = 255) {
        p.style = Paint.Style.FILL; p.color = fill; p.alpha = alpha; c.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.color = C.accent; p.alpha = alpha; c.drawPath(path, p)
    }
    private fun folder(x: Float, y: Float, w: Float, h: Float) = Path().apply {
        moveTo(x, y); lineTo(x + w * .4f, y); lineTo(x + w * .52f, y + 3); lineTo(x + w, y + 3); lineTo(x + w, y + h); lineTo(x, y + h); close()
    }
    private fun page(x: Float, y: Float) = Path().apply { moveTo(x, y); lineTo(x + 6, y); lineTo(x + 9, y + 3); lineTo(x + 9, y + 12); lineTo(x, y + 12); close() }
    override fun onDraw(c: Canvas) {
        val s = minOf(width, height) / 56f
        c.translate((width - 56 * s) / 2, (height - 56 * s) / 2); c.scale(s, s)
        val fade = (255 * minOf(1f, 4 * t, 4 * (1 - t))).toInt()
        val e = t * t * (3 - 2 * t)
        when (work) {
            Work.COPY, Work.MOVE -> {
                shape(c, folder(2f, 18f, 17f, 19f), C.sel); shape(c, folder(37f, 18f, 17f, 19f), C.sel)
                shape(c, page(9f + 30 * e, 21f), C.folder, fade)
            }
            Work.ZIP -> {
                val q = 1 - .32f * sin(t * Math.PI).toFloat()
                c.save(); c.scale(1f, q, 28f, 28f)
                shape(c, Path().apply { addRect(14f, 10f, 42f, 46f, Path.Direction.CW) }, C.sel)
                for (k in 0..3) c.drawLine(28f, 13f + 8 * k, 28f, 17f + 8 * k, p); c.restore()
            }
            Work.EXTRACT -> {
                shape(c, page(23.5f, 26f - 20 * e), C.folder, fade)
                shape(c, Path().apply { addRect(10f, 28f, 46f, 47f, Path.Direction.CW) }, C.sel)
            }
            Work.LOCK -> {
                val up = if (t < .35f) 5f else maxOf(0f, 5f - 25 * (t - .35f))
                p.style = Paint.Style.STROKE; p.color = C.accent
                c.drawPath(Path().apply { moveTo(20f, 27f - up); lineTo(20f, 20f - up); arcTo(RectF(20f, 12f - up, 36f, 28f - up), 180f, 180f); lineTo(36f, 27f - up) }, p)
                shape(c, Path().apply { addRoundRect(RectF(14f, 26f, 42f, 47f), 3f, 3f, Path.Direction.CW) }, C.sel); c.drawLine(28f, 34f, 28f, 39f, p)
            }
            Work.CONVERT -> {
                c.save(); c.scale(maxOf(.06f, abs(cos(t * Math.PI)).toFloat()), 1f, 28f, 28f)
                shape(c, Path().apply { addRoundRect(RectF(11f, 14f, 45f, 43f), 3f, 3f, Path.Direction.CW) }, if (t > .5f) C.folder else C.sel)
                c.drawPath(Path().apply { moveTo(12f, 37f); lineTo(22f, 27f); lineTo(29f, 34f); lineTo(34f, 30f); lineTo(44f, 38f) }, p); c.restore()
            }
            Work.DELETE -> {
                shape(c, page(23.500f, 4f + 21 * t * t), C.folder, fade)
                shape(c, Path().apply { moveTo(20f, 25f); lineTo(22f, 49f); lineTo(34f, 49f); lineTo(36f, 25f) }, C.sel)
                c.drawLine(16f, 25f, 40f, 25f, p)
            }
            Work.SCAN -> {
                shape(c, folder(9f, 13f, 38f, 31f), C.sel)
                val a = t * 2 * Math.PI
                val x = 27f + 6 * cos(a).toFloat(); val y = 28f + 5 * sin(a).toFloat()
                shape(c, Path().apply { addCircle(x, y, 7f, Path.Direction.CW) }, C.card)
                c.drawLine(x + 5, y + 5, x + 11, y + 11, p)
            }
        }
    }
}

/** Progress bar with a soft moving shine. part < 0 means "still counting". */
class BarView(c: Context, var color: Int = C.accent) : View(c) {
    var part = 0f; set(v) { field = v; invalidate() }
    var live = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        r.set(0f, 0f, w, h); p.color = C.line; c.drawRoundRect(r, h / 2, h / 2, p)
        val t = (System.currentTimeMillis() % 1400) / 1400f
        p.color = color
        if (part < 0) { val x = (w * 1.3f) * t - w * .3f; r.set(maxOf(0f, x), 0f, minOf(w, x + w * .3f), h) }
        else r.set(0f, 0f, maxOf(if (part > 0) h else 0f, w * part), h)
        c.drawRoundRect(r, h / 2, h / 2, p)
        if (live && part > 0) {
            c.save(); c.clipRect(r); p.color = 0x55FFFFFF
            val x = (r.width() + h * 8) * t - h * 8; c.drawRect(x, 0f, x + h * 6, h, p); c.restore()
        }
        if (live && ValueAnimator.areAnimatorsEnabled()) postInvalidateOnAnimation()
    }
}
