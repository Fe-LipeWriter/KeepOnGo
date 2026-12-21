package dev.keepongo.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import dev.keepongo.core.*
import dev.keepongo.service.AgentService
import java.io.File

/** Estado legível de uma conversa (pela sessão mais recente). */
fun statusOf(s: Session): Pair<String, Int> = when (s.status) {
    Status.RUNNING -> "trabalhando" to Ui.p.accent
    Status.WAITING_YOU -> "aguardando você" to Ui.p.warn
    Status.DONE -> "concluída" to Ui.p.success
    Status.FAILED -> "falhou" to Ui.p.danger
    Status.KILLED -> (if (SessionStore.wasResumed(s)) "retomando" else "interrompida") to Ui.p.warn
}

fun ago(ms: Long): String {
    val d = (System.currentTimeMillis() - ms) / 1000
    return when { d < 45 -> "agora"; d < 3600 -> "há ${d / 60} min"; d < 86400 -> "há ${d / 3600} h"; else -> "há ${d / 86400} d" }
}

class TasksScreen(private val a: MainActivity) : Screen {
    private val prefs = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private var data: List<Pair<String, List<Session>>> = emptyList()
    private val list = ListView(a)
    private val subtitle = a.text("", T.Caption, Ui.p.muted)
    private val banners = a.vbox()
    private val empty = buildEmpty()
    private val chips = a.hbox()
    private val folder = a.text("", T.Caption, Ui.p.muted)
    private val modelChip = a.text("", T.Caption, Ui.p.muted)
    private val modeChip = a.text("", T.Caption, Ui.p.muted)
    private val effortChip = a.text("", T.Caption, Ui.p.muted)
    /** Agentes cujo catálogo está sendo atualizado em segundo plano. */
    private val refreshing = HashSet<String>()
    private lateinit var input: EditText
    private val adapter = ConvAdapter()

