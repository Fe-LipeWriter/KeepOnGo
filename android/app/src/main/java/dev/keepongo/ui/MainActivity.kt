// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.keepongo.core.*
import dev.keepongo.service.AgentService

/** Uma tela: construída uma vez, depois só atualiza dados (sem reconstruir a árvore de Views). */
interface Screen {
    val view: View
    fun update()
}

/** Tela sobreposta às abas (Configurações, Terminal): tela cheia no celular, painel central em telas largas. */
interface Overlay : Screen {
    fun setChrome(spec: PaneSpec)
    fun onHidden() {}
}

/**
 * Casca do app: duas abas (Tarefas, Agentes) e a conversa em tela cheia por cima.
 * Atualizações vindas do núcleo são coalescidas em no máximo uma por quadro.
 */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var body: FrameLayout
    private val sidebar by lazy { LinearLayout(this) }
    private val center by lazy { FrameLayout(this) }
    private val sideTabs = ArrayList<TextView>()
    private var spec: PaneSpec? = null
    private var sidebarOpen = true
    /** Rascunhos de resposta e anexos por conversa (trocar de conversa não descarta nada). */
    private val drafts = HashMap<String, String>()
    private val draftFiles = HashMap<String, List<Attachment>>()
    /** Compositor que pediu o seletor de arquivos ("task" | "reply"): sobrevive à recriação. */
    private var pickTarget = "task"
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private val tabs = ArrayList<TextView>()
    private lateinit var tasks: TasksScreen
    private lateinit var agents: AgentsScreen
    private var session: SessionScreen? = null
    var login: LoginSheet? = null
    private var tab = 0
    val main = Handler(Looper.getMainLooper())
    private var pending = false
    private val listener: () -> Unit = { scheduleUpdate() }

    private var safeMode = false
    /** Configurações do KeepOnGo (engrenagem): sobrepõe a lista no celular e ocupa o painel central em telas largas. */
    private var settings: Overlay? = null

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        applyOverrideConfiguration(dev.keepongo.Lang.overrides(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Uma falha anterior foi registrada: mostra antes de tentar de novo (evita loop de crash)
        CrashLog.pending(this)?.let { showDiagnostic(it, retry = true); return }
        try {
            savedInstanceState?.getString("pickTarget")?.let { pickTarget = it }
            start(UiState.decode(savedInstanceState?.getString("ui")))
            if (savedInstanceState?.getBoolean("settings") == true) openSettings()
            if (savedInstanceState?.getBoolean("terminal") == true) openTerminal()
        } catch (t: Throwable) {
            CrashLog.record(this, t, "MainActivity.onCreate")
            showDiagnostic(CrashLog.pending(this) ?: t.toString(), retry = true)
        }
    }

    /**
     * Tela mínima de diagnóstico (só Views básicas, sem o design system), exibida em vez de fechar o app.
     * O mesmo texto vai para Download/KeepOnGo-erro.txt.
     */
    private fun showDiagnostic(report: String, retry: Boolean) {
        safeMode = true
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
            setBackgroundColor(0xFF111317.toInt())
        }
        col.addView(TextView(this).apply {
            text = tr("O KeepOnGo encontrou um erro"); textSize = 20f; setTextColor(0xFFFFFFFF.toInt())
        })
        col.addView(TextView(this).apply {
            text = tr("Os detalhes foram salvos em {0}. Seus dados e sessões estão preservados.", "Download/KeepOnGo-erro.txt")
            textSize = 14f; setTextColor(0xFFB0B6C3.toInt()); setPadding(0, pad / 2, 0, pad)
        })
        col.addView(android.widget.ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = report; textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFFE6E8EC.toInt()); setTextIsSelectable(true)
            })
        }, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        if (retry) col.addView(android.widget.Button(this).apply {
            text = tr("Continuar")
            setOnClickListener { CrashLog.clear(this@MainActivity); recreate() }
        })
        setContentView(col)
    }

    private fun start(saved: UiState = UiState()) {
        Ui.init(this)
        AgentService.ensureCore(this)
        AgentService.recoverIfNeeded(this, "o aplicativo foi reaberto após interrupção")
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        tasks = TasksScreen(this)
        agents = AgentsScreen(this)
        content = FrameLayout(this)
        nav = buildNav()
        body = FrameLayout(this)
        root = FrameLayout(this).apply {
            setBackgroundColor(Ui.p.bg)
            addView(body, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                val side = bars.left to bars.right
                v.setPadding(side.first, 0, side.second, 0) // deitado: barras/recortes laterais
                bars.top to maxOf(bars.bottom, ime.bottom)
            } else @Suppress("DEPRECATION") (insets.systemWindowInsetTop to insets.systemWindowInsetBottom)
            v.setPadding(v.paddingLeft, top, v.paddingRight, bottom)
            insets
        }
        setContentView(root)
        setupWindow() // depois do setContentView: a DecorView já existe (evita NPE em alguns aparelhos com Android 15)
        // Sem nenhum agente pronto, a primeira coisa a fazer é configurar um
        tab = saved.tab
        if (Agents.ALL.none { Agents.ready(this, it.id) }) tab = 1
        sidebarOpen = saved.sidebarOpen
        tasks.input.setText(saved.draftTask)
        tasks.attach.set(saved.taskFiles)
        tasks.searchText = saved.search
        saved.openKey?.takeIf { SessionStore.conversation(it).isNotEmpty() }?.let { k ->
            session = SessionScreen(this, k).also { if (saved.draftReply.isNotEmpty()) it.draft = saved.draftReply; it.attach.set(saved.replyFiles) }
        }
        applyLayout(force = true)
    }

    private fun setupWindow() {
        window.setBackgroundDrawable(ColorDrawable(Ui.p.bg))
        @Suppress("DEPRECATION")
        run { window.statusBarColor = 0; window.navigationBarColor = Ui.p.surface }
        if (Build.VERSION.SDK_INT >= 30) {
            window.decorView // garante a DecorView antes de pedir o controlador de insets
            window.setDecorFitsSystemWindows(false)
            val light = if (Ui.p.dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(light,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        }
    }

    private fun buildNav() = hbox(12, 8).apply {
        setBackgroundColor(Ui.p.surface)
        gravity = Gravity.CENTER
        listOf(tr("Tarefas"), tr("Agentes")).forEachIndexed { i, label ->
            val t = text(label, T.Label, lines = 1).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), dp(10), dp(12), dp(10))
                onTap { if (tab != i) { tab = i; show() } }
            }
            tabs.add(t)
            addView(t, lp(0, WRAP, 1f).margins(dp(6), 0, dp(6), 0))
        }
    }

    // ───────────── composição adaptativa ─────────────

    /**
     * Escolhe a composição pelas dimensões ATUAIS da janela (screenWidthDp/HeightDp refletem multijanela,
     * janelas livres e dobráveis), não pela orientação nem pelo modelo do aparelho. As Views são
     * reaproveitadas: textos em composição, rolagem e conversa aberta continuam; nenhum agente é tocado.
     */
    private fun applyLayout(force: Boolean = false, conf: Configuration? = null) {
        val c = conf ?: resources.configuration
        val next = Adaptive.select(c.screenWidthDp, c.screenHeightDp)
        if (!force && next == spec) { show(); return }
        spec = next
        for (v in listOf(content, nav, sidebar, center, tasks.view)) (v.parent as? ViewGroup)?.removeView(v)
        session?.view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        agents.view.let { (it.parent as? ViewGroup)?.removeView(it) }
        body.removeAllViews(); content.removeAllViews(); center.removeAllViews(); sidebar.removeAllViews()
        if (next.pane == Pane.COMPACT) {
            tasks.useWide(false, low = next.lowHeight)
            body.addView(vbox().apply { addView(content, lp(h = 0, weight = 1f)); addView(nav, lp()) }, FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            buildSidebar(next.lowHeight)
            tasks.useWide(true, low = next.lowHeight, sidebar = sidebar)
            body.addView(hbox().apply {
                addView(sidebar, LinearLayout.LayoutParams(dp(next.sidebarDp), MATCH))
                addView(View(this@MainActivity).apply { setBackgroundColor(Ui.p.outline) }, LinearLayout.LayoutParams(1, MATCH))
                addView(center, lp(0, MATCH, 1f))
            }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        show()
    }

    /**
     * Painel esquerdo compacto: identidade + "Nova tarefa" numa linha e Tarefas/Agentes lado a lado
     * (em janelas baixas, tudo numa única linha). O espaço restante fica para a lista de pastas e sessões.
     */
    private fun buildSidebar(low: Boolean) {
        sidebar.orientation = LinearLayout.VERTICAL
        sidebar.setBackgroundColor(Ui.p.bg)
        sideTabs.clear()
        val segmented = hbox(3, 3).apply {
            background = shape(Ui.p.surface, 999f, if (Ui.p.dark) null else Ui.p.outline)
            listOf(tr("Tarefas"), tr("Agentes")).forEachIndexed { i, label ->
                val t = text(label, T.Label, lines = 1).apply {
                    gravity = Gravity.CENTER; minHeight = dp(36); setPadding(dp(8), 0, dp(8), 0)
                    onTap { session = null; settings = null; tab = i; show() }
                }
                sideTabs.add(t)
                addView(t, lp(0, WRAP, 1f))
            }
        }
        val newTask = text(if (low) "" else tr("Nova"), T.Label, Ui.p.onAccent, lines = 1).apply {
            leadingIcon(Icon.PLUS, Ui.p.onAccent, 16, if (low) 0 else 6)
            gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(40)
            setPadding(dp(if (low) 12 else 14), 0, dp(if (low) 12 else 14), 0)
            background = touchable(gradient(999f), 999f); contentDescription = tr("Nova tarefa")
            onTap(haptic = true) { session = null; settings = null; tab = 0; show(); tasks.input.requestFocus() }
        }
        if (low) {
            sidebar.addView(hbox(10, 6).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(IconView(this@MainActivity, Icon.LOGO, Ui.p.accent, 22).apply { contentDescription = "KeepOnGo" }, LinearLayout.LayoutParams(dp(28), dp(28)).margins(r = dp(8)))
                addView(segmented, lp(0, WRAP, 1f))
                addView(newTask, lp(WRAP).margins(l = dp(8)))
                addView(gearButton(), LinearLayout.LayoutParams(dp(40), dp(40)).margins(l = dp(4)))
            })
        } else {
            sidebar.addView(hbox(14, 8).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(IconView(this@MainActivity, Icon.LOGO, Ui.p.accent, 22), LinearLayout.LayoutParams(dp(28), dp(28)))
                addView(text("KeepOnGo", T.Headline), lp(0, WRAP, 1f).margins(l = dp(6)))
                addView(newTask, lp(WRAP))
                addView(gearButton(), LinearLayout.LayoutParams(dp(40), dp(40)).margins(l = dp(4)))
            })
            sidebar.addView(segmented, lp().margins(dp(12), dp(2), dp(12), dp(6)))
        }
    }

    /** Telas largas: a engrenagem fica na barra lateral (alinhada ao título); no celular, no título de cada aba. */
    val isWide get() = spec?.pane?.let { it != Pane.COMPACT } == true

    /** Engrenagem das configurações (ícone vetorial próprio), alinhada ao título. */
    fun gearButton(): View = IconView(this, Icon.GEAR, Ui.p.muted, 22).apply {
        contentDescription = tr("Configurações"); background = touchable(null, 999f)
        onTap { openSettings() }
    }

    fun openSettings() { stash(); session = null; settings = (settings as? SettingsScreen) ?: SettingsScreen(this).also { settings?.onHidden() }; show() }
    fun closeSettings() { settings?.onHidden(); settings = null; show() }
    /** Terminal integrado (aberto pela aba Ferramentas); o shell continua vivo ao fechar. */
    fun openTerminal() { stash(); session = null; settings = (settings as? TerminalScreen) ?: TerminalScreen(this).also { settings?.onHidden() }; show() }

    /**
     * Troca o idioma sem reinstalar e sem recriar a Activity: o estado da interface (rascunhos, anexos,
     * conversa aberta, busca, painel) é capturado, as telas são reconstruídas com os novos textos e o estado
     * é devolvido. Agentes rodam no serviço e não são tocados; nada é reenviado.
     */
    fun applyLanguage(tag: String) {
        val st = snapshot()
        dev.keepongo.Lang.choose(this, tag)
        // Sem resources.updateConfiguration: os textos vêm do catálogo e a direção é aplicada na raiz em show();
        // regravar uma cópia da configuração congelava as dimensões da janela (regressão 0.7.6).
        AgentService.channels(this) // nomes dos canais de notificação no novo idioma
        login?.dismiss(); login = null
        session = null; settings = null
        tabs.clear(); sideTabs.clear()
        start(st)
        openSettings()
    }

    private fun snapshot() = UiState(tab, session?.conversationKey, tasks.input.text.toString(), session?.draft.orEmpty(),
        sidebarOpen, tasks.searchText, tasks.attach.items.toList(), session?.attach?.items?.toList().orEmpty())

    private fun show() {
        val s = session
        val sp = spec ?: return
        root.layoutDirection = if (I18n.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        val st = settings
        if (st != null && s == null) {
            if (sp.pane == Pane.COMPACT) {
                content.removeAllViews(); nav.visibility = View.GONE
                (st.view.parent as? ViewGroup)?.removeView(st.view)
                content.addView(st.view, FrameLayout.LayoutParams(MATCH, MATCH))
            } else {
                center.removeAllViews()
                (st.view.parent as? ViewGroup)?.removeView(st.view)
                center.addView(st.view, FrameLayout.LayoutParams(MATCH, MATCH))
                sidebar.visibility = View.VISIBLE; (sidebar.parent as? LinearLayout)?.getChildAt(1)?.visibility = View.VISIBLE
                sideTabs.forEach { t -> t.background = touchable(null, 999f); t.setTextColor(Ui.p.muted) }
                tasks.org.selectedKey = null
            }
            st.setChrome(sp); st.update()
            return
        }
        if (sp.pane == Pane.COMPACT) {
            content.removeAllViews()
            nav.visibility = if (s != null) View.GONE else View.VISIBLE
            val screen: Screen = s ?: if (tab == 0) tasks else agents
            (screen.view.parent as? ViewGroup)?.removeView(screen.view)
            content.addView(screen.view, FrameLayout.LayoutParams(MATCH, MATCH))
            tabs.forEachIndexed { i, t ->
                val on = i == tab
                t.setTextColor(if (on) Ui.p.accent else Ui.p.muted)
                t.background = if (on) shape(Ui.p.tint(Ui.p.accent, 0x1F), 999f) else null
            }
            tasks.org.selectedKey = null
        } else {
            center.removeAllViews()
            val v = when {
                s != null -> s.view
                tab == 1 -> agents.view
                else -> tasks.newTaskPane()
            }
            (v.parent as? ViewGroup)?.removeView(v)
            center.addView(v, FrameLayout.LayoutParams(MATCH, MATCH))
            sidebar.visibility = if (sp.pane == Pane.MEDIUM && s != null && !sidebarOpen) View.GONE else View.VISIBLE
            (sidebar.parent as? LinearLayout)?.getChildAt(1)?.visibility = sidebar.visibility
            sideTabs.forEachIndexed { i, t ->
                val on = s == null && i == tab || (s != null && i == 0)
                t.background = touchable(if (on) shape(Ui.p.tint(Ui.p.accent, 0x2A), 999f) else null, 999f)
                t.setTextColor(if (on) Ui.p.text else Ui.p.muted)
            }
            tasks.org.selectedKey = s?.conversationKey
        }
        s?.setChrome(sp)
        (s ?: if (tab == 0) tasks else agents).update()
        if (sp.pane != Pane.COMPACT && s != null) tasks.update()
    }

    /** Telas médias: oculta a lista lateral para dar mais espaço à conversa. */
    fun toggleSidebar() { sidebarOpen = !sidebarOpen; show() }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!safeMode && ::tasks.isInitialized) applyLayout(conf = newConfig)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (safeMode || !::tasks.isInitialized) return
        out.putString("ui", snapshot().encode())
        out.putBoolean("settings", settings is SettingsScreen)
        out.putBoolean("terminal", settings is TerminalScreen)
        out.putString("pickTarget", pickTarget)
    }

    // ───────────── anexos: seletor de documentos do Android ─────────────

    /** Abre o seletor nativo (vários arquivos). O resultado vai para o compositor `target` ("task" | "reply"). */
    fun pickFiles(target: String) {
        pickTarget = target
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        runCatching { startActivityForResult(i, REQ_FILES) }
            .onFailure { android.widget.Toast.makeText(this, tr("Nenhum seletor de arquivos disponível neste aparelho"), android.widget.Toast.LENGTH_LONG).show() }
    }

    @Deprecated("API antiga, suficiente aqui")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_FILES || resultCode != RESULT_OK || data == null || !::tasks.isInitialized) return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        // Permissão persistente: o anexo continua legível após girar a tela ou se o app for recriado
        val list = uris.map { u -> FileStage.keep(this, u); FileStage.describe(this, u) }
        if (list.isEmpty()) return
        val bar = if (pickTarget == "reply") session?.attach else tasks.attach
        (bar ?: tasks.attach).add(list)
    }

    companion object { private const val REQ_FILES = 41 }

    fun openConversation(key: String) {
        stash(); settings = null
        session = SessionScreen(this, key).also { s -> drafts.remove(key)?.let { s.draft = it }; draftFiles.remove(key)?.let { s.attach.set(it) } }
        show()
    }
    /** Guarda rascunho e anexos da conversa aberta antes de trocar. */
    private fun stash() { session?.let { drafts[it.conversationKey] = it.draft; draftFiles[it.conversationKey] = it.attach.items.toList() } }
    fun closeConversation() { stash(); session = null; show() }
    fun onConversationDeleted(key: String) { drafts.remove(key); draftFiles.remove(key)?.let { FileStage.release(this, it) }; if (session?.conversationKey == key) closeConversation() }
    fun goToAgents() { settings = null; closeConversation(); tab = 1; show() }
    fun goToTasks() { settings = null; closeConversation(); tab = 0; show() }

    fun openLogin(agent: String, extraArgs: List<String> = emptyList()) {
        AgentService.keepAlive(this) // o login continua com o app em segundo plano (navegador aberto)
        // OpenCode: primeiro o provedor (tela nativa); o CLI só abre depois da escolha
        if (agent == "opencode" && extraArgs.isEmpty()) Logins.cancel() else Logins.start(this, agent, extraArgs)
        login?.dismiss()
        login = LoginSheet(this, agent).also { it.show() }
    }

    private fun scheduleUpdate() {
        if (pending) return
        pending = true
        main.postDelayed({ pending = false; update() }, 16)
    }

    private fun update() {
        if (isFinishing || isDestroyed || safeMode || !::tasks.isInitialized) return
        try {
            val s = session
            settings?.takeIf { s == null }?.update() ?: (s ?: if (tab == 0) tasks else agents).update()
            // Telas largas: a lista lateral e a Atividade acompanham os eventos ao vivo
            if (spec?.pane != Pane.COMPACT && s != null) tasks.update()
            login?.update()
        } catch (t: Throwable) {
            CrashLog.record(this, t, "MainActivity.update")
            showDiagnostic(CrashLog.pending(this) ?: t.toString(), retry = true)
        }
    }

    override fun onStart() {
        super.onStart()
        SessionStore.addListener(listener); Bootstrap.addListener(listener); Logins.addListener(listener); Tools.addListener(listener)
        update()
    }

    override fun onResume() { super.onResume(); if (!safeMode) { login?.onResumeCheckClipboard(); update() } }

    override fun onStop() {
        SessionStore.removeListener(listener); Bootstrap.removeListener(listener); Logins.removeListener(listener); Tools.removeListener(listener)
        super.onStop()
    }

    @Deprecated("API antiga, suficiente aqui")
    override fun onBackPressed() {
        when {
            safeMode -> @Suppress("DEPRECATION") super.onBackPressed()
            session != null -> closeConversation()
            settings != null -> closeSettings()
            tab != 0 && Agents.ALL.any { Agents.ready(this, it.id) } -> goToTasks()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
