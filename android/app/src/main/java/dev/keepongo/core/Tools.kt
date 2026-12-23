// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import org.json.JSONArray
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Ferramentas de desenvolvimento sob demanda (Python, Rust, Go, Java, build de APK…).
 * A interface usa o MESMO comando `pkg` que os agentes usam no terminal (libkogtool.so),
 * então o que o usuário instala aqui e o que um agente instala sozinho ficam no mesmo registro.
 */
data class Pack(val id: String, val name: String, val packages: List<String>, val installed: Boolean, val downloadMb: Long?, val check: String)

object Tools {
    @Volatile var busy: String? = null; private set
    @Volatile var lastLine: String = ""; private set
    @Volatile var lastError: String? = null; private set
    @Volatile private var cache: List<Pack>? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) = listeners.addIfAbsent(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = listeners.forEach { it() }

    fun cached() = cache

    /** Lê o estado dos conjuntos (bloqueante: índice do repositório em cache por 24 h). */
    fun load(ctx: Context): List<Pack> {
        val out = StringBuilder()
        Runtime.shell(ctx, "pkg packs --json 2>/dev/null") { out.append(it) }
        val arr = runCatching { JSONArray(out.toString().trim()) }.getOrNull() ?: return cache ?: emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val pk = o.getJSONArray("packages")
            Pack(o.getString("id"), o.getString("name"), (0 until pk.length()).map { pk.getString(it) },
                o.optBoolean("installed"), if (o.isNull("downloadMb")) null else o.optLong("downloadMb"), o.optString("check"))
        }.also { cache = it; changed() }
    }

    /** Instala/remove em segundo plano (o serviço em primeiro plano mantém o processo vivo). */
    fun run(ctx: Context, verb: String, pack: String) {
        if (busy != null) return
        busy = pack; lastError = null; lastLine = if (verb == "install") tr("Preparando…") else tr("Removendo…"); changed()
        dev.keepongo.service.AgentService.keepAlive(ctx)
        Thread {
            val tail = ArrayList<String>()
            val code = runCatching {
                Runtime.shell(ctx, "pkg $verb $pack 2>&1") { l -> lastLine = l; tail.add(l); if (tail.size > 6) tail.removeAt(0); changed() }
            }.getOrDefault(-1)
            if (code != 0) lastError = tail.lastOrNull { it.isNotBlank() } ?: tr("falhou (código {0})", code)
            busy = null
            runCatching { load(ctx) }
            changed()
        }.start()
    }
}
