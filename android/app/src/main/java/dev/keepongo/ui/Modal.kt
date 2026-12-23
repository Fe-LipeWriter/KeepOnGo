// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import dev.keepongo.core.tr
import dev.keepongo.core.trn
import dev.keepongo.core.I18n
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Modais compactos do KeepOnGo (mesma paleta, cantos e animações dos popovers), sem AlertDialog.
 * Substituem os diálogos legados de renomear/criar pastas e campos de texto do app.
 */
object Modal {
    data class Choice(val label: String, val sub: String? = null, val selected: Boolean = false, val tone: Int? = null, val icon: Icon? = null)

    private fun base(a: MainActivity, card: View): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        card.layoutDirection = if (dev.keepongo.core.I18n.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        d.setContentView(card)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.CENTER)
            setDimAmount(0.55f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        return d
    }

    private fun present(a: MainActivity, d: Dialog, card: View, animateIn: Boolean = true) {
        d.show()
        val dm = a.resources.displayMetrics
        val w = minOf(a.dp(380), dm.widthPixels - a.dp(32))
        d.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (animateIn) {
            card.alpha = 0f; card.scaleX = 0.94f; card.scaleY = 0.94f; card.translationY = a.dpf(10f)
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setDuration(180).setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
    }

    private fun close(a: MainActivity, d: Dialog, card: View, then: (() -> Unit)? = null) {
        val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(card.windowToken, 0)
        card.animate().alpha(0f).scaleX(0.97f).scaleY(0.97f).setDuration(120)
            .withEndAction {
                runCatching { d.dismiss() }
                then?.invoke()
            }.start()
    }

    private fun buttonRow(a: MainActivity, cancel: String, confirm: String, danger: Boolean,
                           onCancel: () -> Unit, onConfirm: () -> Unit): LinearLayout =
        a.hbox(10, 0).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(a.text(cancel, T.Label, Ui.p.muted).apply {
                gravity = Gravity.CENTER
                setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11))
                minHeight = a.dp(42)
                background = a.touchable(null, 999f)
                onTap(f = onCancel)
            }, lp(WRAP))
            addView(a.button(confirm, if (danger) Btn.Danger else Btn.Primary, onConfirm), lp(WRAP))
        }

    /** Campo de texto compacto com teclado, seleção e ação "concluir". */
    fun input(a: MainActivity, title: String, subtitle: String? = null, initial: String = "",
              hint: String = "", confirmLabel: String = tr("Salvar"), onConfirm: (String) -> Unit) {
        val field = EditText(a).apply {
            setText(initial); setSelection(initial.length)
            this.hint = hint; setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text)
            textSize = 16f; typeface = Ui.regular
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
            background = a.shape(Ui.p.surface2, 16f, Ui.p.outline)
            setSelectAllOnFocus(true)
        }
        val card = a.vbox(20, 20).apply {
            background = a.shape(Ui.p.surface, 24f, Ui.p.outline)
            elevation = a.dpf(12f)
            addView(a.text(title, T.Headline))
            if (!subtitle.isNullOrBlank()) addView(a.text(subtitle, T.Caption, Ui.p.muted), lp().margins(t = a.dp(4)))
            addView(field, lp().margins(t = a.dp(14)))
        }
        val d = base(a, card)
        fun submit() {
            val v = field.text.toString().trim()
            if (v.isEmpty()) { field.requestFocus(); return }
            close(a, d, card) { onConfirm(v) }
        }
        val row = buttonRow(a, tr("Cancelar"), confirmLabel, false, { close(a, d, card) }, { submit() })
        card.addView(row, lp().margins(t = a.dp(18)))
        field.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                row.getChildAt(1).alpha = if (s.toString().trim().isEmpty()) 0.5f else 1f
            }
        })
        row.getChildAt(1).alpha = if (initial.trim().isEmpty()) 0.5f else 1f
        present(a, d, card)
        field.postDelayed({
            field.requestFocus()
            (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }, 120)
    }

    /** Confirmação compacta (ações destrutivas ou que alteram apenas organização). */
    fun confirm(a: MainActivity, title: String, body: String, confirmLabel: String = tr("Confirmar"),
                danger: Boolean = false, onConfirm: () -> Unit) {
        val card = a.vbox(20, 20).apply {
            background = a.shape(Ui.p.surface, 24f, Ui.p.outline)
            elevation = a.dpf(12f)
            addView(a.text(title, T.Headline))
            addView(a.text(body, T.Body, Ui.p.muted), lp().margins(t = a.dp(8)))
        }
        val d = base(a, card)
        card.addView(buttonRow(a, tr("Cancelar"), confirmLabel, danger, { close(a, d, card) }, {
            close(a, d, card) { onConfirm() }
        }), lp().margins(t = a.dp(18)))
        present(a, d, card)
    }

    /** Lista compacta com rolagem (escolha de pasta, provedor, etc.). */
    fun choose(a: MainActivity, title: String, subtitle: String? = null, choices: List<Choice>, onPick: (Int) -> Unit) {
        val list = a.vbox(0, 2)
        val card = a.vbox(18, 18).apply {
            background = a.shape(Ui.p.surface, 24f, Ui.p.outline)
            elevation = a.dpf(12f)
            addView(a.text(title, T.Headline))
            if (!subtitle.isNullOrBlank()) addView(a.text(subtitle, T.Caption, Ui.p.muted), lp().margins(t = a.dp(4)))
        }
        val d = base(a, card)
        fun dismissThen(f: () -> Unit) { close(a, d, card, f) }
        for ((i, c) in choices.withIndex()) {
            val row = a.vbox(12, 10).apply {
                minimumHeight = a.dp(44)
                background = a.touchable(if (c.selected) a.shape(Ui.p.tint(Ui.p.accent, 0x1C), 14f) else null, 14f)
                addView(a.text(c.label, T.Body, c.tone ?: Ui.p.text).apply { if (c.selected) typeface = Ui.medium; c.icon?.let { leadingIcon(it, c.tone ?: Ui.p.muted, 16, 10) } })
                if (!c.sub.isNullOrBlank()) addView(a.text(c.sub, T.Caption, Ui.p.muted, lines = 2), lp().margins(t = a.dp(2)))
                onTap(haptic = true) { dismissThen { onPick(i) } }
            }
            list.addView(row, lp().margins(b = a.dp(2)))
        }
        val sv = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(list) }
        card.addView(sv, lp().margins(t = a.dp(12)))
        card.addView(a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(a.text(tr("Cancelar"), T.Label, Ui.p.muted).apply {
                setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(11)); minHeight = a.dp(42)
                background = a.touchable(null, 999f); onTap { close(a, d, card) }
            }, lp(WRAP))
        }, lp().margins(t = a.dp(10)))
        present(a, d, card)
        val dm = a.resources.displayMetrics
        val maxH = (dm.heightPixels * 0.62f).toInt()
        card.post {
            if (sv.height > maxH) sv.layoutParams = sv.layoutParams.apply { height = maxH }.also { sv.requestLayout() }
        }
    }

    /** Texto somente leitura (ex.: registro técnico), com rolagem e fonte monoespaçada. */
    fun message(a: MainActivity, title: String, body: String, mono: Boolean = false) {
        val text = a.text(body.ifEmpty { tr("Vazio") }, if (mono) T.Code else T.Body, Ui.p.text).apply {
            if (mono) setTypeface(Ui.mono)
            else typeface = Ui.regular
            setTextIsSelectable(true)
        }
        val sv = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(text) }
        val card = a.vbox(20, 20).apply {
            background = a.shape(Ui.p.surface, 24f, Ui.p.outline)
            elevation = a.dpf(12f)
            addView(a.text(title, T.Headline))
            addView(sv, lp().margins(t = a.dp(12)))
        }
        val d = base(a, card)
        card.addView(a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(a.button(tr("Fechar"), Btn.Tonal) { close(a, d, card) }, lp(WRAP))
        }, lp().margins(t = a.dp(16)))
        present(a, d, card)
        val maxH = (a.resources.displayMetrics.heightPixels * 0.55f).toInt()
        card.post { if (sv.height > maxH) sv.layoutParams = sv.layoutParams.apply { height = maxH }.also { sv.requestLayout() } }
    }
}
