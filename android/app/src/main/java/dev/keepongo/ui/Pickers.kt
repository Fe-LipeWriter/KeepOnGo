// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import dev.keepongo.core.*
import java.io.File

/** Seletores compartilhados: modo de permissão, modelo por agente e pasta de trabalho. */
object Pickers {
    private fun prefs(a: Context) = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    // ───────────── modo de permissão ─────────────

    val MODES get() = listOf(
        Triple("ask", tr("Perguntar antes de agir"), tr("Você aprova comandos e edições (também pela notificação)")),
        Triple("edits", tr("Edições livres"), tr("Edita arquivos sozinho; pergunta antes de rodar comandos")),
        Triple("auto", tr("Autonomia total"), tr("Nada é perguntado — use em pastas que você confia")),
    )

    fun modeLabel(id: String) = MODES.firstOrNull { it.first == id }?.second ?: id
    fun mode(a: Context) = dev.keepongo.service.AgentService.modeFor(a)

    fun pickMode(a: MainActivity, anchor: android.view.View, done: () -> Unit) =
        pickMode(a, anchor, mode(a), tr("Permissões para novas tarefas"), null) { prefs(a).edit().putString("mode", it).apply(); done() }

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
            !live -> tr("{0} · vale a partir da próxima mensagem", modeLabel(m))
            last!!.agent == "codex" -> tr("O Codex não pede aprovações durante a execução: o modo vale a partir da próxima mensagem")
            dev.keepongo.service.AgentService.setMode(last.id, m) -> tr("{0} · aplicado agora", modeLabel(m))
            else -> tr("{0} · vale a partir da próxima mensagem", modeLabel(m))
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

    /**
     * Conversa: começa com o que a última execução usou; mudanças valem para a próxima mensagem.
     * Overrides explícitos usam string vazia para representar "padrão" (null), pois remover a chave
     * faria o app voltar silenciosamente ao esforço antigo da última execução.
     */
    class Conversation(agent: String, private val key: String, private val lastModel: String?, private val lastEffort: String?) : Target(agent) {
        private fun p(a: Context) = a.getSharedPreferences("conv", Context.MODE_PRIVATE)
        override fun model(a: Context): String? {
            val p = p(a)
            return EffortRules.resolveOverride(p.contains("m_$key"), p.getString("m_$key", null), lastModel).value
        }
        override fun effort(a: Context): String? {
            val p = p(a)
            return EffortRules.resolveOverride(p.contains("e_$key"), p.getString("e_$key", null), lastEffort).value
        }
        override fun set(a: Context, model: String?, effort: String?) {
            p(a).edit()
                .putString("m_$key", EffortRules.overrideValue(model))
                .putString("e_$key", EffortRules.overrideValue(effort))
                .apply()
        }
        fun changed(a: Context) = model(a) != lastModel || effort(a) != lastEffort
    }

    fun model(a: Context, agent: String) = dev.keepongo.service.AgentService.modelFor(a, agent)
    fun effort(a: Context, agent: String) = dev.keepongo.service.AgentService.effortFor(a, agent)

    /** Rótulo do modelo: nome do escolhido (ou do padrão informado pelo agente). */
    fun modelLabel(a: Context, t: Target): String {
        val id = t.model(a)
        val known = id == null || Catalog.cached(a, t.agent) == null || Catalog.find(a, t.agent, id) != null
        return (id?.let { Catalog.displayName(a, t.agent, it) } ?: Catalog.find(a, t.agent, null)?.let { tr("Padrão · {0}", it.name) } ?: tr("Modelo padrão")) +
            (if (known) "" else " ⚠")
    }
    fun modelLabel(a: Context, agent: String) = modelLabel(a, Defaults(agent))

    /** Chip de esforço: null quando não há ajuste separado (ex.: Gemini), exceto se houver valor antigo. */
    fun effortChip(a: Context, t: Target): String? {
        val info = Catalog.effortInfo(a, t.agent, t.model(a))
        val e = t.effort(a)
        if (info.embedded != null) return tr("Esforço: {0} (no modelo)", Catalog.effortLabel(info.embedded))
        if (info.levels.isEmpty()) return e?.let { tr("Esforço: {0}", Catalog.effortLabel(it)) + " ⚠" }
        return e?.let { tr("Esforço: {0}", Catalog.effortLabel(it)) + (if (it in info.levels) "" else " ⚠") } ?: tr("Esforço padrão")
    }
    fun effortChip(a: Context, agent: String) = effortChip(a, Defaults(agent))

