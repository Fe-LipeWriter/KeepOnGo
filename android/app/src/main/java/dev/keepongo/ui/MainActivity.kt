package dev.keepongo.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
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
    private lateinit var root: LinearLayout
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
            start()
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

    private fun start() {
        Ui.init(this)
        AgentService.ensureCore(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        tasks = TasksScreen(this)
        agents = AgentsScreen(this)
        content = FrameLayout(this)
        nav = buildNav()
        root = vbox().apply {
            setBackgroundColor(Ui.p.bg)
            addView(content, lp(h = 0, weight = 1f))
            addView(nav, lp())
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                val ime = insets.getInsets(WindowInsets.Type.ime())
                bars.top to maxOf(bars.bottom, ime.bottom)
            } else @Suppress("DEPRECATION") (insets.systemWindowInsetTop to insets.systemWindowInsetBottom)
            v.setPadding(0, top, 0, bottom)
            insets
        }
        setContentView(root)
        setupWindow() // depois do setContentView: a DecorView já existe (Xiaomi/Android 15 dava NPE antes)
        // Sem nenhum agente pronto, a primeira coisa a fazer é configurar um
        if (Agents.ALL.none { Agents.ready(this, it.id) }) tab = 1
        show()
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

    private fun show() {
        content.removeAllViews()
        val s = session
        nav.visibility = if (s != null) View.GONE else View.VISIBLE
        val screen: Screen = s ?: if (tab == 0) tasks else agents
        (screen.view.parent as? FrameLayout)?.removeView(screen.view)
        content.addView(screen.view, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.forEachIndexed { i, t ->
            val on = i == tab
            t.setTextColor(if (on) Ui.p.accent else Ui.p.muted)
            t.background = if (on) shape(Ui.p.tint(Ui.p.accent, 0x1F), 999f) else null
        }
        screen.update()
    }

    fun openConversation(key: String) { session = SessionScreen(this, key); show() }
    fun closeConversation() { session = null; show() }
    fun goToAgents() { session = null; tab = 1; show() }
    fun goToTasks() { session = null; tab = 0; show() }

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
            (session ?: if (tab == 0) tasks else agents).update()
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
            tab != 0 && Agents.ALL.any { Agents.ready(this, it.id) } -> goToTasks()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
