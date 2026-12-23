// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Teste de regressão da seleção de modelo/esforço (0.7.3), na JVM, sem Android.
// uso: kotlinc tools/tests/ModelSelectionTest.kt android/app/src/main/java/dev/keepongo/core/ModelSelection.kt -include-runtime -d /tmp/models.jar
import dev.keepongo.core.EffortRules
import dev.keepongo.core.EffortRules.Switch

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    check("detecta esforço no id (high)", EffortRules.embeddedInId("gemini-4-neon-high") == "high")
    check("detecta esforço no id (xhigh)", EffortRules.embeddedInId("gemini-4-neon-xhigh") == "xhigh")
    check("detecta esforço no id (low)", EffortRules.embeddedInId("claude-opus-5-5-low") == "low")
    check("não confunde nome de modelo com esforço", EffortRules.embeddedInId("gemini-pro-orchestrator-neon") == null)
    check("não confunde free com esforço", EffortRules.embeddedInId("opencode/deepseek-v4.1-flash-free") == null)

    val (m1, e1) = EffortRules.describe("antigravity", "gemini-4-neon-low", listOf("low", "medium", "high", "xhigh"), null, null)
    check("cache antigo do Antigravity vira esforço embutido", m1 == "embedded" && e1 == "low")
    check("esforço embutido não expõe níveis separados", EffortRules.levelsFor(true, listOf("low", "high"), "low").isEmpty())
    val (m2, e2) = EffortRules.describe("antigravity", "gemini-pro-orchestrator", listOf("low", "medium", "high"), "configurable", null)
    check("modelo configurável mantém níveis", m2 == "configurable" && e2 == null && EffortRules.levelsFor(true, listOf("low", "high"), null) == listOf("low", "high"))
    val (m3, e3) = EffortRules.describe("gemini", "gemini-2.5-pro", emptyList(), null, null)
    check("modelo sem ajuste fica como none", m3 == "none" && e3 == null && EffortRules.levelsFor(false, emptyList(), null).isEmpty())

    // Troca para modelo com esforço embutido não reutiliza esforço antigo e não altera silenciosamente.
    val sw1 = EffortRules.decideSwitch("gemini-4-neon-high", emptyList(), "high", "low")
    check("modelo embutido pede confirmação antes de remover esforço antigo", sw1 is Switch.ConfirmRemove && sw1.oldEffort == "low" && sw1.embedded == "high")
    val sw2 = EffortRules.decideSwitch("gemini-4-neon-high", emptyList(), "high", null)
    check("modelo embutido sem esforço anterior aplica direto", sw2 is Switch.Apply && sw2.effort == null)

    // Modelo configurável: compatível mantém; incompatível pergunta antes; sem escolha pergunta.
    val sw3 = EffortRules.decideSwitch("gemini-pro-orchestrator", listOf("low", "high"), null, "high")
    check("esforço compatível é preservado", sw3 is Switch.Apply && sw3.effort == "high")
    val sw4 = EffortRules.decideSwitch("gemini-pro-orchestrator", listOf("low", "high"), null, "max")
    check("esforço incompatível não é reutilizado", sw4 is Switch.AskEffort && sw4.incompatible == "max" && sw4.model == "gemini-pro-orchestrator")
    val sw5 = EffortRules.decideSwitch("gemini-pro-orchestrator", listOf("low", "high"), null, null)
    check("modelo com níveis pergunta o esforço antes de trocar", sw5 is Switch.AskEffort && sw5.incompatible == null)

    // Modelo sem níveis com esforço antigo também confirma a remoção.
    val sw6 = EffortRules.decideSwitch("gpt-sem-esforco", emptyList(), null, "high")
    check("modelo sem níveis confirma remoção do esforço", sw6 is Switch.ConfirmRemove && sw6.oldEffort == "high" && sw6.embedded == null)

    // Override explícito de "padrão" (null) não volta ao esforço antigo da última execução.
    val clear = EffortRules.resolveOverride(hasOverride = true, stored = EffortRules.overrideValue(null), fallback = "high")
    check("remover esforço grava override explícito e não reutiliza antigo", clear.overridden && clear.value == null)
    val noOverride = EffortRules.resolveOverride(hasOverride = false, stored = null, fallback = "high")
    check("sem override usa o último esforço conhecido", !noOverride.overridden && noOverride.value == "high")
    val setLow = EffortRules.resolveOverride(hasOverride = true, stored = EffortRules.overrideValue("low"), fallback = "high")
    check("override explícito de nível vale sobre o anterior", setLow.overridden && setLow.value == "low")

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
