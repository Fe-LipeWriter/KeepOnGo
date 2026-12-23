// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import org.json.JSONObject
import kotlin.math.roundToInt

/** Uma janela de cota normalizada. `usedPercent` é SEMPRE o percentual CONSUMIDO (0.0 = intacta, 100.0 = esgotada). */
data class QuotaWindow(
    val id: String,
    val label: String,
    val usedPercent: Double,
    val resetsAtMs: Long? = null,
    val status: String? = null,
)

/** Grupo independente de cotas (ex.: "Gemini Models" vs "Claude and GPT models" no Antigravity). */
data class QuotaGroup(
    val name: String?,
    val windows: List<QuotaWindow>,
)

/** Instantâneo de cota normalizado para um agente. */
data class QuotaSnapshot(
    val agent: String,
    val available: Boolean,
    val plan: String?,
    val source: String,
    val fetchedMs: Long,
    val error: String?,
    val groups: List<QuotaGroup>,
) {
    /**
     * Percentual consumido da janela de 5 horas (ou primeira janela equivalente do primeiro grupo),
     * sem criar média artificial entre grupos independentes.
     */
    fun ringPercent(): Double? {
        if (!available || groups.isEmpty()) return null
        val firstGroup = groups.firstOrNull { it.windows.isNotEmpty() } ?: return null
        val w = firstGroup.windows.firstOrNull { it.id == "5h" } ?: firstGroup.windows.first()
        return w.usedPercent.coerceIn(0.0, 100.0)
    }

    fun isStale(nowMs: Long, ttlMs: Long = 5 * 60_000L): Boolean =
        fetchedMs <= 0L || (nowMs - fetchedMs) > ttlMs
}

/** Lógica pura de parsing e formatação de cotas (testável na JVM sem Android). */
object QuotaLogic {
    fun clampPercent(v: Double): Double =
        if (v.isNaN() || v.isInfinite()) 0.0 else (v.coerceIn(0.0, 100.0) * 10.0).roundToInt() / 10.0

    fun remainingToUsedPercent(remainingFraction: Double): Double =
        clampPercent((1.0 - remainingFraction) * 100.0)

