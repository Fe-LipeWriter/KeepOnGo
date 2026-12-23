// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import java.io.File

/**
 * Runtime Linux do KeepOnGo.
 *
 * - Pacotes do Termux são instalados em PREFIX, que tem exatamente o tamanho de
 *   "/data/data/com.termux/files/usr" (31 bytes): os caminhos embutidos são trocados no lugar.
 *   Por isso o applicationId é "dev.keepongo.app" (16 caracteres).
 * - Android 10+ proíbe execve() de arquivos do app (W^X). libkogexec.so (LD_PRELOAD) redireciona
 *   cada exec para /system/bin/linker64, que pode carregar esses ELFs.
 */
object Runtime {
    const val PREFIX = "/data/data/dev.keepongo.app/usr"
    const val HOME = "/data/data/dev.keepongo.app/home"

    fun nativeDir(ctx: Context) = ctx.applicationInfo.nativeLibraryDir
    fun sessionsDir(ctx: Context) = File(ctx.filesDir, "sessions").apply { mkdirs() }
    fun projectsDir() = File(HOME, "projects").apply { mkdirs() }

    /**
     * Runtime instalado? Não depende de bin/bash: ele é um symlink para o nativeLibraryDir, cujo caminho
     * muda a cada atualização do app. Exigir o bash aqui impedia a religação após atualizar (o link
     * quebrado "não existe") e o Claude ficava sem shell ("No suitable shell found") — bug da 0.7.0.
     */
    fun isReady() = File("$PREFIX/bin/node").exists()

    /** Algum link para o APK quebrado (ex.: logo após atualizar o app)? */
    fun linksBroken(): Boolean = listOf("bin/bash", "bin/pkg", "bin/kogtool", "bin/gpgv", "musl/lib/libstdc++.so.6", "musl/lib/libgcc_s.so.1").any { rel ->
        val f = File(PREFIX, rel)
        java.nio.file.Files.isSymbolicLink(f.toPath()) && !f.exists()
    } || !File(PREFIX, "bin/bash").exists()

    fun agentInstalled(agent: String): Boolean {
        if (!File("$PREFIX/bin/$agent").exists()) return false
        if (agent == "codex") {
            return File("$PREFIX/lib/node_modules/@openai/codex/node_modules/@openai/codex-linux-arm64/vendor/aarch64-unknown-linux-musl/bin/codex").exists()
        }
        return true
    }

    fun path() = "$PREFIX/bin:/system/bin"

    /**
     * Liga os componentes nativos do APK ao prefixo. Symlinks para o nativeLibraryDir podem ser
     * executados até por processos sem o hook (ex.: Codex estático chamando bash), porque o SELinux
     * avalia o arquivo de destino, que é do APK.
     */
    /**
     * Git em pastas do armazenamento compartilhado: os arquivos pertencem ao provedor de mídia, então o git
     * recusa ("dubious ownership") sem safe.directory; o FUSE também não guarda bits de execução.
     */
    fun ensureGitConfig() {
        val f = File(HOME, ".gitconfig")
        val cur = if (f.exists()) f.readText() else ""
        if ("directory = *" !in cur) f.appendText("\n[safe]\n\tdirectory = *\n")
        if ("fileMode" !in cur) f.appendText("[core]\n\tfileMode = false\n")
    }

    /**
     * Raiz do armazenamento compartilhado do usuário atual (exige "acesso a todos os arquivos").
     * Perguntado ao sistema em vez de fixo: perfis secundários/de trabalho usam /storage/emulated/<id>.
     */
    @Suppress("DEPRECATION")
    val SHARED: String by lazy { runCatching { android.os.Environment.getExternalStorageDirectory().path }.getOrNull() ?: "/storage/emulated/0" }
    fun hasSharedAccess() = android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager()

    fun linkNative(ctx: Context) {
        val nd = nativeDir(ctx)
        fun link(target: String, at: String) {
            val src = File(nd, target)
            if (!src.exists()) return
            val l = File(at); l.parentFile?.mkdirs(); l.delete()
            runCatching { java.nio.file.Files.createSymbolicLink(l.toPath(), src.toPath()) }
        }
        link("libbash.so", "$PREFIX/bin/bash")
        // Gerenciador de ferramentas sob demanda (o mesmo da tela Ferramentas)
        link("libkogtool.so", "$PREFIX/bin/pkg")
        link("libkogtool.so", "$PREFIX/bin/kogtool")
        link("libgpgv.so", "$PREFIX/bin/gpgv")
        link("libgcrypt.so", "$PREFIX/lib/kog-gpg/libgcrypt.so")
        link("libgpg-error.so", "$PREFIX/lib/kog-gpg/libgpg-error.so")
        link("libassuan.so", "$PREFIX/lib/kog-gpg/libassuan.so")
        link("libnpth.so", "$PREFIX/lib/kog-gpg/libnpth.so")
        link("libgpgbz2.so", "$PREFIX/lib/kog-gpg/libbz2.so.1.0")
        link("libgpgz.so", "$PREFIX/lib/kog-gpg/libz.so.1")
        writeBashEnv()
        link("libmuslstdcxx.so", "$PREFIX/musl/lib/libstdc++.so.6")
        link("libmuslgcc.so", "$PREFIX/musl/lib/libgcc_s.so.1")
    }

