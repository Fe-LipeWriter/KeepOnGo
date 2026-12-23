// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes unitários da camada de cotas (0.7.5), na JVM, sem Android.
// uso: kotlinc tools/tests/QuotasTest.kt android/app/src/main/java/dev/keepongo/core/{QuotaModel,I18n}.kt -cp ~/.kogsdk/json.jar -include-runtime -d /tmp/q.jar
//      java -cp /tmp/q.jar:~/.kogsdk/json.jar QuotasTestKt
import dev.keepongo.core.*

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    // 1. Conversão de restante → consumido
    check("restante 0.93 → 7.0% consumido", QuotaLogic.remainingToUsedPercent(0.93) == 7.0)
    check("restante 1.0 → 0.0% consumido", QuotaLogic.remainingToUsedPercent(1.0) == 0.0)
    check("restante 0.0 → 100.0% consumido", QuotaLogic.remainingToUsedPercent(0.0) == 100.0)
    check("clamp acima de 100 ou NaN", QuotaLogic.clampPercent(120.0) == 100.0 && QuotaLogic.clampPercent(Double.NaN) == 0.0)

    // 2. Independência de grupos e janelas
    val multiGroupJson = """
        {
          "agent": "antigravity",
          "available": true,
          "plan": null,
          "source": "antigravity usage --json",
          "fetchedMs": 1000000,
          "error": null,
          "groups": [
            { "name": "Gemini Models", "windows": [
              { "id": "5h", "label": "5 horas", "usedPercent": 12.0, "resetsAtMs": 1797942032000 },
              { "id": "weekly", "label": "Semanal", "usedPercent": 40.0, "resetsAtMs": 1798343491000 }
            ]},
            { "name": "Claude and GPT models", "windows": [
              { "id": "5h", "label": "5 horas", "usedPercent": 80.0 },
              { "id": "weekly", "label": "Semanal", "usedPercent": 0.0 }
            ]}
          ]
        }
    """.trimIndent()
    val ag = QuotaLogic.fromNormalizedJson(multiGroupJson)
    check("grupos independentes preservados", ag != null && ag.groups.size == 2 && ag.plan == null)
    check("anel usa janela 5h do primeiro grupo sem média artificial (12%, não 46%)", ag?.ringPercent() == 12.0)

    // 3. OpenCode Go JSON oficial
    val goRaw = """{"usage":{"rolling":{"status":"ok","percent":15,"resetsAt":"2026-12-22T12:25:49.330Z"},"weekly":{"status":"ok","percent":4,"resetsAt":"2026-12-28T00:00:00.000Z"},"monthly":{"status":"ok","percent":17,"resetsAt":"2027-01-04T18:32:29.000Z"}}}"""
    val go = QuotaLogic.fromOpenCodeGoJson(goRaw, 5000L)
    check("OpenCode Go normaliza plano e 3 janelas", go != null && go.plan == "OpenCode Go" && go.groups[0].windows.size == 3)
    check("OpenCode Go ringPercent = 15%", go?.ringPercent() == 15.0)

    // 4. Dados ausentes, inválidos ou indisponíveis
    check("JSON inválido retorna null", QuotaLogic.fromNormalizedJson("{broken") == null)
    val unavail = QuotaLogic.fromNormalizedJson("""{"agent":"codex","available":false,"source":"codex","fetchedMs":1000,"error":"Requer conta ChatGPT","groups":[]}""")
    check("indisponível não simula 0%", unavail != null && !unavail.available && unavail.ringPercent() == null)

    // 5. Cache e formatação de idade/renovação
    check("cache recente vs desatualizado (TTL 5 min)", !go!!.isStale(5000L + 60_000L) && go.isStale(5000L + 6 * 60_000L))
    check("parseIsoUtcMs exato", QuotaLogic.parseIsoUtcMs("1970-01-01T00:00:00Z") == 0L)
    check("formatAge e formatReset", QuotaLogic.formatAge(1000L, 10_000L) == "agora" && QuotaLogic.formatReset(65_000L, 0L) == "renova em 1 min")

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
