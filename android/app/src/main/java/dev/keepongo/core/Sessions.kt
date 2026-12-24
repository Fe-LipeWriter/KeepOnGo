// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Estado único da UI, reconstruído a partir dos eventos do núcleo Rust.
 * Os mesmos eventos ficam em `sessions/<id>.jsonl`, então o estado sobrevive à morte do processo.
 */
object SessionStore {
    /** Tipos de cartão cujo título é texto do próprio app (traduzido na exibição); nos demais é nome técnico. */
    val APP_TITLED = setOf("error", "summary", "thinking", "mode")
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var pending = false

    @Volatile var sessions: Map<String, Session> = emptyMap()
        private set

    /** Ganchos do AgentService para notificações de permissão. */
    @Volatile var permissionListener: ((Session, Card) -> Unit)? = null
    @Volatile var permissionDone: ((session: String, reqId: String) -> Unit)? = null

    // ───────────── nomes e exclusão de conversas ─────────────

    private var prefs: android.content.SharedPreferences? = null
    private var dir: File? = null
    /** Ids de sessões excluídas: eventos tardios (ex.: o encerramento) não as fazem reaparecer. */
    private val deleted = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Organizador interno de conversas em pastas (não mexe em sessões nem em arquivos do projeto). */
    private val folderStore = FolderStore()

    fun init(ctx: android.content.Context, sessionsDir: File) {
        prefs = ctx.getSharedPreferences("conversations", android.content.Context.MODE_PRIVATE)
        dir = sessionsDir
        deleted.addAll(prefs!!.getStringSet("deleted", emptySet())!!)
        synchronized(folderStore) { folderStore.load(prefs!!.getString("folders_v1", null)) }
    }

    // ───────────── pastas de sessões ─────────────

    private fun persistFolders() {
        prefs?.edit()?.putString("folders_v1", synchronized(folderStore) { folderStore.encode() })?.apply()
    }

    fun folders(): List<Folder> = synchronized(folderStore) { folderStore.folders() }
    fun folderOf(key: String): String? = synchronized(folderStore) { folderStore.folderOf(key) }
    fun folderCount(folderId: String): Int = synchronized(folderStore) { folderStore.count(folderId) }

    fun createFolder(name: String): Folder {
        val f = synchronized(folderStore) { folderStore.create(name) }
        persistFolders(); notifyListeners(); return f
    }

    fun renameFolder(id: String, name: String): Boolean {
        val ok = synchronized(folderStore) { folderStore.rename(id, name) }
        if (ok) { persistFolders(); notifyListeners() }
        return ok
    }

    /** Exclui só o organizador: as conversas voltam à lista principal e continuam intactas. */
    fun deleteFolder(id: String): Int {
        val keys = recencyKeys()
        val n = synchronized(folderStore) { folderStore.delete(id, keys) }
        persistFolders(); notifyListeners(); return n
    }

    /** Conversas existentes, da mais recente para a mais antiga (base da lista unificada). */
    private fun recencyKeys() = conversations().map { it.first }

    /** Lista unificada: pastas e conversas intercaladas, na ordem do usuário. */
    fun layout(): OrgLayout = recencyKeys().let { k -> synchronized(folderStore) { folderStore.layout(k) } }

    /** Arrastar e soltar (pasta ou conversa). Só muda a organização: nada é interrompido nem apagado. */
    fun place(token: String, folderId: String?, before: String?): Boolean {
        val keys = recencyKeys()
        val ok = synchronized(folderStore) { folderStore.place(token, folderId, before, keys) }
        if (ok) { persistFolders(); notifyListeners() }
        return ok
    }

    fun isExpanded(folderId: String) = synchronized(folderStore) { folderStore.isExpanded(folderId) }
    fun setExpanded(folderId: String, open: Boolean) {
        if (synchronized(folderStore) { folderStore.setExpanded(folderId, open) }) persistFolders()
    }

    fun moveConversation(key: String, folderId: String?): Boolean {
        val ok = synchronized(folderStore) { folderStore.move(key, folderId) }
        if (ok) { persistFolders(); notifyListeners() }
        return ok
    }

