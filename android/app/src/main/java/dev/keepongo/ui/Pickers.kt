package dev.keepongo.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import dev.keepongo.core.*
import org.json.JSONArray
import java.io.File

/** Seletores compartilhados: modo de permissão, modelo por agente e pasta de trabalho. */
object Pickers {
    private fun dialog(a: Context) = AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_DayNight)
    private fun prefs(a: Context) = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    // ───────────── modo de permissão ─────────────

    val MODES = listOf(
        Triple("ask", "Perguntar antes de agir", "Você aprova comandos e edições (também pela notificação)"),
        Triple("edits", "Edições livres", "Edita arquivos sozinho; pergunta antes de rodar comandos"),
        Triple("auto", "Autonomia total", "Nada é perguntado — use em pastas que você confia"),
    )

    fun modeLabel(id: String) = MODES.firstOrNull { it.first == id }?.second ?: id
    fun mode(a: Context) = dev.keepongo.service.AgentService.modeFor(a)

    fun pickMode(a: MainActivity, anchor: android.view.View, done: () -> Unit) =
        pickMode(a, anchor, mode(a), "Permissões para novas tarefas", null) { prefs(a).edit().putString("mode", it).apply(); done() }

    /** Popover de modo genérico (padrão de novas tarefas ou uma conversa específica). */
    fun pickMode(a: MainActivity, anchor: android.view.View, cur: String, title: String, note: String?, pick: (String) -> Unit) {
        Popover(a, anchor).apply {
            header(title, note)
            for ((id, t, sub) in MODES) item(t, sub, selected = id == cur, tone = if (id == "auto") Ui.p.warn else Ui.p.text) { pick(id) }
        }.show()
    }

    /** Modo de uma conversa: escolha explícita dela, senão o que a última execução usou, senão o padrão. */
    fun convMode(a: Context, key: String, last: Session?): String =
        a.getSharedPreferences("conv", Context.MODE_PRIVATE).getString("p_$key", null) ?: last?.mode ?: mode(a)

    /**
     * Troca o modo de uma conversa: grava para as próximas mensagens e, se o agente estiver
     * trabalhando, aplica na hora (pedidos pendentes e futuros), sem reiniciar a tarefa.
     */
    fun setConvMode(a: MainActivity, key: String, last: Session?, m: String) {
        a.getSharedPreferences("conv", Context.MODE_PRIVATE).edit().putString("p_$key", m).apply()
        val live = last != null && (last.status == Status.RUNNING || last.status == Status.WAITING_YOU)
        val msg = when {
            !live -> "${modeLabel(m)} · vale a partir da próxima mensagem"
            last!!.agent == "codex" -> "O Codex não pede aprovações durante a execução: o modo vale a partir da próxima mensagem"
            dev.keepongo.service.AgentService.setMode(last.id, m) -> "${modeLabel(m)} · aplicado agora"
            else -> "${modeLabel(m)} · vale a partir da próxima mensagem"
        }
        Toast.makeText(a, msg, Toast.LENGTH_SHORT).show()
    }

    // ───────────── modelos e esforço ─────────────

    /**
     * Onde a escolha vale: padrão para novas tarefas (por agente) ou uma conversa específica
     * (vale para as próximas mensagens dela, preservando histórico e contexto).
     */
    abstract class Target(val agent: String) {
        abstract fun model(a: Context): String?
        abstract fun effort(a: Context): String?
        /** Grava modelo e esforço juntos: nunca deixa um par inválido para trás. */
        abstract fun set(a: Context, model: String?, effort: String?)
    }

    class Defaults(agent: String) : Target(agent) {
        override fun model(a: Context) = dev.keepongo.service.AgentService.modelFor(a, agent)
        override fun effort(a: Context) = dev.keepongo.service.AgentService.effortFor(a, agent)
        override fun set(a: Context, model: String?, effort: String?) {
            prefs(a).edit().apply {
                if (model == null) remove("model_$agent") else putString("model_$agent", model)
                if (effort == null) remove("effort_$agent") else putString("effort_$agent", effort)
            }.apply()
        }
    }

    /** Conversa: começa com o que a última execução usou; mudanças valem para a próxima mensagem. */
    class Conversation(agent: String, private val key: String, private val lastModel: String?, private val lastEffort: String?) : Target(agent) {
        private fun p(a: Context) = a.getSharedPreferences("conv", Context.MODE_PRIVATE)
        override fun model(a: Context) = if (p(a).contains("m_$key")) p(a).getString("m_$key", null) else lastModel
        override fun effort(a: Context) = if (p(a).contains("e_$key")) p(a).getString("e_$key", null) else lastEffort
        override fun set(a: Context, model: String?, effort: String?) {
            p(a).edit().putString("m_$key", model).putString("e_$key", effort).apply()
        }
        fun changed(a: Context) = model(a) != lastModel || effort(a) != lastEffort
    }

    fun model(a: Context, agent: String) = dev.keepongo.service.AgentService.modelFor(a, agent)
    fun effort(a: Context, agent: String) = dev.keepongo.service.AgentService.effortFor(a, agent)

    /** Rótulo do modelo: nome do escolhido (ou do padrão informado pelo agente). */
    fun modelLabel(a: Context, t: Target): String {
        val id = t.model(a)
        val known = id == null || Catalog.cached(a, t.agent) == null || Catalog.find(a, t.agent, id) != null
        return (id?.let { Catalog.displayName(a, t.agent, it) } ?: Catalog.find(a, t.agent, null)?.let { "Padrão · ${it.name}" } ?: "Modelo padrão") +
            (if (known) "" else " ⚠")
    }
    fun modelLabel(a: Context, agent: String) = modelLabel(a, Defaults(agent))

    /** Chip de esforço: null quando o modelo não oferece níveis (então o chip some). */
    fun effortChip(a: Context, t: Target): String? {
        val levels = Catalog.effortsFor(a, t.agent, t.model(a))
        val e = t.effort(a)
        if (levels.isEmpty()) return e?.let { "Esforço: $it ⚠" } // guardado mas não oferecido: mostra, não troca
        return e?.let { "Esforço: ${Catalog.effortLabel(it)}" + (if (it in levels) "" else " ⚠") } ?: "Esforço padrão"
    }
    fun effortChip(a: Context, agent: String) = effortChip(a, Defaults(agent))

    /** Popover de modelos (nome, id exato, descrição). Consulta o agente se o cache estiver velho. */
    fun pickModel(a: MainActivity, anchor: android.view.View, t: Target, done: () -> Unit) {
        val pop = Popover(a, anchor)
        fun fill(p: Popover) {
            val entry = Catalog.cached(a, t.agent)
            p.header("Modelo · ${Agents.name(t.agent)}", if (entry == null) null else "Lista informada pelo próprio agente")
            if (entry == null) { p.loading("Consultando ${Agents.name(t.agent)}…"); return }
            val models = entry.models.sortedBy { if (it.legacy) 1 else 0 }
            val cur = t.model(a)
            val def = models.firstOrNull { it.isDefault }
            p.item("Padrão do agente", def?.let { "${it.name} · ${it.id}" }, selected = cur == null) { chooseModel(a, anchor, t, null, done) }
            if (cur != null && models.none { it.id == cur })
                p.item(cur, "Não aparece mais na lista do agente · mantido até você trocar", selected = true, tone = Ui.p.warn) { done() }
            var legacyHeader = false
            for (m in models) {
                if (m.legacy && !legacyHeader) { p.divider(); p.header("Versões anteriores"); legacyHeader = true }
                p.item(m.name, m.id + (m.description?.let { " · $it" } ?: ""), selected = m.id == cur,
                    trailing = if (m.efforts.isNotEmpty() && entry.effortSupported) "⚡${m.efforts.size}" else null) { chooseModel(a, anchor, t, m.id, done) }
            }
            p.divider()
            p.item("↻ Atualizar lista", tone = Ui.p.accent) { refreshThen(a, t.agent) { pickModel(a, anchor, t, done) } }
            p.item("Outro identificador…", tone = Ui.p.accent) { ask(a, "Identificador exato do modelo", cur ?: "") { chooseModel(a, anchor, t, it, done) } }
        }
        fill(pop); pop.show()
        if (Catalog.stale(a, t.agent)) Thread {
            Catalog.refresh(a, t.agent)
            a.runOnUiThread { if (pop.isShowing) pop.rebuild { fill(this) } }
        }.start()
    }

    /**
     * Troca de modelo sem substituições automáticas: se o esforço atual não existe no novo
     * modelo, o usuário escolhe o nível antes de a troca valer (fechar sem escolher = nada muda).
     */
    private fun chooseModel(a: MainActivity, anchor: android.view.View, t: Target, id: String?, done: () -> Unit) {
        val levels = Catalog.effortsFor(a, t.agent, id)
        val e = t.effort(a)
        when {
            e == null || e in levels -> { t.set(a, id, e); done(); if (e == null && levels.isNotEmpty()) pickEffort(a, anchor, t, id, done) }
            else -> {
                if (levels.isEmpty()) {
                    // O novo modelo não tem níveis: pede confirmação para remover o esforço
                    Popover(a, anchor).apply {
                        header("${Catalog.displayName(a, t.agent, id) ?: "Este modelo"} não oferece ajuste de esforço",
                            "O esforço \"${Catalog.effortLabel(e)}\" deixaria de valer.")
                        item("Trocar e usar o padrão do modelo") { t.set(a, id, null); done() }
                        item("Manter o modelo atual", tone = Ui.p.muted) { done() }
                    }.show()
                } else pickEffort(a, anchor, t, id, done, why = "\"${Catalog.effortLabel(e)}\" não existe neste modelo. Escolha o nível:")
            }
        }
    }

    /** Popover de esforço: só os níveis que o modelo declara. `forModel` = troca pendente de modelo. */
    fun pickEffort(a: MainActivity, anchor: android.view.View, t: Target, forModel: String? = t.model(a), done: () -> Unit, why: String? = null) {
        val m = Catalog.find(a, t.agent, forModel)
        val levels = Catalog.effortsFor(a, t.agent, forModel)
        if (levels.isEmpty()) {
            Popover(a, anchor).apply {
                header(if (Catalog.cached(a, t.agent)?.effortSupported == false) "${Agents.name(t.agent)} não oferece ajuste de esforço" else "Este modelo não oferece níveis de esforço")
                t.effort(a)?.let { e -> item("Remover \"${Catalog.effortLabel(e)}\" e usar o padrão") { t.set(a, forModel, null); done() } }
                item("Ok", tone = Ui.p.muted) { }
            }.show()
            return
        }
        val cur = if (forModel == t.model(a)) t.effort(a) else null
        Popover(a, anchor).apply {
            header("Esforço · ${m?.name ?: Agents.name(t.agent)}", why)
            item("Padrão do modelo", m?.defaultEffort?.let { "${Catalog.effortLabel(it)} · $it" }, selected = cur == null && why == null) { t.set(a, forModel, null); done() }
            for (l in levels) item(Catalog.effortLabel(l), l, selected = l == cur) { t.set(a, forModel, l); done() }
        }.show()
    }

    private fun refreshThen(a: MainActivity, agent: String, then: () -> Unit) {
        Toast.makeText(a, "Consultando ${Agents.name(agent)}…", Toast.LENGTH_SHORT).show()
        Thread {
            val err = Catalog.refresh(a, agent)
            a.runOnUiThread {
                if (err != null) Toast.makeText(a, "Não foi possível consultar: ${err.take(140)}", Toast.LENGTH_LONG).show()
                then()
            }
        }.start()
    }

    // ───────────── pastas ─────────────

    /** Navegador de pastas: projetos do app e (com permissão) o armazenamento interno inteiro. */
    fun pickFolder(a: MainActivity, start: File? = null, done: (File) -> Unit) {
        val dir = start
        if (dir == null) {
            val roots = mutableListOf("Projetos do KeepOnGo" to Runtime.projectsDir())
            roots += "Armazenamento interno" + (if (Runtime.hasSharedAccess()) "" else " (permitir acesso)") to File(Runtime.SHARED)
            dialog(a).setTitle("Onde o agente vai trabalhar?").setItems(roots.map { it.first }.toTypedArray()) { _, i ->
                val f = roots[i].second
                if (f.path == Runtime.SHARED && !Runtime.hasSharedAccess()) requestShared(a) else pickFolder(a, f, done)
            }.show()
            return
        }
        val subs = dir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
        val items = listOf("✓ Usar esta pasta", "↑ Voltar", "＋ Nova pasta aqui") + subs.map { "▸ ${it.name}" }
        dialog(a).setTitle(dir.path.replace(Runtime.HOME, "~").replace(Runtime.SHARED, "Armazenamento"))
            .setItems(items.toTypedArray()) { _, i ->
                when (i) {
                    0 -> done(dir)
                    1 -> pickFolder(a, if (dir.path == Runtime.SHARED || dir == Runtime.projectsDir()) null else dir.parentFile, done)
                    2 -> ask(a, "Nome da nova pasta", "") { n -> File(dir, n).also { it.mkdirs() }.let { pickFolder(a, it, done) } }
                    else -> pickFolder(a, subs[i - 3], done)
                }
            }.show()
    }

    private fun requestShared(a: Context) {
        dialog(a).setTitle("Acesso às suas pastas")
            .setMessage("Para os agentes trabalharem em pastas fora do app (ex.: Documentos, Projetos), o Android exige a permissão \"Acesso a todos os arquivos\". Os agentes só mexem na pasta que você escolher.")
            .setPositiveButton("Abrir ajuste") { _, _ ->
                runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                    .onFailure { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }.setNegativeButton("Agora não", null).show()
    }

    fun ask(a: Context, title: String, initial: String, f: (String) -> Unit) {
        val e = EditText(a).apply { setText(initial); setSingleLine(); setSelection(initial.length) }
        dialog(a).setTitle(title).setView(FrameLayout(a).apply { setPadding(48, 16, 48, 0); addView(e) })
            .setPositiveButton("OK") { _, _ -> e.text.toString().trim().takeIf { it.isNotEmpty() }?.let(f) }
            .setNegativeButton("Cancelar", null).show()
    }
}
