package dev.keepongo.core

import android.content.Context
import org.json.JSONObject

/** Um modelo como o próprio CLI o descreve. `id` é exatamente o valor aceito pelo agente. */
data class ModelInfo(
    val id: String, val name: String, val description: String?,
    val efforts: List<String>, val defaultEffort: String?, val isDefault: Boolean, val legacy: Boolean,
)

/**
 * Catálogo dinâmico de modelos e esforços, consultado no CLI de cada agente (via núcleo Rust)
 * e guardado em cache por 6 h. Nada aqui é lista fixa.
 */
object Catalog {
    private const val TTL_MS = 6 * 3600_000L
    private fun prefs(c: Context) = c.getSharedPreferences("catalog", Context.MODE_PRIVATE)

    data class Entry(val effortSupported: Boolean, val models: List<ModelInfo>, val fetchedMs: Long)

    fun cached(c: Context, agent: String): Entry? = runCatching {
        val o = JSONObject(prefs(c).getString("v2_$agent", null) ?: return null)
        val arr = o.getJSONArray("models")
        Entry(o.optBoolean("effortSupported"), (0 until arr.length()).map { i ->
            val m = arr.getJSONObject(i)
            val ef = m.optJSONArray("efforts")
            ModelInfo(m.optString("id"), m.optString("name").takeIf { it.isNotEmpty() && it != "null" } ?: m.optString("id"),
                m.optString("description").takeIf { it.isNotEmpty() && it != "null" },
                if (ef == null) emptyList() else (0 until ef.length()).map { ef.getString(it) },
                m.optString("defaultEffort").takeIf { it.isNotEmpty() && it != "null" },
                m.optBoolean("isDefault"), m.optBoolean("legacy"))
        }, o.optLong("fetchedMs"))
    }.getOrNull()

    fun stale(c: Context, agent: String) = cached(c, agent)?.let { System.currentTimeMillis() - it.fetchedMs > TTL_MS } ?: true

    /** Consulta o CLI (bloqueante, até ~60 s). Devolve erro legível ou null. */
    fun refresh(c: Context, agent: String): String? {
        val r = NativeCore.models(agent, Runtime.projectsDir().path)
        if (r.startsWith("error:")) return r.removePrefix("error:")
        val o = runCatching { JSONObject(r) }.getOrElse { return "resposta inválida" }
        o.put("fetchedMs", System.currentTimeMillis())
        prefs(c).edit().putString("v2_$agent", o.toString()).apply()
        return null
    }

    fun find(c: Context, agent: String, id: String?): ModelInfo? {
        val e = cached(c, agent) ?: return null
        return if (id == null) e.models.firstOrNull { it.isDefault } else e.models.firstOrNull { it.id == id }
    }

    /** Nome legível de um id (ou o próprio id, se o catálogo ainda não o conhece). */
    fun displayName(c: Context, agent: String, id: String?): String? = id?.let { find(c, agent, it)?.name ?: it }

    /** Níveis aceitos pelo modelo escolhido (vazio = o agente/modelo não suporta). */
    fun effortsFor(c: Context, agent: String, modelId: String?): List<String> {
        val e = cached(c, agent) ?: return emptyList()
        if (!e.effortSupported) return emptyList()
        return find(c, agent, modelId)?.efforts ?: emptyList()
    }

    /** Rótulo em português preservando o valor exato do agente. */
    fun effortLabel(v: String) = when (v) {
        "none" -> "Sem raciocínio"; "minimal" -> "Mínimo"; "low" -> "Baixo"; "medium" -> "Médio"; "high" -> "Alto"
        "xhigh" -> "Muito alto"; "max" -> "Máximo"; "ultra" -> "Ultra"; "persistent" -> "Persistente"
        else -> v.replaceFirstChar { it.uppercase() }
    }
}
