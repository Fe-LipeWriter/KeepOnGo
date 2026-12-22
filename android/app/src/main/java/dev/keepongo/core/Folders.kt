package dev.keepongo.core

import java.util.Base64

/** Pasta interna de sessões (organizador da lista; não é diretório de projeto). */
data class Folder(val id: String, val name: String, val createdMs: Long)

/**
 * Estado puro das pastas e da pasta de cada conversa, serializável em texto.
 * Não toca em sessões, logs, processos nem diretórios do projeto: mover ou excluir uma pasta
 * muda só esta organização. Por isso é seguro movimentar conversas em execução.
 */
class FolderStore {
    private val folders = LinkedHashMap<String, Folder>()
    private val assignment = HashMap<String, String>()

    fun folders(): List<Folder> = folders.values.sortedBy { it.createdMs }

    fun folder(id: String?): Folder? = id?.let { folders[it] }

    fun folderOf(key: String): String? = assignment[key]?.takeIf { it in folders }

    fun sessionsIn(folderId: String): Set<String> = assignment.filterValues { it == folderId }.keys.toSet()

    fun count(folderId: String): Int = assignment.count { it.value == folderId }

    fun keys(): Set<String> = assignment.keys.toSet()

    fun create(name: String, id: String = newId(), now: Long = System.currentTimeMillis()): Folder {
        val clean = cleanName(name)
        require(clean.isNotEmpty()) { "nome da pasta vazio" }
        val f = Folder(id, clean, now)
        folders[id] = f
        return f
    }

    fun rename(id: String, name: String): Boolean {
        val clean = cleanName(name)
        if (clean.isEmpty()) return false
        val f = folders[id] ?: return false
        folders[id] = f.copy(name = clean)
        return true
    }

    /** Exclui a pasta; as conversas que estavam nela voltam para a lista principal. */
    fun delete(id: String): Int {
        if (folders.remove(id) == null) return 0
        val moved = assignment.filterValues { it == id }.keys.toList()
        moved.forEach { assignment.remove(it) }
        return moved.size
    }

    /** Move uma conversa para a pasta indicada; null = lista principal. */
    fun move(key: String, folderId: String?): Boolean {
        if (folderId == null) {
            assignment.remove(key)
            return true
        }
        if (folderId !in folders) return false
        assignment[key] = folderId
        return true
    }

    /** Remove a organização quando a conversa é excluída. */
    fun removeSession(key: String) {
        assignment.remove(key)
    }

    /**
     * A chave da conversa pode mudar quando o agente informa o id da sessão. Preserva a pasta
     * migrando a atribuição da chave antiga para a nova.
     */
    fun renameKey(oldKey: String, newKey: String): Boolean {
        if (oldKey == newKey) return false
        val f = assignment.remove(oldKey) ?: return false
        if (newKey !in assignment) assignment[newKey] = f
        return true
    }

    fun encode(): String = buildString {
        for (f in folders.values) {
            append("F\t").append(f.id).append('\t').append(f.createdMs).append('\t').append(b64(f.name)).append('\n')
        }
        for ((k, v) in assignment) {
            if (v in folders) append("S\t").append(b64(k)).append('\t').append(v).append('\n')
        }
    }

    fun load(text: String?) {
        folders.clear()
        assignment.clear()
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
            }
        }
    }

    private fun cleanName(s: String) = s.trim().replace(Regex("\\s+"), " ").take(60)
    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun unb64(s: String) = String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

    companion object {
        fun newId(now: Long = System.currentTimeMillis()) =
            "f-" + now.toString(36) + "-" + System.nanoTime().toString(36).takeLast(5)
    }
}
