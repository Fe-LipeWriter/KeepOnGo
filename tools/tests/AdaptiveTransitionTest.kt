// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Regressão KOG-013-R: transições de janela/idioma/configurações devem reavaliar a composição.
// uso: kotlinc tools/tests/AdaptiveTransitionTest.kt android/app/src/main/java/dev/keepongo/core/{Adaptive,Model,Attachments,I18n}.kt -include-runtime -d /tmp/atr.jar && java -jar /tmp/atr.jar
// Limite: verifica a decisão e, por auditoria de código, a composição montada para cada decisão; NÃO é validação visual.
import dev.keepongo.core.*
import java.io.File

var fails = 0
fun check(n: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + n); if (!ok) fails++ }

fun main() {
    val root = File("android/app/src/main/java/dev/keepongo")
    val main = File(root, "ui/MainActivity.kt").readText()
    val app = File(root, "App.kt").readText()

    // Simula a sequência de janelas como o Android entrega em onConfigurationChanged (newConfig).
    val seq = listOf("início amplo" to (915 to 412), "vertical" to (412 to 915), "horizontal" to (915 to 412),
        "volta vertical" to (412 to 915), "multijanela estreita" to (412 to 450), "multijanela larga" to (840 to 600),
        "tablet" to (1280 to 800))
    val panes = seq.map { (n, d) -> n to Adaptive.select(d.first, d.second).pane }
    check("vertical em celular → compacto", panes[1].second == Pane.COMPACT && panes[3].second == Pane.COMPACT)
    check("horizontal/início amplo → dois painéis", panes[0].second != Pane.COMPACT && panes[2].second != Pane.COMPACT)
    check("tablet → dois painéis", panes[6].second != Pane.COMPACT)
    check("cada mudança de janela produz decisão diferente da anterior quando as dimensões mudam de classe",
        panes.zipWithNext().count { it.first.second != it.second.second } >= 3)
    // Troca de idioma não altera a decisão (independe do locale).
    I18n.loader = { null }
    val before = Adaptive.select(915, 412); I18n.set("ar"); val after = Adaptive.select(915, 412); I18n.set("pt-BR")
    check("idioma RTL não muda a composição escolhida", before == after)

    // Causa raiz: nenhuma cópia integral da configuração pode ser sobreposta à Activity.
    check("sem createConfigurationContext com configuração copiada", !app.contains("createConfigurationContext"))
    check("override é delta (Configuration() vazio + locale)", Regex("""Configuration\(\)\.apply""").containsMatchIn(app))
    check("Activity usa applyOverrideConfiguration", main.contains("applyOverrideConfiguration(dev.keepongo.Lang.overrides"))
    check("sem resources.updateConfiguration na troca de idioma", !main.contains("updateConfiguration("))
    check("onConfigurationChanged usa newConfig", main.contains("applyLayout(conf = newConfig)"))
    check("manifesto trata screenSize/smallestScreenSize/screenLayout (multijanela)",
        File("android/app/src/main/AndroidManifest.xml").readText().let { m -> listOf("screenSize", "smallestScreenSize", "screenLayout").all { it in m } })
    check("sem restrição de orientação", !File("android/app/src/main/AndroidManifest.xml").readText().contains("screenOrientation"))

    // Composição montada por decisão (auditoria do applyLayout).
    val al = main.substring(main.indexOf("private fun applyLayout"), main.indexOf("private fun buildSidebar").let { if (it < 0) main.length else it })
    val compact = al.substring(al.indexOf("Pane.COMPACT"), al.indexOf("} else {"))
    val wide = al.substring(al.indexOf("} else {"))
    check("compacto: conteúdo + barra inferior", compact.contains("addView(nav"))
    check("amplo: painel lateral + centro, sem barra inferior", wide.contains("addView(sidebar") && wide.contains("addView(center") && !wide.contains("addView(nav"))
    check("reconstrução remove vistas antigas antes (sem pais duplicados)", al.contains("removeView(v)"))
    check("troca de idioma reconstrói via start(st) preservando rascunhos", main.contains("start(st)") && main.contains("snapshot()"))
    check("sem painel de Atividade", !main.contains("ActivityPanel") && !main.contains("activityPane"))
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
}