    /** Nome dado pelo usuário (null = o primeiro pedido da conversa). */
    fun title(key: String): String? = prefs?.getString("title_$key", null)?.takeIf { it.isNotBlank() }

    /** Renomear só muda o rótulo local: execução, histórico e contexto do agente ficam intactos. */
    fun rename(key: String, name: String?) {
        prefs?.edit()?.apply { if (name.isNullOrBlank()) remove("title_$key") else putString("title_$key", name.trim()) }?.apply()
        notifyListeners()
    }

    /**
     * Exclui a conversa (todas as sessões do fio): some da lista, o log é apagado e nada é retomado.
     * Os arquivos do projeto não são tocados. Quem chama deve encerrar as sessões em execução antes.
     */
    fun delete(key: String): List<Session> {
        val chain = conversation(key)
        val ids = chain.map { it.id }
        deleted.addAll(ids)
        prefs?.edit()?.putStringSet("deleted", HashSet(deleted))?.remove("title_$key")?.apply()
        synchronized(folderStore) { folderStore.removeSession(key) }
        persistFolders()
        synchronized(this) { sessions = sessions - ids.toSet() }
        ids.forEach { deleteLog(it) }
        notifyListeners()
        return chain
    }

    fun isDeleted(id: String) = id in deleted
    private fun deleteLog(id: String) { dir?.let { File(it, "$id.jsonl").delete() } }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    fun onEvent(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        if (o.optString("kind").startsWith("pty")) { val sid = o.optString("session"); if (Shell.owns(sid)) Shell.onEvent(o) else { Shell.early(o); Logins.onEvent(o) }; return }
        if (o.optString("kind") == "quota") { QuotaStore.onQuotaEvent(o); return }
        // Conversa excluída: ignora eventos tardios e apaga o que o núcleo ainda gravou no log
        if (o.optString("session") in deleted) { if (o.optString("kind") == "_ended") deleteLog(o.optString("session")); return }
        val id = o.optString("session")
        val before = sessions[id]
        val oldKey = before?.let { convKey(it) }
        synchronized(this) { sessions = apply(sessions, o) }
        if (o.optString("kind") == "created") {
            val resumeOf = o.optString("resume_of").takeIf { it.isNotEmpty() && it != "null" }
            if (resumeOf != null) {
                sessions.values.filter { it.agentSessionId == resumeOf }.forEach { clearResuming(it.id) }
            }
        }
        // O id de sessão do agente pode mudar a chave da conversa: preserva a pasta atribuída.
        val after = sessions[id]
        if (before != null && after != null) {
            val newKey = convKey(after)
            if (oldKey != null && newKey != oldKey) {
                if (synchronized(folderStore) { folderStore.renameKey(oldKey, newKey) }) persistFolders()
            }
        }
        // Pedido de permissão ao vivo (não no replay): o serviço mostra notificação com Permitir/Negar
        if (o.optString("kind") == "permission_request") sessions[o.optString("session")]?.let { s ->
            s.cards.lastOrNull { it.kind == "permission" }?.let { c -> permissionListener?.invoke(s, c) }
        }
        if (o.optString("kind") == "permission_resolved" || (before?.status == Status.WAITING_YOU && sessions[o.optString("session")]?.status != Status.WAITING_YOU))
            permissionDone?.invoke(o.optString("session"), o.optString("id"))
        notifyListeners()
    }

    /** Coalesce: no máximo uma atualização de UI por quadro, mesmo com rajadas de eventos. */
    private fun notifyListeners() {
        if (pending) return
        pending = true
        main.postDelayed({ pending = false; listeners.forEach { it() } }, 16)
    }

