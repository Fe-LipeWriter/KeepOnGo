package dev.keepongo.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.keepongo.core.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Painel "Atividade" (0.7.4): linha do tempo das operações do agente, arquivos alterados, permissões
 * e informações do agente e da ramificação Git. Só mostra o que está no log da sessão (nada simulado).
 * Em telas amplas fica fixo à direita; nas demais abre sobreposto e recolhe com um toque.
 */
class ActivityPanel(private val a: MainActivity, private val onCollapse: () -> Unit) {
    private val body = a.vbox()
    private val collapse = a.text("»", T.Title, Ui.p.muted).apply {
        gravity = Gravity.CENTER; background = a.touchable(null, 999f); contentDescription = "Recolher painel"
        onTap { onCollapse() }
    }
    val view: View = a.vbox().apply {
        background = a.shape(Ui.p.surface, 22f, if (Ui.p.dark) null else Ui.p.outline)
        addView(a.hbox(18, 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(a.text("Atividade", T.Headline), lp(0, WRAP, 1f))
            addView(collapse, LinearLayout.LayoutParams(a.dp(36), a.dp(36)))
        })
        addView(ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(body) }, lp(h = 0, weight = 1f))
        isClickable = true // não deixa o toque atravessar para a conversa
    }
    private var signature = ""
    private val time = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val branchCache = HashMap<String, Pair<Long, String?>>()

    fun update(chain: List<Session>) {
        val last = chain.lastOrNull()
        val sig = chain.joinToString { "${it.id}:${it.cards.size}:${it.status}:${it.cards.count { c -> c.resolved != null }}:${it.cards.count { c -> !c.ok }}" }
        if (sig == signature) return
        signature = sig
        body.removeAllViews()
        if (last == null) { body.addView(note("Abra uma conversa para ver a atividade do agente.")); return }

        val timeline = ActivityLog.timeline(chain)
        for (e in timeline.take(80)) body.addView(entry(e))
        if (timeline.size > 80) body.addView(note("+ ${timeline.size - 80} eventos anteriores"))

        val files = ActivityLog.changedFiles(chain)
        section("Arquivos alterados")
        if (files.isEmpty()) body.addView(note("Nenhum arquivo alterado nesta conversa."))
        for (f in files) body.addView(a.hbox(18, 5).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(a.text("▢", T.Caption, Ui.p.muted), LinearLayout.LayoutParams(a.dp(18), WRAP))
            addView(a.text(f.substringAfterLast('/'), T.Body, lines = 1).apply { setTextIsSelectable(false) }, lp(0, WRAP, 1f).margins(l = a.dp(8)))
            setOnLongClickListener { copy(f); true }
        })

        val perms = ActivityLog.permissions(chain)
        if (perms.isNotEmpty()) {
            section("Permissões")
            for (p in perms.takeLast(20).reversed()) body.addView(a.vbox(18, 6).apply {
                val (label, color) = when (p.resolved) {
                    null -> "pendente" to Ui.p.warn
                    "allow" -> "permitido" to Ui.p.success
                    "always" -> "permitido nesta sessão" to Ui.p.success
                    "auto" -> "aprovado pelo modo" to Ui.p.success
                    "deny" -> "negado" to Ui.p.danger
                    else -> "expirou" to Ui.p.muted
                }
                addView(a.text("${p.title} · $label", T.Label, color))
                addView(a.text(p.body, T.Code, Ui.p.muted, lines = 2), lp().margins(t = a.dp(2)))
            })
        }

        section("Sessão")
        val spec = Agents.get(last.agent)
        info("Agente", Agents.name(last.agent) + ((last.modelUsed ?: last.model)?.let { " · " + Catalog.displayName(a, last.agent, it) } ?: ""), spec?.color)
        info("Pasta", last.cwd.replace(Runtime.HOME, "~"))
        branch(last.cwd)?.let { info("Branch", it) }
        val tokens = chain.sumOf { it.tokens }
        if (tokens > 0) info("Tokens", if (tokens >= 1000) "%.1fk".format(tokens / 1000.0) else tokens.toString())
        val cost = chain.sumOf { it.costUsd }
        if (cost > 0.0005) info("Custo informado", "US$ %.2f".format(cost))
        body.addView(View(a), LinearLayout.LayoutParams(1, a.dp(16)))
    }

    /** Lê .git/HEAD no máximo a cada 5 s por pasta (arquivo minúsculo; sem processos externos). */
    private fun branch(cwd: String): String? {
        val now = System.currentTimeMillis()
        branchCache[cwd]?.let { (t, b) -> if (now - t < 5000) return b }
        val b = runCatching { ActivityLog.gitBranch(cwd) }.getOrNull()
        branchCache[cwd] = now to b
        return b
    }

    private class Dot(ctx: android.content.Context, val color: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val s = ctx.dp(9)
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(s, s)
        override fun onDraw(c: Canvas) = c.drawCircle(s / 2f, s / 2f, s / 2f, p)
    }

    private fun entry(e: ActivityEntry) = a.hbox(18, 7).apply {
        gravity = Gravity.TOP
        val color = when (e.state) {
            ActivityEntry.State.OK -> Ui.p.success; ActivityEntry.State.FAILED -> Ui.p.danger
            ActivityEntry.State.PENDING -> Ui.p.warn; ActivityEntry.State.INFO -> Ui.p.accent
        }
        addView(Dot(a, color), lp(WRAP).margins(t = a.dp(5)))
        addView(a.text(if (e.ts > 0) time.format(Date(e.ts)) else "—", T.Caption, Ui.p.muted), LinearLayout.LayoutParams(a.dp(44), WRAP).margins(l = a.dp(10)))
        addView(a.vbox().apply {
            addView(a.text(e.title, T.Label, lines = 1))
            if (e.detail.isNotBlank()) addView(a.text(e.detail, T.Caption, Ui.p.muted, lines = 2), lp().margins(t = a.dp(1)))
        }, lp(0, WRAP, 1f).margins(l = a.dp(4)))
    }

    private fun section(title: String) {
        body.addView(View(a).apply { setBackgroundColor(Ui.p.outline) }, lp(h = 1).margins(a.dp(18), a.dp(12), a.dp(18), a.dp(10)))
        body.addView(a.text(title, T.Headline), lp().margins(a.dp(18), 0, a.dp(18), a.dp(6)))
    }

    private fun info(k: String, v: String, color: Int? = null) = body.addView(a.hbox(18, 4).apply {
        addView(a.text("$k:", T.Caption, Ui.p.muted), lp(WRAP))
        addView(a.text(v, T.Caption, color ?: Ui.p.text, lines = 2), lp(0, WRAP, 1f).margins(l = a.dp(6)))
    })

    private fun note(t: String) = a.text(t, T.Caption, Ui.p.muted).apply { setPadding(a.dp(18), a.dp(4), a.dp(18), a.dp(4)) }

    private fun copy(t: String) {
        a.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("KeepOnGo", t))
        Toast.makeText(a, "Caminho copiado", Toast.LENGTH_SHORT).show()
    }
}
