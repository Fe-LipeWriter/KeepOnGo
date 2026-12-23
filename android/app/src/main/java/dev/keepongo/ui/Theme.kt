// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Design system do KeepOnGo, sem dependências: paleta clara/escura (segue o sistema),
 * tipografia, formas e componentes básicos. Tudo é View nativa — leve e rápido.
 */
class Palette(val dark: Boolean) {
    val bg = if (dark) 0xFF0D0E12.toInt() else 0xFFF5F6FA.toInt()
    val surface = if (dark) 0xFF16181F.toInt() else 0xFFFFFFFF.toInt()
    val surface2 = if (dark) 0xFF1E212A.toInt() else 0xFFEDEFF5.toInt()
    val outline = if (dark) 0xFF2A2E39.toInt() else 0xFFE1E4EC.toInt()
    val text = if (dark) 0xFFEDEFF3.toInt() else 0xFF12141A.toInt()
    val muted = if (dark) 0xFF8C92A3.toInt() else 0xFF6A7080.toInt()
    val accent = if (dark) 0xFF8B7CFF.toInt() else 0xFF5B4BF0.toInt()
    val accent2 = if (dark) 0xFF2BD4F0.toInt() else 0xFF0AA6C9.toInt()
    val onAccent = 0xFFFFFFFF.toInt()
    val success = if (dark) 0xFF3DDC97.toInt() else 0xFF15A46A.toInt()
    val warn = if (dark) 0xFFFFB547.toInt() else 0xFFD98A0B.toInt()
    val danger = if (dark) 0xFFFF6B6B.toInt() else 0xFFD93C3C.toInt()
    val ripple = if (dark) 0x33FFFFFF else 0x22000000

    fun tint(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
}

object Ui {
    lateinit var p: Palette
        private set

    fun init(ctx: Context) {
        val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        p = Palette(night != Configuration.UI_MODE_NIGHT_NO)
    }

    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    val mono: Typeface = Typeface.MONOSPACE
}

// ───────────── medidas ─────────────

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float) = v * resources.displayMetrics.density

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** Margens relativas: `l` = início e `r` = fim (espelhadas em árabe/urdu, RTL). */
fun LinearLayout.LayoutParams.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) = apply { setMargins(l, t, r, b); marginStart = l; marginEnd = r }

/** Escritas com marcas acima/abaixo da linha (devanágari, bengali, árabe) precisam do respiro da fonte. */
val tallScript get() = dev.keepongo.core.I18n.lang.substringBefore('-') in setOf("hi", "bn", "ar", "ur")

// ───────────── formas ─────────────

fun Context.shape(color: Int, radiusDp: Float = 20f, stroke: Int? = null) = GradientDrawable().apply {
    setColor(color); cornerRadius = dpf(radiusDp)
    if (stroke != null) setStroke(dp(1), stroke)
}

fun Context.gradient(radiusDp: Float = 999f) = GradientDrawable(
    GradientDrawable.Orientation.TL_BR, intArrayOf(Ui.p.accent, Ui.p.accent2)
).apply { cornerRadius = dpf(radiusDp) }

/** Fundo com ripple (feedback de toque nativo). */
fun Context.touchable(bg: Drawable?, radiusDp: Float = 20f): Drawable =
    RippleDrawable(ColorStateList.valueOf(Ui.p.ripple), bg, shape(Color.BLACK, radiusDp))

fun View.onTap(haptic: Boolean = false, f: () -> Unit) = setOnClickListener {
    if (haptic) performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    f()
}

// ───────────── tipografia ─────────────

enum class T(val size: Float, val face: Typeface) {
    Display(28f, Ui.bold), Title(20f, Ui.medium), Headline(17f, Ui.medium),
    Body(15f, Ui.regular), Label(13f, Ui.medium), Caption(12f, Ui.regular), Code(12.5f, Ui.mono)
}

fun Context.text(s: CharSequence = "", style: T = T.Body, color: Int = Ui.p.text, lines: Int = 0) = TextView(this).apply {
    text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, style.size); typeface = style.face; setTextColor(color)
    includeFontPadding = tallScript
    setLineSpacing(dpf(if (style == T.Body) 3f else 1.5f), 1f)
    if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    // Código, comandos e caminhos são sempre da esquerda para a direita, mesmo em árabe/urdu
    if (style == T.Code) { textDirection = View.TEXT_DIRECTION_LTR; textAlignment = View.TEXT_ALIGNMENT_VIEW_START }
}

// ───────────── componentes ─────────────

fun Context.vbox(padH: Int = 0, padV: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
}

fun Context.hbox(padH: Int = 0, padV: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
}

fun Context.card(padH: Int = 16, padV: Int = 14, color: Int = Ui.p.surface) = vbox(padH, padV).apply {
    background = shape(color, 20f, if (Ui.p.dark) null else Ui.p.outline)
}

