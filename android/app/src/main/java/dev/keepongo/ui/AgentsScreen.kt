package dev.keepongo.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*
import dev.keepongo.core.*
import dev.keepongo.service.AgentService

/**
 * Agentes e ambiente, sem jargão: cada agente mostra um único próximo passo
 * (Instalar → Entrar → Conectado). O técnico fica recolhido em "Avançado".
 */
class AgentsScreen(private val a: MainActivity) : Screen {
    private val prefs = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private val agentsBox = a.vbox()
    private val bgBox = a.vbox()
    private val advanced = a.vbox()
    private var advancedOpen = false
    private var advancedShown = false
    private val rows = HashMap<String, Row>()
    private val tools = ToolsPanel(a)

    override val view: View = ScrollView(a).apply {
        isFillViewport = true
        addView(a.vbox(16, 0).apply {
            setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(24))
            addView(a.text("Agentes", T.Display), lp().margins(l = a.dp(4)))
            addView(a.text("Entre com as contas e assinaturas que você já usa. Os agentes rodam aqui no celular.",
                T.Body, Ui.p.muted), lp().margins(a.dp(4), a.dp(6), a.dp(4), a.dp(16)))
            addView(agentsBox)
            addView(a.text("Execução contínua", T.Headline), lp().margins(a.dp(4), a.dp(18), 0, a.dp(8)))
            addView(bgBox)
            addView(a.text("Ferramentas de desenvolvimento", T.Headline), lp().margins(a.dp(4), a.dp(18), 0, a.dp(8)))
            addView(tools.root)
            addView(a.text("Avançado", T.Label, Ui.p.accent).apply {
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
        }
        updateBackground()
        tools.bind()
        updateAdvanced()
    }

    // ───────────── cartão de agente ─────────────

    private inner class Row(val spec: AgentSpec) {
        val state = a.text("", T.Caption, Ui.p.muted)
        val actions = a.hbox()
        val bar = ActivityBar(a)
        val root = a.card(16, 14).apply {
            addView(a.hbox().apply {
                addView(Avatar(a, spec.color, spec.glyph, 44))
                addView(a.vbox().apply {
                    addView(a.text(spec.name, T.Headline))
                    addView(state, lp().margins(t = a.dp(3)))
                }, lp(0, WRAP, 1f).margins(l = a.dp(14), r = a.dp(8)))
                addView(actions)
            })
            addView(bar, lp().margins(t = a.dp(12)))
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
                    state.text = if (now) Bootstrap.phase.ifEmpty { "Instalando…" } +
                        (if (Bootstrap.progress >= 0) " ${(Bootstrap.progress * 100).toInt()}%" else "") else "Na fila…"
                    state.setTextColor(Ui.p.accent)
                    bar.visibility = View.VISIBLE
                    bar.progress = if (now) Bootstrap.progress else 0f
                }
                !installed -> {
                    state.text = spec.tagline; state.setTextColor(Ui.p.muted)
                    actions.addView(a.button("Instalar", Btn.Tonal) {
                        if (Bootstrap.running) Toast.makeText(a, "Aguarde a instalação atual", Toast.LENGTH_SHORT).show()
                        else AgentService.bootstrap(a, listOf(spec.id))
                    })
                }
                !connected -> {
                    state.text = "Instalado · falta entrar na sua conta"; state.setTextColor(Ui.p.warn)
                    actions.addView(a.button("Entrar", Btn.Primary) { a.openLogin(spec.id) })
                }
                else -> {
                    state.text = "Conectado · pronto para trabalhar"; state.setTextColor(Ui.p.success)
                    actions.addView(a.text("⋯", T.Title, Ui.p.muted).apply {
                        setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4)); background = a.touchable(null, 999f)
                        onTap { menu(this, spec) }
                    })
                }
            }
            val err = Bootstrap.lastError
            if (!Bootstrap.running && err != null && !installed && err.contains(spec.name)) {
                state.text = err; state.setTextColor(Ui.p.danger)
            }
        }
    }

    private fun menu(anchor: View, spec: AgentSpec) {
        val items = ArrayList<MenuItem>()
        if (spec.id == "opencode") items += MenuItem("Adicionar provedor", "OpenAI, Copilot, Anthropic, chave de API…") { a.openLogin(spec.id) }
        else items += MenuItem("Entrar com outra conta") { a.openLogin(spec.id) }
        items += MenuItem("Atualizar agente", "Baixa a versão mais recente") { if (!Bootstrap.running) AgentService.bootstrap(a, listOf(spec.id)) }
        items += MenuItem(if (spec.id == "opencode") "Sair de todos os provedores" else "Sair da conta", danger = true) {
            Thread { Agents.logout(a, spec.id); a.runOnUiThread { update() } }.start()
        }
        a.menu(anchor, spec.name, items)
    }

    // ───────────── execução contínua ─────────────

    private fun updateBackground() {
        bgBox.removeAllViews()
        val c = a.card(16, 14)
        val pm = a.getSystemService(PowerManager::class.java)
        val battery = pm.isIgnoringBatteryOptimizations(a.packageName)
        val notif = Build.VERSION.SDK_INT < 33 ||
            a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        c.addView(check("Bateria sem restrições", "Os agentes seguem com a tela bloqueada", battery, "Permitir") {
            a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}")))
        })
        c.addView(check("Notificações", "Progresso, conclusões e retomadas", notif, "Ativar") {
            a.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName))
        }, lp().margins(t = a.dp(12)))
        c.addView(check("Retomar tarefas interrompidas", "Se o sistema encerrar um agente, ele continua sozinho",
            prefs.getBoolean("auto_resume", true), null, toggle = { v -> prefs.edit().putBoolean("auto_resume", v).apply() }),
            lp().margins(t = a.dp(12)))
        val vendor = Build.MANUFACTURER.lowercase()
        val tip = when {
            vendor.contains("xiaomi") || vendor.contains("redmi") || vendor.contains("poco") ->
                "No Xiaomi: em Informações do app, ative \"Início automático\" e escolha \"Sem restrições\" em Economia de bateria."
            vendor.contains("samsung") -> "No Samsung: em Bateria do app, escolha \"Sem restrições\" e tire o KeepOnGo de \"Apps em suspensão\"."
            vendor.contains("huawei") || vendor.contains("honor") -> "No Huawei/Honor: em Inicialização de apps, gerencie o KeepOnGo manualmente."
            else -> null
        }
        if (tip != null) {
            c.addView(a.text(tip, T.Caption, Ui.p.muted), lp().margins(t = a.dp(14)))
            c.addView(a.button("Abrir ajustes do app", Btn.Tonal) {
                a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
            }, lp(WRAP).margins(t = a.dp(10)))
        }
        bgBox.addView(c)
    }

    private fun check(title: String, sub: String, ok: Boolean, action: String?, toggle: ((Boolean) -> Unit)? = null, f: () -> Unit = {}) =
        a.hbox().apply {
            addView(a.text(if (ok) "✓" else "!", T.Headline, if (ok) Ui.p.success else Ui.p.warn).apply {
                gravity = android.view.Gravity.CENTER
                background = a.shape(Ui.p.tint(if (ok) Ui.p.success else Ui.p.warn, 0x22), 999f)
            }, LinearLayout.LayoutParams(a.dp(32), a.dp(32)))
            addView(a.vbox().apply {
                addView(a.text(title, T.Label)); addView(a.text(sub, T.Caption, Ui.p.muted), lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(8)))
            when {
                toggle != null -> addView(Switch(a).apply { isChecked = ok; setOnCheckedChangeListener { _, v -> toggle(v); update() } })
                !ok && action != null -> addView(a.button(action, Btn.Tonal, f))
            }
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
                addView(a.text("Permissões dos agentes", T.Label))
                addView(label, lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f))
            addView(a.button("Alterar", Btn.Tonal) {}.also { b -> b.onTap { Pickers.pickMode(a, b) { label.text = Pickers.modeLabel(Pickers.mode(a)) } } })
        })
        c.addView(a.text("O Codex no modo não interativo não pede aprovações: ele sempre age dentro da pasta escolhida.",
            T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
        c.addView(a.text("Chaves de API (opcional)", T.Label), lp().margins(t = a.dp(18)))
        c.addView(a.text("Só se você não quiser entrar com sua conta. Elas têm prioridade sobre o login.", T.Caption, Ui.p.muted), lp().margins(t = a.dp(2), b = a.dp(6)))
        val keys = a.getSharedPreferences("keys", Context.MODE_PRIVATE)
        for (k in Runtime.KEYS) c.addView(EditText(a).apply {
            hint = k; setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); textSize = 13f; typeface = Ui.mono
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(keys.getString(k, ""))
            setOnFocusChangeListener { _, has -> if (!has) keys.edit().putString(k, text.toString().trim()).apply() }
        })
        c.addView(a.button("Registro técnico do ambiente", Btn.Ghost) {
            AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_DayNight).setTitle("Registro")
                .setMessage(Bootstrap.log.takeLast(80).joinToString("\n").ifEmpty { "Vazio" }).setPositiveButton("Fechar", null).show()
        }, lp(WRAP).margins(t = a.dp(12)))
        c.addView(a.text("Ambiente: ${Runtime.PREFIX}", T.Caption, Ui.p.muted), lp().margins(t = a.dp(6)))
        advanced.addView(c)
    }
}