    /**
     * Shells não interativos dos agentes carregam BASH_ENV: comando ausente vira uma instrução clara
     * ("pkg install …") em vez de só "command not found" — assim o agente instala o que o projeto pede.
     */
    private fun writeBashEnv() {
        val f = File(PREFIX, "etc/kog-bashenv.sh")
        f.parentFile?.mkdirs()
        f.writeText("""
            |# Gerado pelo KeepOnGo
            |command_not_found_handle() {
            |  local hint=""
            |  case "${'$'}1" in
            |    python|python3|pip|pip3) hint="python" ;;
            |    gcc|cc|c++|g++|clang|clang++|make|cmake|ninja) hint="c" ;;
            |    cargo|rustc|rustup) hint="rust" ;;
            |    go|gofmt) hint="go" ;;
            |    java|javac|jar) hint="java" ;;
            |    kotlin|kotlinc) hint="kotlin" ;;
            |    ruby|gem|bundle) hint="ruby" ;;
            |    php|composer) hint="php" ;;
            |    *) hint="<pacote>  (procure com: pkg search ${'$'}1)" ;;
            |  esac
            |  echo "${'$'}1: comando não encontrado. No KeepOnGo, instale com: pkg install ${'$'}hint" >&2
            |  return 127
            |}
            |""".trimMargin())
    }

    fun env(ctx: Context): Map<String, String> {
        File(PREFIX, "tmp").mkdirs(); File(HOME).mkdirs()
        val prefs = ctx.getSharedPreferences("keys", Context.MODE_PRIVATE)
        val keys = KEYS.mapNotNull { k -> prefs.getString(k, null)?.takeIf { it.isNotBlank() }?.let { k to it.trim() } }
        return mapOf(
            "PATH" to path(),
            "HOME" to HOME,
            "PREFIX" to PREFIX,
            "TMPDIR" to "$PREFIX/tmp",
            "LANG" to "en_US.UTF-8",
            "BASH_ENV" to "$PREFIX/etc/kog-bashenv.sh",
            "SHELL" to "$PREFIX/bin/bash",
            "LD_LIBRARY_PATH" to "$PREFIX/lib",
            "LD_PRELOAD" to "${nativeDir(ctx)}/libkogexec.so",
            "KOG_PREFIX" to PREFIX,
            // Componentes do runtime que vêm no APK (executáveis direto do nativeLibraryDir)
            "KOG_HOOK_BIONIC" to "${nativeDir(ctx)}/libkogexec.so",
            "KOG_HOOK_MUSL" to "${nativeDir(ctx)}/libkogexec-musl.so",
            "KOG_MUSL_LDSO" to "${nativeDir(ctx)}/libldmusl.so",
            "KOG_MUSL_LIBPATH" to "$PREFIX/musl/lib",
            "KOG_STATIC_LOADER" to "${nativeDir(ctx)}/libkogload.so",
            // Runtime compatível com Termux: libs como clipboardy (Gemini CLI) exigem isto no Android
            "TERMUX_VERSION" to "0.118.3",
            // Certificados raiz: binários estáticos/musl (Codex) procuram /etc/ssl, que não existe no Android.
            // Sem isto o login e as chamadas do Codex falham com "error sending request".
            "SSL_CERT_FILE" to "$PREFIX/etc/tls/cert.pem",
            "SSL_CERT_DIR" to "$PREFIX/etc/tls/certs",
            // Claude Code: sem atualizador automático e sem telemetria em segundo plano
            "DISABLE_AUTOUPDATER" to "1",
            "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC" to "1",
        ) + keys
    }

    /** Variáveis que o usuário pode definir em Ajustes (autenticação dos agentes). */
    val KEYS = listOf("ANTHROPIC_API_KEY", "CLAUDE_CODE_OAUTH_TOKEN", "OPENAI_API_KEY", "CODEX_API_KEY", "GEMINI_API_KEY", "OPENROUTER_API_KEY")

    /**
     * Roda um comando de shell no runtime. A JVM não tem o hook, então usamos o sh do sistema,
     * que carrega LD_PRELOAD e faz exec dos binários do prefixo via linker64.
     */
    fun shell(ctx: Context, cmd: String, cwd: File = File(HOME), onLine: (String) -> Unit): Int {
        val pb = ProcessBuilder("/system/bin/sh", "-c", cmd).directory(cwd).redirectErrorStream(true)
        pb.environment().putAll(env(ctx))
        val p = pb.start()
        p.inputStream.bufferedReader().forEachLine(onLine)
        return p.waitFor()
    }
}
