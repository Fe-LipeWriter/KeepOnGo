// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/**
 * Emulador de terminal (subconjunto VT100/xterm) do terminal integrado: grade redimensionável,
 * histórico de rolagem limitado, tela alternativa (programas de tela cheia), quebra de linha
 * adiada, movimentos de cursor, apagamentos e inserções. Ignora cores e estilos (SGR).
 * Sem dependência de Android: testado na JVM.
 */
class TermBuffer(cols: Int = 80, rows: Int = 24, private val maxScrollback: Int = 5000) {
    var cols = cols; private set
    var rows = rows; private set
    private var grid = newGrid(rows, cols)
    private var saved: Array<CharArray>? = null      // tela principal enquanto a alternativa está ativa
    private val scrollback = ArrayDeque<String>()
    var row = 0; private set
    var col = 0; private set
    private var wrapPending = false
    private var savedCursor = 0 to 0
    private var top = 0
    private var bottom = rows - 1
    private var state = 0 // 0 normal · 1 ESC · 2 CSI · 3 OSC · 4 OSC-ESC · 5 charset
    private val params = StringBuilder()
    val altScreen get() = saved != null
    /** Incrementado a cada mudança (a interface só redesenha se mudou). */
    var version = 0L; private set

    private fun newGrid(r: Int, c: Int) = Array(r) { CharArray(c) { ' ' } }

    @Synchronized fun feed(s: String) {
        for (ch in s) when (state) {
            0 -> when (ch) {
                '\u001b' -> state = 1
                '\r' -> { col = 0; wrapPending = false }
                '\n', '\u000b', '\u000c' -> { lineFeed(); wrapPending = false }
                '\b' -> { if (col > 0) col--; wrapPending = false }
                '\t' -> col = minOf(cols - 1, (col / 8 + 1) * 8)
                '\u0007', '\u0000', '\u000e', '\u000f' -> {}
                else -> if (ch >= ' ') put(ch)
            }
            1 -> state = when (ch) {
                '[' -> { params.setLength(0); 2 }
                ']' -> 3
                '(', ')', '*', '+' -> 5
                '7' -> { savedCursor = row to col; 0 }
                '8' -> { row = savedCursor.first.coerceIn(0, rows - 1); col = savedCursor.second.coerceIn(0, cols - 1); 0 }
                'M' -> { reverseIndex(); 0 }
                'D' -> { lineFeed(); 0 }
                'E' -> { col = 0; lineFeed(); 0 }
                'c' -> { reset(); 0 }
                else -> 0
            }
            2 -> if (ch in '@'..'~') { csi(ch); state = 0 } else params.append(ch)
            3 -> when (ch) { '\u0007' -> state = 0; '\u001b' -> state = 4 }
            4 -> state = 0
            5 -> state = 0
        }
        version++
    }

    private fun put(ch: Char) {
        if (wrapPending) { col = 0; lineFeed(); wrapPending = false }
        grid[row][col] = ch
        if (col == cols - 1) wrapPending = true else col++
    }

    private fun lineFeed() {
        if (row == bottom) scrollUp(1) else if (row < rows - 1) row++
    }

    private fun reverseIndex() { if (row == top) scrollDown(1) else if (row > 0) row-- }

    private fun scrollUp(n: Int) = repeat(n) {
        // Só a tela principal com região completa alimenta o histórico
        if (top == 0 && saved == null) {
            scrollback.addLast(String(grid[0]).trimEnd())
            while (scrollback.size > maxScrollback) scrollback.removeFirst()
        }
        for (i in top until bottom) grid[i] = grid[i + 1]
        grid[bottom] = CharArray(cols) { ' ' }
    }

    private fun scrollDown(n: Int) = repeat(n) {
        for (i in bottom downTo top + 1) grid[i] = grid[i - 1]
        grid[top] = CharArray(cols) { ' ' }
    }

    private fun csi(f: Char) {
        val raw = params.toString()
        val private = raw.startsWith("?")
        val p = raw.trimStart('?', '>', '=').split(';').map { it.toIntOrNull() }
        fun arg(i: Int, def: Int = 1) = (p.getOrNull(i) ?: def).let { if (it == 0 && def == 1) 1 else it }
        wrapPending = false
        when (f) {
            'A' -> row = maxOf(if (row >= top) top else 0, row - arg(0))
            'B', 'e' -> row = minOf(if (row <= bottom) bottom else rows - 1, row + arg(0))
            'C', 'a' -> col = minOf(cols - 1, col + arg(0))
            'D' -> col = maxOf(0, col - arg(0))
            'E' -> { row = minOf(rows - 1, row + arg(0)); col = 0 }
            'F' -> { row = maxOf(0, row - arg(0)); col = 0 }
            'G', '`' -> col = (arg(0) - 1).coerceIn(0, cols - 1)
            'd' -> row = (arg(0) - 1).coerceIn(0, rows - 1)
            'H', 'f' -> { row = (arg(0) - 1).coerceIn(0, rows - 1); col = (arg(1) - 1).coerceIn(0, cols - 1) }
            'J' -> when (p.firstOrNull() ?: 0) {
                0 -> { clearLine(row, col, cols); for (j in row + 1 until rows) grid[j].fill(' ') }
                1 -> { for (j in 0 until row) grid[j].fill(' '); clearLine(row, 0, col + 1) }
                3 -> scrollback.clear()
                else -> grid.forEach { it.fill(' ') }
            }
            'K' -> when (p.firstOrNull() ?: 0) {
                0 -> clearLine(row, col, cols)
                1 -> clearLine(row, 0, col + 1)
                else -> grid[row].fill(' ')
            }
            'X' -> clearLine(row, col, minOf(cols, col + arg(0)))
            'P' -> { val n = minOf(arg(0), cols - col); val r = grid[row]
                System.arraycopy(r, col + n, r, col, cols - col - n); r.fill(' ', cols - n, cols) }
            '@' -> { val n = minOf(arg(0), cols - col); val r = grid[row]
                System.arraycopy(r, col, r, col + n, cols - col - n); r.fill(' ', col, col + n) }
            'L' -> if (row in top..bottom) { val sv = top; top = row; scrollDown(arg(0)); top = sv }
            'M' -> if (row in top..bottom) { val sv = top; top = row; scrollUp0(arg(0)); top = sv }
            'S' -> scrollUp(arg(0))
            'T' -> scrollDown(arg(0))
            'r' -> { top = ((p.getOrNull(0) ?: 1) - 1).coerceIn(0, rows - 1)
                bottom = ((p.getOrNull(1) ?: rows) - 1).coerceIn(top, rows - 1); row = 0; col = 0 }
            's' -> savedCursor = row to col
            'u' -> { row = savedCursor.first.coerceIn(0, rows - 1); col = savedCursor.second.coerceIn(0, cols - 1) }
            'h', 'l' -> if (private && p.any { it == 1049 || it == 47 || it == 1047 }) setAlt(f == 'h')
            else -> {} // SGR (m), modos, relatórios: ignorados
        }
    }

