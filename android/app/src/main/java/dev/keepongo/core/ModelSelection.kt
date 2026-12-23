// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/** Decisões puras para não reutilizar esforço obsoleto/incompatível ao trocar de modelo. */
object EffortRules {
    private val LEVELS = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")

    /** Nível embutido no próprio identificador (ex.: gemini-4-neon-high → high). */
    fun embeddedInId(id: String?): String? {
        val s = id?.trim().orEmpty()
        if (s.isEmpty()) return null
        val sep = s.indexOfLast { it == '-' || it == '_' || it == '/' || it == ':' || it == '@' || it == ' ' }
        if (sep < 0 || sep == s.lastIndex) return null
        val tail = s.substring(sep + 1).lowercase()
        return tail.takeIf { it in LEVELS }
    }

    /**
     * Normaliza metadados novos (effortMode/embeddedEffort) e caches antigos (v2).
     * Retorna (modo, esforço embutido).
     */
    fun describe(agent: String, id: String, efforts: List<String>, declaredMode: String?, declaredEmbedded: String?): Pair<String, String?> {
        val inferred = if (agent == "antigravity") embeddedInId(id) else null
        val embedded = declaredEmbedded?.takeIf { it.isNotBlank() } ?: inferred
        val mode = declaredMode?.takeIf { it.isNotBlank() } ?: when {
            embedded != null -> "embedded"
            efforts.isNotEmpty() -> "configurable"
            else -> "none"
        }
        return mode to embedded
    }

    /** Níveis realmente configuráveis: modelo com esforço embutido não aceita nível separado. */
    fun levelsFor(effortSupported: Boolean, efforts: List<String>, embedded: String?): List<String> =
        if (embedded != null || !effortSupported) emptyList() else efforts

    sealed class Switch {
        /** Aplica direto o par modelo/esforço (já compatível). */
        data class Apply(val model: String?, val effort: String?) : Switch()
        /** Precisa o usuário escolher um nível antes de trocar (incompatível ou sem escolha anterior). */
        data class AskEffort(val model: String?, val incompatible: String?) : Switch()
        /** O modelo novo não aceita ajuste separado; confirma antes de descartar o esforço atual. */
        data class ConfirmRemove(val model: String?, val embedded: String?, val oldEffort: String) : Switch()
    }

    fun decideSwitch(newModel: String?, levels: List<String>, embedded: String?, currentEffort: String?): Switch {
        if (embedded != null) {
            return if (currentEffort == null) Switch.Apply(newModel, null)
            else Switch.ConfirmRemove(newModel, embedded, currentEffort)
        }
        if (levels.isEmpty()) {
            return if (currentEffort == null) Switch.Apply(newModel, null)
            else Switch.ConfirmRemove(newModel, null, currentEffort)
        }
        return when {
            currentEffort == null -> Switch.AskEffort(newModel, null)
            currentEffort in levels -> Switch.Apply(newModel, currentEffort)
            else -> Switch.AskEffort(newModel, currentEffort)
        }
    }

    /**
     * Persistência de override por conversa: distingue "sem override" de "usuário escolheu padrão"
     * (null explícito), para não voltar ao esforço antigo depois de trocar de modelo.
     */
    data class Resolved(val value: String?, val overridden: Boolean)

    fun overrideValue(value: String?): String = value ?: ""

    fun resolveOverride(hasOverride: Boolean, stored: String?, fallback: String?): Resolved =
        if (hasOverride) Resolved(stored?.takeIf { it.isNotEmpty() }, true)
        else Resolved(fallback, false)
}
