// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/** Espelho Kotlin de core/src/jni_bridge.rs. */
object NativeCore {
    fun interface Listener { fun onEvent(json: String) }

    init { System.loadLibrary("keepongo_core") }

    /** extraEnv: linhas "CHAVE=valor". */
    external fun init(dataDir: String, path: String, home: String, extraEnv: String, listener: Listener)
    /** mode: "ask" | "edits" | "auto". Retorna o id da sessão ou "error:<mensagem>". */
    /** attachments: linhas "caminho\tnome\ttipo\ttamanho" de arquivos já copiados para a pasta de envio (ou null). */
    external fun start(agent: String, prompt: String, cwd: String, resume: String?, mode: String, model: String?, effort: String?, attachments: String?): String
    /** Resposta a um pedido de permissão: decision = "allow" | "always" | "deny". */
    external fun permission(session: String, requestId: String, decision: String): Boolean
    /** Catálogo do próprio CLI: {"agent","effortSupported","models":[{"id","name","efforts",…}]} ou "error:…". Bloqueante. */
    external fun models(agent: String, cwd: String): String
    /** Cota oficial do agente: {"agent","available","plan","groups":[…]} ou "error:…". Bloqueante. */
    external fun quota(agent: String, cwd: String): String
    /** Troca o modo de permissões de uma sessão em execução (vale para pedidos pendentes e futuros). */
    external fun setMode(session: String, mode: String): Boolean
    external fun stop(session: String): Boolean
    external fun runningCount(): Int
    /** Extrai um .deb do Termux relocando caminhos. "ok:<n>" ou "error:<msg>". */
    external fun installDeb(debPath: String, prefix: String, home: String): String
    /** Verifica InRelease (gpgv + chave oficial pinada) e Packages (SHA-256 + tamanho). "ok" ou "error:<msg>". */
    external fun verifyRepo(prefix: String, inReleasePath: String, packagesPath: String): String

    /** Comando interativo num PTY (logins oficiais). argv separado por '\u0000'. Id ou "error:<msg>". */
    external fun ptyStart(argv: String, extraEnv: String, cwd: String): String
    external fun ptyWrite(id: String, data: String): Boolean
    external fun ptyKill(id: String): Boolean
    external fun ptyResize(id: String, rows: Int, cols: Int): Boolean
    /** 1 eco normal · 0 secreto (senha) · 2 tela cheia · -1 desconhecido */
    external fun ptyMode(id: String): Int
}
