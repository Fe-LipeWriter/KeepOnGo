// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.view.View
import android.widget.LinearLayout
import dev.keepongo.core.*

/** Cartão "Ferramentas": conjuntos instaláveis sob demanda, com tamanho e um botão cada. */
class ToolsPanel(private val a: MainActivity) {
    val root = a.vbox()
    private var loading = false

    fun bind() {
        root.removeAllViews()
        val c = a.card(16, 14)
        c.addView(a.text(tr("Instale só o que seus projetos usam. Os agentes também podem instalar sozinhos com o comando {0} (ex.: {1}).", "pkg", "pkg install python"),
            T.Caption, Ui.p.muted))
        val packs = Tools.cached()
        if (packs == null) {
            c.addView(ActivityBar(a), lp().margins(t = a.dp(12)))
            if (!loading && Runtime.isReady()) { loading = true; Thread { runCatching { Tools.load(a) }; a.runOnUiThread { loading = false; bind() } }.start() }
            if (!Runtime.isReady()) c.addView(a.text(tr("Disponível depois de instalar o primeiro agente."), T.Caption, Ui.p.muted), lp().margins(t = a.dp(8)))
        } else for (p in packs) {
            val row = a.hbox().apply {
                addView(a.vbox().apply {
                    addView(a.text(p.name, T.Label))
                    val busy = Tools.busy == p.id
                    val sub = when {
                        busy -> Tools.lastLine
                        p.installed -> tr("Instalado · {0}", p.packages.joinToString(" "))
                        p.downloadMb != null -> "~" + I18n.num(p.downloadMb) + " MB · " + p.packages.joinToString(" ")
                        else -> p.packages.joinToString(" ")
                    }
                    addView(a.text(sub, T.Caption, if (busy) Ui.p.accent else Ui.p.muted, lines = 2), lp().margins(t = a.dp(2)))
                }, lp(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).margins(r = a.dp(8)))
                when {
                    Tools.busy == p.id -> addView(a.text("…", T.Title, Ui.p.accent))
                    p.installed -> addView(a.button(tr("Remover"), Btn.Ghost) { Tools.run(a, "remove", p.id) }.apply { isEnabled = Tools.busy == null })
                    else -> addView(a.button(tr("Instalar"), Btn.Tonal) { Tools.run(a, "install", p.id) }.apply { isEnabled = Tools.busy == null })
                }
            }
            c.addView(row, lp().margins(t = a.dp(12)))
        }
        Tools.lastError?.let { c.addView(a.text(tr("Falha: {0}", it), T.Caption, Ui.p.danger), lp().margins(t = a.dp(10))) }
        root.addView(c)
        root.visibility = View.VISIBLE
    }
}
