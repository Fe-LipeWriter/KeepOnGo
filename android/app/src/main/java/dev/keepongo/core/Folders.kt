// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import java.util.Base64

/** Pasta interna de sessões (organizador da lista; não é diretório de projeto). */
data class Folder(val id: String, val name: String, val createdMs: Long)

/** Item da lista unificada: pasta ou conversa. Token estável: "f:<id>" ou "s:<chave>". */
sealed class Entry {
    abstract val token: String
    data class F(val folder: Folder) : Entry() { override val token get() = "f:" + folder.id }
    data class S(val key: String) : Entry() { override val token get() = "s:" + key }
}

/** Organização visível: lista principal (pastas e conversas intercaladas) e conversas de cada pasta. */
data class OrgLayout(val root: List<Entry>, val children: Map<String, List<String>>)

/**
 * Estado puro das pastas, da pasta de cada conversa e da ORDEM escolhida pelo usuário, serializável em texto.
 * Não toca em sessões, logs, processos nem diretórios do projeto: mover, reordenar ou excluir uma pasta
 * muda só esta organização. Por isso é seguro reorganizar conversas em execução.
 *
 * Ordem (0.7.4): listas parciais. Itens que ainda não têm posição (conversas novas) aparecem no topo,
 * da mais recente para a mais antiga. Dados da 0.7.3 (sem ordem) migram para: pastas (por criação)
 * seguidas das conversas soltas por atividade, o mesmo que a 0.7.3 exibia.
 */
class FolderStore {
    private val folders = LinkedHashMap<String, Folder>()
    private val assignment = HashMap<String, String>()
    private val rootOrder = ArrayList<String>()
    private val innerOrder = HashMap<String, ArrayList<String>>()
    private val expanded = HashSet<String>()

    fun folders(): List<Folder> = folders.values.sortedBy { it.createdMs }

    fun folder(id: String?): Folder? = id?.let { folders[it] }

    fun folderOf(key: String): String? = assignment[key]?.takeIf { it in folders }

    fun sessionsIn(folderId: String): Set<String> = assignment.filterValues { it == folderId }.keys.toSet()

    fun count(folderId: String): Int = assignment.count { it.value == folderId }

    fun keys(): Set<String> = assignment.keys.toSet()

    fun isExpanded(id: String) = id in expanded
    fun setExpanded(id: String, open: Boolean): Boolean =
        if (id !in folders) false else { if (open) expanded.add(id) else expanded.remove(id); true }

    fun create(name: String, id: String = newId(), now: Long = System.currentTimeMillis()): Folder {
        val clean = cleanName(name)
        require(clean.isNotEmpty()) { "nome da pasta vazio" }
        val f = Folder(id, clean, now)
        folders[id] = f
        // Pasta nova aparece no topo (só se a ordem já foi personalizada; senão a migração a posiciona)
        if (rootOrder.isNotEmpty()) rootOrder.add(0, "f:$id")
        return f
    }

    fun rename(id: String, name: String): Boolean {
        val clean = cleanName(name)
        if (clean.isEmpty()) return false
        val f = folders[id] ?: return false
        folders[id] = f.copy(name = clean)
        return true
    }

    /**
     * Exclui a pasta; as conversas que estavam nela voltam para a lista principal, na posição em que a
     * pasta estava e na ordem interna dela. `keysByRecency` (opcional) posiciona também as que não tinham ordem.
     */
    fun delete(id: String, keysByRecency: List<String> = emptyList()): Int {
        if (id !in folders) return 0
        val ordered = layout(keysByRecency + assignment.filterValues { it == id }.keys.filter { it !in keysByRecency }).children[id].orEmpty()
        folders.remove(id)
        expanded.remove(id)
        innerOrder.remove(id)
        ordered.forEach { assignment.remove(it) }
        val at = rootOrder.indexOf("f:$id")
        if (at >= 0) { rootOrder.removeAt(at); rootOrder.addAll(at, ordered.map { "s:$it" }) }
        return ordered.size
    }

    /** Move uma conversa para a pasta indicada (no topo dela); null = lista principal (no topo). */
    fun move(key: String, folderId: String?): Boolean {
        if (folderId != null && folderId !in folders) return false
        detach("s:$key")
        if (folderId == null) {
            assignment.remove(key)
            if (rootOrder.isNotEmpty()) rootOrder.add(0, "s:$key")
        } else {
            assignment[key] = folderId
            innerOrder[folderId]?.takeIf { it.isNotEmpty() }?.add(0, key)
        }
        return true
    }

    /**
     * Arrastar e soltar: coloca `token` (pasta ou conversa) antes de `before` (token; null = fim),
     * na lista principal (`folderId` null) ou dentro de uma pasta. Pastas só ficam na lista principal.
     * `keysByRecency`: conversas existentes, da mais recente para a mais antiga (fixa a ordem atual antes de mudar).
     */
    fun place(token: String, folderId: String?, before: String?, keysByRecency: List<String>): Boolean {
        if (token == before) return false
        val isFolder = token.startsWith("f:")
        if (isFolder && (folderId != null || token.substring(2) !in folders)) return false
        if (folderId != null && folderId !in folders) return false
        val key = token.substring(2)
        if (!isFolder && !token.startsWith("s:")) return false
        materialize(keysByRecency)
        detach(token)
        if (!isFolder) { if (folderId == null) assignment.remove(key) else assignment[key] = folderId }
        if (folderId == null) {
            val i = before?.let { rootOrder.indexOf(it) } ?: -1
            if (i >= 0) rootOrder.add(i, token) else rootOrder.add(token)
        } else {
            val list = innerOrder.getOrPut(folderId) { ArrayList() }
            val i = before?.removePrefix("s:")?.let { list.indexOf(it) } ?: -1
            if (i >= 0) list.add(i, key) else list.add(key)
        }
        return true
    }

