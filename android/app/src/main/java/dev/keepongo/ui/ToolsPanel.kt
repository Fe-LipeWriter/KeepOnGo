// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.keepongo.core.*

/**
 * Aba Ferramentas: acesso ao terminal e inventário REAL do ambiente (sem catálogo de instalação).
 * Cada item mostra nome, versão, origem e espaço; itens adicionados podem ser removidos, dependências
 * pedem confirmação com a lista de quem as usa, e componentes essenciais ficam protegidos.
 */
class ToolsPanel(private val a: MainActivity) {
    val root = a.vbox()
    private var loading = false
    private var showDeps = false
    private var showEssential = false

    private var lastKey: List<Any?>? = null

    /** Reconstrói só quando dados ou estado mudaram (a aba chama a cada evento). */
    fun bind() {
        val key = listOf(System.identityHashCode(Tools.cached()), Tools.busy, Tools.lastLine, Tools.lastError,
            showDeps, showEssential, Runtime.isReady(), loading, I18n.lang)
        if (key == lastKey && root.childCount > 0) return
        lastKey = key
        root.removeAllViews()
        root.addView(terminalCard())
        val c = a.card(16, 14)
        val items = Tools.cached()
        if (items == null) {
            c.addView(ActivityBar(a))
            if (!Runtime.isReady()) c.addView(a.text(tr("Disponível depois de instalar o primeiro agente."), T.Caption, Ui.p.muted), lp().margins(t = a.dp(8)))
            else reload()
        } else {
            val g = Tools.groups(items)
            c.addView(a.hbox().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(a.vbox().apply {
                    addView(a.text(tr("Ambiente instalado"), T.Label))
                    addView(a.text(trn(items.size, "{0} componente · {1}", "{0} componentes · {1}", I18n.num(items.size), Attachments.human(g.totalBytes)),
                        T.Caption, Ui.p.muted), lp().margins(t = a.dp(2)))
                }, lp(0, WRAP, 1f))
                addView(IconView(a, Icon.REFRESH, Ui.p.muted, 18).apply {
                    background = a.touchable(null, 999f); contentDescription = tr("Atualizar")
                    onTap { reload(force = true) }
                }, LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
            })
            c.addView(a.text(tr("Inclui o que os agentes ou você instalaram pelo terminal ({0}, {1}, {2}).", "pkg", "npm", "pip"),
                T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
            section(c, tr("Adicionados"), g.added, expanded = true, toggle = null)
            if (g.added.isEmpty()) c.addView(a.text(tr("Nada além do essencial por enquanto."), T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
            section(c, tr("Dependências"), g.deps, showDeps) { showDeps = !showDeps; bind() }
            section(c, tr("Essenciais (protegidos)"), g.essential, showEssential) { showEssential = !showEssential; bind() }
        }
        Tools.lastError?.let { c.addView(a.text(tr("Falha: {0}", it), T.Caption, Ui.p.danger), lp().margins(t = a.dp(10))) }
        root.addView(c, lp().margins(t = a.dp(12)))
        root.visibility = View.VISIBLE
    }

    private fun reload(force: Boolean = false) {
        if (loading || !Runtime.isReady()) return
        loading = true
        Thread { runCatching { Tools.load(a) }; a.runOnUiThread { loading = false; lastKey = null; bind() } }.start()
    }

    private fun terminalCard() = a.card(16, 14).apply {
        addView(a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(IconView(a, Icon.TERMINAL, Ui.p.accent, 20).apply {
                background = a.shape(Ui.p.tint(Ui.p.accent, 0x22), 999f)
            }, LinearLayout.LayoutParams(a.dp(36), a.dp(36)))
            addView(a.vbox().apply {
                addView(a.text(tr("Terminal"), T.Label))
                addView(a.text(tr("Shell no mesmo ambiente dos agentes. Instale o que precisar com {0}.", "pkg install"),
                    T.Caption, Ui.p.muted), lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(8)))
            addView(a.button(tr("Abrir"), Btn.Tonal) { a.openTerminal() }.apply { isEnabled = Runtime.isReady() })
        })
    }

    private fun section(c: LinearLayout, title: String, list: List<InvItem>, expanded: Boolean, toggle: (() -> Unit)?) {
        if (list.isEmpty() && toggle != null) return
        c.addView(a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = a.dp(40)
            addView(a.text("$title · ${I18n.num(list.size)}", T.Label, Ui.p.muted), lp(0, WRAP, 1f))
            if (toggle != null) {
                addView(IconView(a, Icon.CHEVRON, Ui.p.muted, 16).apply { rotation = if (expanded) 90f else 0f },
                    LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
                background = a.touchable(null, 10f)
                contentDescription = title + " · " + (if (expanded) tr("Recolher") else tr("Expandir"))
                onTap { toggle() }
            }
        }, lp().margins(t = a.dp(10)))
        if (!expanded) return
        for (it in list) c.addView(row(it), lp().margins(t = a.dp(4)))
    }

    private fun row(it: InvItem) = a.hbox(0, 6).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(a.vbox().apply {
            addView(a.text(it.name, T.Body, lines = 1).apply { textDirection = View.TEXT_DIRECTION_LTR })
            val size = it.sizeBytes?.let { s -> (if (it.estimated) "~" else "") + Attachments.human(s) } ?: "—"
            val parts = listOfNotNull(it.version.ifBlank { null }, Tools.originLabel(it.origin), size)
            val busy = Tools.busy == it.name
            val sub = when {
                busy -> Tools.lastLine
                it.requiredBy.isNotEmpty() -> parts.joinToString(" · ") + " · " + tr("usado por {0}", it.requiredBy.take(3).joinToString(", ") + if (it.requiredBy.size > 3) "…" else "")
                else -> parts.joinToString(" · ")
            }
            addView(a.text(sub, T.Caption, if (busy) Ui.p.accent else Ui.p.muted, lines = 2), lp().margins(t = a.dp(1)))
        }, lp(0, WRAP, 1f).margins(r = a.dp(8)))
        when {
            it.essential -> addView(IconView(a, Icon.LOCK, Ui.p.muted, 16).apply {
                contentDescription = tr("Essencial: não pode ser removido aqui")
            }, LinearLayout.LayoutParams(a.dp(32), a.dp(32)))
            Tools.busy == it.name -> addView(ActivityBar(a), LinearLayout.LayoutParams(a.dp(32), a.dp(4)))
            Tools.removeCommand(it, false) != null -> addView(IconView(a, Icon.TRASH, Ui.p.muted, 18).apply {
                background = a.touchable(null, 999f); contentDescription = tr("Remover {0}", it.name)
                isEnabled = Tools.busy == null
                onTap(haptic = true) { confirmRemove(it) }
            }, LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
        }
    }

    private fun confirmRemove(it: InvItem) {
        val size = it.sizeBytes?.let { s -> Attachments.human(s) }
        if (it.requiredBy.isNotEmpty()) {
            Modal.confirm(a, tr("Remover {0}?", it.name),
                tr("Estes componentes dependem dele e podem parar de funcionar: {0}.", it.requiredBy.joinToString(", ")),
                tr("Remover mesmo assim"), danger = true) { Tools.remove(a, it, force = true) }
        } else {
            Modal.confirm(a, tr("Remover {0}?", it.name),
                if (size != null) tr("Libera cerca de {0}. Você pode instalar de novo pelo terminal.", size) else tr("Você pode instalar de novo pelo terminal."),
                tr("Remover"), danger = true) { Tools.remove(a, it, force = false) }
        }
    }
}
