package dev.keepongo.core

// Interface adaptativa e orientações por fabricante (0.7.4). Sem dependências do Android:
// testado em tools/tests/AdaptiveTest.kt.

/** Composição da tela. Escolhida pelas dimensões da JANELA (multijanela e redimensionamento incluídos). */
enum class Pane {
    /** Uma coluna (celular em pé, janelas estreitas): experiência original. */
    COMPACT,
    /** Lista lateral compacta + conversa; Atividade como painel sobreposto recolhível (celular deitado, tablet em pé). */
    MEDIUM,
    /** Três painéis: navegação, conversa e Atividade (tablets deitados, telas amplas). */
    EXPANDED,
}

data class PaneSpec(val pane: Pane, val sidebarDp: Int, val activityDp: Int, val activityInline: Boolean)

object Adaptive {
    /** Larguras mínimas (dp) para cada composição; a conversa nunca fica com menos de ~340 dp. */
    const val MEDIUM_MIN_W = 600
    const val EXPANDED_MIN_W = 1000
    const val EXPANDED_MIN_H = 520

    fun select(widthDp: Int, heightDp: Int): PaneSpec = when {
        widthDp >= EXPANDED_MIN_W && heightDp >= EXPANDED_MIN_H ->
            PaneSpec(Pane.EXPANDED, sidebarDp = if (widthDp >= 1280) 300 else 272, activityDp = if (widthDp >= 1280) 320 else 288, activityInline = true)
        widthDp >= MEDIUM_MIN_W ->
            PaneSpec(Pane.MEDIUM, sidebarDp = (widthDp * 0.34f).toInt().coerceIn(220, 300), activityDp = 300.coerceAtMost(widthDp - 280), activityInline = false)
        else -> PaneSpec(Pane.COMPACT, 0, 0, false)
    }
}

/**
 * Orientação para manter a execução em segundo plano. Específica só quando o fabricante do aparelho
 * é reconhecido; nos demais, texto genérico. Usa apenas Build.MANUFACTURER/BRAND localmente (nada é enviado).
 */
data class VendorTip(val vendor: String?, val text: String)

object VendorTips {
    const val GENERIC = "Se os agentes pararem com a tela bloqueada, abra os ajustes do app e permita a execução em segundo plano " +
        "sem restrições de bateria. Alguns fabricantes têm uma economia de energia própria, com nomes diferentes."

    fun forDevice(manufacturer: String?, brand: String? = null): VendorTip {
        val m = "${manufacturer.orEmpty()} ${brand.orEmpty()}".lowercase()
        fun has(vararg k: String) = k.any { m.contains(it) }
        return when {
            has("xiaomi", "redmi", "poco") -> VendorTip("Xiaomi",
                "Neste aparelho (Xiaomi/HyperOS): em Informações do app, ative \"Início automático\" e escolha \"Sem restrições\" em Economia de bateria.")
            has("samsung") -> VendorTip("Samsung",
                "Neste aparelho (Samsung): em Bateria do app, escolha \"Sem restrições\" e tire o KeepOnGo de \"Apps em suspensão\".")
            has("huawei", "honor") -> VendorTip("Huawei/Honor",
                "Neste aparelho (Huawei/Honor): em Inicialização de apps, gerencie o KeepOnGo manualmente e permita a execução em segundo plano.")
            has("oneplus", "oppo", "realme") -> VendorTip("OnePlus/OPPO/realme",
                "Neste aparelho (ColorOS/OxygenOS): em Uso da bateria do app, permita a atividade em segundo plano e a inicialização automática.")
            has("vivo", "iqoo") -> VendorTip("vivo",
                "Neste aparelho (vivo): em Bateria, permita o uso elevado em segundo plano para o KeepOnGo.")
            else -> VendorTip(null, GENERIC)
        }
    }
}

/** Entrada da linha do tempo de Atividade, derivada só de eventos reais registrados no log. */
data class ActivityEntry(val ts: Long, val title: String, val detail: String, val state: State) {
    enum class State { OK, FAILED, PENDING, INFO }
}