    /** Lista unificada atual. Conversas sem posição vão ao topo (mais recentes primeiro). */
    fun layout(keysByRecency: List<String>): OrgLayout {
        val existing = keysByRecency.toHashSet()
        val loose = keysByRecency.filter { folderOf(it) == null }
        val placed = rootOrder.filter { t ->
            if (t.startsWith("f:")) t.substring(2) in folders else t.substring(2).let { it in existing && folderOf(it) == null }
        }
        val placedSet = placed.toHashSet()
        val newFolders = folders().map { "f:" + it.id }.filter { it !in placedSet }
        val newLoose = loose.map { "s:$it" }.filter { it !in placedSet }
        val tokens = newFolders + newLoose + placed
        val root = tokens.map { t -> if (t.startsWith("f:")) Entry.F(folders[t.substring(2)]!!) else Entry.S(t.substring(2)) }
        val children = folders.keys.associateWith { fid ->
            val inFolder = keysByRecency.filter { folderOf(it) == fid }
            val known = innerOrder[fid].orEmpty().filter { it in existing && folderOf(it) == fid }
            val knownSet = known.toHashSet()
            inFolder.filter { it !in knownSet } + known
        }
        return OrgLayout(root, children)
    }

    /** Remove a organização quando a conversa é excluída. */
    fun removeSession(key: String) {
        assignment.remove(key)
        detach("s:$key")
    }

    /**
     * A chave da conversa pode mudar quando o agente informa o id da sessão. Preserva a pasta e a
     * posição migrando da chave antiga para a nova.
     */
    fun renameKey(oldKey: String, newKey: String): Boolean {
        if (oldKey == newKey) return false
        var changed = false
        val i = rootOrder.indexOf("s:$oldKey")
        if (i >= 0) { rootOrder[i] = "s:$newKey"; changed = true }
        for (l in innerOrder.values) { val j = l.indexOf(oldKey); if (j >= 0) { l[j] = newKey; changed = true } }
        val f = assignment.remove(oldKey)
        if (f != null) { if (newKey !in assignment) assignment[newKey] = f; changed = true }
        return changed
    }

    private fun detach(token: String) {
        rootOrder.remove(token)
        if (token.startsWith("s:")) innerOrder.values.forEach { it.remove(token.substring(2)) }
    }

    /** Fixa a ordem exibida agora, para que uma mudança não reposicione os demais itens. */
    private fun materialize(keysByRecency: List<String>) {
        val l = layout(keysByRecency)
        rootOrder.clear(); rootOrder.addAll(l.root.map { it.token })
        for ((fid, keys) in l.children) innerOrder[fid] = ArrayList(keys)
    }

    fun encode(): String = buildString {
        for (f in folders.values) {
            append("F\t").append(f.id).append('\t').append(f.createdMs).append('\t').append(b64(f.name)).append('\n')
        }
        for ((k, v) in assignment) {
            if (v in folders) append("S\t").append(b64(k)).append('\t').append(v).append('\n')
        }
        // 0.7.4: ordem e pastas abertas (linhas novas; versões antigas as ignoram)
        for (t in rootOrder) append("R\t").append(b64(t)).append('\n')
        for ((fid, keys) in innerOrder) if (fid in folders) for (k in keys) append("I\t").append(fid).append('\t').append(b64(k)).append('\n')
        for (fid in expanded) if (fid in folders) append("E\t").append(fid).append('\n')
    }

    fun load(text: String?) {
        folders.clear(); assignment.clear(); rootOrder.clear(); innerOrder.clear(); expanded.clear()
        if (text.isNullOrBlank()) return
        for (line in text.lines()) {
            val p = line.split('\t')
            when {
                p.size == 4 && p[0] == "F" -> {
                    val name = runCatching { unb64(p[3]) }.getOrNull()?.let(::cleanName) ?: continue
                    if (name.isEmpty() || p[1].isEmpty()) continue
                    folders[p[1]] = Folder(p[1], name, p[2].toLongOrNull() ?: 0L)
                }
                p.size == 3 && p[0] == "S" -> {
                    val key = runCatching { unb64(p[1]) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
                    if (p[2] in folders) assignment[key] = p[2]
                }
                p.size == 2 && p[0] == "R" -> runCatching { unb64(p[1]) }.getOrNull()
                    ?.takeIf { (it.startsWith("f:") || it.startsWith("s:")) && it.length > 2 && it !in rootOrder }?.let { rootOrder.add(it) }
                p.size == 3 && p[0] == "I" -> {
                    val key = runCatching { unb64(p[2]) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
                    val l = innerOrder.getOrPut(p[1]) { ArrayList() }
                    if (key !in l) l.add(key)
                }
                p.size == 2 && p[0] == "E" -> expanded.add(p[1])
            }
        }
        expanded.retainAll(folders.keys)
        innerOrder.keys.retainAll(folders.keys)
    }

    private fun cleanName(s: String) = s.trim().replace(Regex("\\s+"), " ").take(60)
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun unb64(s: String) = String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

    companion object {
        fun newId(now: Long = System.currentTimeMillis()) =
            "f-" + now.toString(36) + "-" + System.nanoTime().toString(36).takeLast(5)
    }
}
