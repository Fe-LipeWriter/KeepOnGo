// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes unitários da política de retomada e segurança (KOG-013-R2), na JVM, sem Android.
// uso: kotlinc tools/tests/RecoveryTest.kt android/app/src/main/java/dev/keepongo/core/Recovery.kt -include-runtime -d /tmp/rec.jar
//      java -jar /tmp/rec.jar
import dev.keepongo.core.RecoveryPolicy
import dev.keepongo.core.RecoveryPolicy.Candidate
import dev.keepongo.core.RecoveryPolicy.Eligibility

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun base(
    id: String = "s2",
    agentSessionId: String? = "ag-1",
    isKilled: Boolean = true,
    lastEventMs: Long = 1_000_000L,
    hasExpiredPermission: Boolean = false,
    userStopped: Boolean = false,
    deleted: Boolean = false,
    alreadyResumed: Boolean = false,
    inFlight: Boolean = false,
    resumeFailed: Boolean = false,
    chainLength: Int = 1,
) = Candidate(id, agentSessionId, isKilled, lastEventMs, hasExpiredPermission, userStopped, deleted, alreadyResumed, inFlight, resumeFailed, chainLength)

fun main() {
    val now = 1_060_000L

    // 1. Retomada automática habilitada vs desabilitada
    check("elegível com auto_resume=true → AUTO_RESUME",
        RecoveryPolicy.classify(base(), true, now) == Eligibility.AUTO_RESUME)
    check("auto_resume=false → não retoma automaticamente",
        RecoveryPolicy.classify(base(), false, now) == Eligibility.ALREADY_HANDLED)

    // 2. Segurança: permissão pendente expirada e sessão sem id do agente
    check("permissão expirada exige intervenção manual",
        RecoveryPolicy.classify(base(hasExpiredPermission = true), true, now) == Eligibility.NEEDS_MANUAL_PERMISSION)
    check("sem agentSessionId não cria sessão nova silenciosamente",
        RecoveryPolicy.classify(base(agentSessionId = null), true, now) == Eligibility.NEEDS_MANUAL_NO_SESSION)

    // 3. Prevenção de duplicidade, cancelamento e exclusão
    check("parada pelo usuário não retoma",
        RecoveryPolicy.classify(base(userStopped = true), true, now) == Eligibility.USER_STOPPED)
    check("excluída não retoma",
        RecoveryPolicy.classify(base(deleted = true), true, now) == Eligibility.ALREADY_HANDLED)
    check("já retomada não duplica",
        RecoveryPolicy.classify(base(alreadyResumed = true), true, now) == Eligibility.ALREADY_HANDLED)
    check("em andamento (inFlight) não duplica",
        RecoveryPolicy.classify(base(inFlight = true), true, now) == Eligibility.ALREADY_HANDLED)
    check("falha anterior aguarda retomada manual",
        RecoveryPolicy.classify(base(resumeFailed = true), true, now) == Eligibility.ALREADY_HANDLED)

    // 4. Limites de cadeia e idade
    check("cadeia >= MAX_CHAIN → MAX_CHAIN_REACHED",
        RecoveryPolicy.classify(base(chainLength = RecoveryPolicy.MAX_CHAIN), true, now) == Eligibility.MAX_CHAIN_REACHED)
    check("interrompida há > 6h → TOO_OLD",
        RecoveryPolicy.classify(base(lastEventMs = 0L), true, now + RecoveryPolicy.MAX_AGE_MS + 1000L) == Eligibility.TOO_OLD)

    // 5. Prompt seguro alerta sobre efeitos parciais
    val prompt = RecoveryPolicy.safeResumePrompt("teste")
    check("prompt seguro alerta sobre efeitos parciais/completos",
        "parcial" in prompt && "antes de repetir" in prompt)

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