    /** Popover de modelos (nome, id exato, descrição). Consulta o agente se o cache estiver velho. */
    fun pickModel(a: MainActivity, anchor: android.view.View, t: Target, done: () -> Unit) {
        val pop = Popover(a, anchor)
        fun fill(p: Popover) {
            val entry = Catalog.cached(a, t.agent)
            p.header(tr("Modelo · {0}", Agents.name(t.agent)), if (entry == null) null else tr("Lista informada pelo próprio agente"))
            if (entry == null) { p.loading(tr("Consultando {0}…", Agents.name(t.agent))); return }
            val models = entry.models.sortedBy { if (it.legacy) 1 else 0 }
            val cur = t.model(a)
            val def = models.firstOrNull { it.isDefault }
            p.item(tr("Padrão do agente"), def?.let { "${it.name} · ${it.id}" }, selected = cur == null) { chooseModel(a, anchor, t, null, done) }
            if (cur != null && models.none { it.id == cur })
                p.item(cur, tr("Não aparece mais na lista do agente · mantido até você trocar"), selected = true, tone = Ui.p.warn) { done() }
            var legacyHeader = false
            for (m in models) {
                if (m.legacy && !legacyHeader) { p.divider(); p.header(tr("Versões anteriores")); legacyHeader = true }
                val trail = when {
                    m.effortMode == "embedded" -> tr("esforço no modelo")
                    m.efforts.isNotEmpty() && entry.effortSupported -> tr("{0} níveis", I18n.num(m.efforts.size))
                    else -> null
                }
                p.item(m.name, m.id + (m.description?.let { " · $it" } ?: ""), selected = m.id == cur,
                    trailing = trail) { chooseModel(a, anchor, t, m.id, done) }
            }
            p.divider()
            p.item(tr("Atualizar lista"), icon = Icon.REFRESH, tone = Ui.p.accent) { refreshThen(a, t.agent) { pickModel(a, anchor, t, done) } }
            p.item(tr("Outro identificador…"), tone = Ui.p.accent) {
                Modal.input(a, tr("Outro identificador de modelo"), tr("O valor exato aceito pelo agente."), initial = cur ?: "",
                    hint = tr("ID do modelo"), confirmLabel = tr("Usar")) { chooseModel(a, anchor, t, it, done) }
            }
        }
        fill(pop); pop.show()
        if (Catalog.stale(a, t.agent)) Thread {
            Catalog.refresh(a, t.agent)
            a.runOnUiThread { if (pop.isShowing) pop.rebuild { fill(this) } }
        }.start()
    }

    /**
     * Troca de modelo sem substituições automáticas: modelo com esforço embutido não recebe nível
     * separado; se o esforço antigo não existe no novo modelo, o usuário decide antes de a troca valer.
     */
    private fun chooseModel(a: MainActivity, anchor: android.view.View, t: Target, id: String?, done: () -> Unit) {
        val info = Catalog.effortInfo(a, t.agent, id)
        val e = t.effort(a)
        when (val sw = EffortRules.decideSwitch(id, info.levels, info.embedded, e)) {
            is EffortRules.Switch.Apply -> { t.set(a, sw.model, sw.effort); done() }
            is EffortRules.Switch.AskEffort -> {
                val why = sw.incompatible?.let { tr("\"{0}\" não existe neste modelo. Escolha o nível:", Catalog.effortLabel(it)) }
                    ?: tr("Escolha o esforço para este modelo (ou use o padrão):")
                pickEffort(a, anchor, t, sw.model, done, why)
            }
            is EffortRules.Switch.ConfirmRemove -> {
                val embedded = sw.embedded
                Popover(a, anchor).apply {
                    if (embedded != null) header(tr("Este modelo traz o esforço no próprio identificador"),
                        tr("Esforço do modelo: {0}. O ajuste separado \"{1}\" será removido.", Catalog.effortLabel(embedded), Catalog.effortLabel(sw.oldEffort)))
                    else header(tr("{0} não oferece ajuste de esforço", Catalog.displayName(a, t.agent, sw.model) ?: tr("Este modelo")),
                        tr("O esforço \"{0}\" deixaria de valer.", Catalog.effortLabel(sw.oldEffort)))
                    item(if (embedded != null) tr("Trocar e usar o modelo como está") else tr("Trocar e usar o padrão do modelo")) {
                        t.set(a, sw.model, null); done()
                    }
                    item(tr("Manter o modelo atual"), tone = Ui.p.muted) { done() }
                }.show()
            }
        }
    }

