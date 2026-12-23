// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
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
    Status.RUNNING -> tr("trabalhando") to Ui.p.accent
    Status.WAITING_YOU -> tr("aguardando você") to Ui.p.warn
    Status.DONE -> tr("concluída") to Ui.p.success
    Status.FAILED -> tr("falhou") to Ui.p.danger
    Status.KILLED -> when {
        SessionStore.isResuming(s.id) -> tr("retomando") to Ui.p.accent
        SessionStore.resumeError(s.id) != null -> tr("falha na retomada") to Ui.p.danger
        else -> tr("interrompida") to Ui.p.warn
    }
}

/** Tempo relativo no idioma da interface (mesmas regras do painel de cotas). */
fun ago(ms: Long): String = QuotaLogic.formatAge(ms, System.currentTimeMillis())

/** Medidas padronizadas dos chips do compositor (dp). */
const val CHIP_H = 34
const val CHIP_GAP = 6

class TasksScreen(private val a: MainActivity) : Screen {
    private val prefs = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private val subtitle = a.text("", T.Caption, Ui.p.muted)
    private val banners = a.vbox()
    private val emptyTitle = a.text("", T.Title)
    private val emptyBody = a.text("", T.Body, Ui.p.muted)
    private val emptySuggestions = a.vbox()
    private val empty = buildEmpty()
    /** Agentes: linha rolável (celular) ou com quebra (telas largas: todos visíveis). */
    private val chipsLine = a.hbox()
    private val chipsFlow = FlowRow(a)
    private val chipsScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(chipsLine) }
    private val agentsHolder = FrameLayout(a)
    /** Seletor de agente condensado (pouca altura): um chip que abre a lista de todos os agentes. */
    private val agentChip = a.text("", T.Caption, Ui.p.text).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(170); visibility = View.GONE }
    private lateinit var sendBtn: View
    /** Anexos da nova tarefa. */
    val attach = AttachBar(a, "task")
    private val bannerHost = FrameLayout(a)
    /**
     * Contêiner do estado vazio (0.7.4r2). O ListView mede e posiciona cabeçalhos mesmo com visibility=GONE:
     * o convite oculto (título + 4 sugestões) reservava centenas de dp acima das conversas e, na lista lateral
     * do modo horizontal, empurrava os cartões para a parte inferior. Agora o conteúdo é inserido/removido
     * deste contêiner, que fica com altura 0 quando vazio.
     */
    private val emptyHost = FrameLayout(a)
    private var tight = false
    private val fitListener = View.OnLayoutChangeListener { v, _, top, _, bottom, _, oTop, _, oBottom ->
        if (bottom - top != oBottom - oTop) v.post { fitTo(v.height) }
    }

    private val folder = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(120)
    }
    private val modelChip = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(220)
    }
    private val modeChip = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(170)
    }
    private val effortChip = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(190)
    }
    /** Agentes cujo catálogo está sendo atualizado em segundo plano. */
    private val refreshing = HashSet<String>()
    lateinit var input: EditText
        private set

    /** Lista unificada de pastas e conversas (mesma instância no celular e na barra lateral). */
    val org = OrgList(a) { v, key -> convMenu(v, key) }
    /** Busca de sessões + "Nova pasta". */
    val searchRow: View
    private val search = EditText(a)
    /** Compositor de tarefas (embaixo no celular; na área central em telas largas). */
    val composerBox: View = composer()
    private val header = a.vbox(20, 0).apply {
        setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(6))
        // Título com a engrenagem das configurações à direita, alinhada a ele
        addView(a.hbox().apply {
            addView(a.text("KeepOnGo", T.Display, lines = 1), lp(0, WRAP, 1f))
            addView(a.gearButton(), LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
        })
        addView(subtitle, lp().margins(t = a.dp(2)))
    }
    private var wide = false

    init {
        searchRow = a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(search.apply {
                hint = tr("Buscar sessões"); setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); textSize = 14f; typeface = Ui.regular
                maxLines = 1; inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9))
                background = a.shape(Ui.p.surface, 999f, Ui.p.outline)
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(e: android.text.Editable?) { org.query = e?.toString().orEmpty(); org.update(); updateEmptyState() }
                    override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                    override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                })
            }, lp(0, WRAP, 1f))
            addView(a.text(tr("Pasta"), T.Label, Ui.p.accent, lines = 1).apply {
                leadingIcon(Icon.PLUS, Ui.p.accent, 14, 4)
                gravity = Gravity.CENTER; setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9))
                background = a.touchable(a.shape(Ui.p.tint(Ui.p.accent, 0x16), 999f, Ui.p.tint(Ui.p.accent, 0x44)), 999f)
                contentDescription = tr("Nova pasta")
                onTap(haptic = true) { FoldersUI.create(a) { org.update() } }
            }, lp(WRAP).margins(l = a.dp(8)))
        }
        bannerHost.addView(banners)
        org.addHeader(bannerHost)
        org.addHeader(emptyHost)
    }

    /** Celular (uma coluna): cabeçalho, busca, lista e compositor. */
    override val view: View = a.vbox().apply { addOnLayoutChangeListener(fitListener) }

    var searchText: String
        get() = search.text.toString()
        set(v) { if (v != search.text.toString()) search.setText(v) }

    /** Remonta as partes para a composição atual (sem recriar Views: estado, textos, anexos e rolagem continuam). */
    fun useWide(isWide: Boolean, low: Boolean = false, sidebar: LinearLayout? = null) {
        wide = isWide
        for (v in listOf(header, searchRow, org.view, composerBox, banners)) (v.parent as? ViewGroup)?.removeView(v)
        (view as LinearLayout).removeAllViews()
        org.dense = isWide
        // Agentes: no celular, linha rolável (como antes); em telas largas, todos visíveis com quebra de linha
        agentsHolder.removeAllViews(); (chipsScroll.parent as? ViewGroup)?.removeView(chipsScroll); (chipsFlow.parent as? ViewGroup)?.removeView(chipsFlow)
        agentsHolder.addView(if (isWide) chipsFlow else chipsScroll)
        composerBox.elevation = if (isWide) 0f else a.dpf(6f)
        if (!isWide) {
            bannerHost.addView(banners)
            org.setPadding(a.dp(14), a.dp(12))
            header.setPadding(a.dp(20), a.dp(if (low) 8 else 18), a.dp(20), a.dp(if (low) 2 else 6))
            view.addView(header)
            view.addView(searchRow, lp().margins(a.dp(14), a.dp(2), a.dp(14), a.dp(if (low) 6 else 10)))
            view.addView(org.view, lp(h = 0, weight = 1f))
            view.addView(composerBox, lp().margins(a.dp(12), a.dp(4), a.dp(12), a.dp(if (low) 6 else 10)))
        } else if (sidebar != null) {
            org.setPadding(a.dp(10), a.dp(12))
            sidebar.addView(searchRow, lp().margins(a.dp(12), a.dp(2), a.dp(12), a.dp(8)))
            sidebar.addView(org.view, lp(h = 0, weight = 1f))
        }
        updateComposer()
        org.update()
    }

    /**
     * Ajusta o compositor à altura realmente disponível (muda com o teclado, multijanela e rotação):
     * com pouco espaço os agentes viram um seletor único e o campo mostra menos linhas, sem esconder controles.
     */
    private fun fitTo(heightPx: Int) {
        val hDp = (heightPx / a.resources.displayMetrics.density).toInt()
        if (hDp <= 0) return
        val t = Adaptive.tightComposer(hDp)
        val lines = Adaptive.inputLines(hDp)
        if (t == tight && input.maxLines == lines) return
        tight = t
        input.maxLines = lines
        agentsHolder.visibility = if (t) View.GONE else View.VISIBLE
        agentChip.visibility = if (t) View.VISIBLE else View.GONE
    }

    override fun update() {
        org.update()
        val running = SessionStore.sessions.values.count { it.status == Status.RUNNING }
        val all = SessionStore.conversations()
        subtitle.text = when {
            running == 0 -> if (all.isEmpty()) tr("Delegue uma tarefa e acompanhe daqui") else tr("Nenhum agente trabalhando agora")
            else -> trn(running, "{0} agente trabalhando · continua com a tela bloqueada", "{0} agentes trabalhando · continuam com a tela bloqueada")
        }
        updateEmptyState()
        updateBanners()
        updateComposer()
    }

    private fun updateEmptyState() {
        val none = org.isEmpty
        // Em telas largas o convite "O que vamos construir?" fica na área central (newTaskPane)
        val show = Lists.showEmpty(none, wide, search.text.isEmpty())
        if (show && empty.parent == null) emptyHost.addView(empty)
        else if (!show && empty.parent != null) emptyHost.removeView(empty)
        when {
            search.text.isNotBlank() -> { emptyTitle.text = tr("Nada encontrado"); emptyBody.text = tr("Nenhuma conversa corresponde à busca."); emptySuggestions.visibility = View.GONE }
            else -> {
                emptyTitle.text = tr("O que vamos construir?")
                emptyBody.text = tr("Descreva a tarefa como falaria com alguém do time. O agente trabalha sozinho, mesmo com o celular no bolso, e avisa quando terminar.")
                emptySuggestions.visibility = View.VISIBLE
            }
        }
    }

    /** Área central "Nova tarefa" (telas largas): convite + sugestões + compositor. */
    fun newTaskPane(): View {
        (composerBox.parent as? ViewGroup)?.removeView(composerBox)
        (banners.parent as? ViewGroup)?.removeView(banners)
        val low = a.resources.configuration.screenHeightDp < Adaptive.LOW_HEIGHT
        val side = if (low) 16 else 28
        return a.vbox().apply {
            addOnLayoutChangeListener(fitListener)
            addView(ScrollView(a).apply {
                isVerticalScrollBarEnabled = false
                addView(a.vbox(side, if (low) 12 else 24).apply {
                    addView(banners)
                    addView(a.text(tr("Nova tarefa"), if (low) T.Title else T.Display))
                    addView(a.text(subtitle.text, T.Caption, Ui.p.muted), lp().margins(t = a.dp(4), b = a.dp(if (low) 8 else 18)))
                    addView(a.text(tr("Descreva a tarefa como falaria com alguém do time. O agente trabalha sozinho, mesmo com a tela bloqueada, e avisa quando terminar."), T.Body, Ui.p.muted))
                    for (s in suggestions) addView(a.text(s, T.Body).apply {
                        setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
                        background = a.touchable(a.shape(Ui.p.surface, 16f, if (Ui.p.dark) null else Ui.p.outline), 16f)
                        onTap { input.setText(s); input.setSelection(s.length); input.requestFocus() }
                    }, lp().margins(t = a.dp(8)))
                })
            }, lp(h = 0, weight = 1f))
            addView(composerBox, lp().margins(a.dp(side - 6), a.dp(4), a.dp(side - 6), a.dp(if (low) 6 else 14)))
        }
    }

    // ───────────── avisos contextuais ─────────────

    private fun updateBanners() {
        banners.removeAllViews()
        val readyAny = Agents.ALL.any { Agents.ready(a, it.id) }
        if (!readyAny) banners.addView(banner(tr("Conecte um agente para começar"),
            tr("Entre com sua conta do Claude, ChatGPT ou Google. Leva um minuto."), tr("Configurar"), Ui.p.accent) { a.goToAgents() })
        val pm = a.getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(a.packageName)) banners.addView(banner(tr("Mantenha os agentes trabalhando"),
            tr("Permita a execução contínua para que as tarefas não parem com a tela bloqueada."), tr("Permitir"), Ui.p.warn) {
            a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}")))
        })
    }

    private fun banner(title: String, body: String, action: String, color: Int, f: () -> Unit) = a.vbox(16, 14).apply {
        background = a.shape(Ui.p.tint(color, 0x1C), 20f)
        addView(a.text(title, T.Headline))
        addView(a.text(body, T.Caption, Ui.p.muted), lp().margins(t = a.dp(4), b = a.dp(10)))
        addView(a.button(action, Btn.Primary, f), lp(WRAP))
    }.let { b -> FrameLayout(a).apply { setPadding(0, 0, 0, a.dp(10)); addView(b) } }

    private val suggestions get() = listOf(tr("Explique a estrutura deste projeto"), tr("Escreva testes para as funções principais"),
        tr("Encontre e corrija bugs óbvios"), tr("Crie um README claro"))

    private fun buildEmpty() = a.vbox(6, 20).apply {
        addView(emptyTitle)
        addView(emptyBody, lp().margins(t = a.dp(6)))
        addView(emptySuggestions, lp().margins(t = a.dp(14)))
        for (s in suggestions) {
            emptySuggestions.addView(a.text(s, T.Body).apply {
                setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
                background = a.touchable(a.shape(Ui.p.surface, 16f, if (Ui.p.dark) null else Ui.p.outline), 16f)
                onTap { input.setText(s); input.setSelection(s.length); input.requestFocus() }
            }, lp().margins(b = a.dp(8)))
        }
    }

    /** Menu ⋯ da conversa na lista. */
    private fun convMenu(anchor: View, key: String) {
        val chain = SessionStore.conversation(key)
        val last = chain.lastOrNull() ?: return
        val live = chain.any { it.status == Status.RUNNING || it.status == Status.WAITING_YOU }
        val folderName = FoldersUI.name(SessionStore.folderOf(key))
        a.menu(anchor, SessionStore.title(key) ?: last.prompt.take(48), listOf(
            MenuItem(tr("Abrir")) { a.openConversation(key) },
            MenuItem(tr("Pasta: {0}", folderName ?: tr("Nenhuma")), tr("Mover, retirar ou criar pasta · também: segure e arraste")) {
                FoldersUI.pick(a, anchor, key) { org.update() }
            },
            MenuItem(tr("Renomear")) {
                Modal.input(a, tr("Renomear conversa"), tr("Muda só o rótulo; histórico e execução continuam."),
                    initial = SessionStore.title(key) ?: chain.first().prompt.take(60), hint = tr("Nome da conversa"), confirmLabel = tr("Salvar")) {
                    SessionStore.rename(key, it); update()
                }
            },
            MenuItem(tr("Permissões: {0}", Pickers.modeLabel(Pickers.convMode(a, key, last))), if (live) tr("Muda agora, sem interromper") else tr("Para as próximas mensagens")) {
                Pickers.pickMode(a, anchor, Pickers.convMode(a, key, last), tr("Permissões desta conversa"), null) { m -> Pickers.setConvMode(a, key, last, m) }
            },
            MenuItem(tr("Excluir"), if (live) tr("Encerra o agente, sem retomada. Os arquivos do projeto ficam") else tr("Os arquivos do projeto ficam"), danger = true) {
                Modal.confirm(a, tr("Excluir esta conversa?"),
                    if (live) tr("O agente será encerrado e não será retomado. O histórico desta conversa será apagado do app; os arquivos do projeto não são apagados.")
                    else tr("O histórico desta conversa será apagado do app; os arquivos do projeto não são apagados."),
                    confirmLabel = tr("Excluir"), danger = true) {
                    AgentService.deleteConversation(a, key); a.onConversationDeleted(key); update()
                }
            }))
    }

    // ───────────── compositor ─────────────

    /**
     * Compositor: agentes; anexos; [anexo][campo][enviar] numa linha (o envio nunca invade os controles);
     * pasta, modelo, esforço e permissões numa faixa rolável própria abaixo.
     */
    private fun composer() = a.vbox(12, 8).apply {
        background = a.shape(Ui.p.surface, 26f, Ui.p.outline)
        elevation = a.dpf(6f)
        addView(agentsHolder, lp())
        addView(attach.view, lp().margins(t = a.dp(6)))
        input = EditText(a).apply {
            hint = tr("Descreva a tarefa…"); setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text)
            textSize = 16f; typeface = Ui.regular; background = null
            setPadding(a.dp(4), a.dp(8), a.dp(4), a.dp(8)); maxLines = 6; minLines = 1
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        sendBtn = a.sendButton { send() }
        addView(ComposerRow(a, attach.button(44), input, sendBtn, 44, 6), lp().margins(t = a.dp(4)))
        // Chips de configuração (0.7.6): mesma altura (34 dp), espaçamento simétrico e conjunto CENTRALIZADO
        // quando cabe; se excede a largura, a faixa rola na horizontal (fillViewport + gravity CENTER).
        addView(HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true
            addView(a.hbox().apply {
                gravity = Gravity.CENTER
                for ((chip, act) in listOf<Pair<TextView, () -> Unit>>(agentChip to { pickAgent() }, folder to { pickFolder() },
                        modelChip to { selectedAgent()?.let { ag -> Pickers.pickModel(a, modelChip, Pickers.Defaults(ag)) { updateComposer() } } },
                        effortChip to { selectedAgent()?.let { ag -> Pickers.pickEffort(a, effortChip, Pickers.Defaults(ag), done = { updateComposer() }) } },
                        modeChip to { Pickers.pickMode(a, modeChip) { updateComposer() } })) {
                    addView(chip.apply {
                        setPaddingRelative(a.dp(10), 0, a.dp(12), 0); maxLines = 1
                        gravity = Gravity.CENTER_VERTICAL
                        background = a.touchable(a.shape(Ui.p.surface2, 999f), 999f)
                        onTap { act() }
                    }, LinearLayout.LayoutParams(WRAP, a.dp(CHIP_H)).margins(l = a.dp(CHIP_GAP / 2), r = a.dp(CHIP_GAP / 2)))
                }
            })
        }, lp().margins(t = a.dp(4)))
    }

    /** Seletor condensado: todos os agentes num popover (acesso garantido mesmo com pouca altura). */
    private fun pickAgent() {
        val pop = Popover(a, agentChip)
        pop.header(tr("Agente"))
        val sel = selectedAgent()
        for (spec in Agents.ALL) {
            val ready = Agents.ready(a, spec.id)
            pop.item(spec.name, if (ready) null else tr("configurar"), selected = spec.id == sel) {
                if (ready) { prefs.edit().putString("agent", spec.id).apply(); updateComposer() } else a.goToAgents()
            }
        }
        pop.show()
    }

    private fun selectedAgent(): String? {
        val ready = Agents.ALL.filter { Agents.ready(a, it.id) }.map { it.id }
        val saved = prefs.getString("agent", null)
        return if (saved in ready) saved else ready.firstOrNull()
    }

    private fun updateComposer() {
        val chips: ViewGroup = if (wide) chipsFlow else chipsLine
        chipsLine.removeAllViews(); chipsFlow.removeAllViews()
        val sel = selectedAgent()
        agentChip.text = sel?.let { Agents.name(it) } ?: tr("Agente"); agentChip.leadingIcon(Icon.AGENT, Ui.p.accent, 14, 5)
        sel?.let { Agents.get(it) }?.let { agentChip.setTextColor(it.color) }
        for (spec in Agents.ALL) {
            val ready = Agents.ready(a, spec.id)
            val on = spec.id == sel
            chips.addView(a.hbox(10, 6).apply {
                background = a.touchable(a.shape(if (on) Ui.p.tint(spec.color, 0x2A) else Ui.p.surface2, 999f,
                    if (on) spec.color else null), 999f)
                addView(Avatar(a, spec.color, spec.glyph, 20))
                addView(a.text(spec.name, T.Label, if (ready) Ui.p.text else Ui.p.muted), lp(WRAP).margins(l = a.dp(6)))
                if (!ready) addView(a.text(tr("configurar"), T.Caption, Ui.p.accent), lp(WRAP).margins(l = a.dp(6)))
                onTap { if (ready) { prefs.edit().putString("agent", spec.id).apply(); updateComposer() } else a.goToAgents() }
            }, if (wide) ViewGroup.MarginLayoutParams(WRAP, WRAP) else lp(WRAP).margins(r = a.dp(6)))
        }
        val repo = prefs.getString("cwd", Runtime.projectsDir().path)!!
        folder.leadingIcon(Icon.FOLDER, Ui.p.muted, 14, 5); folder.text = (if (repo == Runtime.projectsDir().path) "projects" else File(repo).name)
        modelChip.leadingIcon(Icon.MODEL, Ui.p.muted, 14, 5); modelChip.text = (sel?.let { Pickers.modelLabel(a, it) } ?: tr("Modelo"))
        // Esforço só aparece se o modelo escolhido declara níveis ou tem esforço no id
        val ec = sel?.let { Pickers.effortChip(a, it) }
        effortChip.visibility = if (ec == null) View.GONE else View.VISIBLE
        effortChip.leadingIcon(Icon.EFFORT, Ui.p.muted, 14, 5); effortChip.text = ec ?: ""
        // Catálogo vencido: atualiza em segundo plano, sem travar a interface
        if (sel != null && Catalog.stale(a, sel) && refreshing.add(sel)) Thread {
            Catalog.refresh(a, sel)
            a.runOnUiThread { refreshing.remove(sel); updateComposer() }
        }.start()
        val m = Pickers.mode(a)
        modeChip.text = when (m) { "ask" -> tr("Perguntar"); "edits" -> tr("Edições livres"); else -> tr("Autonomia") }
        val mc = if (m == "auto") Ui.p.warn else Ui.p.muted
        modeChip.setTextColor(mc); modeChip.leadingIcon(Icon.SHIELD, mc, 14, 5)
    }

    private fun send() {
        val typed = input.text.toString().trim()
        if (typed.isEmpty() && attach.items.isEmpty()) { input.requestFocus(); return }
        val agent = selectedAgent() ?: run { a.goToAgents(); return }
        val repo = prefs.getString("cwd", Runtime.projectsDir().path)!!
        File(repo).mkdirs()
        val p = typed.ifEmpty { tr("Analise os arquivos anexados.") }
        sendBtn.isEnabled = false
        // Os arquivos só são lidos/copiados agora, no envio efetivo; se algum falhar, nada é enviado
        FileStage.sendWith(a, attach) { lines ->
            AgentService.start(a, agent, p, repo, attachments = lines.ifEmpty { null })
            input.setText("")
            Toast.makeText(a, tr("{0} começou a trabalhar", Agents.name(agent)), Toast.LENGTH_SHORT).show()
        }
        sendBtn.isEnabled = true
    }

    /** Pasta de trabalho: projetos do app, armazenamento interno (com permissão) ou clonar um repositório. */
    private fun pickFolder() {
        a.menu(folder, tr("Pasta do projeto"), listOf(
            MenuItem(tr("Escolher pasta…"), tr("Projetos do app ou armazenamento interno")) { Pickers.pickFolder(a) { setCwd(it) } },
            MenuItem(tr("Clonar repositório Git"), tr("Baixa para {0}", "~/projects")) {
                Modal.input(a, tr("Clonar repositório Git"), tr("Baixa para {0}", "~/projects"), initial = "https://github.com/",
                    hint = tr("URL do repositório"), confirmLabel = tr("Clonar")) { url -> clone(url) }
            }))
    }

    private fun setCwd(f: File) { prefs.edit().putString("cwd", f.path).apply(); updateComposer() }

    private fun clone(url: String) {
        val name = url.trimEnd('/').substringAfterLast('/').removeSuffix(".git").ifEmpty { "repo" }
        val dest = File(Runtime.projectsDir(), name)
        Toast.makeText(a, tr("Clonando {0}…", name), Toast.LENGTH_SHORT).show()
        Thread {
            val out = StringBuilder()
            val code = runCatching { Runtime.shell(a, "git clone --depth 50 '${url.replace("'", "")}' '${dest.path}' 2>&1") { out.appendLine(it) } }.getOrDefault(-1)
            a.runOnUiThread {
                if (code == 0) { setCwd(dest); Toast.makeText(a, tr("{0} pronto", name), Toast.LENGTH_SHORT).show() }
                else Toast.makeText(a, tr("Falha ao clonar: {0}", out.lines().lastOrNull { it.isNotBlank() } ?: code), Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
