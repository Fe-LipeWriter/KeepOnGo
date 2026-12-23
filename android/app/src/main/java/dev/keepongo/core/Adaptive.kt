// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

// Interface adaptativa e orientações por fabricante (0.7.4). Sem dependências do Android:
// testado em tools/tests/AdaptiveTest.kt.

/** Composição da tela. Escolhida pelas dimensões da JANELA (multijanela e redimensionamento incluídos). */
enum class Pane {
    /** Uma coluna (celular em pé, janelas estreitas): experiência original. */
    COMPACT,
    /** Lista lateral compacta e recolhível + conversa (celular deitado, tablet em pé). */
    MEDIUM,
    /** Navegação fixa e mais larga + conversa (tablets deitados, telas amplas). */
    EXPANDED,
}

/** `lowHeight`: janela baixa (celular deitado, teclado): cabeçalhos em uma linha e controles condensados. */
data class PaneSpec(val pane: Pane, val sidebarDp: Int, val lowHeight: Boolean)

object Adaptive {
    /** Larguras mínimas (dp) para cada composição; a conversa nunca fica com menos de ~340 dp. */
    const val MEDIUM_MIN_W = 600
    const val EXPANDED_MIN_W = 1000
    const val EXPANDED_MIN_H = 520

    const val LOW_HEIGHT = 480

    fun select(widthDp: Int, heightDp: Int): PaneSpec {
        val low = heightDp < LOW_HEIGHT
        return when {
            widthDp >= EXPANDED_MIN_W && heightDp >= EXPANDED_MIN_H -> PaneSpec(Pane.EXPANDED, if (widthDp >= 1280) 320 else 296, low)
            widthDp >= MEDIUM_MIN_W -> PaneSpec(Pane.MEDIUM, (widthDp * 0.36f).toInt().coerceIn(240, 320), low)
            else -> PaneSpec(Pane.COMPACT, 0, low)
        }
    }

    /** Linhas visíveis do campo de texto conforme a altura disponível para o compositor (dp). */
    fun inputLines(availableDp: Int) = when { availableDp < 260 -> 2; availableDp < 420 -> 3; else -> 6 }

    /** Compositor condensado (agentes num único seletor) quando sobra pouca altura, p.ex. com teclado aberto. */
    fun tightComposer(availableDp: Int) = availableDp < 380
}

/**
 * Orientação para manter a execução em segundo plano. Específica só quando o fabricante do aparelho
 * é reconhecido; nos demais, texto genérico. Usa apenas Build.MANUFACTURER/BRAND localmente (nada é enviado).
 */
data class VendorTip(val vendor: String?, val text: String)

object VendorTips {
    val GENERIC get() = tr(GENERIC_SRC)
    private val GENERIC_SRC = mark("Se os agentes pararem com a tela bloqueada, abra os ajustes do app e permita a execução em segundo plano sem restrições de bateria. Alguns fabricantes têm uma economia de energia própria, com nomes diferentes.")

    fun forDevice(manufacturer: String?, brand: String? = null): VendorTip {
        val m = "${manufacturer.orEmpty()} ${brand.orEmpty()}".lowercase()
        fun has(vararg k: String) = k.any { m.contains(it) }
        return when {
            has("xiaomi", "redmi", "poco") -> VendorTip("Xiaomi",
                tr("Neste aparelho (Xiaomi/HyperOS): em Informações do app, ative \"Início automático\" e escolha \"Sem restrições\" em Economia de bateria."))
            has("samsung") -> VendorTip("Samsung",
                tr("Neste aparelho (Samsung): em Bateria do app, escolha \"Sem restrições\" e tire o {0} de \"Apps em suspensão\".", "KeepOnGo"))
            has("huawei", "honor") -> VendorTip("Huawei/Honor",
                tr("Neste aparelho (Huawei/Honor): em Inicialização de apps, gerencie o {0} manualmente e permita a execução em segundo plano.", "KeepOnGo"))
            has("oneplus", "oppo", "realme") -> VendorTip("OnePlus/OPPO/realme",
                tr("Neste aparelho (ColorOS/OxygenOS): em Uso da bateria do app, permita a atividade em segundo plano e a inicialização automática."))
            has("vivo", "iqoo") -> VendorTip("vivo",
                tr("Neste aparelho (vivo): em Bateria, permita o uso elevado em segundo plano para o {0}.", "KeepOnGo"))
            else -> VendorTip(null, GENERIC)
        }
    }
}

/** Informações do repositório Git da pasta da conversa (cabeçalho da conversa). */
object GitInfo {
    /** Ramificação Git da pasta (lê .git/HEAD subindo diretórios; aceita worktrees). null = sem Git ou HEAD destacado sem nome. */
    fun branch(cwd: String): String? {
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
 * Anexos: URIs com permissão persistente (o conteúdo não é copiado antes do envio).
 */
data class UiState(val tab: Int = 0, val openKey: String? = null, val draftTask: String = "", val draftReply: String = "",
                   val sidebarOpen: Boolean = true, val search: String = "",
                   val taskFiles: List<Attachment> = emptyList(), val replyFiles: List<Attachment> = emptyList()) {
    fun encode(): String = listOf("v2", tab.toString(), openKey.orEmpty(), draftTask, draftReply,
        if (sidebarOpen) "1" else "0", search, Attachments.encode(taskFiles), Attachments.encode(replyFiles)).joinToString("\u0000")

    companion object {
        fun decode(s: String?): UiState {
            val p = s?.split("\u0000") ?: return UiState()
            if (p.size < 9 || p[0] != "v2") return UiState()
            return UiState(p[1].toIntOrNull() ?: 0, p[2].ifEmpty { null }, p[3], p[4], p[5] == "1", p[6],
                Attachments.decode(p[7]), Attachments.decode(p[8]))
        }
    }
}
