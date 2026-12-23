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
import kotlin.math.cos
import kotlin.math.sin

val main = Handler(Looper.getMainLooper())

/** Every colour in the app comes from here, so themes can change them in one place. */
object C {
    var dark = false; var accent = 0; var onAccent = 0; var bg = 0; var card = 0; var text = 0; var sub = 0
    var line = 0; var soft = 0; var sel = 0; var folder = 0; var glyph = 0; var warn = 0
    fun init(c: Context) {
        dark = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        fun p(l: String, d: String) = Color.parseColor(if (dark) d else l)
        accent = p("#0B6B58", "#5FD3B6"); onAccent = p("#FFFFFF", "#00382C")
        bg = p("#F3F6F5", "#0F1513"); card = p("#FFFFFF", "#1A2320"); text = p("#14211E", "#E6EFEC"); sub = p("#566661", "#A3B3AE")
        line = p("#DFE7E4", "#2C3834"); soft = p("#E9EFED", "#26312D"); sel = p("#DCEFE9", "#1F4238")
        folder = p("#8CC8B8", "#4F9C8A"); glyph = p("#0A4A3D", "#06281F"); warn = p("#C2510C", "#FF9A57")
    }
    const val RED = 0xFFB3261E.toInt()
}

/** Saved choices. */
object Prefs {
    lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("ez", 0) }
    var hidden: Boolean get() = sp.getBoolean("hidden", false); set(v) = sp.edit().putBoolean("hidden", v).apply()
    var list: Boolean get() = sp.getBoolean("list", false); set(v) = sp.edit().putBoolean("list", v).apply()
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
    var tabs: List<String> get() = lines("tabs", Vols.main); set(v) = sp.edit().putString("tabs", v.joinToString("\n")).apply()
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
        if (bottom) { setGravity(Gravity.BOTTOM); setWindowAnimations(android.R.style.Animation_InputMethod) }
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
        put(menuRow(res, s) { d.dismiss(); act() }, h = 50)
    }
}
fun Context.menuRow(res: Int, s: String, end: String = "", act: () -> Unit) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL; background = press(null, 10); setPadding(dp(4), 0, dp(4), 0); setOnClickListener { act() }
    put(ImageView(context).apply { setImageDrawable(icon(res, C.accent)) }, 24, 24, r = 16)
    put(label(s, 16), 0, WRAP, 1f)
    if (end.isNotEmpty()) put(label(end, 14, true, C.warn), WRAP)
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
