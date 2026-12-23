// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cache local e consulta sob demanda das cotas oficiais por agente (KOG-012).
 * - Claude: atualização passiva via `rate_limit_event` (custo zero).
 * - Antigravity / Codex: via `NativeCore.quota` (CLIs oficiais).
 * - OpenCode Go: via `GET https://opencode.ai/inference/go/v1/usage` com chave local (nunca exposta).
 */
object QuotaStore {
    const val TTL_MS = 5 * 60_000L
    private const val GO_USAGE_URL = "https://opencode.ai/inference/go/v1/usage"

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val inFlight = Collections.synchronizedSet(HashSet<String>())
    private var appCtx: Context? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun notifyListeners() { main.post { listeners.forEach { it() } } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("quotas", Context.MODE_PRIVATE)

    fun cached(ctx: Context, agent: String): QuotaSnapshot? {
        val raw = prefs(ctx).getString("v1_$agent", null) ?: return null
        return QuotaLogic.fromNormalizedJson(raw)
    }

    fun isLoading(agent: String): Boolean = agent in inFlight

    /** Recebe evento passivo `kind == "quota"` vindo do núcleo Rust (ex.: Claude `rate_limit_event`). */
    fun onQuotaEvent(eventObj: JSONObject) {
        val ctx = appCtx ?: return
        val data = eventObj.optJSONObject("data") ?: return
        val agent = eventObj.optString("agent").ifEmpty { data.optString("agent") }
        if (agent.isEmpty()) return
        val snap = QuotaLogic.fromNormalizedJson(data.toString()) ?: return
        if (snap.available) {
            prefs(ctx).edit().putString("v1_$agent", data.toString()).apply()
            notifyListeners()
        }
    }

    fun clear(ctx: Context, agent: String) {
        prefs(ctx).edit().remove("v1_$agent").apply()
        notifyListeners()
    }

    /** Consulta sob demanda (se cache venceu ou `force == true`). Nunca bloqueia a UI. */
    fun refresh(ctx: Context, agent: String, force: Boolean = false) {
        appCtx = ctx.applicationContext
        if (!Agents.ready(ctx, agent)) return
        val now = System.currentTimeMillis()
        val cur = cached(ctx, agent)
        if (!force && cur != null && !cur.isStale(now, TTL_MS)) return
        if (agent == "claude") return // passivo: não dispara turno artificial para medir cota
        if (!inFlight.add(agent)) return
        notifyListeners()

        Thread({
            try {
                val json = when (agent) {
                    "opencode" -> fetchOpenCodeGo()
                    "antigravity", "codex" -> fetchNative(agent)
                    else -> null
                }
                if (json != null) {
                    val parsed = QuotaLogic.fromNormalizedJson(json)
                    if (parsed != null) {
                        // Se falhou agora mas já tínhamos dado válido, preserva o último válido (ficará marcado como desatualizado)
                        if (parsed.available || cur == null || !cur.available) {
                            prefs(ctx).edit().putString("v1_$agent", json).apply()
                        }
                    }
                }
            } catch (_: Exception) {
                // Falha silenciosa: nunca compromete a execução dos agentes
            } finally {
                inFlight.remove(agent)
                notifyListeners()
            }
        }, "quota-$agent").start()
    }

    private fun fetchNative(agent: String): String? {
        val r = NativeCore.quota(agent, Runtime.projectsDir().path)
        if (r.startsWith("error:")) {
            val msg = r.removePrefix("error:").trim()
            return JSONObject()
                .put("agent", agent)
                .put("available", false)
                .put("source", agent)
                .put("fetchedMs", System.currentTimeMillis())
                .put("error", msg)
                .put("groups", org.json.JSONArray())
                .toString()
        }
        return r
    }

    private fun fetchOpenCodeGo(): String {
        val now = System.currentTimeMillis()
        val authFile = File(Runtime.HOME, ".local/share/opencode/auth.json")
        val key = runCatching {
            if (!authFile.isFile) null
            else JSONObject(authFile.readText()).optJSONObject("opencode-go")?.optString("key")?.takeIf { it.isNotBlank() }
        }.getOrNull()
        if (key == null) {
            return JSONObject()
                .put("agent", "opencode")
                .put("available", false)
                .put("source", "opencode.ai/inference/go/v1/usage")
                .put("fetchedMs", now)
                .put("error", mark("Disponível apenas para assinatura OpenCode Go"))
                .put("groups", org.json.JSONArray())
                .toString()
        }
        val conn = (URL(GO_USAGE_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Authorization", "Bearer $key")
            setRequestProperty("User-Agent", "opencode/1.0")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val snap = QuotaLogic.fromOpenCodeGoJson(body, now)
                if (snap != null) snapshotToJson(snap)
                else errorJson("opencode", mark("Resposta inesperada do OpenCode Go"), now)
            } else if (code == 401 || code == 403) {
                errorJson("opencode", mark("Cota indisponível para esta chave"), now)
            } else {
                errorJson("opencode", mark("Cota indisponível") + " (HTTP $code)", now)
            }
        } finally {
            conn.disconnect()
        }
    }

    fun snapshotToJson(s: QuotaSnapshot): String = JSONObject().apply {
        put("agent", s.agent)
        put("available", s.available)
        put("plan", s.plan ?: JSONObject.NULL)
        put("source", s.source)
        put("fetchedMs", s.fetchedMs)
        put("error", s.error ?: JSONObject.NULL)
        put("groups", org.json.JSONArray().apply {
            for (g in s.groups) {
                put(JSONObject().apply {
                    put("name", g.name ?: JSONObject.NULL)
                    put("windows", org.json.JSONArray().apply {
                        for (w in g.windows) {
                            put(JSONObject().apply {
                                put("id", w.id)
                                put("label", w.label)
                                put("usedPercent", w.usedPercent)
                                put("resetsAtMs", w.resetsAtMs ?: JSONObject.NULL)
                                put("status", w.status ?: JSONObject.NULL)
                            })
                        }
                    })
                })
            }
        })
    }.toString()

    private fun errorJson(agent: String, msg: String, now: Long): String = JSONObject()
        .put("agent", agent)
        .put("available", false)
        .put("source", "opencode.ai/inference/go/v1/usage")
        .put("fetchedMs", now)
        .put("error", msg)
        .put("groups", org.json.JSONArray())
        .toString()
}
