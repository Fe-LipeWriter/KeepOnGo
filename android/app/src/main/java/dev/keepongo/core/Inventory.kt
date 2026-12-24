// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import org.json.JSONArray

/** Um componente realmente instalado no ambiente (pacote Termux, módulo npm, pacote pip ou agente). */
data class InvItem(
    val name: String, val version: String, val origin: String, val role: String,
    val sizeBytes: Long?, val estimated: Boolean, val essential: Boolean, val removable: Boolean,
    val requiredBy: List<String>,
)

/** Modelo puro do inventário (sem Android): leitura do JSON do núcleo, grupos e comandos de remoção. */
object Inventory {

    fun parse(json: String): List<InvItem>? {
        val arr = runCatching { JSONArray(json.trim()) }.getOrNull() ?: return null
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val req = o.optJSONArray("required_by")
            InvItem(o.getString("name"), o.optString("version"), o.optString("origin"), o.optString("role"),
                if (o.isNull("size_bytes")) null else o.optLong("size_bytes"), o.optBoolean("size_estimated"),
                o.optBoolean("essential"), o.optBoolean("removable"),
                (0 until (req?.length() ?: 0)).map { req!!.getString(it) })
        }
    }

    private val SAFE = Regex("^[A-Za-z0-9@/._+-]+$")

    /** Comando de remoção pela origem; `null` para essenciais ou nomes inesperados. */
    fun removeCommand(item: InvItem, force: Boolean): String? {
        if (item.essential || !item.removable || !SAFE.matches(item.name) || item.name.startsWith("-")) return null
        return when (item.origin) {
            "termux" -> "pkg remove " + (if (force) "--force " else "") + item.name
            "npm" -> "npm uninstall -g " + item.name
            "pip" -> "python3 -m pip uninstall -y " + item.name
            else -> null
        }
    }

    /** Grupos da interface: adicionados, dependências (de outros itens) e essenciais. */
    data class Groups(val added: List<InvItem>, val deps: List<InvItem>, val essential: List<InvItem>, val totalBytes: Long)

    fun groups(items: List<InvItem>): Groups {
        val bySize = compareByDescending<InvItem> { it.sizeBytes ?: 0L }.thenBy { it.name }
        val ess = items.filter { it.essential }.sortedWith(compareBy<InvItem> { it.role != "agent" }.then(bySize))
        val deps = items.filter { !it.essential && it.requiredBy.isNotEmpty() }.sortedWith(bySize)
        val added = items.filter { !it.essential && it.requiredBy.isEmpty() }.sortedWith(bySize)
        return Groups(added, deps, ess, items.sumOf { it.sizeBytes ?: 0L })
    }

    fun originLabel(origin: String) = when (origin) {
        "termux" -> "pkg (Termux)"
        "npm" -> "npm"
        "pip" -> "pip"
        "agent" -> tr("agente")
        else -> origin
    }
}
