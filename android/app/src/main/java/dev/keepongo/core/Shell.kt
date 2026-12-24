// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Sessão do terminal integrado: um `bash` de login num PTY real do núcleo Rust, no mesmo runtime
 * (prefixo, hooks, `pkg`) que os agentes usam. Continua viva ao sair da tela; termina com "Reiniciar"
 * ou quando o processo do app acaba. Nada do terminal é gravado em disco: o histórico de comandos fica
 * só em memória e linhas digitadas com eco desligado (senhas) nunca entram nele.
 */
object Shell {
    val buffer = TermBuffer(80, 24)
    val history = CommandHistory()
    @Volatile var ptyId: String? = null; private set
    @Volatile var exitCode: Int? = null; private set
    @Volatile var error: String? = null; private set
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) = listeners.addIfAbsent(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = listeners.forEach { it() }

    val running get() = ptyId != null && exitCode == null
    fun owns(id: String) = id.isNotEmpty() && id == ptyId
    /** Durante a partida, a primeira saída pode chegar antes do id: guardada e reaplicada. */
    @Volatile var starting = false; private set
    private val early = java.util.concurrent.ConcurrentLinkedQueue<JSONObject>()
    fun early(o: JSONObject) { if (starting) early.add(o) }

    /** Inicia (ou mantém) o shell. `cwd`: pasta inicial (projeto aberto ou HOME). */
    @Synchronized fun ensure(ctx: Context, cwd: String = Runtime.HOME) {
        if (running) return
        error = null; exitCode = null
        if (!Runtime.isReady()) { error = tr("O terminal fica disponível depois de instalar o primeiro agente."); changed(); return }
        val bash = "${Runtime.PREFIX}/bin/bash"
        val argv = if (java.io.File(bash).exists()) listOf(bash, "-l") else listOf("${Runtime.PREFIX}/bin/sh", "-l")
        val env = "KOG_TERMINAL=1\nPS1=\\w \\$ "
        early.clear(); starting = true
        val r = try { NativeCore.ptyStart(argv.joinToString("\u0000"), env, cwd) } catch (t: Throwable) { "error:$t" }
        // id atribuído ANTES de encerrar a partida: nenhum evento fica sem dono
        if (r.startsWith("error:")) { starting = false; error = r.removePrefix("error:"); ptyId = null }
        else {
            ptyId = r; starting = false
            NativeCore.ptyResize(r, buffer.rows, buffer.cols)
            while (true) { val o = early.poll() ?: break; if (owns(o.optString("session"))) onEvent(o) }
        }
        changed()
    }

    /** Eventos do núcleo ("pty"/"pty_exit"), em qualquer thread. */
    fun onEvent(o: JSONObject) {
        if (!owns(o.optString("session"))) return
        when (o.optString("kind")) {
            "pty" -> buffer.feed(o.optString("data"))
            "pty_exit" -> { exitCode = o.optInt("code", -1); buffer.feed("\r\n[" + tr("processo encerrado ({0})", exitCode ?: -1) + "]\r\n") }
        }
        changed()
    }

    fun mode(): Int = ptyId?.let { NativeCore.ptyMode(it) } ?: -1

    /** Envia uma linha digitada; registra no histórico só se o terminal não estiver em modo secreto. */
    fun submit(line: String) {
        val id = ptyId ?: return
        val m = mode()
        history.record(line, m)
        NativeCore.ptyWrite(id, line + "\r")
    }

    /** Teclas especiais e sequências (Ctrl+C = "\u0003", setas, Tab…), sem passar pelo histórico. */
    fun key(seq: String) { ptyId?.let { NativeCore.ptyWrite(it, seq) } }

    fun resize(cols: Int, rows: Int) {
        if (cols == buffer.cols && rows == buffer.rows) return
        buffer.resize(cols, rows)
        ptyId?.let { NativeCore.ptyResize(it, buffer.rows, buffer.cols) }
        changed()
    }

    fun restart(ctx: Context, cwd: String = Runtime.HOME) {
        ptyId?.let { NativeCore.ptyKill(it) }
        ptyId = null; exitCode = null
        buffer.clear()
        ensure(ctx, cwd)
    }

    fun clear() { buffer.clear(); key("\u000c") }

    object Keys {
        const val CTRL_C = "\u0003"
        const val CTRL_D = "\u0004"
        const val TAB = "\t"
        const val ESC = "\u001b"
        const val UP = "\u001b[A"
        const val DOWN = "\u001b[B"
        const val RIGHT = "\u001b[C"
        const val LEFT = "\u001b[D"
    }
}
