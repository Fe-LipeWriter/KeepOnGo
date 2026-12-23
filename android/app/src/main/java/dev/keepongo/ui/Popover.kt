// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView

/**
 * Popover compacto ancorado no elemento tocado: abre com escala + fade a partir da âncora
 * e fecha sozinho depois da escolha. Substitui diálogos de lista (modelo, esforço, modo, menus ⋯).
 */
class Popover(private val a: MainActivity, private val anchor: View) {
    private val list = a.vbox(6, 6)
    private val card = a.vbox().apply {
        background = a.shape(Ui.p.surface, 18f, Ui.p.outline)
        elevation = a.dpf(14f)
    }
    private val popup = PopupWindow(a)
    private var closing = false
    var onDismiss: (() -> Unit)? = null

    /** Título discreto no topo (ex.: "Esforço · Opus 5.5"). */
    fun header(title: String, sub: String? = null) = apply {
        list.addView(a.vbox(12, 8).apply {
            addView(a.text(title, T.Label, Ui.p.muted))
            if (sub != null) addView(a.text(sub, T.Caption, Ui.p.muted), lp().margins(t = a.dp(2)))
        })
    }

    fun divider() = apply {
        list.addView(View(a).apply { setBackgroundColor(Ui.p.outline) }, lp(h = a.dp(1)).margins(a.dp(10), a.dp(4), a.dp(10), a.dp(4)))
    }

    /**
     * Uma opção. `selected` mostra o ✓; `tone` colore o título (ex.: perigo).
     * Toque: fecha com animação e só então executa a ação.
     */
    fun item(title: String, sub: String? = null, selected: Boolean = false, tone: Int = Ui.p.text,
             trailing: String? = null, enabled: Boolean = true, icon: Icon? = null, f: () -> Unit) = apply {
        list.addView(a.hbox(12, 9).apply {
            background = a.touchable(if (selected) a.shape(Ui.p.tint(Ui.p.accent, 0x1C), 12f) else null, 12f)
            minimumHeight = a.dp(44)
            addView(a.vbox().apply {
                addView(a.text(title, T.Body, if (enabled) tone else Ui.p.muted).apply { if (selected) typeface = Ui.medium; icon?.let { leadingIcon(it, tone, 16, 10) } })
                if (sub != null) addView(a.text(sub, T.Caption, Ui.p.muted, lines = 3), lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f))
            if (trailing != null) addView(a.text(trailing, T.Caption, Ui.p.muted), lp(WRAP).margins(l = a.dp(8)))
            addView(IconView(a, Icon.CHECK, Ui.p.accent, 16).apply { visibility = if (selected) View.VISIBLE else View.INVISIBLE },
                LinearLayout.LayoutParams(a.dp(20), a.dp(20)).margins(l = a.dp(6)))
            if (enabled) onTap(haptic = true) { close(f) } else alpha = 0.6f
        })
    }

    /** Linha de carregamento (ex.: consultando o agente). */
    fun loading(text: String) = apply {
        list.addView(a.vbox(12, 10).apply {
            addView(a.text(text, T.Caption, Ui.p.muted))
            addView(ActivityBar(a), lp().margins(t = a.dp(8)))
        })
    }

    fun show() {
        val sv = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }
        card.addView(sv)
        val root = android.widget.FrameLayout(a).apply { setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(10)); clipToPadding = false; addView(card) }
        val dm = a.resources.displayMetrics
        val w = minOf(a.dp(340), dm.widthPixels - a.dp(16))
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val loc = IntArray(2); anchor.getLocationOnScreen(loc)
        val frame = Rect(); anchor.getWindowVisibleDisplayFrame(frame)
        val spaceBelow = frame.bottom - (loc[1] + anchor.height)
        val spaceAbove = loc[1] - frame.top
        val below = spaceBelow >= minOf(root.measuredHeight, a.dp(260)) || spaceBelow >= spaceAbove
        val maxH = (if (below) spaceBelow else spaceAbove) - a.dp(8)
        val h = minOf(root.measuredHeight, maxH)
        popup.apply {
            root.layoutDirection = if (dev.keepongo.core.I18n.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            contentView = root; width = w; height = h
            isFocusable = true; isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(0))
            animationStyle = 0 // animação própria
            elevation = 0f
            setOnDismissListener { onDismiss?.invoke() }
        }
        val x = (loc[0] + anchor.width / 2 - w / 2).coerceIn(a.dp(8), dm.widthPixels - w - a.dp(8))
        val y = if (below) loc[1] + anchor.height else loc[1] - h
        popup.showAtLocation(anchor.rootView, Gravity.NO_GRAVITY, x, y)
        // Escala a partir do ponto da âncora
        card.pivotX = (loc[0] + anchor.width / 2 - x).toFloat().coerceIn(0f, w.toFloat())
        card.pivotY = if (below) 0f else h.toFloat()
        card.alpha = 0f; card.scaleX = 0.92f; card.scaleY = 0.92f
        card.translationY = a.dpf(if (below) -6f else 6f)
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(170)
            .setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    /** Fecha com animação; `then` roda depois (a escolha aplica sem "piscar"). */
    fun close(then: (() -> Unit)? = null) {
        if (closing) return
        closing = true
        card.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(110).withEndAction {
            runCatching { popup.dismiss() }
            then?.invoke()
        }.start()
    }

    /** Substitui o conteúdo (ex.: carregou a lista) mantendo o popover aberto. */
    fun rebuild(fill: Popover.() -> Unit) {
        list.removeAllViews(); fill()
        popup.update(popup.width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    val isShowing get() = popup.isShowing && !closing
}

/** Atalho: menu ⋯ consistente em todo o app. */
fun MainActivity.menu(anchor: View, vararg items: Pair<String, () -> Unit>) =
    Popover(this, anchor).apply { for ((t, f) in items) item(t, f = f) }.show()

/** Variante com textos de apoio e tons (perigo para ações destrutivas). */
data class MenuItem(val title: String, val sub: String? = null, val danger: Boolean = false, val f: () -> Unit)
fun MainActivity.menu(anchor: View, title: String?, items: List<MenuItem>) = Popover(this, anchor).apply {
    if (title != null) header(title)
    var dividerDone = false
    for (m in items) {
        if (m.danger && !dividerDone) { divider(); dividerDone = true }
        item(m.title, m.sub, tone = if (m.danger) Ui.p.danger else Ui.p.text, f = m.f)
    }
}.show()

