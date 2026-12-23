// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/**
 * Emulador VT100 mínimo (o suficiente para os menus dos logins: clack/Ink redesenham
 * com cursor-up + erase). Grade fixa; ignora cores. Barato: só existe durante um login.
 */
class Terminal(val cols: Int = 80, val rows: Int = 40) {
    private val grid = Array(rows) { CharArray(cols) { ' ' } }
    private var r = 0
    private var c = 0
    private var state = 0 // 0 normal, 1 ESC, 2 CSI, 3 OSC, 4 OSC-ESC
    private val params = StringBuilder()
    /** Texto bruto acumulado (sem escapes): usado para achar URLs e prompts. */
    val plain = StringBuilder()
    private val osc = StringBuilder()
    /** URLs vistas em hyperlinks OSC 8 (o Claude imprime assim). */
    val links = ArrayList<String>()

    @Synchronized fun feed(s: String) {
        for (ch in s) when (state) {
            0 -> when (ch) {
                '\u001b' -> state = 1
                '\r' -> c = 0
                '\n' -> { lineFeed(); plain.append('\n') }
                '\b' -> if (c > 0) c--
                '\t' -> c = minOf(cols - 1, (c / 8 + 1) * 8)
                '\u0007' -> {}
                else -> if (ch >= ' ') {
                    if (c >= cols) { c = 0; lineFeed() }
                    grid[r][c++] = ch; plain.append(ch)
                }
            }
            1 -> state = when (ch) { '[' -> { params.setLength(0); 2 }; ']' -> { osc.setLength(0); 3 }; else -> 0 }
            2 -> if (ch in '@'..'~') { csi(ch); state = 0 } else params.append(ch)
            3 -> when (ch) { '\u0007' -> { endOsc(); state = 0 }; '\u001b' -> state = 4; else -> osc.append(ch) }
            4 -> { endOsc(); state = 0 }
        }
        if (plain.length > 64_000) plain.delete(0, plain.length - 32_000)
    }

    private fun endOsc() {
        val o = osc.toString()
        if (o.startsWith("8;")) o.substringAfter(';').substringAfter(';').takeIf { it.startsWith("http") }?.let { if (it !in links) links.add(it) }
    }

    private fun lineFeed() {
        if (r < rows - 1) r++ else { for (i in 0 until rows - 1) grid[i] = grid[i + 1]; grid[rows - 1] = CharArray(cols) { ' ' } }
    }

    private fun csi(f: Char) {
        val p = params.toString().trimStart('?').split(';').map { it.toIntOrNull() }
        val n = (p.firstOrNull() ?: 1).coerceAtLeast(1)
        when (f) {
            'A' -> r = maxOf(0, r - n)
            'B' -> r = minOf(rows - 1, r + n)
            'C' -> c = minOf(cols - 1, c + n)
            'D' -> c = maxOf(0, c - n)
            'G' -> c = (n - 1).coerceIn(0, cols - 1)
            'H', 'f' -> { r = ((p.getOrNull(0) ?: 1) - 1).coerceIn(0, rows - 1); c = ((p.getOrNull(1) ?: 1) - 1).coerceIn(0, cols - 1) }
            'K' -> when (p.firstOrNull() ?: 0) {
                0 -> for (i in c until cols) grid[r][i] = ' '
                1 -> for (i in 0..minOf(c, cols - 1)) grid[r][i] = ' '
                else -> grid[r].fill(' ')
            }
            'J' -> when (p.firstOrNull() ?: 0) {
                0 -> { for (i in c until cols) grid[r][i] = ' '; for (j in r + 1 until rows) grid[j].fill(' ') }
                else -> { grid.forEach { it.fill(' ') }; if ((p.firstOrNull() ?: 0) == 2) { r = 0; c = 0 } }
            }
            else -> {} // cores (m), modos (h/l) etc.
        }
    }

    /** Tela atual sem linhas vazias nas pontas. */
    @Synchronized fun screen(): String {
        val lines = grid.map { String(it).trimEnd() }
        val first = lines.indexOfFirst { it.isNotEmpty() }.takeIf { it >= 0 } ?: return ""
        val last = lines.indexOfLast { it.isNotEmpty() }
        return lines.subList(first, last + 1).joinToString("\n")
    }
}
