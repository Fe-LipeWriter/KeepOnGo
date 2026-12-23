// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Instala o runtime (pacotes Termux) e os agentes (npm), sem root e sem o app Termux.
 * A extração/relocação dos .deb é feita em Rust (NativeCore.installDeb).
 */
object Bootstrap {
    private const val REPO = "https://packages.termux.dev/apt/termux-main/"
    val BASE = listOf("dash", "bash", "coreutils", "git", "nodejs-lts", "npm", "ripgrep", "findutils", "grep", "sed", "diffutils", "less", "procps", "ca-certificates", "openssh", "curl", "tar", "gzip")

    private const val AG_MANIFEST = "https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json"
    private val ANTIGRAVITY_INSTALL = """
        set -e
        M=${'$'}(curl -fsSL $AG_MANIFEST)
        U=${'$'}(printf '%s\n' "${'$'}M" | sed -n 's/.*"url"[^"]*"\([^"]*\)".*/\1/p' | head -1)
        S=${'$'}(printf '%s\n' "${'$'}M" | sed -n 's/.*"sha512"[^"]*"\([^"]*\)".*/\1/p' | head -1)
        V=${'$'}(printf '%s\n' "${'$'}M" | sed -n 's/.*"version"[^"]*"\([^"]*\)".*/\1/p' | head -1)
        [ -n "${'$'}U" ] && [ -n "${'$'}S" ] || { echo "manifesto inválido"; exit 1; }
        echo "Antigravity ${'$'}V"
        T=${'$'}PREFIX/tmp/antigravity.tgz
        curl -fsSL -o "${'$'}T" "${'$'}U"
        echo "${'$'}S  ${'$'}T" | sha512sum -c -
        rm -rf ${'$'}PREFIX/opt/antigravity.new && mkdir -p ${'$'}PREFIX/opt/antigravity.new
        tar -xzf "${'$'}T" -C ${'$'}PREFIX/opt/antigravity.new && rm -f "${'$'}T"
        rm -rf ${'$'}PREFIX/opt/antigravity && mv ${'$'}PREFIX/opt/antigravity.new ${'$'}PREFIX/opt/antigravity
        ln -sf ../opt/antigravity/antigravity ${'$'}PREFIX/bin/antigravity
    """.trimIndent()

    /**
     * Comando de instalação por agente (validado no aparelho, ver docs/RESULTS.md):
     *  - Claude Code e OpenCode não publicam build Android: usamos o build linux-arm64-musl,
     *    que roda via ld-musl + hook musl; o binário é ligado em $PREFIX/bin.
     *  - Gemini CLI é JS puro (node do Termux).
     *  - Codex: o wrapper JS escolhe o binário musl estático, que roda via kogload.
     */
    val AGENTS = linkedMapOf(
        "claude" to "npm install -g --force @anthropic-ai/claude-code-linux-arm64-musl && ln -sf ../lib/node_modules/@anthropic-ai/claude-code-linux-arm64-musl/claude \$PREFIX/bin/claude",
        // Antigravity: build OFICIAL para Android (bionic) indicado pelo manifesto do instalador do Google,
        // com verificação do SHA-512 publicado nele. Instalado em $PREFIX/opt/antigravity.
        "antigravity" to ANTIGRAVITY_INSTALL,
        "codex" to "npm install -g --os=linux --cpu=arm64 @openai/codex",
        "opencode" to "npm install -g --force opencode-linux-arm64-musl && ln -sf ../lib/node_modules/opencode-linux-arm64-musl/bin/opencode \$PREFIX/bin/opencode",
    )

    @Volatile var running = false; private set
    /** Estado legível para a UI (o log técnico fica só em "detalhes"). */
    @Volatile var phase = ""; private set
    /** 0..1, ou -1 para indeterminado. */
    @Volatile var progress = -1f; private set
    /** Agente sendo instalado agora (para mostrar o progresso no cartão certo). */
    @Volatile var currentAgent: String? = null; private set
    @Volatile var lastError: String? = null; private set
    /** Agentes pedidos nesta rodada (aguardando a vez). */
    @Volatile var queued: Set<String> = emptySet(); private set
    val log = CopyOnWriteArrayList<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun say(s: String) { log.add(Redact.text(s)); if (log.size > 400) log.removeAt(0); listeners.forEach { it() } }

