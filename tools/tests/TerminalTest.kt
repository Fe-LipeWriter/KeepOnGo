// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Terminal integrado (KOG-014): emulador, histórico sem senhas, geometria e integração com o PTY.
// O PTY real (entrada interativa, eco desligado, resize, Ctrl+C) é testado em Rust: core/src/pty.rs.
// uso: kotlinc tools/tests/TerminalTest.kt android/app/src/main/java/dev/keepongo/core/TermBuffer.kt -include-runtime -d /tmp/term.jar && java -jar /tmp/term.jar
import dev.keepongo.core.*
import java.io.File

var fails = 0
fun check(n: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + n); if (!ok) fails++ }

fun main() {
    // ── emulador ──
    val t = TermBuffer(10, 3, maxScrollback = 50)
    t.feed("ola\r\nmundo")
    check("texto e quebra de linha", t.text() == "ola\nmundo")
    t.feed("\r\nl3\r\nl4")
    check("rolagem envia linhas ao histórico", t.scrollbackSize() == 1 && t.text() == "ola\nmundo\nl3\nl4")
    val w = TermBuffer(5, 3); w.feed("abcdefg")
    check("quebra automática na última coluna (adiada)", w.text() == "abcde\nfg")
    val b = TermBuffer(20, 3); b.feed("abc\b\bX")
    check("backspace move o cursor", b.line(0) == "aXc")
    val k = TermBuffer(20, 3); k.feed("hello world\r\u001b[6C\u001b[K")
    check("CSI C + K apaga até o fim da linha", k.line(0) == "hello")
    val j = TermBuffer(20, 3); j.feed("a\r\nb\r\nc\u001b[2J\u001b[H")
    check("CSI 2J limpa a tela", j.text().isBlank())
    val h = TermBuffer(20, 4); h.feed("\u001b[3;5Hx")
    check("CSI H posiciona cursor (linha 3, coluna 5)", h.line(2) == "    x" && h.row == 2 && h.col == 5)
    val c = TermBuffer(20, 3); c.feed("\u001b[31mred\u001b[0m \u001b]0;titulo\u0007ok")
    check("cores e OSC (título) ignorados", c.line(0) == "red ok")
    val p = TermBuffer(20, 3); p.feed("abcdef\r\u001b[2C\u001b[2P")
    check("CSI P apaga caracteres", p.line(0) == "abef")
    val ins = TermBuffer(20, 3); ins.feed("abc\r\u001b[1C\u001b[2@")
    check("CSI @ insere espaços", ins.line(0) == "a  bc")
    // tela alternativa (vim, less, top): não suja o histórico e restaura a tela principal
    val alt = TermBuffer(20, 3); alt.feed("prompt$ vim\r\n")
    alt.feed("\u001b[?1049h\u001b[Htela cheia\r\n1\r\n2\r\n3")
    check("tela alternativa ativa e isolada", alt.altScreen && !alt.text().contains("prompt"))
    alt.feed("\u001b[?1049l")
    check("ao sair, volta a tela principal sem lixo no histórico", !alt.altScreen && alt.text().startsWith("prompt$ vim") && !alt.text().contains("tela cheia"))
    // redimensionar preserva conteúdo
    val r = TermBuffer(20, 4); r.feed("1\r\n2\r\n3\r\n4")
    r.resize(30, 2)
    check("resize: linhas que não cabem sobem ao histórico", r.cols == 30 && r.rows == 2 && r.text() == "1\n2\n3\n4")
    val lim = TermBuffer(10, 2, maxScrollback = 5); repeat(30) { lim.feed("x$it\r\n") }
    check("histórico de rolagem limitado", lim.scrollbackSize() == 5)
    val utf = TermBuffer(20, 2); utf.feed("ação 日本 ✓")
    check("UTF-8 (acentos, CJK)", utf.line(0) == "ação 日本 ✓")
    val clr = TermBuffer(20, 2); clr.feed("a\r\nb\r\nc"); clr.clear()
    check("limpar zera tela e histórico", clr.text().isBlank() && clr.scrollbackSize() == 0)
    val v0 = clr.version; clr.feed("z")
    check("versão muda a cada alteração (redesenho sob demanda)", clr.version > v0)

    // ── histórico sem senhas ──
    val hist = CommandHistory(max = 3)
    check("comando normal entra no histórico", hist.record("ls -la", CommandHistory.MODE_ECHO))
    check("entrada com eco desligado (senha) NÃO entra", !hist.record("hunter2", CommandHistory.MODE_SECRET) && "hunter2" !in hist.all())
    check("linha vazia e repetição consecutiva ignoradas", !hist.record("  ", 1) && !hist.record("ls -la", 1))
    hist.record("a", 1); hist.record("b", 1); hist.record("c", 1)
    check("histórico limitado e navegável do mais recente", hist.size == 3 && hist.back(0) == "c" && hist.back(2) == "a" && hist.back(3) == null)

    // ── geometria ──
    check("colunas pela largura do caractere", TermGeometry.cols(800, 8f) == 100 && TermGeometry.cols(50, 8f) == 20)
    check("linhas pela altura da linha", TermGeometry.rows(600, 20) == 30 && TermGeometry.rows(10, 20) == 4)
    val big = (1..5000).joinToString("\n") { "L$it" }
    check("exibição limitada às últimas linhas", TermGeometry.tail(big, 100).lines().size == 100 && TermGeometry.tail(big, 100).endsWith("L5000"))
    check("texto curto não é cortado", TermGeometry.tail("a\nb", 10) == "a\nb")

    // ── integração (auditoria do código) ──
    val root = File("android/app/src/main/java/dev/keepongo")
    val shell = File(root, "core/Shell.kt").readText()
    val screen = File(root, "ui/TerminalScreen.kt").readText()
    val sessions = File(root, "core/Sessions.kt").readText()
    val pty = File("core/src/pty.rs").readText()
    check("shell real em PTY do núcleo (bash -l)", shell.contains("NativeCore.ptyStart") && shell.contains("\"-l\""))
    check("histórico consulta o modo do PTY antes de registrar", shell.contains("history.record(line, m)") && shell.contains("NativeCore.ptyMode"))
    check("histórico só em memória (nada gravado em disco)", !shell.contains("writeText") && !shell.contains("FileOutputStream") && !shell.contains("SharedPreferences"))
    check("Ctrl+C envia ETX ao PTY", shell.contains("CTRL_C = \"\\u0003\"") && screen.contains("Shell.Keys.CTRL_C"))
    check("campo vira senha sem sugestões quando o eco desliga", screen.contains("TYPE_TEXT_VARIATION_PASSWORD") && screen.contains("TYPE_TEXT_FLAG_NO_SUGGESTIONS"))
    check("teclado sem aprendizado personalizado", screen.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"))
    check("saída selecionável e cópia de tudo", screen.contains("setTextIsSelectable(true)") && screen.contains("setPrimaryClip"))
    check("seleção não é destruída por redesenho", screen.contains("out.hasSelection()"))
    check("grade acompanha a área (resize do PTY)", screen.contains("Shell.resize(") && shell.contains("NativeCore.ptyResize"))
    check("eventos do PTY roteados ao terminal sem afetar logins", sessions.contains("Shell.owns(sid)") && sessions.contains("Logins.onEvent(o)"))
    check("núcleo detecta eco desligado e redimensiona", pty.contains("fn input_mode") && pty.contains("TIOCSWINSZ") && pty.contains("fn real_pty_interactive_secret_resize_and_interrupt"))
    check("sem emojis como ícones no terminal", !Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]").containsMatchIn(screen))
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails != 0) kotlin.system.exitProcess(1)
}
