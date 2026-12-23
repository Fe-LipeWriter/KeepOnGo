// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import dev.keepongo.core.RowGeometry
import dev.keepongo.core.tr

/**
 * Linha do compositor: [anexo][campo][enviar], com geometria explícita (0.7.4r2).
 *
 * Causa da sobreposição na 0.7.4r: a linha era um LinearLayout horizontal com baselineAligned=true
 * (padrão) e gravity=BOTTOM. Botões de texto (clipe/seta) e o EditText têm linhas de base diferentes; com o
 * campo em várias linhas, o LinearLayout deslocava os botões pela diferença de descendentes, empurrando
 * o botão de envio para fora de sua faixa e sobre o campo. Aqui não há baseline: os botões têm tamanho
 * fixo, o campo recebe EXATAMENTE a largura restante e todos são ancorados à base da linha.
 */
class ComposerRow(ctx: Context, private val leading: View, private val field: View, private val trailing: View,
                  private val btnDp: Int, private val gapDp: Int) : ViewGroup(ctx) {
    init { addView(leading); addView(field); addView(trailing) }

    private fun geo(width: Int) = RowGeometry.compute(width - paddingLeft - paddingRight, context.dp(btnDp), context.dp(btnDp), context.dp(gapDp))

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val g = geo(w)
        val b = context.dp(btnDp)
        val exact = { px: Int -> MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY) }
        leading.measure(exact(b), exact(b)); trailing.measure(exact(b), exact(b))
        field.measure(exact(g.fieldWidth), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val h = maxOf(b, field.measuredHeight) + paddingTop + paddingBottom
        setMeasuredDimension(w, resolveSize(h, hSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val g = geo(r - l)
        val inner = b - t - paddingTop - paddingBottom
        val (btnTop, fieldTop) = RowGeometry.vertical(inner, leading.measuredHeight, field.measuredHeight)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun place(v: View, left: Int, top: Int) {
            val x = paddingLeft + if (rtl) RowGeometry.mirror(left, v.measuredWidth, g.total) else left
            v.layout(x, paddingTop + top, x + v.measuredWidth, paddingTop + top + v.measuredHeight)
        }
        place(leading, g.leadingLeft, btnTop); place(field, g.fieldLeft, fieldTop); place(trailing, g.trailingLeft, btnTop)
    }
}

/** Botão de envio: círculo com o gradiente da marca e seta vetorial (proporção 1:1 preservada). */
fun Context.sendButton(f: () -> Unit): View = IconView(this, Icon.SEND, Ui.p.onAccent, 20).apply {
    contentDescription = tr("Enviar")
    background = touchable(gradient(), 999f)
    onTap(haptic = true) { f() }
}