    fun fromNormalizedJson(raw: String): QuotaSnapshot? = runCatching {
        val o = JSONObject(raw)
        val agent = o.optString("agent").takeIf { it.isNotEmpty() } ?: return null
        val available = o.optBoolean("available", false)
        val plan = o.optString("plan").takeIf { it.isNotEmpty() && it != "null" }
        val source = o.optString("source", "")
        val fetchedMs = o.optLong("fetchedMs", 0L)
        val error = o.optString("error").takeIf { it.isNotEmpty() && it != "null" }
        val arr = o.optJSONArray("groups")
        val groups = ArrayList<QuotaGroup>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val g = arr.getJSONObject(i)
                val gName = g.optString("name").takeIf { it.isNotEmpty() && it != "null" }
                val wArr = g.optJSONArray("windows") ?: continue
                val windows = ArrayList<QuotaWindow>()
                for (j in 0 until wArr.length()) {
                    val w = wArr.getJSONObject(j)
                    val id = w.optString("id").takeIf { it.isNotEmpty() } ?: continue
                    val label = w.optString("label").takeIf { it.isNotEmpty() } ?: windowLabel(id)
                    val used = w.optDouble("usedPercent", Double.NaN)
                    if (used.isNaN()) continue
                    val resets = if (w.has("resetsAtMs") && !w.isNull("resetsAtMs")) w.optLong("resetsAtMs") else null
                    val status = w.optString("status").takeIf { it.isNotEmpty() && it != "null" }
                    windows += QuotaWindow(id, label, clampPercent(used), resets, status)
                }
                if (windows.isNotEmpty()) groups += QuotaGroup(gName, windows)
            }
        }
        QuotaSnapshot(agent, available && groups.isNotEmpty(), plan, source, fetchedMs, error, groups)
    }.getOrNull()

    /** Analisa a resposta de `GET https://opencode.ai/inference/go/v1/usage`. */
    fun fromOpenCodeGoJson(raw: String, nowMs: Long): QuotaSnapshot? = runCatching {
        val root = JSONObject(raw)
        val u = root.optJSONObject("usage") ?: return null
        val defs = listOf(
            Triple("rolling", "5h", windowLabel("5h")),
            Triple("weekly", "weekly", windowLabel("weekly")),
            Triple("monthly", "monthly", windowLabel("monthly")),
        )
        val windows = ArrayList<QuotaWindow>()
        for ((key, id, label) in defs) {
            val w = u.optJSONObject(key) ?: continue
            if (!w.has("percent")) continue
            val pct = w.optDouble("percent", Double.NaN)
            if (pct.isNaN()) continue
            val resets = w.optString("resetsAt").takeIf { it.isNotEmpty() && it != "null" }?.let { parseIsoUtcMs(it) }
            val status = w.optString("status").takeIf { it.isNotEmpty() && it != "null" }
            windows += QuotaWindow(id, label, clampPercent(pct), resets, status)
        }
        if (windows.isEmpty()) return null
        QuotaSnapshot(
            agent = "opencode",
            available = true,
            plan = "OpenCode Go",
            source = "opencode.ai/inference/go/v1/usage",
            fetchedMs = nowMs,
            error = null,
            groups = listOf(QuotaGroup(null, windows)),
        )
    }.getOrNull()

    /** Rótulo-fonte (pt-BR) de uma janela conhecida; guardado nos dados e traduzido só na exibição. */
    fun windowLabel(id: String): String = when (id) {
        "5h", "five_hour", "rolling" -> mark("5 horas")
        "weekly", "seven_day" -> mark("Semanal")
        "monthly" -> mark("Mensal")
        else -> id
    }

    /** Mensagem de erro exibida: textos do próprio app traduzidos; o restante (detalhe técnico, HTTP) intacto. */
    fun displayError(e: String): String {
        val keys = listOf("Disponível apenas para assinatura OpenCode Go", "Resposta inesperada do OpenCode Go",
            "Cota indisponível para esta chave", "Cota indisponível")
        val k = keys.firstOrNull { e.startsWith(it) } ?: return e
        return tr(k) + e.removePrefix(k)
    }

    /** Rótulo exibido: janelas conhecidas no idioma da interface; nomes vindos do provedor ficam como estão. */
    fun displayLabel(w: QuotaWindow): String = windowLabel(w.id).let { if (it != w.id) tr(it) else w.label }

    /** Converte timestamp ISO-8601 UTC (`YYYY-MM-DDTHH:MM:SSZ` ou com fração) em ms desde epoch. */
    fun parseIsoUtcMs(iso: String): Long? {
        val s = iso.trim()
        val tIdx = s.indexOf('T')
        if (tIdx < 0 || !s.endsWith('Z')) return null
        val date = s.substring(0, tIdx).split('-')
        val timePart = s.substring(tIdx + 1, s.length - 1).substringBefore('.').split(':')
        if (date.size != 3 || timePart.size != 3) return null
        val y = date[0].toLongOrNull() ?: return null
        val m = date[1].toLongOrNull() ?: return null
        val d = date[2].toLongOrNull() ?: return null
        val hh = timePart[0].toLongOrNull() ?: return null
        val mm = timePart[1].toLongOrNull() ?: return null
        val ss = timePart[2].toLongOrNull() ?: return null
        if (m !in 1..12 || d !in 1..31 || hh !in 0..23 || mm !in 0..59 || ss !in 0..59) return null
        val yAdj = y - if (m <= 2) 1L else 0L
        val era = Math.floorDiv(yAdj, 400L)
        val yoe = Math.floorMod(yAdj, 400L)
        val doy = (153L * (m + if (m > 2) -3L else 9L) + 2L) / 5L + d - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        val days = era * 146097L + doe - 719468L
        val secs = days * 86400L + hh * 3600L + mm * 60L + ss
        return if (secs < 0L) null else secs * 1000L
    }

    fun formatAge(fetchedMs: Long, nowMs: Long): String {
        if (fetchedMs <= 0L) return tr("sem leitura")
        val s = ((nowMs - fetchedMs).coerceAtLeast(0L)) / 1000L
        return when {
            s < 45 -> tr("agora")
            s < 3600 -> tr("há {0} min", I18n.num(s / 60))
            s < 86400 -> tr("há {0} h", I18n.num(s / 3600))
            else -> tr("há {0} d", I18n.num(s / 86400))
        }
    }

    fun formatReset(resetsAtMs: Long?, nowMs: Long): String? {
        if (resetsAtMs == null || resetsAtMs <= 0L) return null
        val diff = resetsAtMs - nowMs
        if (diff <= 0L) return tr("renova agora")
        val mins = diff / 60_000L
        val hours = mins / 60L
        val days = hours / 24L
        return when {
            days > 0 -> tr("renova em {0} d {1} h", I18n.num(days), I18n.num(hours % 24))
            hours > 0 -> tr("renova em {0} h {1} min", I18n.num(hours), I18n.num(mins % 60))
            else -> tr("renova em {0} min", I18n.num(mins.coerceAtLeast(1)))
        }
    }
}
