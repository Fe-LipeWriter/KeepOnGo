// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.keepongo.core.*
import dev.keepongo.service.AgentService

/**
 * Agentes e ambiente, sem jargão: cada agente mostra um único próximo passo
 * (Instalar → Entrar → Conectado). O técnico fica recolhido em "Avançado".
 */
class AgentsScreen(private val a: MainActivity) : Screen {
    private val agentsBox = a.vbox()
    /** Título com a engrenagem à direita (celular; em telas largas ela fica na barra lateral). */
    private val gear = a.gearButton()
    private val advanced = a.vbox()
    private var advancedOpen = false
    private var advancedShown = false
    private val rows = HashMap<String, Row>()
    private val tools = ToolsPanel(a)

    init {
        QuotaStore.addListener { if (view.isAttachedToWindow) rows.values.forEach { it.bindQuota() } }
    }

    override val view: View = ScrollView(a).apply {
        isFillViewport = true
        addView(a.vbox(16, 0).apply {
            setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(24))
            addView(a.hbox().apply {
                addView(a.text(tr("Agentes"), T.Display, lines = 1), lp(0, WRAP, 1f).margins(l = a.dp(4)))
                addView(gear, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
            })
            addView(a.text(tr("Entre com as contas e assinaturas que você já usa. Os agentes rodam aqui no celular."),
                T.Body, Ui.p.muted), lp().margins(a.dp(4), a.dp(6), a.dp(4), a.dp(16)))
            addView(agentsBox)
            addView(a.text(tr("Ferramentas de desenvolvimento"), T.Headline), lp().margins(a.dp(4), a.dp(18), 0, a.dp(8)))
            addView(tools.root)
            addView(a.text(tr("Avançado"), T.Label, Ui.p.accent).apply {
                setPadding(a.dp(4), a.dp(20), a.dp(4), a.dp(10))
                onTap { advancedOpen = !advancedOpen; update() }
            })
            addView(advanced)
        })
    }

    override fun update() {
        for (spec in Agents.ALL) {
            val r = rows.getOrPut(spec.id) { Row(spec).also { agentsBox.addView(it.root, lp().margins(b = a.dp(10))) } }
            r.bind()
            if (Agents.ready(a, spec.id)) QuotaStore.refresh(a, spec.id, force = false)
        }
        gear.visibility = if (a.isWide) View.GONE else View.VISIBLE
        tools.bind()
        updateAdvanced()
    }

    // ───────────── cartão de agente ─────────────

