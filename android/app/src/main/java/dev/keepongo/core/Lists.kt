// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/** Regras puras da lista de conversas (testáveis na JVM). */
object Lists {
    /** O convite/“nada encontrado” só entra na lista quando ela está vazia; em telas largas o convite fica no painel central. */
    fun showEmpty(none: Boolean, wide: Boolean, searchEmpty: Boolean) = none && !(wide && searchEmpty)

    /**
     * Posição vertical do primeiro cartão dentro da lista: soma das alturas dos cabeçalhos *presentes*.
     * Cabeçalhos ocultos devem medir 0 (são removidos do contêiner), então o 1º cartão fica no topo.
     */
    fun firstRowTop(paddingTop: Int, headerHeights: List<Int>) = paddingTop + headerHeights.sum()
}
