package dev.keepongo.ui

import android.Manifest
import android.app.Activity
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

/**
 * Casca do app: duas abas (Tarefas, Agentes) e a conversa em tela cheia por cima.
 * Atualizações vindas do núcleo são coalescidas em no máximo uma por quadro.
 */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var body: FrameLayout
    private lateinit var scrim: FrameLayout
    private lateinit var activity: ActivityPanel
    private val sidebar by lazy { LinearLayout(this) }
    private val center by lazy { FrameLayout(this) }
    private val activitySlot by lazy { FrameLayout(this) }
    private val sideTabs = ArrayList<LinearLayout>()
    private var spec: PaneSpec? = null
    private var activityOpen = true
    private var overlayRequested = false
    private var sidebarOpen = true
    /** Rascunhos de resposta por conversa (trocar de conversa não descarta o que foi digitado). */
    private val drafts = HashMap<String, String>()
    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private val tabs = ArrayList<TextView>()
    private lateinit var tasks: TasksScreen
    private lateinit var agents: AgentsScreen
    private var session: SessionScreen? = null
    var login: LoginSheet? = null
    private var tab = 0
    private val main = Handler(Looper.getMainLooper())
    private var pending = false
    private val listener: () -> Unit = { scheduleUpdate() }

    private var safeMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Uma falha anterior foi registrada: mostra antes de tentar de novo (evita loop de crash)
        CrashLog.pending(this)?.let { showDiagnostic(it, retry = true); return }
        try {
            start(UiState.decode(savedInstanceState?.getString("ui")))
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
            text = "O KeepOnGo encontrou um erro"; textSize = 20f; setTextColor(0xFFFFFFFF.toInt())
        })
        col.addView(TextView(this).apply {
            text = "Os detalhes foram salvos em Download/KeepOnGo-erro.txt. Seus dados e sessões estão preservados."
            textSize = 14f; setTextColor(0xFFB0B6C3.toInt()); setPadding(0, pad / 2, 0, pad)
        })
        col.addView(android.widget.ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = report; textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(0xFFE6E8EC.toInt()); setTextIsSelectable(true)
            })
        }, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        if (retry) col.addView(android.widget.Button(this).apply {
            text = "Continuar"
            setOnClickListener { CrashLog.clear(this@MainActivity); recreate() }
        })
        setContentView(col)
    }

    private fun start(saved: UiState = UiState()) {
        Ui.init(this)
        AgentService.ensureCore(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        tasks = TasksScreen(this)
        agents = AgentsScreen(this)
        activity = ActivityPanel(this) { toggleActivity() }
        content = FrameLayout(this)
        nav = buildNav()
        body = FrameLayout(this)
        scrim = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Ui.p.tint(0xFF000000.toInt(), 0x88))
            setOnClickListener { toggleActivity() } // toque fora recolhe
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Ui.p.bg)
            addView(body, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(scrim, FrameLayout.LayoutParams(MATCH, MATCH))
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
        activityOpen = saved.activityOpen; sidebarOpen = saved.sidebarOpen
        tasks.input.setText(saved.draftTask)
        tasks.searchText = saved.search
        saved.openKey?.takeIf { SessionStore.conversation(it).isNotEmpty() }?.let { k ->
            session = SessionScreen(this, k).also { if (saved.draftReply.isNotEmpty()) it.draft = saved.draftReply }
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
        listOf("Tarefas", "Agentes").forEachIndexed { i, label ->
            val t = text(label, T.Label).apply {
                gravity = Gravity.CENTER; setPadding(dp(22), dp(10), dp(22), dp(10))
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
    private fun applyLayout(force: Boolean = false) {
        val c = resources.configuration
        val next = Adaptive.select(c.screenWidthDp, c.screenHeightDp)
        if (!force && next == spec) { show(); return }
        spec = next
        for (v in listOf(content, nav, sidebar, center, activity.view, tasks.view)) (v.parent as? ViewGroup)?.removeView(v)
        session?.view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        agents.view.let { (it.parent as? ViewGroup)?.removeView(it) }
        body.removeAllViews(); content.removeAllViews(); center.removeAllViews(); sidebar.removeAllViews(); scrim.removeAllViews()
        if (next.pane == Pane.COMPACT) {
            tasks.useWide(false)
            body.addView(vbox().apply { addView(content, lp(h = 0, weight = 1f)); addView(nav, lp()) }, FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            buildSidebar()
            tasks.useWide(true, sidebar)
            body.addView(hbox().apply {
                addView(sidebar, LinearLayout.LayoutParams(dp(next.sidebarDp), MATCH))
                addView(View(this@MainActivity).apply { setBackgroundColor(Ui.p.outline) }, LinearLayout.LayoutParams(1, MATCH))
                addView(center, lp(0, MATCH, 1f))
                if (next.activityInline) addView(activitySlot, LinearLayout.LayoutParams(dp(next.activityDp), MATCH))
            }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        show()
    }

    /** Painel esquerdo: identidade, navegação, Nova tarefa (gradiente), busca e lista hierárquica. */
    private fun buildSidebar() {
        sidebar.orientation = LinearLayout.VERTICAL
        sidebar.setBackgroundColor(Ui.p.bg)
        sidebar.addView(hbox(18, 14).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text("»", T.Display, Ui.p.accent))
            addView(text("KeepOnGo", T.Title), lp(WRAP).margins(l = dp(8)))
        })
        sideTabs.clear()
        listOf("Tarefas" to "☑", "Agentes" to "◇").forEachIndexed { i, (label, icon) ->
            val row = hbox(14, 10).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(text(icon, T.Title, Ui.p.muted), LinearLayout.LayoutParams(dp(26), WRAP))
                addView(text(label, T.Label), lp(WRAP).margins(l = dp(10)))
                onTap { session = null; tab = i; show() }
            }
            sideTabs.add(row)
            sidebar.addView(row, lp().margins(dp(10), dp(2), dp(10), dp(2)))
        }
        sidebar.addView(text("＋  Nova tarefa", T.Label, Ui.p.onAccent).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12))
            background = touchable(gradient(16f), 16f)
            onTap(haptic = true) { session = null; tab = 0; show(); tasks.input.requestFocus() }
        }, lp().margins(dp(12), dp(12), dp(12), dp(12)))
    }

    private fun show() {
        val s = session
        val sp = spec ?: return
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
            sideTabs.forEachIndexed { i, row ->
                val on = s == null && i == tab || (s != null && i == 0)
                row.background = touchable(if (on) shape(Ui.p.tint(Ui.p.accent, 0x24), 14f) else null, 14f)
                (row.getChildAt(1) as TextView).setTextColor(if (on) Ui.p.text else Ui.p.muted)
                (row.getChildAt(0) as TextView).setTextColor(if (on) Ui.p.accent else Ui.p.muted)
            }
            tasks.org.selectedKey = s?.conversationKey
        }
        placeActivity()
        (s ?: if (tab == 0) tasks else agents).update()
        if (sp.pane != Pane.COMPACT && s != null) tasks.update()
    }

    /** Atividade: fixa à direita (três painéis) ou sobreposta e recolhível (demais composições). */
    private fun placeActivity() {
        val sp = spec ?: return
        val s = session
        (activity.view.parent as? ViewGroup)?.removeView(activity.view)
        activitySlot.removeAllViews(); scrim.removeAllViews()
        val shown = s != null && activityOpen && (sp.activityInline || overlayRequested)
        if (sp.activityInline) {
            scrim.visibility = View.GONE
            activitySlot.visibility = if (shown) View.VISIBLE else View.GONE
            if (shown) activitySlot.addView(activity.view, FrameLayout.LayoutParams(MATCH, MATCH).apply { setMargins(0, dp(10), dp(10), dp(10)) })
        } else {
            activitySlot.visibility = View.GONE
            if (shown) {
                val w = if (sp.pane == Pane.COMPACT) minOf(dp(340), resources.displayMetrics.widthPixels - dp(40)) else dp(sp.activityDp)
                scrim.addView(activity.view, FrameLayout.LayoutParams(w, MATCH, Gravity.END).apply { setMargins(0, dp(8), dp(8), dp(8)) })
                if (scrim.visibility != View.VISIBLE) {
                    scrim.visibility = View.VISIBLE
                    scrim.alpha = 0f; scrim.animate().alpha(1f).setDuration(160).start()
                    activity.view.translationX = dpf(40f)
                    activity.view.animate().translationX(0f).setDuration(200).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
                }
            } else scrim.visibility = View.GONE
        }
        if (shown) activity.update(s!!.chainNow().ifEmpty { SessionStore.conversation(s.conversationKey) })
        s?.setChrome(sp.pane, shown)
    }

    /** Mostra/recolhe a Atividade (botão ◷ da conversa, » do painel ou toque fora dele). */
    fun toggleActivity() {
        val sp = spec ?: return
        if (sp.activityInline) activityOpen = !activityOpen
        else { overlayRequested = !overlayRequested; activityOpen = true }
        placeActivity()
    }

    /** Telas médias: oculta a lista lateral para dar mais espaço à conversa. */
    fun toggleSidebar() { sidebarOpen = !sidebarOpen; show() }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!safeMode && ::tasks.isInitialized) applyLayout()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (safeMode || !::tasks.isInitialized) return
        out.putString("ui", UiState(tab, session?.conversationKey, tasks.input.text.toString(), session?.draft.orEmpty(),
            activityOpen, sidebarOpen, tasks.searchText).encode())
    }

    fun openConversation(key: String) {
        session?.let { drafts[it.conversationKey] = it.draft }
        overlayRequested = false
        session = SessionScreen(this, key).also { s -> drafts.remove(key)?.let { s.draft = it } }
        if (spec?.pane == Pane.MEDIUM) sidebarOpen = sidebarOpen // mantém a escolha do usuário
        show()
    }
    fun closeConversation() { session?.let { drafts[it.conversationKey] = it.draft }; session = null; overlayRequested = false; show() }
    fun onConversationDeleted(key: String) { drafts.remove(key); if (session?.conversationKey == key) closeConversation() }
    fun goToAgents() { closeConversation(); tab = 1; show() }
    fun goToTasks() { closeConversation(); tab = 0; show() }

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
            (s ?: if (tab == 0) tasks else agents).update()
            // Telas largas: a lista lateral e a Atividade acompanham os eventos ao vivo
            if (spec?.pane != Pane.COMPACT && s != null) tasks.update()
            if (s != null && activity.view.parent != null) activity.update(s.chainNow())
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
            scrim.visibility == View.VISIBLE -> toggleActivity()
            session != null -> closeConversation()
            tab != 0 && Agents.ALL.any { Agents.ready(this, it.id) } -> goToTasks()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
