// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.keepongo.core.*
import dev.keepongo.service.AgentService

/**
 * Uma conversa: a tarefa original e todas as continuações/retomadas num fio só.
 * Itens de tipos fixos num ListView (reciclagem de Views), detalhes técnicos ocultos por padrão.
 */
class SessionScreen(private val a: MainActivity, private val key: String) : Screen {
    private sealed class Item {
        data class User(val text: String, val files: String? = null) : Item()
        data class Note(val text: String, val color: Int) : Item()
        data class Msg(val text: String) : Item()
        /** Pedido de permissão: session = sessão que espera a resposta; live = o processo ainda aguarda. */
        data class Perm(val session: String, val reqId: String, val tool: String, val body: String, val resolved: String?, val live: Boolean) : Item()
        data class Thought(val text: String) : Item()
        data class Tool(val title: String, val body: String, val ok: Boolean, val icon: Icon) : Item()
        data class Raw(val text: String, val err: Boolean) : Item()
    }

    private var items: List<Item> = emptyList()
    private var showDetails = false
    private var chain: List<Session> = emptyList()
    private val list = ListView(a)
    private val adapter = TimelineAdapter()
    private val avatarBox = FrameLayout(a)
    private val name = a.text("", T.Headline)
    private val status = a.text("", T.Caption)
    /** Modelo e esforço usados nesta conversa, com indicação de confirmação pelo agente. */
    private val config = a.text("", T.Caption, Ui.p.muted, lines = 3)
    private val action = FrameLayout(a)
    private val bar = ActivityBar(a)
    private val input = EditText(a)
    private var lastCount = -1
    /** Modelo/esforço da PRÓXIMA mensagem desta conversa (troca sem perder histórico e contexto). */
    private val nextRow = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
    private val nextChips = a.hbox()
    private val nextLabel = a.text(tr("Próxima mensagem:"), T.Caption, Ui.p.muted)
    private val nextModel = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(230)
    }
    private val nextEffort = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(190)
    }
    /** Modo de permissões: sempre visível, inclusive com o agente trabalhando. */
    private val nextMode = a.text("", T.Caption, Ui.p.muted).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(190)
    }
    private var target: Pickers.Conversation? = null

    val conversationKey get() = key
    fun chainNow() = chain
    /** Texto em composição (preservado ao trocar de layout/orientação e ao alternar conversas). */
    var draft: String
        get() = input.text.toString()
        set(v) { input.setText(v); input.setSelection(v.length) }

    /** "‹" volta à lista (celular); "☰" mostra/oculta a lista lateral (telas médias); oculto com três painéis. */
    private val navBtn = IconView(a, Icon.BACK, Ui.p.text, 24).apply {
        background = a.touchable(null, 999f); contentDescription = tr("Voltar")
    }
    /** Pasta do projeto e ramificação Git (lida do .git/HEAD; só aparece se existir). */
    private val place = a.text("", T.Caption, Ui.p.muted, lines = 1).apply { ellipsize = TextUtils.TruncateAt.MIDDLE }
    private var branchAt = 0L
    private var branch: String? = null

    /** Anexos da próxima resposta. */
    val attach = AttachBar(a, "reply")
    private lateinit var sendBtn: View

    fun setChrome(spec: PaneSpec) {
        when (spec.pane) {
            Pane.COMPACT -> { navBtn.visibility = View.VISIBLE; navBtn.icon = Icon.BACK; navBtn.contentDescription = tr("Voltar"); navBtn.onTap { a.closeConversation() } }
            Pane.MEDIUM -> { navBtn.visibility = View.VISIBLE; navBtn.icon = Icon.MENU; navBtn.contentDescription = tr("Lista de conversas"); navBtn.onTap { a.toggleSidebar() } }
            Pane.EXPANDED -> navBtn.visibility = View.GONE
        }
    }

    /**
     * Altura disponível (muda com teclado, rotação e multijanela): com pouco espaço, a linha de configuração
     * e a faixa "Próxima mensagem" saem (continuam no menu ⋯), priorizando a conversa e o campo de resposta.
     */
    private var roomDp = 0
    private fun fitTo(hPx: Int) {
        val h = (hPx / a.resources.displayMetrics.density).toInt()
        if (h <= 0 || h == roomDp) return
        roomDp = h
        config.visibility = if (h < 520) View.GONE else View.VISIBLE
        place.visibility = if (h < 300) View.GONE else View.VISIBLE
        nextRow.visibility = if (h < 340) View.GONE else View.VISIBLE
        input.maxLines = Adaptive.inputLines(h)
    }

    override val view: View = a.vbox().apply {
        addView(a.hbox(8, 8).apply {
            addView(navBtn, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
            addView(avatarBox, lp(WRAP).margins(l = a.dp(2), r = a.dp(10)))
            addView(a.vbox().apply { addView(name); addView(status, lp().margins(t = a.dp(2))); addView(place, lp().margins(t = a.dp(2))) }, lp(0, WRAP, 1f))
            addView(IconView(a, Icon.MORE, Ui.p.muted, 20).apply {
                background = a.touchable(null, 999f); contentDescription = tr("Mais opções")
                onTap { moreMenu(this) }
            }, LinearLayout.LayoutParams(a.dp(40), a.dp(40)))
            addView(action, lp(WRAP).margins(l = a.dp(4)))
        })
        addView(config, lp().margins(a.dp(16), 0, a.dp(16), a.dp(6)))
        addView(bar, lp().margins(a.dp(16), 0, a.dp(16), a.dp(2)))
        list.apply {
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false; setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(16))
            transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL // rola junto se já estiver no fim
            adapter = this@SessionScreen.adapter
        }
        addView(list, lp(h = 0, weight = 1f))
        nextRow.addView(nextChips)
        addView(nextRow, lp().margins(a.dp(14), a.dp(2), a.dp(14), 0))
        addView(attach.view, lp().margins(a.dp(14), a.dp(4), a.dp(14), 0))
        addView(replyBar(), lp().margins(a.dp(12), a.dp(4), a.dp(12), a.dp(10)))
        addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob -> if (b - t != ob - ot) v.post { fitTo(v.height) } }
    }

    override fun update() {
        chain = SessionStore.conversation(key)
        val last = chain.lastOrNull() ?: return
        val spec = Agents.get(last.agent)
        if (avatarBox.childCount == 0) avatarBox.addView(Avatar(a, spec?.color ?: Ui.p.accent, spec?.glyph ?: "?", 36))
        (avatarBox.getChildAt(0) as Avatar).live = last.status == Status.RUNNING
        name.text = SessionStore.title(key) ?: Agents.name(last.agent)
        val (label, color) = statusOf(last)
        config.text = configLine(last)
        val now = System.currentTimeMillis()
        if (now - branchAt > 5000) { branchAt = now; branch = runCatching { GitInfo.branch(last.cwd) }.getOrNull() }
        if (place.compoundDrawablesRelative[0] == null) place.leadingIcon(Icon.FOLDER, Ui.p.muted, 12, 4)
        place.text = android.text.TextUtils.concat(last.cwd.replace(Runtime.HOME, "~"), *(branch?.let { arrayOf("  ·  ", place.iconSpan(Icon.BRANCH, Ui.p.muted), " $it") } ?: emptyArray<CharSequence>()))
        status.text = label + " · " + ago(last.lastEventMs) + (if (chain.sumOf { it.tokens } > 0) " · " + tr("{0} tokens", fmtTokens(chain.sumOf { it.tokens })) else "")
        status.setTextColor(color)
        bar.visibility = if (last.status == Status.RUNNING) View.VISIBLE else View.INVISIBLE
        action.removeAllViews()
        if (last.status == Status.RUNNING || last.status == Status.WAITING_YOU)
            action.addView(a.button(tr("Parar"), Btn.Danger) { AgentService.stop(a, last.id) })
        else if (last.status == Status.KILLED && !SessionStore.isResuming(last.id))
            action.addView(a.button(tr("Retomar"), Btn.Primary) {
                if (last.agentSessionId != null) AgentService.manualResume(a, last)
                else a.menu(action, tr("A sessão anterior foi interrompida antes de iniciar no agente. Iniciar uma nova execução?"), listOf(
                    MenuItem(tr("Retomar")) { AgentService.manualResume(a, last) },
                    MenuItem(tr("Cancelar")) {}))
            })
        val running = last.status == Status.RUNNING
        input.isEnabled = !running
        input.hint = if (running) tr("O agente está trabalhando…") else tr("Responder ou pedir mais…")

        bindNext(last)
        items = buildItems()
        adapter.notifyDataSetChanged()
        if (items.size != lastCount) { if (lastCount < 0) list.setSelection(items.size - 1); lastCount = items.size }
    }

    private fun moreMenu(anchor: View) {
        val last = chain.lastOrNull()
        val items = arrayListOf(
            MenuItem(tr("Copiar conversa inteira"), tr("Pedidos, respostas e ações em Markdown")) { copy(tr("Conversa copiada"), transcript()) },
            MenuItem(tr("Copiar última resposta")) { this@SessionScreen.items.lastOrNull { x -> x is Item.Msg }?.let { m -> copy(tr("Resposta copiada"), (m as Item.Msg).text) } },
            MenuItem(if (showDetails) tr("Ocultar detalhes técnicos") else tr("Mostrar detalhes técnicos"), tr("Saída bruta e erros do agente")) { showDetails = !showDetails; update() },
        )
        if (last != null) items.add(0, MenuItem(tr("Permissões: {0}", Pickers.modeLabel(Pickers.convMode(a, key, last))),
            if (last.status == Status.RUNNING || last.status == Status.WAITING_YOU) tr("Muda agora, sem interromper a tarefa") else tr("Vale para as próximas mensagens")) {
            modeMenu(anchor) })
        // Acesso permanente a modelo, esforço e pasta, inclusive com a tarefa em execução.
        target?.let { t ->
            items.add(if (last != null) 1 else 0, MenuItem(tr("Modelo: {0}", Pickers.modelLabel(a, t)), tr("Troca para a próxima mensagem; histórico e contexto continuam")) {
                Pickers.pickModel(a, anchor, t) { update() }
            })
            val effortText = Pickers.effortChip(a, t)
            if (effortText != null) items.add(if (last != null) 2 else 1, MenuItem(effortText, tr("Níveis de esforço do modelo escolhido")) {
                Pickers.pickEffort(a, anchor, t, done = { update() })
            })
        }
        val folderId = SessionStore.folderOf(key)
        val folderName = folderId?.let { id -> SessionStore.folders().firstOrNull { it.id == id }?.name }
        items += MenuItem(tr("Pasta: {0}", folderName ?: tr("Nenhuma")), tr("Mover esta conversa para uma pasta ou retirar")) {
            FoldersUI.pick(a, anchor, key) { update() }
        }
        if (last != null) items += MenuItem(tr("Copiar pasta do projeto"), last.cwd.replace(Runtime.HOME, "~")) { copy(tr("Caminho copiado"), last.cwd) }
        items += MenuItem(tr("Renomear conversa")) { rename() }
        items += MenuItem(tr("Excluir conversa"), tr("Encerra a execução; os arquivos do projeto ficam"), danger = true) { confirmDelete(anchor) }
        a.menu(anchor, SessionStore.title(key) ?: Agents.name(last?.agent ?: ""), items)
    }

    private fun modeMenu(anchor: View) {
        val last = chain.lastOrNull() ?: return
        val live = last.status == Status.RUNNING || last.status == Status.WAITING_YOU
        Pickers.pickMode(a, anchor, Pickers.convMode(a, key, last), tr("Permissões desta conversa"),
            if (live) tr("Aplica na hora, inclusive a pedidos pendentes") else null) { m -> Pickers.setConvMode(a, key, last, m); update() }
    }

    private fun rename() {
        Modal.input(a, tr("Renomear conversa"), tr("Muda só o rótulo na lista; execução, contexto e histórico continuam."),
            initial = SessionStore.title(key) ?: chain.firstOrNull()?.prompt?.take(60) ?: "",
            hint = tr("Nome da conversa"), confirmLabel = tr("Salvar")) { SessionStore.rename(key, it); update() }
    }

    private fun confirmDelete(anchor: View) {
        val live = chain.any { it.status == Status.RUNNING || it.status == Status.WAITING_YOU }
        a.menu(anchor, tr("Excluir esta conversa?"), listOf(
            MenuItem(tr("Excluir"), if (live) tr("O agente será encerrado e não será retomado. Os arquivos do projeto não são apagados.") else tr("Os arquivos do projeto não são apagados."), danger = true) {
                AgentService.deleteConversation(a, key); a.closeConversation()
            },
            MenuItem(tr("Cancelar")) {}))
    }

    /** Chips roláveis acima da resposta: mostram e trocam modelo/esforço sem comprimir o texto. */
    private fun bindNext(last: Session) {
        val t = Pickers.Conversation(last.agent, key, last.modelUsed ?: last.model, last.effortUsed ?: last.effort).also { target = it }
        if (nextChips.childCount == 0) {
            nextChips.addView(nextLabel, lp(WRAP).margins(r = a.dp(6)))
            for (c in listOf(nextMode, nextModel, nextEffort)) nextChips.addView(c.apply {
                setPadding(a.dp(10), a.dp(5), a.dp(10), a.dp(5)); maxLines = 1
                background = a.touchable(a.shape(Ui.p.surface2, 999f), 999f)
            }, lp(WRAP).margins(r = a.dp(6)))
            nextModel.onTap { target?.let { Pickers.pickModel(a, nextModel, it) { update() } } }
            nextEffort.onTap { target?.let { Pickers.pickEffort(a, nextEffort, it, done = { update() }) } }
            nextMode.onTap { modeMenu(nextMode) }
        }
        nextModel.text = Pickers.modelLabel(a, t)
        nextMode.text = Pickers.modeLabel(Pickers.convMode(a, key, last))
        val mcol = if (Pickers.convMode(a, key, last) == "auto") Ui.p.warn else Ui.p.muted
        nextMode.setTextColor(mcol); nextMode.leadingIcon(Icon.SHIELD, mcol, 14, 5)
        val ec = Pickers.effortChip(a, t)
        nextEffort.visibility = if (ec == null) View.GONE else View.VISIBLE
        nextEffort.text = ec ?: ""
        val changed = t.changed(a)
        val col = if (changed) Ui.p.accent else Ui.p.muted
        nextModel.setTextColor(col); nextEffort.setTextColor(col)
        nextModel.leadingIcon(Icon.MODEL, col, 14, 5); nextEffort.leadingIcon(Icon.EFFORT, col, 14, 5)
        val running = last.status == Status.RUNNING || last.status == Status.WAITING_YOU
        nextLabel.text = if (running) tr("Ajustes:") else tr("Próxima mensagem:")
        // Sempre acessíveis (roláveis); com a tarefa em execução, modelo/esforço valem na próxima mensagem e o modo ao vivo.
        nextModel.visibility = View.VISIBLE
    }

    private fun copy(toast: String, text: String) {
        val cm = a.getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(android.content.ClipData.newPlainText("KeepOnGo", text))
        Toast.makeText(a, toast, Toast.LENGTH_SHORT).show()
    }

    /** Conversa em texto (Markdown simples): pedidos, respostas completas e ações. */
    private fun transcript(): String = buildString {
        for (i in buildItems()) when (i) {
            is Item.User -> append("## ").append(tr("Você")).append("\n").append(i.text).append(i.files?.let { "\n\n" + tr("Anexos: {0}", it) } ?: "").append("\n\n")
            is Item.Msg -> append("## ").append(Agents.name(chain.lastOrNull()?.agent ?: "")).append("\n").append(i.text).append("\n\n")
            is Item.Tool -> append("- ").append(i.title).append(": `").append(i.body.replace('\n', ' ')).append("`\n")
            is Item.Perm -> append("- ").append(tr("Permissão ({0}): {1}", i.resolved ?: tr("pendente"), i.body)).append("\n")
            is Item.Note -> append("> ").append(i.text).append("\n")
            else -> {}
        }
    }

    /** "Opus 5.5 · claude-opus-5-5 · esforço Alto (high) · confirmado pelo agente" */
    private fun configLine(s: Session): String {
        val id = s.modelUsed ?: s.model
        val info = Catalog.find(a, s.agent, id)
        val model = when {
            id == null -> tr("Modelo padrão do agente")
            info != null && info.name != id -> "${info.name} · $id"
            else -> id
        }
        val embedded = info?.embeddedEffort ?: EffortRules.embeddedInId(id).takeIf { s.agent == "antigravity" }
        val effortVal = if (s.configConfirmed) s.effortUsed else s.effort
        val effort = when {
            embedded != null -> tr("esforço {0} (definido pelo modelo)", Catalog.effortLabel(embedded))
            s.agent == "gemini" -> tr("esforço gerenciado pelo {0}", "Gemini CLI")
            effortVal == null && Catalog.cached(a, s.agent)?.effortSupported == false -> tr("sem ajuste de esforço")
            effortVal != null -> tr("esforço {0} ({1})", Catalog.effortLabel(effortVal), effortVal)
            else -> tr("esforço padrão do modelo")
        }
        val proof = when {
            s.configConfirmed -> tr("confirmado pelo agente")
            s.modelUsed != null && s.agent == "claude" -> tr("modelo confirmado; esforço solicitado")
            s.modelUsed != null -> tr("modelo confirmado")
            else -> tr("solicitado")
        }
        return "$model · $effort · $proof"
    }

    private fun fmtTokens(n: Long) = if (n >= 1000) I18n.dec(n / 1000.0, 1) + "k" else I18n.num(n)

    private fun buildItems(): List<Item> {
        val out = ArrayList<Item>()
        for ((i, s) in chain.withIndex()) {
            val auto = s.prompt.startsWith("A execução anterior foi interrompida")
            if (auto) out += Item.Note(tr("Retomada automaticamente após interrupção"), Ui.p.warn)
            else out += Item.User(s.prompt, s.attachments.takeIf { it.isNotEmpty() }?.joinToString(" · "))
            var lastMsg: String? = null
            for (c in s.cards) when (c.kind) {
                "message" -> if (c.body.isNotBlank()) { out += Item.Msg(c.body.trim()); lastMsg = c.body.trim() }
                // Eco da resposta final (inteiro, ou cortado em logs da 0.7.1): não duplica nem trunca
                "summary" -> if (c.body.isNotBlank() && !Replies.isEcho(c.body, lastMsg)) out += Item.Msg(c.body.trim())
                "thinking" -> if (c.body.isNotBlank()) out += Item.Thought(c.body.trim())
                "tool" -> out += Item.Tool(toolTitle(c.title), c.body, c.ok, toolIcon(c.title))
                "file" -> out += Item.Tool(verb(c.title), c.body.substringAfterLast('/'), true, Icon.EDIT)
                "mode" -> out += Item.Note(tr("Permissões: {0}", Pickers.modeLabel(c.body)), Ui.p.muted)
                "permission" -> out += Item.Perm(s.id, c.reqId ?: "", c.title, c.body, c.resolved,
                    s.status == Status.RUNNING || s.status == Status.WAITING_YOU)
                "error" -> if (!(SessionStore.wasResumed(s) && i < chain.size - 1)) out += Item.Note(tr(c.body), Ui.p.danger) // tr: só textos do próprio app mudam; mensagens do agente ficam intactas
                "stderr", "raw" -> if (showDetails) out += Item.Raw(c.body, c.kind == "stderr")
            }
            if (s.status == Status.FAILED && s.cards.none { it.kind == "summary" }) out += Item.Note(tr("A tarefa falhou."), Ui.p.danger)
            SessionStore.resumeError(s.id)?.let { err -> out += Item.Note(tr("Falha na retomada: {0}", err), Ui.p.danger) }
        }
        return out
    }

    private fun verb(change: String) = when (change.lowercase()) {
        "write", "add", "create" -> tr("Arquivo criado"); "delete", "remove" -> tr("Arquivo removido"); else -> tr("Arquivo editado")
    }

    private fun toolIcon(t: String) = when (t.lowercase()) {
        "bash", "shell", "command" -> Icon.TERMINAL
        "edit", "write", "multiedit", "patch", "replace", "write_file" -> Icon.EDIT
        "read", "read_file", "view" -> Icon.READ
        "grep", "glob", "search", "find", "list", "ls", "codebase_search", "search_file_content" -> Icon.SEARCH
        "webfetch", "websearch", "fetch", "web_fetch", "google_web_search" -> Icon.GLOBE
        "task", "agent" -> Icon.AGENT
        "todowrite", "plan", "update_plan" -> Icon.PLAN
        else -> Icon.DOT
    }

    private fun toolTitle(t: String) = when (t.lowercase()) {
        "bash", "shell", "command" -> tr("Comando")
        "edit", "multiedit", "replace" -> tr("Edição")
        "write", "write_file" -> tr("Novo arquivo")
        "read", "read_file", "view" -> tr("Leitura")
        "grep", "search_file_content" -> tr("Busca no código")
        "glob", "find", "list", "ls" -> tr("Arquivos")
        "webfetch", "web_fetch" -> tr("Página web")
        "websearch", "google_web_search" -> tr("Pesquisa web")
        "todowrite" -> tr("Plano")
        "task", "agent" -> tr("Subagente")
        else -> t
    }

    private fun replyBar(): View {
        input.apply {
            setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); textSize = 15f; background = null
            setPadding(a.dp(6), a.dp(10), a.dp(6), a.dp(10)); maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        sendBtn = a.sendButton { reply() }
        return ComposerRow(a, attach.button(40), input, sendBtn, 40, 6).apply {
            background = a.shape(Ui.p.surface, 26f, Ui.p.outline)
            setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(6))
        }
    }

    /** Continua a mesma sessão do agente (contexto preservado). */
    private fun reply() {
        val typed = input.text.toString().trim()
        val last = chain.lastOrNull() ?: return
        if ((typed.isEmpty() && attach.items.isEmpty()) || last.status == Status.RUNNING) return
        val text = typed.ifEmpty { tr("Analise os arquivos anexados.") }
        val resume = chain.lastOrNull { it.agentSessionId != null }?.agentSessionId
        val t = target
        val mode = Pickers.convMode(a, key, last)
        // Os anexos só são lidos/copiados agora; se algum falhar, a mensagem não é enviada
        FileStage.sendWith(a, attach) { lines ->
            val att = lines.ifEmpty { null }
            if (t != null) AgentService.start(a, last.agent, text, last.cwd, resume, t.model(a), t.effort(a), mode, att)
            else AgentService.start(a, last.agent, text, last.cwd, resume, last.modelUsed ?: last.model, last.effortUsed ?: last.effort, mode, att)
            input.setText("")
        }
    }

    // ───────────── itens ─────────────

    private inner class TimelineAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 7
        override fun getItemViewType(i: Int) = when (items[i]) {
            is Item.User -> 0; is Item.Note -> 1; is Item.Msg -> 2; is Item.Thought -> 3; is Item.Tool -> 4; is Item.Raw -> 5; is Item.Perm -> 6
        }
        override fun isEnabled(position: Int) = false

        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View = when (val it = items[i]) {
            is Item.User -> (convert as? FrameLayout ?: FrameLayout(a).apply {
                setPaddingRelative(a.dp(48), a.dp(10), 0, a.dp(8))
                addView(a.text("", T.Body, Ui.p.text).apply {
                    setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
                    background = a.shape(Ui.p.tint(Ui.p.accent, 0x2A), 18f)
                    setTextIsSelectable(true)
                }, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.END))
            }).also { v ->
                // O texto do usuário é exibido intacto; a lista de anexos é um indicador da interface (ícone vetorial)
                val tv = v.getChildAt(0) as TextView
                tv.text = if (it.files == null) it.text else android.text.TextUtils.concat(it.text, "\n\n", tv.iconSpan(Icon.ATTACH, Ui.p.muted, 14), " ", it.files)
            }

            is Item.Note -> (convert as? TextView ?: a.text("", T.Caption).apply {
                gravity = Gravity.CENTER; setPadding(a.dp(8), a.dp(10), a.dp(8), a.dp(10))
            }).also { v -> v.text = it.text; v.setTextColor(it.color) }

            is Item.Msg -> {
                // Resposta do agente: texto selecionável + "Copiar" (resposta completa, sem cortes)
                val box = convert as? LinearLayout ?: a.vbox().apply {
                    setPadding(a.dp(2), a.dp(8), a.dp(2), a.dp(4))
                    addView(a.text("", T.Body).apply { setTextIsSelectable(true) })
                    addView(a.text(tr("Copiar"), T.Caption, Ui.p.accent).apply {
                        setPaddingRelative(0, a.dp(6), a.dp(12), a.dp(4)); background = a.touchable(null, 8f)
                    }, lp(WRAP))
                }
                (box.getChildAt(0) as TextView).text = it.text
                box.getChildAt(1).setOnClickListener { _ -> copy(tr("Resposta copiada"), it.text) }
                box
            }

            is Item.Perm -> {
                val wrap = convert as? FrameLayout ?: FrameLayout(a).apply { setPadding(0, a.dp(4), 0, a.dp(4)); addView(a.vbox(14, 12)) }
                val box = wrap.getChildAt(0) as LinearLayout
                box.removeAllViews()
                box.background = a.shape(Ui.p.tint(Ui.p.warn, if (it.resolved == null && it.live) 0x26 else 0x12), 16f)
                box.addView(a.text(tr("Permissão pedida · {0}", toolTitle(it.tool)), T.Label, Ui.p.warn))
                box.addView(a.text(it.body, T.Code, Ui.p.text).apply { setTextIsSelectable(true) }, lp().margins(t = a.dp(6)))
                if (it.resolved == null && it.live) {
                    box.addView(a.hbox().apply {
                        addView(a.button(tr("Permitir"), Btn.Primary) { AgentService.permit(a, it.session, it.reqId, "allow") })
                        addView(a.button(tr("Sempre"), Btn.Tonal) { AgentService.permit(a, it.session, it.reqId, "always") }, lp(WRAP).margins(l = a.dp(8)))
                        addView(View(a), lp(0, 1, 1f))
                        addView(a.button(tr("Negar"), Btn.Danger) { AgentService.permit(a, it.session, it.reqId, "deny") })
                    }, lp().margins(t = a.dp(12)))
                    // Trocar o modo daqui também resolve este pedido, se o novo modo o permitir
                    box.addView(a.text(tr("{0} · alterar modo", Pickers.modeLabel(Pickers.convMode(a, key, chain.lastOrNull()))), T.Caption, Ui.p.accent).apply {
                        leadingIcon(Icon.SHIELD, Ui.p.accent, 13, 5)
                        setPaddingRelative(0, a.dp(10), a.dp(12), a.dp(2)); background = a.touchable(null, 8f)
                        onTap { modeMenu(this) }
                    }, lp(WRAP))
                } else {
                    val (txt, col) = when (it.resolved) {
                        "allow" -> tr("Permitido") to Ui.p.success
                        "always" -> tr("Permitido nesta sessão") to Ui.p.success
                        "auto" -> tr("Aprovado pelo modo de permissões") to Ui.p.success
                        "deny" -> tr("Negado") to Ui.p.danger
                        else -> tr("Expirou (o agente foi encerrado antes da resposta)") to Ui.p.muted
                    }
                    box.addView(a.text(txt, T.Caption, col).apply {
                        when (it.resolved) { "allow", "always", "auto" -> leadingIcon(Icon.CHECK, col, 13, 5); "deny" -> leadingIcon(Icon.CLOSE, col, 13, 5) }
                    }, lp().margins(t = a.dp(8)))
                }
                wrap
            }

            is Item.Thought -> (convert as? TextView ?: a.text("", T.Caption, Ui.p.muted, lines = 3).apply {
                setPaddingRelative(a.dp(12), a.dp(4), a.dp(4), a.dp(6))
                setTypeface(Ui.regular, android.graphics.Typeface.ITALIC)
            }).also { v -> v.text = it.text }

            is Item.Tool -> {
                val row = convert as? FrameLayout ?: a.hbox(12, 9).apply {
                    background = a.shape(Ui.p.surface, 14f, if (Ui.p.dark) null else Ui.p.outline)
                    gravity = Gravity.TOP
                    addView(IconView(a, Icon.DOT, Ui.p.accent, 16), LinearLayout.LayoutParams(a.dp(22), a.dp(20)))
                    addView(a.vbox().apply {
                        addView(a.text("", T.Caption, Ui.p.muted))
                        addView(a.text("", T.Code, Ui.p.text, lines = 3), lp().margins(t = a.dp(2)))
                    }, lp(0, WRAP, 1f).margins(l = a.dp(8)))
                    addView(View(a).apply { background = a.shape(Ui.p.success, 999f) }, LinearLayout.LayoutParams(a.dp(7), a.dp(7)).margins(t = a.dp(5)))
                }.let { r -> FrameLayout(a).apply { setPadding(0, a.dp(3), 0, a.dp(3)); addView(r) } }
                val inner = row.getChildAt(0) as LinearLayout
                (inner.getChildAt(0) as IconView).apply { icon = it.icon; color = if (it.ok) Ui.p.accent else Ui.p.danger }
                val col = inner.getChildAt(1) as LinearLayout
                (col.getChildAt(0) as TextView).text = it.title
                (col.getChildAt(1) as TextView).text = it.body
                inner.getChildAt(2).background = a.shape(if (it.ok) Ui.p.success else Ui.p.danger, 999f)
                row
            }

            is Item.Raw -> (convert as? TextView ?: a.text("", T.Code, lines = 6).apply {
                setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4))
            }).also { v -> v.text = it.text; v.setTextColor(if (it.err) Ui.p.danger else Ui.p.muted) }
        }
    }
}
