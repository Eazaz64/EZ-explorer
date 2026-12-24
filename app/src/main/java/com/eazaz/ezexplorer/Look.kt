package com.eazaz.ezexplorer

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import android.widget.Switch

/** The three ready-made colour sets. Your own colour or picture can replace them in Settings. */
class Palette(val name: String, val bar: Long, val card: Long, val text: Long, val sub: Long, val line: Long, val accent: Long, val folder: Long, val back: Long, val glyph: Long)
val palettes = listOf("Ember", "Midnight", "Graphite")
private val darkSets = listOf(
    Palette("Ember", 0xFF1C1613, 0xFF272019, 0xFFF8EFE7, 0xFFC4B3A5, 0xFF3A2F27, 0xFFFFB066, 0xFFFFB957, 0xFFD9822F, 0xFF7A3F0A),
    Palette("Midnight", 0xFF12151F, 0xFF1C2130, 0xFFEDF0FA, 0xFFA9B1C8, 0xFF2B3246, 0xFF8FB0FF, 0xFF7FA6FF, 0xFF4C73D9, 0xFF183273),
    Palette("Graphite", 0xFF161718, 0xFF222426, 0xFFF2F3F3, 0xFFB0B5B8, 0xFF33363A, 0xFF4FDDB8, 0xFFFFD25E, 0xFFDFA327, 0xFF6B4700))
private val lightSets = listOf(
    Palette("Ember", 0xFFFFFAF5, 0xFFFFFFFF, 0xFF2A1D14, 0xFF71594A, 0xFFF0E2D6, 0xFFA8500C, 0xFFFFC36B, 0xFFE8953C, 0xFF8A4A0E),
    Palette("Midnight", 0xFFF6F8FF, 0xFFFFFFFF, 0xFF141A2B, 0xFF56607A, 0xFFE0E6F5, 0xFF2F5BD0, 0xFF93B3FF, 0xFF5F85E8, 0xFF1C3A85),
    Palette("Graphite", 0xFFF6F7F7, 0xFFFFFFFF, 0xFF1A1C1D, 0xFF5A6063, 0xFFE3E6E7, 0xFF0B7A62, 0xFFFFD25E, 0xFFE3A72C, 0xFF7A5200))

/** Builds a full set around one colour, so panels never clash with it. */
fun paletteFrom(tint: Int, dark: Boolean): Palette {
    fun m(a: Long, t: Float) = C.mix(a.toInt(), tint, t).toLong() and 0xFFFFFFFFL
    return if (dark) Palette("", m(0xFF141414, .06f), m(0xFF1F1F1F, .09f), m(0xFFF6F6F6, .04f), m(0xFFB4B4B4, .12f), m(0xFF303030, .14f), tint.toLong(), C.mix(tint, Color.WHITE, .22f).toLong(), C.mix(tint, Color.BLACK, .22f).toLong(), C.mix(tint, Color.BLACK, .68f).toLong())
    else Palette("", m(0xFFFCFCFC, .04f), 0xFFFFFFFF, m(0xFF1C1C1C, .08f), m(0xFF5C5C5C, .12f), m(0xFFE6E6E6, .12f), tint.toLong(), C.mix(tint, Color.WHITE, .5f).toLong(), C.mix(tint, Color.WHITE, .18f).toLong(), C.mix(tint, Color.BLACK, .4f).toLong())
}
fun paletteOf(i: Int, dark: Boolean) = (if (dark) darkSets else lightSets)[i.coerceIn(0, 2)]

/** Each tool keeps its own colour everywhere in the app. */
object Hue {
    fun of(res: Int): Int = when (res) {
        R.drawable.ic_phone, R.drawable.ic_sd, R.drawable.ic_doc, R.drawable.ic_open, R.drawable.ic_code -> 0xFF5B9DFF
        R.drawable.ic_clock, R.drawable.ic_video, R.drawable.ic_rename, R.drawable.ic_sort -> 0xFFA98BFF
        R.drawable.ic_trash -> 0xFFFF7A70
        R.drawable.ic_chart, R.drawable.ic_folder, R.drawable.ic_newfolder, R.drawable.ic_star, R.drawable.ic_zip -> 0xFFFFB13D
        R.drawable.ic_copy, R.drawable.ic_lock, R.drawable.ic_check, R.drawable.ic_download, R.drawable.ic_restore -> 0xFF2FCBB0
        R.drawable.ic_image, R.drawable.ic_music, R.drawable.ic_mail -> 0xFFF57BB4
        R.drawable.ic_share, R.drawable.ic_apk -> 0xFF6FCF7C
        R.drawable.ic_info, R.drawable.ic_list, R.drawable.ic_grid, R.drawable.ic_plus -> 0xFF5CC8F2
        else -> 0xFF9AA7B8
    }.toInt()
}

/** A rounded tile with a coloured icon. size is in dp. */
fun Context.tile(res: Int, size: Int) = ImageView(this).apply {
    val h = Hue.of(res); val pad = (dp(size) * .22f).toInt()
    setImageDrawable(icon(res, if (C.dark) h else C.mix(h, Color.BLACK, .32f))); setPadding(pad, pad, pad, pad); scaleType = ImageView.ScaleType.FIT_CENTER
    background = round(C.mix(C.card, h, if (C.dark) .2f else .18f), size * .32f)
}
fun Context.toggle() = Switch(this).apply {
    val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
    thumbTintList = ColorStateList(states, intArrayOf(C.accent, C.sub)); trackTintList = ColorStateList(states, intArrayOf(C.mix(C.card, C.accent, .55f), C.line))
}

/** How long things move. Off also follows "Remove animations" in the phone's own settings. */
object Motion {
    val curve = PathInterpolator(.2f, 0f, 0f, 1f)
    val on get() = Prefs.motion > 0 && ValueAnimator.areAnimatorsEnabled()
    fun ms(n: Int): Long = if (!on) 0 else if (Prefs.motion == 2) (n * 1.6f).toLong() else n.toLong()
    private fun style(fast: Int, slow: Int) = if (!on) 0 else if (Prefs.motion == 2) slow else fast
    val pop get() = style(R.style.Motion_Pop, R.style.Motion_PopSlow)
    val sheet get() = style(R.style.Motion_Sheet, R.style.Motion_SheetSlow)
    val page get() = style(R.style.Motion_Page, R.style.Motion_PageSlow)
}

/** The filled shape behind the open tab. It glides when you change tabs. */
@SuppressLint("ViewConstructor")
class PillView(c: Context) : View(c) {
    companion object { private var l = -1f; private var r = -1f }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var a: ValueAnimator? = null
    fun to(left: Float, right: Float) {
        a?.cancel()
        val l0 = l; val r0 = r
        if (l0 < 0 || !Motion.on || l0 == left && r0 == right) { l = left; r = right; invalidate(); return }
        a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.ms(220); interpolator = Motion.curve
            addUpdateListener { val t = it.animatedValue as Float; l = l0 + (left - l0) * t; r = r0 + (right - r0) * t; invalidate() }; start()
        }
    }
    override fun onDetachedFromWindow() { a?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(cv: Canvas) { if (l < 0) return; val h = context.dp(17).toFloat(); val y = height / 2f; p.color = C.accent; cv.drawRoundRect(l, y - h, r, y + h, h, h, p) }
}

/** The app's folder picture as a small icon. */
@SuppressLint("ViewConstructor")
class FolderIcon(c: Context) : View(c) {
    private val art = IconPainter(c); private val e = Entry("", "", true)
    override fun onDraw(cv: Canvas) = art.draw(cv, e, null, 0f, 0f, width.toFloat(), height.toFloat(), 0f)
}
