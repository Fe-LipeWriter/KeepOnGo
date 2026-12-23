// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/**
 * Integridade das respostas (0.7.2). Sem dependências do Android: testado em tools/tests/RepliesTest.kt.
 *
 * O Claude repete a resposta final no evento `result` (cartão "summary"). Até a 0.7.1 o núcleo cortava
 * esse eco em 500 caracteres + "…"; como deixava de ser igual à mensagem, a conversa mostrava a resposta
 * duas vezes (a segunda truncada no meio de uma palavra) e "Copiar última resposta" copiava a truncada.
 */
object Replies {
    /** O resumo só repete (inteiro ou cortado pela 0.7.1) a última mensagem? Então não deve ser exibido. */
    fun isEcho(summary: String, lastMsg: String?): Boolean {
        val s = summary.trim()
        val m = lastMsg?.trim() ?: return false
        if (s == m) return true
        // Logs antigos: clip(500) = 500 caracteres (code points) + "…"
        if (s.endsWith('…')) {
            val head = s.dropLast(1)
            return head.isNotEmpty() && m.startsWith(head) && m.length > head.length
        }
        return false
    }
}
