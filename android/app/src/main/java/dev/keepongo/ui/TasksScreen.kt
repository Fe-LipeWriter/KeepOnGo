package dev.keepongo.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.*
import dev.keepongo.core.*
import dev.keepongo.service.AgentService
import java.io.File
import kotlin.math.abs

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
    private var allData: List<Pair<String, List<Session>>> = emptyList()
    private var data: List<Pair<String, List<Session>>> = emptyList()
    private var currentFolder: String? = null
    private val list = DragListView(a)
    private val subtitle = a.text("", T.Caption, Ui.p.muted)
    private val banners = a.vbox()
    private val emptyTitle = a.text("", T.Title)
    private val emptyBody = a.text("", T.Body, Ui.p.muted)
    private val emptySuggestions = a.vbox()
    private val empty = buildEmpty()
    private val chips = a.hbox()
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
    private lateinit var input: EditText
    private val adapter = ConvAdapter()
    private val folderBar = HorizontalScrollView(a)
    private val folderRow = a.hbox()
    private var folderSignature = ""
    private var draggedCard: View? = null
    private var dragReady = false
    private val touchSlop by lazy { ViewConfiguration.get(a).scaledTouchSlop }

    /** ListView que deixa o cartão pronto para arrastar (após breve pressão) sem roubar o gesto. */
    private inner class DragListView(ctx: Context) : ListView(ctx) {
        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (dragReady && ev.actionMasked == MotionEvent.ACTION_MOVE) return false
            return super.onInterceptTouchEvent(ev)
        }
    }

    override val view: View = a.vbox().apply {
        setOnDragListener { _, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_STARTED -> true
                DragEvent.ACTION_DRAG_ENDED -> {
                    draggedCard?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(130)?.start()
                    draggedCard = null
                    true
                }
                else -> false
            }
        }
        val header = a.vbox(20, 0).apply {
            setPadding(a.dp(20), a.dp(18), a.dp(20), a.dp(6))
            addView(a.text("KeepOnGo", T.Display))
            addView(subtitle, lp().margins(t = a.dp(4)))
        }
        addView(header)
        folderBar.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(a.dp(14), a.dp(4), a.dp(14), a.dp(8))
            addView(folderRow)
        }
        addView(folderBar, lp())
        list.apply {
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false; setPadding(a.dp(14), 0, a.dp(14), a.dp(12))
            addHeaderView(banners, null, false)
            addHeaderView(empty, null, false)
            adapter = this@TasksScreen.adapter
        }
        addView(list, lp(h = 0, weight = 1f))
        addView(composer(), lp().margins(a.dp(12), a.dp(4), a.dp(12), a.dp(10)))
    }

    override fun update() {
        allData = SessionStore.conversations()
        val folders = SessionStore.folders()
        if (currentFolder != null && folders.none { it.id == currentFolder }) currentFolder = null
        data = allData.filter { (k, _) ->
            val f = SessionStore.folderOf(k)
            if (currentFolder == null) f == null else f == currentFolder
        }
        adapter.notifyDataSetChanged()
        val running = SessionStore.sessions.values.count { it.status == Status.RUNNING }
        val cur = currentFolder?.let { id -> folders.firstOrNull { it.id == id } }
        subtitle.text = when {
            cur != null -> "Pasta ${cur.name} · ${data.size} ${if (data.size == 1) "conversa" else "conversas"}"
            running == 0 -> if (allData.isEmpty()) "Delegue uma tarefa e acompanhe daqui" else "Nenhum agente trabalhando agora"
            running == 1 -> "1 agente trabalhando · continua com a tela bloqueada"
            else -> "$running agentes trabalhando · continuam com a tela bloqueada"
        }
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        if (data.isEmpty()) updateEmpty(folders)
        rebuildFolderBarIfNeeded(folders)
        updateBanners()
        updateComposer()
    }

    // ───────────── pastas de sessões (organizador interno) ─────────────

    private fun rebuildFolderBarIfNeeded(folders: List<Folder>) {
        val sig = (currentFolder ?: "-") + "|" + folders.joinToString { "${it.id}:${it.name}" } + "|" +
            allData.joinToString { "${it.first}=${SessionStore.folderOf(it.first) ?: "-"}" } + "|" + folders.joinToString { "${it.id}=${SessionStore.folderCount(it.id)}" }
        if (sig == folderSignature) return
        folderSignature = sig
        folderRow.removeAllViews()
        val rootCount = allData.count { SessionStore.folderOf(it.first) == null }
        folderRow.addView(folderChip("Principal", rootCount, null, selected = currentFolder == null) { openFolder(null) },
            lp(WRAP).margins(r = a.dp(8)))
        for (f in folders) {
            folderRow.addView(folderChip("▰ ${f.name}", SessionStore.folderCount(f.id), f, selected = currentFolder == f.id) { openFolder(f.id) },
                lp(WRAP).margins(r = a.dp(8)))
        }
        folderRow.addView(a.text("＋ Nova pasta", T.Label, Ui.p.accent).apply {
            setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9))
            background = a.touchable(a.shape(Ui.p.tint(Ui.p.accent, 0x16), 16f, Ui.p.tint(Ui.p.accent, 0x44)), 16f)
            minHeight = a.dp(40)
            gravity = Gravity.CENTER
            onTap(haptic = true) { FoldersUI.create(a) }
        }, lp(WRAP).margins(r = a.dp(8)))
    }

    private fun folderChip(label: String, count: Int, folder: Folder?, selected: Boolean, onOpen: () -> Unit): View {
        val normalBg = a.touchable(a.shape(if (selected) Ui.p.tint(Ui.p.accent, 0x24) else Ui.p.surface, 16f,
            if (selected) Ui.p.accent else Ui.p.outline), 16f)
        val chip = a.hbox(10, 7).apply {
            background = normalBg
            minimumHeight = a.dp(40)
            val name = a.text(label, T.Label, if (selected) Ui.p.accent else Ui.p.text).apply {
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = a.dp(160)
            }
            addView(name, lp(WRAP))
            addView(a.text(count.toString(), T.Caption, Ui.p.muted), lp(WRAP).margins(l = a.dp(2)))
            onTap(haptic = true) { onOpen() }
            if (folder != null) setOnLongClickListener { v ->
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                FoldersUI.menu(a, v, folder, open = onOpen) { update() }
                true
            }
            setOnDragListener { v, e ->
                when (e.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        v.background = a.shape(Ui.p.tint(Ui.p.accent, 0x3A), 16f, Ui.p.accent)
                        v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(90).start(); true
                    }
                    DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> {
                        v.background = normalBg
                        v.animate().scaleX(1f).scaleY(1f).setDuration(110).start(); true
                    }
                    DragEvent.ACTION_DROP -> {
                        v.background = normalBg; v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                        val key = e.clipData?.getItemAt(0)?.text?.toString()
                        if (!key.isNullOrEmpty() && SessionStore.moveConversation(key, folder?.id)) {
                            val msg = if (folder == null) "Conversa movida para a lista principal"
                                      else "Conversa movida para \"${folder.name}\""
                            Toast.makeText(a, msg, Toast.LENGTH_SHORT).show()
                            update()
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        return chip
    }

    private fun openFolder(id: String?) {
        if (currentFolder == id) { update(); return }
        currentFolder = id
        update()
        list.animate().cancel()
        list.alpha = 0.72f; list.translationX = a.dpf(10f)
        list.animate().alpha(1f).translationX(0f).setDuration(190)
            .setInterpolator(DecelerateInterpolator(1.4f)).start()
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
        addView(emptyTitle)
        addView(emptyBody, lp().margins(t = a.dp(6)))
        addView(emptySuggestions, lp().margins(t = a.dp(14)))
        for (s in listOf("Explique a estrutura deste projeto", "Escreva testes para as funções principais",
                "Encontre e corrija bugs óbvios", "Crie um README claro")) {
            emptySuggestions.addView(a.text(s, T.Body).apply {
                setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
                background = a.touchable(a.shape(Ui.p.surface, 16f, if (Ui.p.dark) null else Ui.p.outline), 16f)
                onTap { input.setText(s); input.setSelection(s.length); input.requestFocus() }
            }, lp().margins(b = a.dp(8)))
        }
    }

    private fun updateEmpty(folders: List<Folder>) {
        val cur = currentFolder?.let { id -> folders.firstOrNull { it.id == id } }
        when {
            cur != null -> {
                emptyTitle.text = "Pasta vazia"
                emptyBody.text = "Arraste uma conversa para esta pasta ou use o menu ⋯ dela para mover. A execução e o histórico não mudam."
                emptySuggestions.visibility = View.GONE
            }
            allData.isNotEmpty() -> {
                emptyTitle.text = "Todas as conversas estão em pastas"
                emptyBody.text = "Abra uma pasta acima ou crie uma nova. A lista principal mostra as conversas sem pasta."
                emptySuggestions.visibility = View.GONE
            }
            else -> {
                emptyTitle.text = "O que vamos construir?"
                emptyBody.text = "Descreva a tarefa como falaria com alguém do time. O agente trabalha sozinho, mesmo com o celular no bolso, e avisa quando terminar."
                emptySuggestions.visibility = View.VISIBLE
            }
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
        private val card = a.vbox(14, 14).apply {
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
        }
        val root: View = FrameLayout(a).apply {
            setPadding(0, 0, 0, a.dp(10))
            addView(card)
            tag = this@Holder
        }

        // Gesto: toque abre; pressionar sem mover abre o submenu; pressionar e arrastar move para pasta.
        private var downX = 0f
        private var downY = 0f
        private var dragging = false
        private var longPressed = false
        private val armDrag = Runnable { if (!dragging && !longPressed) dragReady = true }
        private val longPress = Runnable {
            if (!dragging && !longPressed) {
                longPressed = true; dragReady = false
                card.isPressed = false
                card.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                convMenu(card, key)
            }
        }

        init {
            card.onTap { a.openConversation(key) }
            card.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        dragging = false; longPressed = false; dragReady = false
                        v.isPressed = true
                        v.postDelayed(armDrag, 120)
                        v.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!dragging && !longPressed) {
                            val dx = e.rawX - downX; val dy = e.rawY - downY
                            if (dx * dx + dy * dy > touchSlop * touchSlop) {
                                v.removeCallbacks(armDrag); v.removeCallbacks(longPress)
                                v.isPressed = false
                                dragReady = false
                                dragging = true
                                startSessionDrag(v, key)
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.removeCallbacks(armDrag); v.removeCallbacks(longPress)
                        dragReady = false; v.isPressed = false
                        if (dragging) dragging = false
                        else if (!longPressed) v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.removeCallbacks(armDrag); v.removeCallbacks(longPress)
                        dragReady = false; dragging = false; v.isPressed = false
                        v.alpha = 1f
                        true
                    }
                    else -> true
                }
            }
        }

        fun bind(k: String, first: Session, last: Session, chain: List<Session>, spec: AgentSpec?) {
            key = k
            card.alpha = 1f; card.scaleX = 1f; card.scaleY = 1f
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

    private fun startSessionDrag(v: View, key: String) {
        val data = ClipData.newPlainText("KeepOnGo sessão", key)
        val shadow = View.DragShadowBuilder(v)
        val ok = runCatching { v.startDragAndDrop(data, shadow, null, 0) }.getOrDefault(false)
        if (!ok) { v.alpha = 1f; return }
        draggedCard = v
        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        v.animate().alpha(0.45f).scaleX(0.98f).scaleY(0.98f).setDuration(100).start()
    }

    /** Menu da conversa na lista (pressionar e segurar o cartão). */
    private fun convMenu(anchor: View, key: String) {
        val chain = SessionStore.conversation(key)
        val last = chain.lastOrNull() ?: return
        val live = chain.any { it.status == Status.RUNNING || it.status == Status.WAITING_YOU }
        val folderId = SessionStore.folderOf(key)
        val folderName = folderId?.let { id -> SessionStore.folders().firstOrNull { it.id == id }?.name }
        a.menu(anchor, SessionStore.title(key) ?: last.prompt.take(48), listOf(
            MenuItem("Abrir") { a.openConversation(key) },
            MenuItem("Pasta: ${folderName ?: "Nenhuma"}", "Adicionar, mover ou retirar da pasta") {
                FoldersUI.pick(a, anchor, key) { update() }
            },
            MenuItem("Renomear") {
                Modal.input(a, "Renomear conversa", "Muda só o rótulo; histórico e execução continuam.",
                    initial = SessionStore.title(key) ?: chain.first().prompt.take(60), hint = "Nome da conversa", confirmLabel = "Salvar") {
                    SessionStore.rename(key, it); update()
                }
            },
            MenuItem("Permissões: ${Pickers.modeLabel(Pickers.convMode(a, key, last))}", if (live) "Muda agora, sem interromper" else "Para as próximas mensagens") {
                Pickers.pickMode(a, anchor, Pickers.convMode(a, key, last), "Permissões desta conversa", null) { m -> Pickers.setConvMode(a, key, last, m) }
            },
            MenuItem("Excluir", (if (live) "Encerra o agente, sem retomada. " else "") + "Os arquivos do projeto ficam", danger = true) {
                Modal.confirm(a, "Excluir esta conversa?",
                    (if (live) "O agente será encerrado e não será retomado. " else "") + "O histórico desta conversa será apagado do app; os arquivos do projeto não são apagados.",
                    confirmLabel = "Excluir", danger = true) {
                    AgentService.deleteConversation(a, key); update()
                }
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
            // Pasta do projeto, modelo, esforço e permissões: um toque cada, sempre visíveis/roláveis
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
        // Esforço só aparece se o modelo escolhido declara níveis ou tem esforço no id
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

    /** Pasta de trabalho: projetos do app, armazenamento interno (com permissão) ou clonar um repositório. */
    private fun pickFolder() {
        a.menu(folder, "Pasta do projeto", listOf(
            MenuItem("Escolher pasta…", "Projetos do app ou armazenamento interno") { Pickers.pickFolder(a) { setCwd(it) } },
            MenuItem("Clonar repositório Git", "Baixa para ~/projects") {
                Modal.input(a, "Clonar repositório Git", "Baixa para ~/projects", initial = "https://github.com/",
                    hint = "URL do repositório", confirmLabel = "Clonar") { url -> clone(url) }
            }))
    }

    private fun setCwd(f: File) { prefs.edit().putString("cwd", f.path).apply(); updateComposer() }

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
