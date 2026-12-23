// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import org.json.JSONObject

/** Um modelo como o próprio CLI o descreve. `id` é exatamente o valor aceito pelo agente. */
data class ModelInfo(
    val id: String, val name: String, val description: String?,
    val efforts: List<String>, val defaultEffort: String?, val isDefault: Boolean, val legacy: Boolean,
    /** configurable = níveis separados; embedded = esforço faz parte do id; none = sem ajuste. */
    val effortMode: String = "none",
    val embeddedEffort: String? = null,
)

/** Metadados efetivos de esforço de um modelo (novos ou de cache antigo). */
data class EffortInfo(val levels: List<String>, val embedded: String?, val mode: String)

/**
 * Catálogo dinâmico de modelos e esforços, consultado no CLI de cada agente (via núcleo Rust)
 * e guardado em cache por 6 h. Nada aqui é lista fixa.
 */
object Catalog {
    private const val TTL_MS = 6 * 3600_000L
    private fun prefs(c: Context) = c.getSharedPreferences("catalog", Context.MODE_PRIVATE)

    data class Entry(val effortSupported: Boolean, val models: List<ModelInfo>, val fetchedMs: Long)

    fun cached(c: Context, agent: String): Entry? = runCatching {
        val p = prefs(c)
        val raw = p.getString("v3_$agent", null) ?: p.getString("v2_$agent", null) ?: return null
        val o = JSONObject(raw)
        val arr = o.getJSONArray("models")
        Entry(o.optBoolean("effortSupported"), (0 until arr.length()).map { i ->
            val m = arr.getJSONObject(i)
            val id = m.optString("id")
            val ef = m.optJSONArray("efforts")
            val efforts = if (ef == null) emptyList() else (0 until ef.length()).map { ef.getString(it) }
            val (mode, embedded) = EffortRules.describe(agent, id, efforts,
                m.optString("effortMode").takeIf { it.isNotEmpty() && it != "null" },
                m.optString("embeddedEffort").takeIf { it.isNotEmpty() && it != "null" })
            ModelInfo(id, m.optString("name").takeIf { it.isNotEmpty() && it != "null" } ?: id,
                m.optString("description").takeIf { it.isNotEmpty() && it != "null" },
                efforts, m.optString("defaultEffort").takeIf { it.isNotEmpty() && it != "null" },
                m.optBoolean("isDefault"), m.optBoolean("legacy"), mode, embedded)
        }, o.optLong("fetchedMs"))
    }.getOrNull()

    fun stale(c: Context, agent: String): Boolean =
        !prefs(c).contains("v3_$agent") || cached(c, agent)?.let { System.currentTimeMillis() - it.fetchedMs > TTL_MS } ?: true

    /** Consulta o CLI (bloqueante, até ~60 s). Devolve erro legível ou null. */
    fun refresh(c: Context, agent: String): String? {
        val r = NativeCore.models(agent, Runtime.projectsDir().path)
        if (r.startsWith("error:")) return r.removePrefix("error:")
        val o = runCatching { JSONObject(r) }.getOrElse { return "resposta inválida" }
        o.put("fetchedMs", System.currentTimeMillis())
        prefs(c).edit().putString("v3_$agent", o.toString()).apply()
        return null
    }

    fun find(c: Context, agent: String, id: String?): ModelInfo? {
        val e = cached(c, agent) ?: return null
        return if (id == null) e.models.firstOrNull { it.isDefault } else e.models.firstOrNull { it.id == id }
    }

    /** Nome legível de um id (ou o próprio id, se o catálogo ainda não o conhece). */
    fun displayName(c: Context, agent: String, id: String?): String? = id?.let { find(c, agent, it)?.name ?: it }

    fun effortInfo(c: Context, agent: String, modelId: String?): EffortInfo {
        val e = cached(c, agent)
        val m = find(c, agent, modelId)
        val inferred = if (agent == "antigravity") EffortRules.embeddedInId(m?.id ?: modelId) else null
        val embedded = m?.embeddedEffort ?: inferred
        val levels = EffortRules.levelsFor(e?.effortSupported ?: false, m?.efforts ?: emptyList(), embedded)
        val mode = m?.effortMode?.takeIf { it != "none" || embedded == null } ?: when {
            embedded != null -> "embedded"
            levels.isNotEmpty() -> "configurable"
            else -> "none"
        }
        return EffortInfo(levels, embedded, if (embedded != null) "embedded" else mode)
    }

    /** Níveis aceitos pelo modelo escolhido (vazio = sem ajuste separado ou esforço embutido). */
    fun effortsFor(c: Context, agent: String, modelId: String?): List<String> = effortInfo(c, agent, modelId).levels

    fun embeddedEffortFor(c: Context, agent: String, modelId: String?): String? = effortInfo(c, agent, modelId).embedded

    /** Rótulo no idioma da interface preservando o valor exato do agente. */
    fun effortLabel(v: String) = when (v) {
        "none" -> tr("Sem raciocínio"); "minimal" -> tr("Mínimo"); "low" -> tr("Baixo"); "medium" -> tr("Médio"); "high" -> tr("Alto")
        "xhigh" -> tr("Muito alto"); "max" -> tr("Máximo"); "ultra" -> tr("Ultra"); "persistent" -> tr("Persistente")
        else -> v.replaceFirstChar { it.uppercase() }
    }
}
