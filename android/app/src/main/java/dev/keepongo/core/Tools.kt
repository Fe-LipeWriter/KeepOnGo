// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Inventário do ambiente (aba Ferramentas). Não há catálogo de instalação na interface: o que aparece
 * aqui é o que existe no prefixo, venha do preparo do app, dos agentes ou de comandos do usuário
 * (`pkg`, `npm`, `pip` no terminal). Essenciais (runtime base e agentes) não podem ser removidos aqui.
 */
object Tools {
    @Volatile var busy: String? = null; private set
    @Volatile var lastLine: String = ""; private set
    @Volatile var lastError: String? = null; private set
    @Volatile private var cache: List<InvItem>? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) = listeners.addIfAbsent(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = listeners.forEach { it() }

    fun cached() = cache

    /** Lê o inventário (bloqueante; só disco, sem rede). */
    fun load(ctx: Context): List<InvItem> {
        val out = StringBuilder()
        Runtime.shell(ctx, "pkg inventory --json 2>/dev/null") { out.append(it) }
        val items = parse(out.toString()) ?: return cache ?: emptyList()
        cache = items; changed()
        return items
    }

    /** Remove em segundo plano com o gerenciador da origem. `force` só depois de alertar o usuário. */
    fun remove(ctx: Context, item: InvItem, force: Boolean) {
        if (busy != null) return
        val cmd = removeCommand(item, force) ?: return
        busy = item.name; lastError = null; lastLine = tr("Removendo…"); changed()
        dev.keepongo.service.AgentService.keepAlive(ctx)
        Thread {
            val tail = ArrayList<String>()
            val code = runCatching {
                Runtime.shell(ctx, "$cmd 2>&1") { l -> lastLine = l; tail.add(l); if (tail.size > 6) tail.removeAt(0); changed() }
            }.getOrDefault(-1)
            if (code != 0) lastError = tail.lastOrNull { it.isNotBlank() } ?: tr("falhou (código {0})", code)
            busy = null
            runCatching { load(ctx) }
            changed()
        }.start()
    }

    fun parse(json: String) = Inventory.parse(json)
    fun removeCommand(item: InvItem, force: Boolean) = Inventory.removeCommand(item, force)
    fun groups(items: List<InvItem>) = Inventory.groups(items)
    fun originLabel(origin: String) = Inventory.originLabel(origin)
}