    override val view: View = a.vbox().apply {
        val header = a.vbox(20, 0).apply {
            setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(6))
            addView(a.text("KeepOnGo", T.Display))
            addView(subtitle, lp().margins(t = a.dp(4)))
        }
        list.apply {
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false; setPadding(a.dp(14), 0, a.dp(14), a.dp(12))
            addHeaderView(header, null, false)
            addHeaderView(banners, null, false)
            addHeaderView(empty, null, false)
            adapter = this@TasksScreen.adapter
        }
        addView(list, lp(h = 0, weight = 1f))
        addView(composer(), lp().margins(a.dp(12), a.dp(4), a.dp(12), a.dp(10)))
    }

    override fun update() {
        data = SessionStore.conversations()
        adapter.notifyDataSetChanged()
        val running = SessionStore.sessions.values.count { it.status == Status.RUNNING }
        subtitle.text = when (running) {
            0 -> if (data.isEmpty()) "Delegue uma tarefa e acompanhe daqui" else "Nenhum agente trabalhando agora"
            1 -> "1 agente trabalhando · continua com a tela bloqueada"
            else -> "$running agentes trabalhando · continuam com a tela bloqueada"
        }
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        updateBanners()
        updateComposer()
    }

    // ───────────── avisos contextuais ─────────────

    private fun updateBanners() {
        banners.removeAllViews()
        val readyAny = Agents.ALL.any { Agents.ready(a, it.id) }
        if (!readyAny) banners.addView(banner("Conecte um agente para começar",
            "Entre com sua conta do Claude, ChatGPT ou Google. Leva um minuto.", "Configurar", Ui.p.accent) { a.goToAgents() })
        val pm = a.getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(a.packageName)) banners.addView(banner("Mantenha os agentes trabalhando",
            "Permita a execução contínua para que as tarefas não parem com a tela bloqueada.", "Permitir", Ui.p.warn) {
            a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}")))
        })
    }

    private fun banner(title: String, body: String, action: String, color: Int, f: () -> Unit) = a.vbox(16, 14).apply {
        background = a.shape(Ui.p.tint(color, 0x1C), 20f)
        addView(a.text(title, T.Headline))
        addView(a.text(body, T.Caption, Ui.p.muted), lp().margins(t = a.dp(4), b = a.dp(10)))
        addView(a.button(action, Btn.Primary, f), lp(WRAP))
    }.let { b -> FrameLayout(a).apply { setPadding(0, 0, 0, a.dp(10)); addView(b) } }

    private fun buildEmpty() = a.vbox(6, 20).apply {
        addView(a.text("O que vamos construir?", T.Title))
        addView(a.text("Descreva a tarefa como falaria com alguém do time. O agente trabalha sozinho, mesmo com o celular no bolso, e avisa quando terminar.",
            T.Body, Ui.p.muted), lp().margins(t = a.dp(6), b = a.dp(14)))
        for (s in listOf("Explique a estrutura deste projeto", "Escreva testes para as funções principais",
                "Encontre e corrija bugs óbvios", "Crie um README claro")) {
            addView(a.text(s, T.Body).apply {
                setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
                background = a.touchable(a.shape(Ui.p.surface, 16f, if (Ui.p.dark) null else Ui.p.outline), 16f)
                onTap { input.setText(s); input.setSelection(s.length); input.requestFocus() }
            }, lp().margins(b = a.dp(8)))
        }
    }

    // ───────────── lista de conversas ─────────────

    private inner class ConvAdapter : BaseAdapter() {
        override fun getCount() = data.size
        override fun getItem(i: Int) = data[i]
        override fun getItemId(i: Int) = data[i].first.hashCode().toLong()
        override fun hasStableIds() = true

        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
            val (_, chain) = data[i]
            val last = chain.last()
            val first = chain.first()
            val spec = Agents.get(last.agent)
            val h = (convert?.tag as? Holder) ?: Holder()
            h.bind(data[i].first, first, last, chain, spec)
            return h.root
        }
    }

    private inner class Holder {
        val avatarBox = FrameLayout(a)
        val title = a.text("", T.Body, lines = 2).apply { typeface = Ui.medium }
        val meta = a.text("", T.Caption, Ui.p.muted, lines = 1)
        val pillBox = FrameLayout(a)
        val bar = ActivityBar(a)
        var key = ""
        val root: View = FrameLayout(a).apply {
            setPadding(0, 0, 0, a.dp(10))
            addView(a.vbox(14, 14).apply {
                background = a.touchable(a.shape(Ui.p.surface, 20f, if (Ui.p.dark) null else Ui.p.outline))
                addView(a.hbox().apply {
                    gravity = Gravity.TOP
                    addView(avatarBox)
                    addView(a.vbox().apply {
                        addView(title)
                        addView(meta, lp().margins(t = a.dp(6)))
                    }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(8)))
                    addView(pillBox)
                })
                addView(bar, lp().margins(t = a.dp(12)))
                onTap { a.openConversation(key) }
                // Pressionar e segurar: menu da conversa (renomear, excluir)
                setOnLongClickListener { v -> performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); convMenu(v, key); true }
            })
            tag = this@Holder
        }

        fun bind(k: String, first: Session, last: Session, chain: List<Session>, spec: AgentSpec?) {
            key = k
            avatarBox.removeAllViews()
            avatarBox.addView(Avatar(a, spec?.color ?: Ui.p.accent, spec?.glyph ?: "?", 38).apply { live = last.status == Status.RUNNING })
            title.text = SessionStore.title(k) ?: first.prompt
            val tools = chain.sumOf { s -> s.cards.count { it.kind == "tool" } }
            val files = chain.flatMap { s -> s.cards.filter { it.kind == "file" }.map { it.body } }.toSet().size
            val usedModel = (last.modelUsed ?: last.model)?.let { Catalog.displayName(a, last.agent, it) }
            val parts = mutableListOf(Agents.name(last.agent) + (usedModel?.let { " · $it" } ?: ""), ago(last.lastEventMs))
            if (tools > 0) parts += "$tools ações"
            if (files > 0) parts += "$files arquivos"
            val cost = chain.sumOf { it.costUsd }
            if (cost > 0.0005) parts += "US$ %.2f".format(cost)
            meta.text = parts.joinToString(" · ")
            pillBox.removeAllViews()
            val (label, color) = statusOf(last)
            pillBox.addView(a.pill(label, color))
            bar.visibility = if (last.status == Status.RUNNING) View.VISIBLE else View.GONE
        }
    }

    /** Menu da conversa na lista (pressionar e segurar o cartão). */
    private fun convMenu(anchor: View, key: String) {
        val chain = SessionStore.conversation(key)
        val last = chain.lastOrNull() ?: return
        val live = chain.any { it.status == Status.RUNNING || it.status == Status.WAITING_YOU }
        a.menu(anchor, SessionStore.title(key) ?: last.prompt.take(48), listOf(
            MenuItem("Abrir") { a.openConversation(key) },
            MenuItem("Renomear") { Pickers.ask(a, "Nome da conversa", SessionStore.title(key) ?: chain.first().prompt.take(60)) { SessionStore.rename(key, it) } },
            MenuItem("Permissões: ${Pickers.modeLabel(Pickers.convMode(a, key, last))}", if (live) "Muda agora, sem interromper" else "Para as próximas mensagens") {
                Pickers.pickMode(a, anchor, Pickers.convMode(a, key, last), "Permissões desta conversa", null) { m -> Pickers.setConvMode(a, key, last, m) }
            },
            MenuItem("Excluir", (if (live) "Encerra o agente, sem retomada. " else "") + "Os arquivos do projeto ficam", danger = true) {
                a.menu(anchor, "Excluir esta conversa?", listOf(
                    MenuItem("Excluir", "O histórico desta conversa será apagado do app", danger = true) { AgentService.deleteConversation(a, key) },
                    MenuItem("Cancelar") {}))
            }))
    }

    // ───────────── compositor ─────────────

    private fun composer() = a.vbox(12, 10).apply {
        background = a.shape(Ui.p.surface, 26f, Ui.p.outline)
        elevation = a.dpf(6f)
        addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        input = EditText(a).apply {
            hint = "Descreva a tarefa…"; setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text)
            textSize = 16f; typeface = Ui.regular; background = null
            setPadding(a.dp(4), a.dp(8), a.dp(4), a.dp(8)); maxLines = 6; minLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        addView(input, lp())
        addView(a.hbox().apply {
            // Pasta, modelo e permissões: um toque cada, sempre visíveis
            addView(HorizontalScrollView(a).apply {
                isHorizontalScrollBarEnabled = false
                addView(a.hbox().apply {
                    for ((chip, act) in listOf<Pair<TextView, () -> Unit>>(folder to { pickFolder() },
                            modelChip to { selectedAgent()?.let { ag -> Pickers.pickModel(a, modelChip, Pickers.Defaults(ag)) { updateComposer() } } },
                            effortChip to { selectedAgent()?.let { ag -> Pickers.pickEffort(a, effortChip, Pickers.Defaults(ag), done = { updateComposer() }) } },
                            modeChip to { Pickers.pickMode(a, modeChip) { updateComposer() } })) {
                        addView(chip.apply {
                            setPadding(a.dp(10), a.dp(6), a.dp(10), a.dp(6)); maxLines = 1
                            background = a.touchable(a.shape(Ui.p.surface2, 999f), 999f)
                            onTap { act() }
                        }, lp(WRAP).margins(r = a.dp(6)))
                    }
                })
            }, lp(0, WRAP, 1f))
            addView(a.text("↑", T.Title, Ui.p.onAccent).apply {
                gravity = Gravity.CENTER
                background = a.touchable(a.gradient(), 999f)
                onTap(haptic = true) { send() }
            }, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
        }, lp().margins(t = a.dp(4)))
    }

    private fun selectedAgent(): String? {
        val ready = Agents.ALL.filter { Agents.ready(a, it.id) }.map { it.id }
        val saved = prefs.getString("agent", null)
        return if (saved in ready) saved else ready.firstOrNull()
    }

    private fun updateComposer() {
        chips.removeAllViews()
        val sel = selectedAgent()
        for (spec in Agents.ALL) {
            val ready = Agents.ready(a, spec.id)
            val on = spec.id == sel
            chips.addView(a.hbox(10, 6).apply {
                background = a.touchable(a.shape(if (on) Ui.p.tint(spec.color, 0x2A) else Ui.p.surface2, 999f,
                    if (on) spec.color else null), 999f)
                addView(Avatar(a, spec.color, spec.glyph, 20))
                addView(a.text(spec.name, T.Label, if (ready) Ui.p.text else Ui.p.muted), lp(WRAP).margins(l = a.dp(6)))
                if (!ready) addView(a.text("  configurar", T.Caption, Ui.p.accent))
                onTap { if (ready) { prefs.edit().putString("agent", spec.id).apply(); updateComposer() } else a.goToAgents() }
            }, lp(WRAP).margins(r = a.dp(6)))
        }
        val repo = prefs.getString("cwd", Runtime.projectsDir().path)!!
        folder.text = "▸ " + (if (repo == Runtime.projectsDir().path) "projects" else File(repo).name)
        modelChip.text = "◆ " + (sel?.let { Pickers.modelLabel(a, it) } ?: "Modelo")
        // Esforço só aparece se o modelo escolhido declara níveis (Gemini não declara)
        val ec = sel?.let { Pickers.effortChip(a, it) }
        effortChip.visibility = if (ec == null) View.GONE else View.VISIBLE
        effortChip.text = "⚡ " + (ec ?: "")
        // Catálogo vencido: atualiza em segundo plano, sem travar a interface
        if (sel != null && Catalog.stale(a, sel) && refreshing.add(sel)) Thread {
            Catalog.refresh(a, sel)
            a.runOnUiThread { refreshing.remove(sel); updateComposer() }
        }.start()
        val m = Pickers.mode(a)
        modeChip.text = when (m) { "ask" -> "◎ Perguntar"; "edits" -> "◎ Edições livres"; else -> "◎ Autonomia" }
        modeChip.setTextColor(if (m == "auto") Ui.p.warn else Ui.p.muted)
    }

    private fun send() {
        val p = input.text.toString().trim()
        if (p.isEmpty()) { input.requestFocus(); return }
        val agent = selectedAgent() ?: run { a.goToAgents(); return }
        val repo = prefs.getString("cwd", Runtime.projectsDir().path)!!
        File(repo).mkdirs()
        AgentService.start(a, agent, p, repo)
        input.setText("")
        Toast.makeText(a, "${Agents.name(agent)} começou a trabalhar", Toast.LENGTH_SHORT).show()
    }

    /** Pastas de projeto em ~/projects, com opção de criar ou clonar. */
    /** Pasta de trabalho: projetos do app, armazenamento interno (com permissão) ou clonar um repositório. */
    private fun pickFolder() {
        a.menu(folder, "Pasta do projeto", listOf(
            MenuItem("Escolher pasta…", "Projetos do app ou armazenamento interno") { Pickers.pickFolder(a) { setCwd(it) } },
            MenuItem("Clonar repositório Git", "Baixa para ~/projects") { Pickers.ask(a, "URL do repositório", "https://github.com/") { url -> clone(url) } }))
    }

    private fun setCwd(f: File) { prefs.edit().putString("cwd", f.path).apply(); updateComposer() }

    private fun ask(title: String, hint: String, f: (String) -> Unit) {
        val e = EditText(a).apply { this.hint = hint; setSingleLine() }
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_DayNight).setTitle(title).setView(FrameLayout(a).apply {
            setPadding(a.dp(20), a.dp(8), a.dp(20), 0); addView(e)
        }).setPositiveButton("OK") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let(f) }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun clone(url: String) {
        val name = url.trimEnd('/').substringAfterLast('/').removeSuffix(".git").ifEmpty { "repo" }
        val dest = File(Runtime.projectsDir(), name)
        Toast.makeText(a, "Clonando $name…", Toast.LENGTH_SHORT).show()
        Thread {
            val out = StringBuilder()
            val code = runCatching { Runtime.shell(a, "git clone --depth 50 '${url.replace("'", "")}' '${dest.path}' 2>&1") { out.appendLine(it) } }.getOrDefault(-1)
            a.runOnUiThread {
                if (code == 0) { setCwd(dest); Toast.makeText(a, "$name pronto", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(a, "Falha ao clonar: ${out.lines().lastOrNull { it.isNotBlank() } ?: code}", Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