enum class Btn { Primary, Tonal, Ghost, Danger }

fun Context.button(label: String, kind: Btn = Btn.Primary, f: () -> Unit) = text(label, T.Label).apply {
    gravity = Gravity.CENTER
    setPadding(dp(18), dp(11), dp(18), dp(11))
    minHeight = dp(42)
    val bg = when (kind) {
        Btn.Primary -> gradient()
        Btn.Tonal -> shape(Ui.p.tint(Ui.p.accent, 0x26), 999f)
        Btn.Ghost -> null
        Btn.Danger -> shape(Ui.p.tint(Ui.p.danger, 0x22), 999f)
    }
    setTextColor(when (kind) { Btn.Primary -> Ui.p.onAccent; Btn.Danger -> Ui.p.danger; else -> Ui.p.accent })
    background = touchable(bg, 999f)
    onTap(haptic = kind == Btn.Primary, f)
}

/** Pílula de estado (ex.: "rodando", "concluída"). */
fun Context.pill(label: String, color: Int) = text(label, T.Caption, color).apply {
    typeface = Ui.medium
    setPadding(dp(9), dp(4), dp(9), dp(4))
    background = shape(Ui.p.tint(color, 0x24), 999f)
}

/** Avatar circular do agente: cor própria + inicial. */
class Avatar(ctx: Context, private val color: Int, private val glyph: String, sizeDp: Int = 40) : View(ctx) {
    private val size = ctx.dp(sizeDp)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Ui.p.tint(color, 0x2E) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1.5f) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; textAlign = Paint.Align.CENTER; typeface = Ui.bold; textSize = size * 0.42f
    }
    var live = false
        set(v) { field = v; invalidate() }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Ui.p.success }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Ui.p.bg }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)
    override fun onDraw(c: Canvas) {
        val r = size / 2f
        c.drawCircle(r, r, r - ring.strokeWidth, fill)
        c.drawCircle(r, r, r - ring.strokeWidth, ring)
        c.drawText(glyph, r, r - (ink.descent() + ink.ascent()) / 2, ink)
        if (live) { c.drawCircle(size - size * 0.14f, size * 0.14f, size * 0.15f, dotRing); c.drawCircle(size - size * 0.14f, size * 0.14f, size * 0.10f, dot) }
    }
}

/** Barra fina de atividade (indeterminada) desenhada à mão: só anima enquanto visível. */
class ActivityBar(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint().apply { color = Ui.p.tint(Ui.p.accent, 0x22) }
    private val h = ctx.dp(3)
    var progress = -1f  // -1 = indeterminado
        set(v) { field = v; invalidate() }
    override fun onMeasure(w: Int, hh: Int) = setMeasuredDimension(MeasureSpec.getSize(w), h)
    override fun onSizeChanged(w: Int, hh: Int, ow: Int, oh: Int) {
        paint.shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), 0f, Ui.p.accent, Ui.p.accent2, android.graphics.Shader.TileMode.CLAMP)
    }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        c.drawRoundRect(0f, 0f, w, h.toFloat(), h / 2f, h / 2f, track)
        if (progress >= 0f) {
            c.drawRoundRect(0f, 0f, w * progress.coerceIn(0f, 1f), h.toFloat(), h / 2f, h / 2f, paint)
        } else {
            val t = (System.currentTimeMillis() % 1400) / 1400f
            val seg = w * 0.35f
            val x = -seg + (w + seg) * t
            c.drawRoundRect(x, 0f, x + seg, h.toFloat(), h / 2f, h / 2f, paint)
            if (isShown) postInvalidateOnAnimation()
        }
    }
}

/** Linha que quebra quando falta largura (ex.: todos os agentes visíveis em telas largas). Sem dependências. */
class FlowRow(ctx: Context, private val gapH: Int = ctx.dp(6), private val gapV: Int = ctx.dp(6)) : ViewGroup(ctx) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val maxW = MeasureSpec.getSize(wSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0; var used = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == GONE) continue
            measureChild(c, MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), hSpec)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapV; rowH = 0 }
            x += c.measuredWidth + gapH; used = maxOf(used, x - gapH); rowH = maxOf(rowH, c.measuredHeight)
        }
        setMeasuredDimension(resolveSize(used + paddingLeft + paddingRight, wSpec), resolveSize(y + rowH + paddingTop + paddingBottom, hSpec))
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i); if (c.visibility == GONE) continue
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gapV; rowH = 0 }
            val left = if (rtl) r - l - paddingRight - x - c.measuredWidth else paddingLeft + x
            c.layout(left, paddingTop + y, left + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gapH; rowH = maxOf(rowH, c.measuredHeight)
        }
    }
}