    /**
     * Recarrega todas as sessões do disco. Sessões que estavam RUNNING mas cujo processo não existe
     * mais (o app foi morto) viram KILLED: candidatas a retomada.
     */
    fun loadFromDisk(dir: File, runningIds: Set<String>) {
        val files = dir.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedBy { it.lastModified() } ?: return
        var map = emptyMap<String, Session>()
        for (f in files) {
            if (f.name.removeSuffix(".jsonl") in deleted) { f.delete(); continue }
            runCatching {
                f.forEachLine { line -> runCatching { map = apply(map, JSONObject(line)) } }
            }
        }
        map = map.mapValues { (id, s) ->
            if ((s.status == Status.RUNNING || s.status == Status.WAITING_YOU) && id !in runningIds)
                s.copy(status = Status.KILLED, cards = s.cards.map { if (it.kind == "permission" && it.resolved == null) it.copy(resolved = "expired") else it } +
                    Card("error", mark("Interrompida"), mark("O processo do app foi encerrado durante a execução."), false))
            else s
        }
        synchronized(this) { sessions = map + sessions.filterKeys { it in runningIds } }
        notifyListeners()
    }

    /**
     * Conversas: uma sessão e suas retomadas/continuações (mesmo id de sessão do agente) formam um fio.
     * Chave = id de sessão do agente da raiz, ou o id local enquanto o agente não informou o dele.
     */
    fun convKey(s: Session) = s.resumeOf ?: s.agentSessionId ?: s.id

    /** Sessões da conversa, em ordem cronológica. */
    fun conversation(key: String) = sessions.values.filter { convKey(it) == key }.sortedBy { it.createdMs }

    /** Uma entrada por conversa (a sessão mais recente), mais recentes primeiro. */
    fun conversations(): List<Pair<String, List<Session>>> =
        sessions.values.groupBy { convKey(it) }.map { (k, v) -> k to v.sortedBy { it.createdMs } }
            .sortedByDescending { it.second.last().lastEventMs }

    /** Controle de retomadas ativas em andamento (sessionId -> início em ms) e falhas de retomada. */
    private val resumingIds = java.util.Collections.synchronizedMap(HashMap<String, Long>())
    private val resumeFailed = java.util.Collections.synchronizedMap(HashMap<String, String>())

    fun isResuming(id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val started = resumingIds[id] ?: return false
        if (nowMs - started > RecoveryPolicy.RESUME_TIMEOUT_MS) {
            resumingIds.remove(id)
            resumeFailed.putIfAbsent(id, "Tempo limite esgotado ao tentar retomar a sessão.")
            return false
        }
        return true
    }

    fun markResuming(id: String) {
        resumeFailed.remove(id)
        resumingIds[id] = System.currentTimeMillis()
        notifyListeners()
    }

    fun clearResuming(id: String) {
        if (resumingIds.remove(id) != null) notifyListeners()
    }

    fun markResumeFailed(id: String, reason: String) {
        resumingIds.remove(id)
        resumeFailed[id] = reason
        notifyListeners()
    }

    fun resumeError(id: String): String? = resumeFailed[id]

    /** A sessão já foi retomada por outra (exclui a própria sessão para não bloquear retomadas em cadeia)? */
    fun wasResumed(s: Session) = s.agentSessionId != null &&
        sessions.values.any { it.id != s.id && it.resumeOf == s.agentSessionId && it.createdMs >= s.createdMs }

    /** Tamanho da cadeia de retomadas que termina em `s` (limita a recuperação automática). */
    fun chainLength(s: Session): Int {
        var n = 0
        var cur: Session? = s
        while (cur?.resumeOf != null && n < 20) {
            n++
            cur = sessions.values.firstOrNull { it.agentSessionId == cur!!.resumeOf && it.id != cur!!.id }
        }
        return n
    }

    private fun apply(map: Map<String, Session>, o: JSONObject): Map<String, Session> {
        val id = o.optString("session")
        val ts = o.optLong("ts_ms", System.currentTimeMillis())
        if (o.optString("kind") == "created") {
            val s = Session(id, o.optString("agent"), o.optString("prompt"), o.optString("cwd"), ts,
                resumeOf = o.optString("resume_of").takeIf { it.isNotEmpty() && it != "null" },
                model = o.optString("model").takeIf { it.isNotEmpty() && it != "null" },
                effort = o.optString("effort").takeIf { it.isNotEmpty() && it != "null" },
                mode = o.optString("mode").takeIf { it.isNotEmpty() && it != "null" },
                attachments = o.optJSONArray("attachments")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList())
            return map + (id to (map[id] ?: s))
        }
        val s = map[id] ?: return map
        return map + (id to reduce(s, o).copy(lastEventMs = ts))
    }