    /** Popover de esforço: níveis do modelo, esforço embutido e atualização dinâmica da lista. */
    fun pickEffort(a: MainActivity, anchor: android.view.View, t: Target, forModel: String? = t.model(a), done: () -> Unit, why: String? = null) {
        val m = Catalog.find(a, t.agent, forModel)
        val info = Catalog.effortInfo(a, t.agent, forModel)
        val levels = info.levels
        if (info.embedded != null) {
            Popover(a, anchor).apply {
                header(tr("Esforço definido pelo modelo"),
                    tr("{0} usa {1} no próprio identificador; não há nível separado para enviar.", m?.name ?: info.embedded, Catalog.effortLabel(info.embedded)))
                if (t.effort(a) != null) item(tr("Remover ajuste separado e usar o padrão")) { t.set(a, forModel, null); done() }
                item(tr("Ok"), tone = Ui.p.muted) { }
                divider()
                item(tr("Atualizar níveis de esforço"), icon = Icon.REFRESH, tone = Ui.p.accent) {
                    refreshThen(a, t.agent) { pickEffort(a, anchor, t, forModel, done, why) }
                }
            }.show()
            return
        }
        if (levels.isEmpty()) {
            Popover(a, anchor).apply {
                header(if (Catalog.cached(a, t.agent)?.effortSupported == false) tr("{0} não oferece ajuste de esforço", Agents.name(t.agent)) else tr("Este modelo não oferece níveis de esforço"))
                t.effort(a)?.let { e -> item(tr("Remover \"{0}\" e usar o padrão", Catalog.effortLabel(e))) { t.set(a, forModel, null); done() } }
                item(tr("Ok"), tone = Ui.p.muted) { }
                divider()
                item(tr("Atualizar níveis de esforço"), icon = Icon.REFRESH, tone = Ui.p.accent) {
                    refreshThen(a, t.agent) { pickEffort(a, anchor, t, forModel, done, why) }
                }
            }.show()
            return
        }
        val cur = if (forModel == t.model(a)) t.effort(a) else null
        Popover(a, anchor).apply {
            header(tr("Esforço · {0}", m?.name ?: Agents.name(t.agent)), why)
            item(tr("Padrão do modelo"), m?.defaultEffort?.let { "${Catalog.effortLabel(it)} · $it" }, selected = cur == null) { t.set(a, forModel, null); done() }
            for (l in levels) item(Catalog.effortLabel(l), l, selected = l == cur) { t.set(a, forModel, l); done() }
            divider()
            item(tr("Atualizar níveis de esforço"), icon = Icon.REFRESH, tone = Ui.p.accent) {
                refreshThen(a, t.agent) { pickEffort(a, anchor, t, forModel, done, why) }
            }
        }.show()
    }

    private fun refreshThen(a: MainActivity, agent: String, then: () -> Unit) {
        Toast.makeText(a, tr("Consultando {0}…", Agents.name(agent)), Toast.LENGTH_SHORT).show()
        Thread {
            val err = Catalog.refresh(a, agent)
            a.runOnUiThread {
                if (err != null) Toast.makeText(a, tr("Não foi possível consultar: {0}", err.take(140)), Toast.LENGTH_LONG).show()
                then()
            }
        }.start()
    }

    // ───────────── pastas de trabalho (projeto) ─────────────

    /** Navegador de pastas: projetos do app e (com permissão) o armazenamento interno inteiro. */
    fun pickFolder(a: MainActivity, start: File? = null, done: (File) -> Unit) {
        if (start == null) {
            val roots = listOf(
                Modal.Choice(tr("Projetos do {0}", "KeepOnGo"), Runtime.projectsDir().path.replace(Runtime.HOME, "~")),
                Modal.Choice(if (Runtime.hasSharedAccess()) tr("Armazenamento interno") else tr("Armazenamento interno (permitir acesso)"),
                    if (Runtime.hasSharedAccess()) Runtime.SHARED else tr("O Android exige \"Acesso a todos os arquivos\"")),
            )
            Modal.choose(a, tr("Onde o agente vai trabalhar?"), tr("O organizador de pastas de sessões é separado."), roots) { i ->
                val f = listOf(Runtime.projectsDir(), File(Runtime.SHARED))[i]
                if (f.path == Runtime.SHARED && !Runtime.hasSharedAccess()) requestShared(a) else pickFolder(a, f, done)
            }
            return
        }
        val subs = start.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
        val choices = mutableListOf(
            Modal.Choice(tr("Usar esta pasta"), icon = Icon.CHECK, tone = null, sub = start.path.replace(Runtime.HOME, "~").replace(Runtime.SHARED, tr("Armazenamento"))),
            Modal.Choice(tr("Voltar"), icon = Icon.BACK),
            Modal.Choice(tr("Nova pasta aqui"), icon = Icon.PLUS),
        )
        subs.forEach { choices += Modal.Choice(it.name, icon = Icon.FOLDER) }
        Modal.choose(a, start.path.replace(Runtime.HOME, "~").replace(Runtime.SHARED, tr("Armazenamento")),
            tr("Escolha uma pasta ou crie uma nova"), choices) { i ->
            when (i) {
                0 -> done(start)
                1 -> pickFolder(a, if (start.path == Runtime.SHARED || start == Runtime.projectsDir()) null else start.parentFile, done)
                2 -> Modal.input(a, tr("Nome da nova pasta"), hint = tr("Nome"), confirmLabel = tr("Criar")) { n ->
                    val dest = File(start, n).also { it.mkdirs() }
                    pickFolder(a, dest, done)
                }
                else -> pickFolder(a, subs[i - 3], done)
            }
        }
    }

    private fun requestShared(a: MainActivity) {
        Modal.confirm(a, tr("Acesso às suas pastas"),
            tr("Para os agentes trabalharem em pastas fora do app (ex.: Documentos, Projetos), o Android exige a permissão \"Acesso a todos os arquivos\". Os agentes só mexem na pasta que você escolher."),
            confirmLabel = tr("Abrir ajuste")) {
            runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                .onFailure { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }
    }

    fun ask(a: MainActivity, title: String, initial: String, f: (String) -> Unit) {
        Modal.input(a, title, initial = initial, confirmLabel = tr("Salvar")) { f(it) }
    }
}
