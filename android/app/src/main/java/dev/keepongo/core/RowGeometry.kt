// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/** Geometria pura da linha do compositor (testável na JVM). Unidades: px. */
object RowGeometry {
    data class Slots(val leadingLeft: Int, val fieldLeft: Int, val fieldWidth: Int, val trailingLeft: Int, val total: Int)

    /** Botões de tamanho fixo nas pontas; o campo ocupa só o espaço restante (nunca negativo). */
    fun compute(width: Int, leading: Int, trailing: Int, gap: Int): Slots {
        val w = maxOf(0, width)
        val field = maxOf(0, w - leading - trailing - 2 * gap)
        val fieldLeft = leading + gap
        return Slots(0, fieldLeft, field, fieldLeft + field + gap, w)
    }

    /**
     * Posição vertical (0.7.6), dentro da área útil de altura [inner]:
     * - uma linha (campo mais baixo que os botões): o campo é CENTRALIZADO na faixa dos botões, então texto e
     *   placeholder ficam alinhados ao centro do clipe e do envio;
     * - várias linhas: o campo cresce para cima e os botões continuam ancorados à base (junto da última linha).
     * Retorna (topo dos botões, topo do campo).
     */
    fun vertical(inner: Int, button: Int, field: Int): Pair<Int, Int> {
        val btnTop = inner - button
        val fieldTop = if (field <= button) btnTop + (button - field) / 2 else inner - field
        return btnTop to fieldTop
    }

    /** Espelhamento horizontal para idiomas da direita para a esquerda (árabe, urdu). */
    fun mirror(left: Int, width: Int, total: Int) = total - left - width

    /** Verificação usada nos testes e na auditoria: sem sobreposição e dentro dos limites. */
    fun valid(s: Slots, leading: Int, trailing: Int): Boolean =
        s.leadingLeft >= 0 && s.leadingLeft + leading <= s.fieldLeft &&
            s.fieldLeft + s.fieldWidth <= s.trailingLeft &&
            (s.total < leading + trailing || s.trailingLeft + trailing <= s.total)
}