    /** Bloqueante: chamar fora da main thread (o AgentService usa uma thread própria). */
    fun run(ctx: Context, agents: List<String>): Boolean {
        if (running) return false
        running = true
        lastError = null
        queued = agents.toSet()
        try {
            if (!File("${Runtime.PREFIX}/bin/node").exists() || missingBase().isNotEmpty()) {
                // Primeira instalação ou base incompleta (ex.: pacote novo na base após atualizar o app)
                currentAgent = agents.firstOrNull()
                installPackages(ctx, BASE)
            }
            Runtime.linkNative(ctx)
            runCatching { Runtime.ensureGitConfig() }
            for (a in agents) {
                val cmd = AGENTS[a] ?: continue
                currentAgent = a
                phase = tr("Baixando {0}…", Agents.name(a)); progress = -1f
                say("→ instalando $a")
                val code = Runtime.shell(ctx, "export NPM_CONFIG_PREFIX=\$PREFIX NPM_CONFIG_FUND=false NPM_CONFIG_AUDIT=false; ($cmd) 2>&1") { say("  $it") }
                if (code == 0 && Runtime.agentInstalled(a)) say("✓ $a instalado")
                else { lastError = tr("Não foi possível instalar {0}. Verifique a conexão e tente de novo.", Agents.name(a)); say("✗ $a falhou (código $code)") }
                queued = queued - a
            }
            phase = tr("Pronto"); say("Pronto.")
            return lastError == null
        } catch (e: Exception) {
            lastError = tr("Falha ao preparar o ambiente: {0}", e.message)
            say("✗ erro: ${e.message}")
            return false
        } finally {
            running = false; currentAgent = null; queued = emptySet(); progress = -1f
            listeners.forEach { it() }
        }
    }

    /** Pacotes da base ainda não registrados como instalados (atualizações do app podem acrescentar). */
    fun missingBase(): List<String> {
        val f = File(Runtime.PREFIX, "var/lib/kogpkg/installed")
        if (!f.exists()) return BASE
        val have = f.readLines().map { it.substringBefore('=') }.toSet()
        return BASE.filter { it !in have }
    }

    /** Completa a base em segundo plano, sem tela (chamado ao iniciar o serviço). */
    fun healBase(ctx: Context) {
        if (running || !Runtime.isReady() || missingBase().isEmpty()) return
        running = true
        try { installPackages(ctx, BASE) } catch (e: Exception) { say("✗ base: ${e.message}") }
        finally {
            // O pacote bash reinstalado substituiria o symlink do APK por um arquivo comum (inexecutável sem o hook, ex.: Codex)
            runCatching { Runtime.linkNative(ctx) }
            running = false; listeners.forEach { it() }
        }
    }

