// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Paint
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import dev.keepongo.core.*

/**
 * Terminal integrado: `bash` num PTY real do runtime do KeepOnGo (mesmo prefixo e `pkg` dos agentes).
 * A saída é selecionável e copiável; o campo de entrada envia linhas e uma fileira de teclas envia
 * Ctrl+C, Ctrl+D, Tab, Esc e setas. Quando o programa desliga o eco (senha), o campo vira campo de
 * senha e a linha não entra no histórico. A grade acompanha o tamanho da área (retrato, paisagem,
 * tablet, multijanela) e o PTY recebe o novo tamanho.
 */
class TerminalScreen(private val a: MainActivity) : Overlay {
    private val out = a.text("", T.Code, Ui.p.text).apply {
        typeface = Ui.mono
        setTextIsSelectable(true)
        textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
        includeFontPadding = false
        setHorizontallyScrolling(false)
        setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8))
    }
    private val scroll = ScrollView(a).apply {
        isFillViewport = true; isVerticalScrollBarEnabled = true
        background = a.shape(Ui.p.surface, 16f, Ui.p.outline)
        addView(out)
    }
    private val modeIcon = IconView(a, Icon.TERMINAL, Ui.p.muted, 18)
    private var secret = false
    private var histStep = -1
    private var lastVersion = -1L

    private val input = EditText(a).apply {
        typeface = Ui.mono; textSize = T.Code.size; setTextColor(Ui.p.text); setHintTextColor(Ui.p.muted)
        background = null; isSingleLine = true
        textDirection = View.TEXT_DIRECTION_LTR; layoutDirection = View.LAYOUT_DIRECTION_LTR
        imeOptions = EditorInfo.IME_ACTION_SEND or (if (Build.VERSION.SDK_INT >= 26) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0)
        setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEND || ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN) { submit(); true } else false
        }
        setOnKeyListener { _, code, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && code == KeyEvent.KEYCODE_ENTER) { submit(); true } else false
        }
    }

    override val view: View = a.vbox().apply {
        // Cabeçalho: voltar, título e ações (copiar tudo, limpar, reiniciar)
        addView(a.hbox(8, 8).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(iconButton(Icon.BACK, tr("Voltar")) { a.closeSettings() })
            addView(a.text(tr("Terminal"), T.Title, lines = 1), lp(0, WRAP, 1f).margins(l = a.dp(6)))
            addView(iconButton(Icon.COPY, tr("Copiar tudo")) { copyAll() })
            addView(iconButton(Icon.TRASH, tr("Limpar")) { Shell.clear(); render(force = true) })
            addView(iconButton(Icon.REFRESH, tr("Reiniciar")) {
                Modal.confirm(a, tr("Reiniciar o terminal?"), tr("O processo atual será encerrado. Os arquivos não são afetados."), tr("Reiniciar")) {
                    Shell.restart(a); render(force = true)
                }
            })
        })
        addView(scroll, lp(h = 0, weight = 1f).margins(l = a.dp(12), r = a.dp(12)))
        // Teclas especiais (rolagem horizontal em telas estreitas)
        addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            addView(a.hbox(10, 6).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                key("Ctrl+C", tr("Interromper")) { input.setText(""); Shell.key(Shell.Keys.CTRL_C) }
                key("Ctrl+D", tr("Fim da entrada")) { Shell.key(Shell.Keys.CTRL_D) }
                key("Tab", tr("Completar")) { flushThen(Shell.Keys.TAB) }
                key("Esc", "Esc") { Shell.key(Shell.Keys.ESC) }
                arrow(-90f, tr("Acima")) { historyOrKey(up = true) }
                arrow(90f, tr("Abaixo")) { historyOrKey(up = false) }
                arrow(180f, tr("Esquerda")) { Shell.key(Shell.Keys.LEFT) }
                arrow(0f, tr("Direita")) { Shell.key(Shell.Keys.RIGHT) }
            })
        }, lp().margins(t = a.dp(4)))
        // Campo de entrada
        addView(a.hbox(12, 6).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = a.shape(Ui.p.surface2, 22f, Ui.p.outline)
            addView(modeIcon, LinearLayout.LayoutParams(a.dp(26), a.dp(26)))
            addView(input, lp(0, WRAP, 1f).margins(l = a.dp(6), r = a.dp(6)))
            addView(iconButton(Icon.SEND, tr("Enviar")) { submit() })
        }, lp().margins(a.dp(12), a.dp(4), a.dp(12), a.dp(10)))
        // Grade = área visível: recalcula colunas/linhas ao girar, redimensionar ou abrir o teclado
        scroll.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) fit() }
    }

    private fun iconButton(icon: Icon, desc: String, f: () -> Unit) = IconView(a, icon, Ui.p.text, 20).apply {
        background = a.touchable(null, 999f); contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(a.dp(44), a.dp(44))
        onTap(haptic = true) { f() }
    }

    private fun LinearLayout.key(label: String, desc: String, f: () -> Unit) {
        addView(a.text(label, T.Label, Ui.p.text).apply {
            typeface = Ui.mono; gravity = Gravity.CENTER; minWidth = a.dp(52); minHeight = a.dp(38)
            setPadding(a.dp(12), 0, a.dp(12), 0)
            background = a.touchable(a.shape(Ui.p.surface2, 12f, Ui.p.outline), 12f)
            contentDescription = desc
            onTap(haptic = true) { f() }
        }, LinearLayout.LayoutParams(WRAP, a.dp(38)).margins(r = a.dp(6)))
    }

    private fun LinearLayout.arrow(rotation: Float, desc: String, f: () -> Unit) {
        addView(IconView(a, Icon.CHEVRON, Ui.p.text, 18).apply {
            this.rotation = rotation
            background = a.touchable(a.shape(Ui.p.surface2, 12f, Ui.p.outline), 12f)
            contentDescription = desc
            onTap(haptic = true) { f() }
        }, LinearLayout.LayoutParams(a.dp(46), a.dp(38)).margins(r = a.dp(6)))
    }

    /** Linha completa: vai ao PTY com Enter; o histórico só registra se o eco estiver ligado. */
    private fun submit() {
        val line = input.text.toString()
        input.setText(""); histStep = -1
        Shell.submit(line)
        scrollToEnd()
    }

    /** Tab e afins: o texto digitado vai antes, para o shell completar sobre ele. */
    private fun flushThen(seq: String) {
        val t = input.text.toString()
        input.setText("")
        Shell.key(t + seq)
    }

    /** Setas verticais: histórico local em modo linha; teclas reais em programas de tela cheia. */
    private fun historyOrKey(up: Boolean) {
        if (Shell.mode() == CommandHistory.MODE_RAW || secret) { Shell.key(if (up) Shell.Keys.UP else Shell.Keys.DOWN); return }
        histStep = (histStep + if (up) 1 else -1).coerceIn(-1, Shell.history.size - 1)
        val v = if (histStep < 0) "" else Shell.history.back(histStep).orEmpty()
        input.setText(v); input.setSelection(v.length)
    }

    private fun copyAll() {
        val cm = a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("KeepOnGo terminal", Shell.buffer.text()))
        Toast.makeText(a, tr("Copiado"), Toast.LENGTH_SHORT).show()
    }

    /** Colunas e linhas que cabem na área de saída, pela largura real do caractere monoespaçado. */
    private fun fit() {
        val w = scroll.width - out.paddingLeft - out.paddingRight
        val h = scroll.height - out.paddingTop - out.paddingBottom
        if (w <= 0 || h <= 0) return
        val pt = Paint().apply { typeface = Ui.mono; textSize = out.textSize }
        val cw = pt.measureText("M").coerceAtLeast(1f)
        val lh = out.lineHeight.coerceAtLeast(1)
        Shell.resize(TermGeometry.cols(w, cw), TermGeometry.rows(h, lh))
    }

    private fun scrollToEnd() = scroll.post { scroll.fullScroll(View.FOCUS_DOWN); input.requestFocus() }

    private fun render(force: Boolean = false) {
        val b = Shell.buffer
        // Não redesenha enquanto o usuário seleciona texto (perderia a seleção)
        if (!force && out.hasSelection()) return
        if (force || b.version != lastVersion) {
            lastVersion = b.version
            val atEnd = !scroll.canScrollVertically(1)
            out.text = TermGeometry.tail(b.text(), MAX_LINES)
            if (atEnd || force) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        updateMode()
    }

    /** Eco desligado (senha): campo oculto, sem sugestões, e linha fora do histórico. */
    private fun updateMode() {
        val m = Shell.mode()
        val s = m == CommandHistory.MODE_SECRET
        if (s != secret) {
            secret = s
            val base = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            input.inputType = if (s) base or InputType.TYPE_TEXT_VARIATION_PASSWORD else base or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            input.typeface = Ui.mono
            input.hint = if (s) tr("Entrada oculta (senha)") else ""
            modeIcon.icon = if (s) Icon.LOCK else Icon.TERMINAL; modeIcon.color = if (s) Ui.p.accent else Ui.p.muted
            modeIcon.contentDescription = if (s) tr("Entrada oculta (senha)") else tr("Terminal")
        }
        val err = Shell.error
        input.isEnabled = Shell.running
        if (err != null && !Shell.running) input.hint = err
        else if (!Shell.running && Shell.exitCode != null) input.hint = tr("Processo encerrado. Toque em Reiniciar.")
    }

    private val tick = object : Runnable {
        override fun run() { render(); if (view.isAttachedToWindow) a.main.postDelayed(this, 250) }
    }
    private val onShell: () -> Unit = { a.main.post { render() } }
    private var started = false

    override fun setChrome(spec: PaneSpec) {}

    override fun update() {
        if (!started) {
            started = true
            Shell.addListener(onShell)
            // inputType inicial (texto sem sugestões nem aprendizado do teclado)
            input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            input.typeface = Ui.mono
            Thread { Shell.ensure(a); a.main.post { fit(); render(force = true) } }.start()
            a.main.postDelayed(tick, 250)
        }
        render()
    }

    override fun onHidden() { Shell.removeListener(onShell); a.main.removeCallbacks(tick); started = false }

    companion object { const val MAX_LINES = 2000 }
}
