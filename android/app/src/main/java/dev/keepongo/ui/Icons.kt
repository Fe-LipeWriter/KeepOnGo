// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView

/**
 * Iconografia própria do KeepOnGo (0.7.4r2): desenhos vetoriais em Canvas numa grade de 24 unidades,
 * traço de 2 unidades com pontas e junções arredondadas, sem imagens nem bibliotecas.
 * Substitui emojis e símbolos de fonte (clipe, setas, reticências, menu, x, raio, losango…), cuja aparência variava por fabricante.
 * Diretriz em docs/DECISIONS.md (ADR 38): controles e indicadores usam só estes ícones; texto de usuários,
 * respostas e arquivos nunca é alterado.
 */
enum class Icon { ATTACH, SEND, BACK, MENU, MORE, CLOSE, PLUS, CHEVRON, FOLDER, SEARCH, MODEL, EFFORT, SHIELD,
    BRANCH, CHECK, ALERT, TERMINAL, EDIT, FILE, READ, GLOBE, AGENT, DOT, RESUME, LOGO, PLAN, REFRESH, GEAR, BATTERY, BELL, INFO, COPY, LOCK, TRASH }

/** Desenha um ícone num quadrado (x, y, size) com a cor e o traço padrão. */
object IconPainter {
    private val path = Path()
    private val DIRECTIONAL = setOf(Icon.BACK, Icon.CHEVRON, Icon.LOGO)
    private val oval = RectF()