    private fun reduce(s: Session, o: JSONObject): Session = when (o.optString("kind")) {
        "session_started" -> s.copy(agentSessionId = o.optString("agent_session_id").ifEmpty { s.agentSessionId },
            modelUsed = o.optString("model").takeIf { it.isNotEmpty() && it != "null" } ?: s.modelUsed)
        "config" -> s.copy(
            modelUsed = o.optString("model").takeIf { it.isNotEmpty() && it != "null" } ?: s.modelUsed,
            effortUsed = o.optString("effort").takeIf { it.isNotEmpty() && it != "null" },
            configConfirmed = o.optBoolean("confirmed"))
        "mode" -> s.copy(mode = o.optString("mode").ifEmpty { s.mode },
            cards = s.cards + Card("mode", mark("Permissões"), o.optString("mode")))
        "message" -> {
            val text = o.optString("text")
            val last = s.cards.lastOrNull()
            if (o.optBoolean("delta") && last?.kind == "message")
                s.copy(cards = s.cards.dropLast(1) + last.copy(body = last.body + text))
            else s.copy(cards = s.cards + Card("message", "", text))
        }
        "thinking" -> s.copy(cards = s.cards + Card("thinking", mark("Pensando"), o.optString("text")))
        "tool_call" -> s.copy(cards = s.cards + Card("tool", o.optString("tool"), o.optString("summary")))
        "tool_result" -> {
            val idx = s.cards.indexOfLast { it.kind == "tool" }
            if (idx < 0) s else s.copy(cards = s.cards.toMutableList().also {
                it[idx] = it[idx].copy(ok = o.optBoolean("ok", true))
            })
        }
        "file_change" -> s.copy(cards = s.cards + Card("file", o.optString("change"), o.optString("path")))
        "permission_request" -> s.copy(status = Status.WAITING_YOU,
            cards = s.cards + Card("permission", o.optString("tool"), o.optString("summary"), reqId = o.optString("id")))
        "permission_resolved" -> {
            val id = o.optString("id")
            val cards = s.cards.map { if (it.kind == "permission" && it.reqId == id && it.resolved == null) it.copy(resolved = o.optString("decision")) else it }
            val stillPending = cards.any { it.kind == "permission" && it.resolved == null }
            s.copy(cards = cards, status = if (!stillPending && s.status == Status.WAITING_YOU) Status.RUNNING else s.status)
        }
        "usage" -> s.copy(tokens = s.tokens + o.optLong("input_tokens") + o.optLong("output_tokens"),
            costUsd = s.costUsd + o.optDouble("cost_usd", 0.0).let { if (it.isNaN()) 0.0 else it })
        "finished" -> s.copy(status = if (o.optBoolean("ok")) Status.DONE else Status.FAILED,
            cards = o.optString("summary").takeIf { it.isNotEmpty() && it != "null" }
                ?.let { s.cards + Card("summary", mark("Resultado"), it, o.optBoolean("ok")) } ?: s.cards)
        "killed" -> s.copy(status = Status.KILLED, cards = s.cards.map { if (it.kind == "permission" && it.resolved == null) it.copy(resolved = "expired") else it }) .let { k -> k.copy(
            cards = k.cards + Card("error", mark("Processo encerrado"), "sinal=${o.opt("signal")} código=${o.opt("exit_code")}", false)) }
        "stderr" -> s.copy(cards = s.cards + Card("stderr", "stderr", o.optString("line"), false))
        "raw" -> s.copy(cards = s.cards + Card("raw", "", o.optString("line")))
        "_ended" -> if (s.status == Status.RUNNING) s.copy(status = Status.DONE) else s
        else -> s
    }
}