    private inner class Row(val spec: AgentSpec) {
        val state = a.text("", T.Caption, Ui.p.muted)
        val actions = a.hbox().apply { gravity = Gravity.CENTER_VERTICAL }
        val bar = ActivityBar(a)
        val quotaRing = QuotaRingView(a).apply {
            background = a.touchable(null, 999f)
            onTap { quotaExpanded = !quotaExpanded; bindQuota() }
        }
        val quotaPanel = QuotaDetailPanel(a)
        var quotaExpanded = false
        val root = a.card(16, 14).apply {
            addView(a.hbox().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Avatar(a, spec.color, spec.glyph, 44))
                addView(a.vbox().apply {
                    addView(a.text(spec.name, T.Headline))
                    addView(state, lp().margins(t = a.dp(3)))
                }, lp(0, WRAP, 1f).margins(l = a.dp(14), r = a.dp(8)))
                addView(actions)
            })
            addView(bar, lp().margins(t = a.dp(12)))
            addView(quotaPanel.root)
        }

        fun bindQuota() {
            val connected = Agents.installed(spec.id) && Agents.connected(a, spec.id)
            if (!connected) {
                quotaPanel.bind(spec, null, false, false)
                return
            }
            val snap = QuotaStore.cached(a, spec.id)
            val loading = QuotaStore.isLoading(spec.id)
            quotaRing.bind(snap?.ringPercent(), loading)
            quotaPanel.bind(spec, snap, loading, quotaExpanded)
        }

        fun bind() {
            val installed = Agents.installed(spec.id)
            val connected = Agents.connected(a, spec.id)
            val installingThis = Bootstrap.running && (Bootstrap.currentAgent == spec.id || spec.id in Bootstrap.queued)
            actions.removeAllViews()
            bar.visibility = View.GONE
            when {
                installingThis -> {
                    val now = Bootstrap.currentAgent == spec.id
                    state.text = if (now) Bootstrap.phase.ifEmpty { tr("Instalando…") } +
                        (if (Bootstrap.progress >= 0) " " + tr("{0}%", I18n.num((Bootstrap.progress * 100).toInt())) else "") else tr("Na fila…")
                    state.setTextColor(Ui.p.accent)
                    bar.visibility = View.VISIBLE
                    bar.progress = if (now) Bootstrap.progress else 0f
                }
                !installed -> {
                    state.text = tr(spec.tagline); state.setTextColor(Ui.p.muted)
                    actions.addView(a.button(tr("Instalar"), Btn.Tonal) {
                        if (Bootstrap.running) Toast.makeText(a, tr("Aguarde a instalação atual"), Toast.LENGTH_SHORT).show()
                        else AgentService.bootstrap(a, listOf(spec.id))
                    })
                }
                !connected -> {
                    state.text = tr("Instalado · falta entrar na sua conta"); state.setTextColor(Ui.p.warn)
                    actions.addView(a.button(tr("Entrar"), Btn.Primary) { a.openLogin(spec.id) })
                }
                else -> {
                    state.text = tr("Conectado · pronto para trabalhar"); state.setTextColor(Ui.p.success)
                    actions.addView(quotaRing, LinearLayout.LayoutParams(a.dp(34), a.dp(34)).apply {
                        gravity = Gravity.CENTER_VERTICAL; marginEnd = a.dp(4)
                    })
                    actions.addView(IconView(a, Icon.MORE, Ui.p.muted, 20).apply {
                        background = a.touchable(null, 999f); contentDescription = tr("Mais opções")
                        onTap { menu(this, spec) }
                    }, LinearLayout.LayoutParams(a.dp(44), a.dp(36)))
                }
            }
            val err = Bootstrap.lastError
            if (!Bootstrap.running && err != null && !installed && err.contains(spec.name)) {
                state.text = err; state.setTextColor(Ui.p.danger)
            }
            bindQuota()
        }
    }

    private fun menu(anchor: View, spec: AgentSpec) {
        val items = ArrayList<MenuItem>()
        if (spec.id == "opencode") items += MenuItem(tr("Adicionar provedor"), tr("OpenAI, Copilot, Anthropic, chave de API…")) { a.openLogin(spec.id) }
        else items += MenuItem(tr("Entrar com outra conta")) { a.openLogin(spec.id) }
        items += MenuItem(tr("Atualizar agente"), tr("Baixa a versão mais recente")) { if (!Bootstrap.running) AgentService.bootstrap(a, listOf(spec.id)) }
        items += MenuItem(if (spec.id == "opencode") tr("Sair de todos os provedores") else tr("Sair da conta"), danger = true) {
            Thread { Agents.logout(a, spec.id); a.runOnUiThread { update() } }.start()
        }
        a.menu(anchor, spec.name, items)
    }

    // ───────────── avançado ─────────────

    private fun updateAdvanced() {
        if (advancedOpen == advancedShown) return // só reconstrói ao abrir/fechar (preserva o foco dos campos)
        advancedShown = advancedOpen
        advanced.removeAllViews()
        if (!advancedOpen) return
        val c = a.card(16, 14)
        // Permissões padrão das tarefas (o mesmo ajuste do chip ◎ no compositor)
        c.addView(a.hbox().apply {
            val label = a.text(Pickers.modeLabel(Pickers.mode(a)), T.Caption, Ui.p.muted)
            addView(a.vbox().apply {
                addView(a.text(tr("Permissões dos agentes"), T.Label))
                addView(label, lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f))
            addView(a.button(tr("Alterar"), Btn.Tonal) {}.also { b -> b.onTap { Pickers.pickMode(a, b) { label.text = Pickers.modeLabel(Pickers.mode(a)) } } })
        })
        c.addView(a.text(tr("O Codex no modo não interativo não pede aprovações: ele sempre age dentro da pasta escolhida."),
            T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
        c.addView(a.text(tr("Chaves de API (opcional)"), T.Label), lp().margins(t = a.dp(18)))
        c.addView(a.text(tr("Só se você não quiser entrar com sua conta. Elas têm prioridade sobre o login."), T.Caption, Ui.p.muted), lp().margins(t = a.dp(2), b = a.dp(6)))
        val keys = a.getSharedPreferences("keys", Context.MODE_PRIVATE)
        for (k in Runtime.KEYS) c.addView(EditText(a).apply {
            hint = k; setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); textSize = 13f; typeface = Ui.mono
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(keys.getString(k, ""))
            setOnFocusChangeListener { _, has -> if (!has) keys.edit().putString(k, text.toString().trim()).apply() }
        })
        c.addView(a.button(tr("Registro técnico do ambiente"), Btn.Ghost) {
            Modal.message(a, tr("Registro do ambiente"), Bootstrap.log.takeLast(80).joinToString("\n"), mono = true)
        }, lp(WRAP).margins(t = a.dp(12)))
        c.addView(a.text(tr("Ambiente: {0}", Runtime.PREFIX), T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
        advanced.addView(c)
    }
}