    fun draw(c: Canvas, icon: Icon, x: Float, y: Float, size: Float, paint: Paint) {
        val u = size / 24f
        c.save(); c.translate(x, y); c.scale(u, u)
        // Ícones direcionais acompanham a direção da escrita (árabe/urdu: voltar aponta para a direita)
        if (dev.keepongo.core.I18n.rtl && icon in DIRECTIONAL) c.scale(-1f, 1f, 12f, 12f)
        val stroke = paint.strokeWidth
        paint.strokeWidth = 2f; paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
        val p = path; p.reset()
        when (icon) {
            Icon.ATTACH -> { // clipe
                p.moveTo(16.5f, 6.5f); p.lineTo(8.6f, 14.4f)
                p.cubicTo(7.6f, 15.4f, 8.6f, 17.4f, 10f, 16.6f); p.lineTo(18.2f, 8.4f)
                p.cubicTo(20.2f, 6.4f, 17.6f, 2.6f, 15.3f, 4.9f); p.lineTo(6.6f, 13.6f)
                p.cubicTo(3.4f, 16.8f, 7.4f, 21.4f, 10.7f, 18.1f); p.lineTo(17.5f, 11.3f)
                c.drawPath(p, paint)
            }
            Icon.SEND -> { p.moveTo(12f, 19f); p.lineTo(12f, 5.5f); p.moveTo(6f, 11f); p.lineTo(12f, 5f); p.lineTo(18f, 11f); c.drawPath(p, paint) }
            Icon.BACK -> { p.moveTo(15f, 5f); p.lineTo(8f, 12f); p.lineTo(15f, 19f); c.drawPath(p, paint) }
            Icon.CHEVRON -> { p.moveTo(9.5f, 6f); p.lineTo(15.5f, 12f); p.lineTo(9.5f, 18f); c.drawPath(p, paint) }
            Icon.LOGO -> { p.moveTo(5f, 6f); p.lineTo(11f, 12f); p.lineTo(5f, 18f); p.moveTo(12f, 6f); p.lineTo(18f, 12f); p.lineTo(12f, 18f); c.drawPath(p, paint) }
            Icon.REFRESH -> {
                oval.set(4.5f, 4.5f, 19.5f, 19.5f)
                c.drawArc(oval, -45f, 270f, false, paint)
                p.moveTo(15.5f, 4.5f); p.lineTo(19.5f, 4.5f); p.lineTo(19.5f, 8.5f)
                c.drawPath(p, paint)
            }
            Icon.GEAR -> { // engrenagem: 8 dentes, traço contínuo
                val teeth = 8
                for (i in 0 until teeth * 4) {
                    val a = Math.toRadians(i * 360.0 / (teeth * 4) - 90 + 360.0 / teeth / 8)
                    val r = if ((i / 2) % 2 == 0) 9.5f else 7f
                    val px = 12f + r * Math.cos(a).toFloat(); val py = 12f + r * Math.sin(a).toFloat()
                    if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                }
                p.close(); c.drawPath(p, paint); c.drawCircle(12f, 12f, 3f, paint)
            }
            Icon.BATTERY -> {
                oval.set(4f, 7f, 18.5f, 17f); c.drawRoundRect(oval, 2f, 2f, paint); c.drawLine(21f, 10.5f, 21f, 13.5f, paint)
                p.moveTo(11.8f, 8.8f); p.lineTo(9.5f, 12.4f); p.lineTo(12.6f, 12.4f); p.lineTo(10.6f, 15.4f); c.drawPath(p, paint)
            }
            Icon.BELL -> {
                p.moveTo(6f, 16.5f); p.lineTo(6f, 11f); p.cubicTo(6f, 7.2f, 8.6f, 5f, 12f, 5f); p.cubicTo(15.4f, 5f, 18f, 7.2f, 18f, 11f)
                p.lineTo(18f, 16.5f); p.lineTo(19.5f, 18f); p.lineTo(4.5f, 18f); p.close(); c.drawPath(p, paint)
                c.drawLine(10f, 20.5f, 14f, 20.5f, paint)
            }
            Icon.INFO -> { c.drawCircle(12f, 12f, 8.5f, paint); c.drawLine(12f, 11f, 12f, 16.5f, paint); paint.style = Paint.Style.FILL; c.drawCircle(12f, 7.8f, 1.2f, paint) }
            Icon.COPY -> { // duas folhas sobrepostas
                oval.set(8.5f, 8.5f, 19.5f, 19.5f); c.drawRoundRect(oval, 2f, 2f, paint)
                p.moveTo(15.5f, 5.5f); p.lineTo(15.5f, 4.5f); p.lineTo(4.5f, 4.5f); p.lineTo(4.5f, 15.5f); p.lineTo(5.5f, 15.5f); c.drawPath(p, paint)
            }
            Icon.LOCK -> { // cadeado (componente protegido / entrada secreta)
                oval.set(5f, 10.5f, 19f, 20f); c.drawRoundRect(oval, 2f, 2f, paint)
                p.moveTo(8f, 10.5f); p.lineTo(8f, 8f); p.cubicTo(8f, 2.7f, 16f, 2.7f, 16f, 8f); p.lineTo(16f, 10.5f); c.drawPath(p, paint)
            }
            Icon.TRASH -> { // lixeira
                c.drawLine(4.5f, 6.5f, 19.5f, 6.5f, paint)
                p.moveTo(9.5f, 6.5f); p.lineTo(9.5f, 4f); p.lineTo(14.5f, 4f); p.lineTo(14.5f, 6.5f)
                p.moveTo(6.5f, 6.5f); p.lineTo(7.5f, 20f); p.lineTo(16.5f, 20f); p.lineTo(17.5f, 6.5f); c.drawPath(p, paint)
                c.drawLine(10.5f, 10f, 10.5f, 16.5f, paint); c.drawLine(13.5f, 10f, 13.5f, 16.5f, paint)
            }
            Icon.MENU -> { c.drawLine(4f, 7f, 20f, 7f, paint); c.drawLine(4f, 12f, 20f, 12f, paint); c.drawLine(4f, 17f, 20f, 17f, paint) }
            Icon.MORE -> { paint.style = Paint.Style.FILL; for (cx in floatArrayOf(5.5f, 12f, 18.5f)) c.drawCircle(cx, 12f, 1.7f, paint) }
            Icon.CLOSE -> { c.drawLine(6.5f, 6.5f, 17.5f, 17.5f, paint); c.drawLine(17.5f, 6.5f, 6.5f, 17.5f, paint) }
            Icon.PLUS -> { c.drawLine(12f, 5f, 12f, 19f, paint); c.drawLine(5f, 12f, 19f, 12f, paint) }
            Icon.FOLDER -> {
                p.moveTo(3.5f, 18.5f); p.lineTo(3.5f, 6.5f); p.lineTo(9f, 6.5f); p.lineTo(11f, 8.5f)
                p.lineTo(20.5f, 8.5f); p.lineTo(20.5f, 18.5f); p.close(); c.drawPath(p, paint)
            }
            Icon.SEARCH -> { c.drawCircle(10.5f, 10.5f, 5.5f, paint); c.drawLine(14.6f, 14.6f, 19.5f, 19.5f, paint) }
            Icon.MODEL -> { p.moveTo(12f, 3.5f); p.lineTo(20.5f, 12f); p.lineTo(12f, 20.5f); p.lineTo(3.5f, 12f); p.close(); c.drawPath(p, paint) }
            Icon.AGENT -> { p.moveTo(12f, 6f); p.lineTo(18f, 12f); p.lineTo(12f, 18f); p.lineTo(6f, 12f); p.close(); c.drawPath(p, paint); paint.style = Paint.Style.FILL; c.drawCircle(12f, 12f, 1.6f, paint) }
            Icon.EFFORT -> { p.moveTo(13.5f, 3f); p.lineTo(6f, 13.5f); p.lineTo(11.5f, 13.5f); p.lineTo(10.5f, 21f); p.lineTo(18f, 10.5f); p.lineTo(12.5f, 10.5f); p.close(); c.drawPath(p, paint) }
            Icon.SHIELD -> {
                p.moveTo(12f, 3.5f); p.lineTo(19f, 6.5f); p.lineTo(19f, 11.5f)
                p.cubicTo(19f, 16f, 16f, 19f, 12f, 20.5f); p.cubicTo(8f, 19f, 5f, 16f, 5f, 11.5f); p.lineTo(5f, 6.5f); p.close()
                c.drawPath(p, paint)
            }
            Icon.BRANCH -> {
                c.drawCircle(7f, 5.5f, 2f, paint); c.drawCircle(7f, 18.5f, 2f, paint); c.drawCircle(17f, 8f, 2f, paint)
                c.drawLine(7f, 7.5f, 7f, 16.5f, paint)
                p.moveTo(17f, 10f); p.cubicTo(17f, 14f, 8f, 12f, 7f, 16.5f); c.drawPath(p, paint)
            }
            Icon.CHECK -> { p.moveTo(5f, 12.5f); p.lineTo(10f, 17.5f); p.lineTo(19f, 7f); c.drawPath(p, paint) }
            Icon.ALERT -> { c.drawCircle(12f, 12f, 8.5f, paint); c.drawLine(12f, 7.5f, 12f, 12.8f, paint); paint.style = Paint.Style.FILL; c.drawCircle(12f, 16.3f, 1.2f, paint) }
            Icon.TERMINAL -> { p.moveTo(5f, 7f); p.lineTo(10f, 12f); p.lineTo(5f, 17f); c.drawPath(p, paint); c.drawLine(12.5f, 17f, 19f, 17f, paint) }
            Icon.EDIT -> {
                p.moveTo(4.5f, 19.5f); p.lineTo(5.3f, 15.6f); p.lineTo(15.8f, 5.1f); p.lineTo(18.9f, 8.2f); p.lineTo(8.4f, 18.7f); p.close()
                c.drawPath(p, paint); c.drawLine(13.6f, 7.3f, 16.7f, 10.4f, paint)
            }
            Icon.FILE, Icon.READ -> {
                p.moveTo(6f, 3.5f); p.lineTo(13.5f, 3.5f); p.lineTo(18.5f, 8.5f); p.lineTo(18.5f, 20.5f); p.lineTo(6f, 20.5f); p.close()
                p.moveTo(13.5f, 3.5f); p.lineTo(13.5f, 8.5f); p.lineTo(18.5f, 8.5f); c.drawPath(p, paint)
                if (icon == Icon.READ) { c.drawLine(9f, 13f, 15.5f, 13f, paint); c.drawLine(9f, 16.5f, 14f, 16.5f, paint) }
            }
            Icon.PLAN -> { for (yy in floatArrayOf(7f, 12f, 17f)) { c.drawLine(10f, yy, 19.5f, yy, paint); c.drawCircle(5.5f, yy, 1f, paint) } }
            Icon.GLOBE -> {
                c.drawCircle(12f, 12f, 8.5f, paint); c.drawLine(3.5f, 12f, 20.5f, 12f, paint)
                oval.set(8f, 3.5f, 16f, 20.5f); c.drawOval(oval, paint)
            }
            Icon.DOT -> { paint.style = Paint.Style.FILL; c.drawCircle(12f, 12f, 4.5f, paint) }
            Icon.RESUME -> {
                oval.set(4.5f, 4.5f, 19.5f, 19.5f); c.drawArc(oval, -60f, 290f, false, paint)
                p.moveTo(16f, 3.5f); p.lineTo(16.3f, 6.6f); p.lineTo(13.2f, 7f); c.drawPath(p, paint)
            }
        }
        paint.strokeWidth = stroke; paint.style = Paint.Style.STROKE
        c.restore()
    }
}