    /** Remoção de linhas dentro da região sem alimentar o histórico. */
    private fun scrollUp0(n: Int) = repeat(n) {
        for (i in top until bottom) grid[i] = grid[i + 1]
        grid[bottom] = CharArray(cols) { ' ' }
    }

    private fun clearLine(r: Int, from: Int, to: Int) { for (i in from.coerceAtLeast(0) until to.coerceAtMost(cols)) grid[r][i] = ' ' }

    private fun setAlt(on: Boolean) {
        if (on && saved == null) { saved = grid; grid = newGrid(rows, cols); savedCursor = row to col; row = 0; col = 0 }
        else if (!on && saved != null) { grid = saved!!; saved = null; row = savedCursor.first; col = savedCursor.second }
        top = 0; bottom = rows - 1
    }

    private fun reset() { grid = newGrid(rows, cols); saved = null; row = 0; col = 0; top = 0; bottom = rows - 1 }

    @Synchronized fun clear() { scrollback.clear(); grid = newGrid(rows, cols); row = 0; col = 0; version++ }

    /** Redimensiona preservando o conteúdo: linhas que não cabem sobem para o histórico. */
    @Synchronized fun resize(newCols: Int, newRows: Int) {
        val c = newCols.coerceAtLeast(10); val r = newRows.coerceAtLeast(2)
        if (c == cols && r == rows) return
        val used = (0 until rows).lastOrNull { String(grid[it]).isNotBlank() || it == row } ?: 0
        val lines = (0..used).map { String(grid[it]).trimEnd() }
        val overflow = (lines.size - r).coerceAtLeast(0)
        if (saved == null) lines.take(overflow).forEach { scrollback.addLast(it) }
        while (scrollback.size > maxScrollback) scrollback.removeFirst()
        val g = newGrid(r, c)
        lines.drop(overflow).forEachIndexed { i, s -> s.take(c).forEachIndexed { j, ch -> g[i][j] = ch } }
        grid = g; saved = saved?.let { newGrid(r, c) }
        row = (row - overflow).coerceIn(0, r - 1); col = col.coerceIn(0, c - 1)
        cols = c; rows = r; top = 0; bottom = r - 1; wrapPending = false
        version++
    }

    /** Histórico + tela atual (sem linhas vazias no fim), para exibição, seleção e cópia. */
    @Synchronized fun text(): String {
        val screen = grid.map { String(it).trimEnd() }
        val last = maxOf(screen.indexOfLast { it.isNotEmpty() }, row)
        val visible = screen.subList(0, last + 1)
        return if (saved != null) visible.joinToString("\n")
        else (scrollback + visible).joinToString("\n")
    }

    @Synchronized fun scrollbackSize() = scrollback.size
    @Synchronized fun line(r: Int) = String(grid[r]).trimEnd()
}

/** Histórico de comandos do terminal: só em memória e nunca com entradas digitadas sem eco. */
class CommandHistory(private val max: Int = 200) {
    private val items = ArrayList<String>()
    val size get() = items.size
    fun all(): List<String> = items.toList()

    /** Registra a linha enviada; `mode` é o modo do PTY no envio (0 = secreto: eco desligado). */
    fun record(line: String, mode: Int): Boolean {
        if (mode == MODE_SECRET || line.isBlank()) return false
        if (items.lastOrNull() == line) return false
        items.add(line); while (items.size > max) items.removeAt(0)
        return true
    }

    /** Navegação ↑/↓: índice a partir do fim (0 = mais recente); null fora do intervalo. */
    fun back(stepsFromEnd: Int): String? = items.getOrNull(items.size - 1 - stepsFromEnd)

    companion object {
        const val MODE_SECRET = 0
        const val MODE_ECHO = 1
        const val MODE_RAW = 2
    }
}

/** Geometria pura do terminal (testada na JVM). */
object TermGeometry {
    fun cols(widthPx: Int, charWidthPx: Float) = (widthPx / charWidthPx).toInt().coerceIn(20, 400)
    fun rows(heightPx: Int, lineHeightPx: Int) = (heightPx / lineHeightPx).coerceIn(4, 300)
    /** Últimas `max` linhas (a cópia completa usa o texto inteiro). */
    fun tail(text: String, max: Int): String {
        var idx = text.length; var n = 0
        while (idx > 0) { idx = text.lastIndexOf('\n', idx - 1); if (idx < 0) return text; if (++n >= max) return text.substring(idx + 1) }
        return text
    }
}