    private fun get(url: String, noCache: Boolean = false): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 60000
        if (noCache) c.setRequestProperty("Cache-Control", "no-cache")
        return c.inputStream.use { it.readBytes() }
    }

    private fun installPackages(ctx: Context, names: List<String>) {
        val cache = File(ctx.cacheDir, "debs").apply { mkdirs() }
        phase = tr("Preparando o ambiente…"); progress = 0f
        say("Baixando e verificando índice de pacotes (InRelease + gpgv)…")
        val stateDir = File(Runtime.PREFIX, "var/lib/kogpkg").apply { mkdirs() }
        val inrFile = File(stateDir, "InRelease")
        val pkgFile = File(stateDir, "Packages")
        var verified = false
        var lastVerifyErr = "falha desconhecida"
        for (attempt in 0 until 2) {
            val noCache = attempt > 0
            val inrTmp = File(stateDir, "InRelease.new")
            val pkgTmp = File(stateDir, "Packages.new")
            inrTmp.writeBytes(get("${REPO}dists/stable/InRelease", noCache))
            pkgTmp.writeBytes(get("${REPO}dists/stable/main/binary-aarch64/Packages", noCache))
            val vr = NativeCore.verifyRepo(Runtime.PREFIX, inrTmp.path, pkgTmp.path)
            if (vr == "ok") {
                inrTmp.renameTo(inrFile)
                pkgTmp.renameTo(pkgFile)
                verified = true
                break
            }
            inrTmp.delete(); pkgTmp.delete()
            lastVerifyErr = vr.removePrefix("error:")
        }
        if (!verified) throw SecurityException("Repositório não autenticado: $lastVerifyErr")
        val index = parseIndex(pkgFile.readText())
        val order = resolve(index, names)
        say("${order.size} pacotes a instalar")
        val stateFile = File(Runtime.PREFIX, "var/lib/kogpkg/installed").apply { parentFile?.mkdirs() }
        val installed = if (stateFile.exists()) stateFile.readLines().toMutableSet() else mutableSetOf()
        for ((i, p) in order.withIndex()) {
            progress = i.toFloat() / order.size
            phase = tr("Preparando o ambiente")
            listeners.forEach { it() }
            val f = index.getValue(p)
            val key = "$p=${f["Version"]}"
            if (key in installed) continue
            val deb = File(cache, File(f.getValue("Filename")).name)
            if (!deb.exists()) {
                say("↓ $p ${f["Version"]}")
                val tmp = File(deb.path + ".part")
                tmp.writeBytes(get(REPO + f.getValue("Filename")))
                tmp.renameTo(deb)
            }
            val expectedSize = f["Size"]?.trim()?.toLongOrNull() ?: 0L
            if (expectedSize > 0L && deb.length() != expectedSize) {
                deb.delete()
                throw SecurityException("$p: tamanho divergente (esperado $expectedSize, obtido ${deb.length()})")
            }
            val expectedSha = f["SHA256"]?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw SecurityException("$p: índice sem SHA256")
            val gotSha = java.security.MessageDigest.getInstance("SHA-256")
                .digest(deb.readBytes()).joinToString("") { "%02x".format(it) }
            if (!gotSha.equals(expectedSha, ignoreCase = true)) {
                deb.delete()
                throw SecurityException("$p: SHA-256 divergente (esperado $expectedSha, obtido $gotSha)")
            }
            val r = NativeCore.installDeb(deb.path, Runtime.PREFIX, Runtime.HOME)
            if (r.startsWith("error:")) throw IllegalStateException("$p: ${r.removePrefix("error:")}")
            installed.add(key); stateFile.writeText(installed.joinToString("\n"))
            deb.delete()
        }
        say("✓ runtime instalado em ${Runtime.PREFIX}")
    }

    private fun parseIndex(text: String): Map<String, Map<String, String>> {
        val out = HashMap<String, Map<String, String>>()
        for (block in text.split("\n\n")) {
            val f = HashMap<String, String>()
            for (line in block.lines()) {
                val i = line.indexOf(": ")
                if (i > 0 && !line.startsWith(" ")) f[line.substring(0, i)] = line.substring(i + 2)
            }
            val name = f["Package"] ?: continue
            out[name] = f
            f["Provides"]?.split(",")?.map { it.substringBefore("(").trim() }?.filter { it.isNotEmpty() }
                ?.forEach { out.putIfAbsent(it, f) }
        }
        return out
    }

    private fun resolve(index: Map<String, Map<String, String>>, names: List<String>): List<String> {
        val seen = HashSet<String>(); val order = ArrayList<String>()
        fun visit(n0: String) {
            val f = index[n0] ?: run { say("  aviso: pacote ausente $n0"); return }
            val n = f.getValue("Package")
            if (!seen.add(n)) return
            f["Depends"]?.split(",")?.forEach { alt ->
                val d = alt.split("|")[0].substringBefore("(").trim()
                if (d.isNotEmpty()) visit(d)
            }
            order.add(n)
        }
        names.forEach(::visit)
        return order
    }
}