/** Drawable de ícone: para compor com texto (chips, rótulos) via setCompoundDrawables. */
class IconDrawable(private val icon: Icon, color: Int, private val px: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(c: Canvas) { val b = bounds; IconPainter.draw(c, icon, b.left.toFloat(), b.top.toFloat(), b.width().toFloat(), paint) }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
    @Deprecated("API do Drawable") override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth() = px
    override fun getIntrinsicHeight() = px
    fun setColor(c: Int) { paint.color = c; invalidateSelf() }
}

/**
 * Botão de ícone (sem texto, portanto sem linha de base: não sofre o alinhamento por baseline do LinearLayout).
 * `box` = área tocável; o desenho ocupa `glyph` dp centralizados.
 */
class IconView(ctx: Context, icon: Icon, color: Int, private val glyphDp: Int = 22) : View(ctx) {
    var icon: Icon = icon; set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    var color: Int get() = paint.color; set(v) { paint.color = v; invalidate() }
    override fun onMeasure(w: Int, h: Int) {
        val d = context.dp(40)
        setMeasuredDimension(resolveSize(d, w), resolveSize(d, h))
    }
    override fun onDraw(c: Canvas) {
        val g = context.dpf(glyphDp.toFloat())
        IconPainter.draw(c, icon, (width - g) / 2f, (height - g) / 2f, g, paint)
    }
}

/** Coloca um ícone antes do texto (alinhado ao centro da linha), substituindo prefixos como "◆ ". */
fun TextView.leadingIcon(icon: Icon?, color: Int = currentTextColor, sizeDp: Int = 14, gapDp: Int = 6) {
    if (icon == null) { setCompoundDrawablesRelative(null, null, null, null); return }
    val px = context.dp(sizeDp)
    val d = IconDrawable(icon, color, px).apply { setBounds(0, 0, px, px) }
    setCompoundDrawablesRelative(d, null, null, null)
    compoundDrawablePadding = context.dp(gapDp)
}

/** Ícone embutido no meio de um texto (ex.: ramificação Git após o caminho). */
fun TextView.iconSpan(icon: Icon, color: Int = currentTextColor, sizeDp: Int = 12): CharSequence {
    val px = context.dp(sizeDp)
    val d = IconDrawable(icon, color, px).apply { setBounds(0, 0, px, px) }
    return android.text.SpannableString("\u200B").apply { setSpan(android.text.style.ImageSpan(d, android.text.style.ImageSpan.ALIGN_BOTTOM), 0, 1, 0) }
}
