// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes da interface adaptativa (0.7.4), na JVM, sem Android.
// uso: kotlinc tools/tests/AdaptiveTest.kt android/app/src/main/java/dev/keepongo/core/{Adaptive,Model,Attachments,I18n}.kt -include-runtime -d /tmp/ad.jar
import dev.keepongo.core.*

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    // Seleção pelo tamanho da janela (dp), não pela orientação nem pelo aparelho
    check("celular em pé (411x891) → compacto", Adaptive.select(411, 891).pane == Pane.COMPACT)
    check("celular deitado (891x411) → médio", Adaptive.select(891, 411).pane == Pane.MEDIUM)
    check("celular pequeno deitado (640x360) → médio", Adaptive.select(640, 360).pane == Pane.MEDIUM)
    check("tablet em pé (800x1280) → médio", Adaptive.select(800, 1280).pane == Pane.MEDIUM)
    check("tablet deitado (1280x800) → três painéis", Adaptive.select(1280, 800).pane == Pane.EXPANDED)
    check("multijanela metade do tablet (640x800) → médio", Adaptive.select(640, 800).pane == Pane.MEDIUM)
    check("multijanela estreita (320x800) → compacto", Adaptive.select(320, 800).pane == Pane.COMPACT)
    check("janela larga e baixa (1100x400) → médio", Adaptive.select(1100, 400).pane == Pane.MEDIUM)
    check("dobrável aberto (841x900) → médio", Adaptive.select(841, 900).pane == Pane.MEDIUM)
    for (w in 600..2000 step 7) {
        val s = Adaptive.select(w, 800)
        if (w - s.sidebarDp < 340) { check("conversa >= 340 dp em $w", false); break }
    }
    check("conversa sempre >= 340 dp (600..2000 dp), dois painéis", true)
    // Janelas baixas (celular deitado, teclado aberto): cabeçalhos condensados e compositor ajustado
    check("celular deitado é janela baixa", Adaptive.select(891, 411).lowHeight && Adaptive.select(640, 360).lowHeight)
    check("tablet não é janela baixa", !Adaptive.select(1280, 800).lowHeight && !Adaptive.select(800, 1280).lowHeight)
    check("celular em pé não é janela baixa", !Adaptive.select(411, 891).lowHeight)
    check("lista lateral cabe com folga em 600 dp", Adaptive.select(600, 360).sidebarDp in 220..260)
    check("compositor condensado com teclado (deitado: ~160 dp livres)", Adaptive.tightComposer(160) && Adaptive.inputLines(160) == 2)
    check("compositor completo com altura folgada", !Adaptive.tightComposer(700) && Adaptive.inputLines(700) == 6)
    check("linhas do campo nunca diminuem com mais altura", (100..1200 step 10).zipWithNext().all { (x, y) -> Adaptive.inputLines(x) <= Adaptive.inputLines(y) })

    // Fabricantes: instrução específica só para o aparelho identificado
    check("Xiaomi recebe instrução Xiaomi", VendorTips.forDevice("Xiaomi").vendor == "Xiaomi")
    check("POCO (marca) recebe instrução Xiaomi", VendorTips.forDevice("Xiaomi", "POCO").vendor == "Xiaomi")
    check("Samsung recebe instrução Samsung", VendorTips.forDevice("samsung").let { it.vendor == "Samsung" && !it.text.contains("Xiaomi") })
    check("Motorola recebe orientação genérica", VendorTips.forDevice("motorola").let { it.vendor == null && it.text == VendorTips.GENERIC })
    check("Google Pixel recebe orientação genérica", VendorTips.forDevice("Google").vendor == null)
    check("fabricante desconhecido/nulo → genérica", VendorTips.forDevice(null).vendor == null)
    for (v in listOf("samsung", "motorola", "Google", "OnePlus", "vivo", "HUAWEI", "Nothing", "Sony"))
        if (VendorTips.forDevice(v).text.contains("Xiaomi")) check("$v não vê Xiaomi", false)
    check("nenhum outro fabricante vê instruções da Xiaomi", true)
    check("genérica não cita fabricante", listOf("Xiaomi", "Samsung", "Huawei", "MIUI").none { VendorTips.GENERIC.contains(it) })

    // Branch Git real (lido do .git/HEAD), inclusive em subpastas e worktrees
    val tmp = kotlin.io.path.createTempDirectory("kogtest").toFile()
    java.io.File(tmp, "repo/.git").mkdirs(); java.io.File(tmp, "repo/.git/HEAD").writeText("ref: refs/heads/_dev\n")
    java.io.File(tmp, "repo/sub/dir").mkdirs()
    check("branch da pasta", GitInfo.branch(java.io.File(tmp, "repo").path) == "_dev")
    check("branch a partir de subpasta", GitInfo.branch(java.io.File(tmp, "repo/sub/dir").path) == "_dev")
    java.io.File(tmp, "wt").mkdirs(); java.io.File(tmp, "wt/.git").writeText("gitdir: ${tmp.path}/gd\n")
    java.io.File(tmp, "gd").mkdirs(); java.io.File(tmp, "gd/HEAD").writeText("0123456789abcdef\n")
    check("worktree com HEAD destacado", GitInfo.branch(java.io.File(tmp, "wt").path) == "(0123456)")
    check("sem Git → nada (não inventa)", GitInfo.branch(java.io.File(tmp, "nada").path) == null)
    tmp.deleteRecursively()

    // Estado da interface preservado na recriação (inclui anexos ainda não enviados)
    val files = listOf(Attachment("content://x/1", "main.rs", "text/x-rust", 2048), Attachment("content://y/foto%201", "foto 1.png", "image/png", -1))
    val st = UiState(1, "claude-1", "tarefa\ncom linhas", "resposta em composição", false, "busca", files, files.take(1))
    check("estado sobrevive a encode/decode (com anexos)", UiState.decode(st.encode()) == st)
    check("estado vazio/corrompido/antigo → padrão", UiState.decode(null) == UiState() && UiState.decode("x") == UiState() && UiState.decode("0\u0000k\u0000a\u0000b\u00001\u00001\u0000s") == UiState())

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
