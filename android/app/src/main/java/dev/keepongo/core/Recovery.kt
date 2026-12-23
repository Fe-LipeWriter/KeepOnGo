// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/**
 * Regras puras de elegibilidade e segurança para retomada de sessões interrompidas (KOG-013-R2).
 * Sem dependências do Android: testável na JVM em tools/tests/RecoveryTest.kt.
 */
object RecoveryPolicy {
    const val MAX_CHAIN = 3
    const val MAX_AGE_MS = 6 * 3600_000L
    const val RESUME_TIMEOUT_MS = 15_000L

    data class Candidate(
        val id: String,
        val agentSessionId: String?,
        val isKilled: Boolean,
        val lastEventMs: Long,
        val hasExpiredPermission: Boolean,
        val userStopped: Boolean,
        val deleted: Boolean,
        val alreadyResumed: Boolean,
        val inFlight: Boolean,
        val resumeFailed: Boolean,
        val chainLength: Int,
    )

    enum class Eligibility {
        AUTO_RESUME,
        NEEDS_MANUAL_PERMISSION,
        NEEDS_MANUAL_NO_SESSION,
        TOO_OLD,
        MAX_CHAIN_REACHED,
        USER_STOPPED,
        ALREADY_HANDLED,
    }

    fun classify(c: Candidate, autoResumePref: Boolean, nowMs: Long): Eligibility {
        if (!c.isKilled || c.deleted || c.alreadyResumed || c.inFlight || c.resumeFailed) return Eligibility.ALREADY_HANDLED
        if (c.userStopped) return Eligibility.USER_STOPPED
        if (c.hasExpiredPermission) return Eligibility.NEEDS_MANUAL_PERMISSION
        if (c.agentSessionId.isNullOrBlank()) return Eligibility.NEEDS_MANUAL_NO_SESSION
        if (nowMs - c.lastEventMs > MAX_AGE_MS) return Eligibility.TOO_OLD
        if (c.chainLength >= MAX_CHAIN) return Eligibility.MAX_CHAIN_REACHED
        return if (autoResumePref) Eligibility.AUTO_RESUME else Eligibility.ALREADY_HANDLED
    }

    /** Prompt seguro: alerta o agente sobre possíveis efeitos parciais/completos do comando interrompido. */
    fun safeResumePrompt(reason: String): String =
        "A execução anterior foi interrompida ($reason). Verifique o estado atual do diretório e dos arquivos antes de repetir qualquer comando ou edição, pois a última operação pode ter sido concluída parcial ou totalmente, e continue a tarefa de onde parou."
}
