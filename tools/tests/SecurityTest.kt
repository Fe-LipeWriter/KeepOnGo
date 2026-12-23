// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes unitários de redação de segredos (KOG-A2), na JVM, sem Android.
// uso: kotlinc tools/tests/SecurityTest.kt android/app/src/main/java/dev/keepongo/core/Redact.kt -include-runtime -d /tmp/sec.jar
//      java -jar /tmp/sec.jar
import dev.keepongo.core.Redact

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    val sample = "Erro: OPENAI_API_KEY=sk-proj-synthetic1234567890 e Authorization: Bearer tok_synthetic_abcdef123456"
    val red = Redact.text(sample)
    check("redige chave de API sintética", !red.contains("sk-proj-synthetic1234567890"))
    check("redige Bearer token sintético", !red.contains("tok_synthetic_abcdef123456"))
    check("insere marcador [REDACTED]", "[REDACTED]" in red)

    val normal = "KeepOnGo 0.7.6r3 · Erro ao abrir /data/data/dev.keepongo.app/files/sessions/s1.jsonl"
    check("preserva mensagens técnicas normais sem truncar", Redact.text(normal) == normal)

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
