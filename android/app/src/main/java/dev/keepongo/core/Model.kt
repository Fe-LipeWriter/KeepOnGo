// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

// Modelo de sessões, sem dependências do Android (testável na JVM).

enum class Status { RUNNING, WAITING_YOU, DONE, FAILED, KILLED }

data class Card(
    val kind: String, val title: String, val body: String = "", val ok: Boolean = true,
    /** Pedido de permissão: id no protocolo do agente e a decisão (null = pendente). */
    val reqId: String? = null, val resolved: String? = null,
)

data class Session(
    val id: String,
    val agent: String,
    val prompt: String,
    val cwd: String,
    val createdMs: Long,
    val status: Status = Status.RUNNING,
    val agentSessionId: String? = null,
    /** id de sessão do agente que esta sessão retoma (cadeia de recuperação). */
    val resumeOf: String? = null,
    val cards: List<Card> = emptyList(),
    val tokens: Long = 0,
    val costUsd: Double = 0.0,
    val lastEventMs: Long = createdMs,
    /** Modelo e esforço pedidos ao iniciar (null = padrão do agente). */
    val model: String? = null,
    val effort: String? = null,
    /** Modelo informado pelo próprio agente e esforço efetivo, quando o agente confirma. */
    val modelUsed: String? = null,
    val effortUsed: String? = null,
    val configConfirmed: Boolean = false,
    /** Modo de permissões em vigor (ask | edits | auto); muda durante a sessão pelo evento "mode". */
    val mode: String? = null,
    /** Nomes dos arquivos anexados ao pedido (o conteúdo não fica no log). */
    val attachments: List<String> = emptyList(),
)
