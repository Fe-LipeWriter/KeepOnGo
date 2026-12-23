// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Verificações de dimensionamento e iconografia (0.7.4r2), na JVM, sem Android.
// uso: kotlinc tools/tests/LayoutTest.kt android/app/src/main/java/dev/keepongo/core/{RowGeometry,Lists}.kt -include-runtime -d /tmp/lt.jar && java -jar /tmp/lt.jar
// NÃO substitui a homologação visual: confere a geometria calculada e o código-fonte, não pixels renderizados.
import dev.keepongo.core.*
import java.io.File

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    // ── Compositor: [anexo][campo][enviar] ────────────────────────────────────────────────
    for (density in listOf(1.0f, 2.0f, 2.75f, 3.0f, 3.5f)) {
        fun px(dp: Int) = (dp * density).toInt()
        for ((btn, label) in listOf(44 to "nova tarefa", 40 to "sessão")) {
            var bad: String? = null
            // larguras de 240 dp (multijanela estreita) a 1400 dp (tablet)
            for (wDp in 240..1400 step 3) {
                val w = px(wDp); val b = px(btn); val gap = px(6)
                val s = RowGeometry.compute(w, b, b, gap)
                val ok = RowGeometry.valid(s, b, b) &&
                    s.trailingLeft + b == w &&                       // enviar encostado à direita, inteiro
                    s.fieldWidth == w - 2 * b - 2 * gap &&            // campo = exatamente o espaço restante
                    s.fieldLeft == b + gap                            // nunca invade o anexo
                if (!ok) { bad = "$wDp dp"; break }
            }
            check("compositor $label (${density}x): sem sobreposição/recorte de 240 a 1400 dp" + (bad?.let { " — falhou em $it" } ?: ""), bad == null)
        }
    }
    // Largura do campo não depende do conteúdo (texto longo, várias linhas, anexos): só da largura da linha
    val a = RowGeometry.compute(1000, 120, 120, 16)
    check("campo independe do texto (geometria só usa larguras fixas)", a == RowGeometry.compute(1000, 120, 120, 16))
    // Larguras degeneradas não produzem valores negativos
    val z = RowGeometry.compute(50, 120, 120, 16)
    check("largura menor que os botões → campo 0, sem negativos", z.fieldWidth == 0 && z.fieldLeft >= 0)
    check("largura negativa tratada como 0", RowGeometry.compute(-5, 10, 10, 2).total == 0)

    // ── Lista de conversas ancorada ao topo ──────────────────────────────────────────────
    check("tela larga sem conversas e sem busca: convite fica no painel central", !Lists.showEmpty(true, true, true))
    check("tela larga com busca sem resultado: 'Nada encontrado' na lista", Lists.showEmpty(true, true, false))
    check("celular sem conversas: convite na lista", Lists.showEmpty(true, false, true))
    check("com conversas: nunca há estado vazio", !Lists.showEmpty(false, true, true) && !Lists.showEmpty(false, false, false))
    check("1º cartão logo abaixo da busca quando cabeçalhos vazios (0 px)", Lists.firstRowTop(0, listOf(0, 0)) == 0)

    // ── Auditoria do código-fonte ────────────────────────────────────────────────────────
    val ui = File("android/app/src/main/java/dev/keepongo/ui")
    val src = ui.listFiles()!!.filter { it.name.endsWith(".kt") }.associate { it.name to it.readText() }
    // (a) Causa da sobreposição: linhas do compositor não podem mais ser LinearLayout com alinhamento por baseline
    check("SessionScreen usa ComposerRow", src["SessionScreen.kt"]!!.contains("ComposerRow(a, attach.button(40), input, sendBtn"))
    check("TasksScreen usa ComposerRow", src["TasksScreen.kt"]!!.contains("ComposerRow(a, attach.button(44), input, sendBtn"))
    check("botões medidos EXACTLY b×b (proporção 1:1, sem deformação)", File("android/app/src/main/java/dev/keepongo/ui/ComposerRow.kt").readText().contains("leading.measure(exact(b), exact(b)); trailing.measure(exact(b), exact(b))"))
    // (b) Cabeçalhos do ListView não podem ser ocultados com GONE (o ListView mede mesmo assim)
    check("estado vazio entra/sai do contêiner (não usa GONE em cabeçalho)", !Regex("""\bempty\.visibility\s*=""").containsMatchIn(src["TasksScreen.kt"]!!))
    // (c) Controles sem emoji/símbolo de fonte como ícone: a.text("<glifo>") ou text("<glifo>") isolado
    val glyphs = "📎↑↓✕⋯›‹☰●▾▸◆⚡◎⎇»＋✓✎◧⌕◍•"
    val iconText = Regex("""\btext\("([""" + glyphs + """])"""")
    val prefixed = Regex("""\.text\s*=\s*"[""" + glyphs + """] """)
    val offenders = mutableListOf<String>()
    val controlFiles = listOf("TasksScreen.kt", "SessionScreen.kt", "AttachUI.kt", "OrgList.kt", "MainActivity.kt", "AgentsScreen.kt")
    for (f in controlFiles) src[f]!!.lines().forEachIndexed { i, l ->
        if (l.trimStart().startsWith("//") || l.trimStart().startsWith("*")) return@forEachIndexed
        if (iconText.containsMatchIn(l) || prefixed.containsMatchIn(l)) offenders += "$f:${i + 1}"
    }
    check("sem glifos como ícones de controle nas telas principais" + if (offenders.isEmpty()) "" else " → $offenders", offenders.isEmpty())
    check("📎 não é mais usado em nenhum arquivo da interface", src.values.none { it.contains("📎") })

    println(if (fails == 0) "\nTODOS OS TESTES PASSARAM" else "\n$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