object ActivityLog {
    fun timeline(chain: List<Session>): List<ActivityEntry> {
        val out = ArrayList<ActivityEntry>()
        for (s in chain) {
            out += ActivityEntry(s.createdMs, "Agente iniciado", s.agent + (s.modelUsed ?: s.model)?.let { " · $it" }.orEmpty(), ActivityEntry.State.INFO)
            for (c in s.cards) when (c.kind) {
                "tool" -> out += ActivityEntry(c.ts, toolTitle(c.title), c.body, if (c.ok) ActivityEntry.State.OK else ActivityEntry.State.FAILED)
                "file" -> out += ActivityEntry(c.ts, when (c.title.lowercase()) {
                    "write", "add", "create" -> "Arquivo criado"; "delete", "remove" -> "Arquivo removido"; else -> "Arquivo editado"
                }, c.body.substringAfterLast('/'), ActivityEntry.State.OK)
                "permission" -> out += ActivityEntry(c.ts, "Permissão solicitada", c.body, when (c.resolved) {
                    null -> ActivityEntry.State.PENDING; "deny", "expired" -> ActivityEntry.State.FAILED; else -> ActivityEntry.State.OK
                })
                "error" -> out += ActivityEntry(c.ts, "Interrupção", c.body, ActivityEntry.State.FAILED)
            }
            when (s.status) {
                Status.DONE -> out += ActivityEntry(s.lastEventMs, "Concluída", "", ActivityEntry.State.OK)
                Status.FAILED -> out += ActivityEntry(s.lastEventMs, "Falhou", "", ActivityEntry.State.FAILED)
                else -> {}
            }
        }
        // Estável: mantém a ordem dos eventos quando o instante é desconhecido (ts = 0, logs antigos)
        return out.reversed()
    }

    /** Arquivos alterados (caminho completo), sem repetição, na ordem da primeira alteração. */
    fun changedFiles(chain: List<Session>): List<String> =
        chain.flatMap { s -> s.cards.filter { it.kind == "file" && it.body.isNotBlank() }.map { it.body } }.distinct()

    fun permissions(chain: List<Session>): List<Card> = chain.flatMap { s -> s.cards.filter { it.kind == "permission" } }

    fun toolTitle(t: String) = when (t.lowercase()) {
        "bash", "shell", "command" -> "Comando executado"
        "edit", "multiedit", "replace" -> "Edição"
        "write", "write_file" -> "Novo arquivo"
        "read", "read_file", "view" -> "Leitura de arquivo"
        "grep", "search_file_content", "glob", "find", "list", "ls" -> "Busca no projeto"
        "webfetch", "web_fetch", "websearch", "google_web_search" -> "Acesso à web"
        "todowrite" -> "Plano atualizado"
        "task", "agent" -> "Subagente"
        else -> t
    }

    /** Ramificação Git da pasta (lê .git/HEAD subindo diretórios; aceita worktrees). null = sem Git ou HEAD destacado sem nome. */
    fun gitBranch(cwd: String): String? {
        var dir: java.io.File? = java.io.File(cwd)
        var hops = 0
        while (dir != null && hops++ < 12) {
            val g = java.io.File(dir, ".git")
            val gitDir = when {
                g.isDirectory -> g
                g.isFile -> runCatching { g.readText().trim().removePrefix("gitdir:").trim() }.getOrNull()
                    ?.let { p -> java.io.File(p).let { if (it.isAbsolute) it else java.io.File(dir, p) } }
                else -> null
            }
            if (gitDir != null) {
                val head = runCatching { java.io.File(gitDir, "HEAD").readText().trim() }.getOrNull() ?: return null
                return if (head.startsWith("ref: refs/heads/")) head.removePrefix("ref: refs/heads/")
                else head.take(7).takeIf { it.length == 7 }?.let { "($it)" }
            }
            dir = dir.parentFile
        }
        return null
    }
}

/**
 * Estado da interface que sobrevive à recriação da Activity (salvo no Bundle). As mudanças de
 * orientação/tamanho não recriam a Activity (configChanges no manifesto); isto cobre as demais.
 */
data class UiState(val tab: Int = 0, val openKey: String? = null, val draftTask: String = "", val draftReply: String = "",
                   val activityOpen: Boolean = true, val sidebarOpen: Boolean = true, val search: String = "") {
    fun encode(): String = listOf(tab.toString(), openKey.orEmpty(), draftTask, draftReply, if (activityOpen) "1" else "0",
        if (sidebarOpen) "1" else "0", search).joinToString("\u0000")

    companion object {
        fun decode(s: String?): UiState {
            val p = s?.split("\u0000") ?: return UiState()
            if (p.size < 7) return UiState()
            return UiState(p[0].toIntOrNull() ?: 0, p[1].ifEmpty { null }, p[2], p[3], p[4] == "1", p[5] == "1", p[6])
        }
    }
}
