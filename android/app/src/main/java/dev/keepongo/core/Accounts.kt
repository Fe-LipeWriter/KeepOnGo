// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** O que o app sabe sobre cada agente: apresentação, instalação e login OFICIAL. */
data class AgentSpec(
    val id: String,
    val name: String,
    val tagline: String,
    val color: Int,
    val glyph: String,
    /** Comando do login oficial do CLI (roda num PTY, via supervisor). */
    val login: List<String>,
    /** Arquivo de credenciais que o CLI grava ao concluir o login (relativo à HOME). */
    val credentials: String,
    val logout: List<String>?,
    /** O login exige escolhas num menu (OpenCode): mostra o terminal e as teclas. */
    val interactiveMenu: Boolean = false,
    /** Variáveis extras só para o login. */
    val loginEnv: Map<String, String> = emptyMap(),
    /** Comando oficial que confirma o login (código 0 = conectado), quando não há arquivo de credencial fixo. */
    val statusCheck: List<String>? = null,
)

object Agents {
    val ALL = listOf(
        AgentSpec("claude", "Claude Code", mark("Sua assinatura Claude Pro ou Max"), 0xFFE07A5F.toInt(), "C",
            login = listOf("claude", "auth", "login"), credentials = ".claude/.credentials.json",
            logout = listOf("claude", "auth", "logout")),
        AgentSpec("codex", "Codex", mark("Sua conta ChatGPT Plus, Pro ou Team"), 0xFF2BB08A.toInt(), "X",
            login = listOf("codex", "login"), credentials = ".codex/auth.json",
            logout = listOf("codex", "logout")),
        // Google Antigravity (sucessor do Gemini CLI para contas Google): build oficial para Android + ACP oficial.
        // Sem arquivo de credencial documentado: o sucesso é confirmado por `antigravity login --status`
        // e registrado num marcador (credentials).
        AgentSpec("antigravity", "Antigravity", mark("Sua conta Google (Google AI Pro, Ultra ou gratuita)"), 0xFF5B8DEF.toInt(), "A",
            login = listOf("antigravity", "login", "--no-browser"), credentials = ".gemini/antigravity-cli/.keepongo-connected",
            logout = listOf("antigravity", "logout"), statusCheck = listOf("antigravity", "login", "--status")),
        AgentSpec("opencode", "OpenCode", mark("Use ChatGPT, Copilot, Claude e outros provedores"), 0xFFF2A93B.toInt(), "O",
            login = listOf("opencode", "auth", "login"), credentials = ".local/share/opencode/auth.json",
            logout = null, interactiveMenu = true),
    )

    fun get(id: String) = ALL.firstOrNull { it.id == id }
    /** Agentes descontinuados continuam com nome legível no histórico. */
    private val LEGACY = mapOf("gemini" to "Gemini CLI")
    fun name(id: String) = get(id)?.name ?: LEGACY[id] ?: id

    fun installed(id: String) = Runtime.agentInstalled(id)

    /** Conectado = credencial oficial presente (ou, no modo avançado, uma chave de API). */
    fun connected(ctx: Context, id: String): Boolean {
        val spec = get(id) ?: return false
        val f = File(Runtime.HOME, spec.credentials)
        if (f.isFile && f.length() > 2) return true
        val keys = ctx.getSharedPreferences("keys", Context.MODE_PRIVATE)
        val envs = when (id) {
            "claude" -> listOf("ANTHROPIC_API_KEY", "CLAUDE_CODE_OAUTH_TOKEN")
            "codex" -> listOf("OPENAI_API_KEY", "CODEX_API_KEY")
            "antigravity" -> listOf("GEMINI_API_KEY")
            else -> emptyList()
        }
        return envs.any { !keys.getString(it, null).isNullOrBlank() }
    }

    fun ready(ctx: Context, id: String) = installed(id) && connected(ctx, id)

    /** Confirma o login pelo comando oficial e grava o marcador (bloqueante). */
    fun verifyStatus(ctx: Context, spec: AgentSpec): Boolean {
        val cmd = spec.statusCheck ?: return File(Runtime.HOME, spec.credentials).let { it.isFile && it.length() > 2 }
        val ok = runCatching { Runtime.shell(ctx, cmd.joinToString(" ") + " >/dev/null 2>&1") {} == 0 }.getOrDefault(false)
        val f = File(Runtime.HOME, spec.credentials)
        if (ok) { f.parentFile?.mkdirs(); f.writeText("{\"verified\":${System.currentTimeMillis()}}") } else f.delete()
        return ok
    }

    /** Provedores do OpenCode (catálogo que o próprio OpenCode mantém), já conectados primeiro. */
    data class Provider(val id: String, val name: String, val connected: Boolean)

    fun opencodeProviders(ctx: Context): List<Provider> {
        fun read(): List<Provider>? {
            val out = StringBuilder()
            Runtime.shell(ctx, "kogtool providers 2>/dev/null") { out.append(it) }
            val arr = runCatching { org.json.JSONArray(out.toString()) }.getOrNull() ?: return null
            return (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Provider(it.getString("id"), it.getString("name"), it.optBoolean("connected")) } }
        }
        // Sem catálogo ainda: o próprio OpenCode baixa ao listar modelos
        return read() ?: run { Runtime.shell(ctx, "opencode models >/dev/null 2>&1") {}; read() } ?: emptyList()
    }

    fun logout(ctx: Context, id: String) {
        val spec = get(id) ?: return
        spec.logout?.let { cmd -> runCatching { Runtime.shell(ctx, cmd.joinToString(" ") + " 2>&1") { } } }
        File(Runtime.HOME, spec.credentials).delete()
        QuotaStore.clear(ctx, id)
    }
}

/**
 * Um login em andamento. A saída do PTY alimenta um Terminal; daqui saem a URL a abrir
 * no navegador e se o CLI está pedindo um código. O sucesso é detectado pelo arquivo de
 * credenciais (mais confiável que interpretar texto).
 */
class LoginSession(val spec: AgentSpec, private val startedMs: Long = System.currentTimeMillis()) {
    enum class State { STARTING, WAITING_BROWSER, WAITING_CODE, DONE, FAILED }

    var ptyId: String? = null
    val term = Terminal()
    @Volatile var state = State.STARTING
    @Volatile var error: String? = null
    @Volatile var url: String? = null
    @Volatile var urlOpened = false
    /** Código de dispositivo (Codex --device-auth): o usuário digita em auth.openai.com/codex/device. */
    @Volatile var deviceCode: String? = null
    private val credFile = File(Runtime.HOME, spec.credentials)
    private val credBefore = if (credFile.exists()) credFile.lastModified() else 0L

    fun onOutput(data: String) {
        term.feed(data)
        if (url == null) url = term.links.firstOrNull() ?: URL_RE.find(term.plain)?.value?.trimEnd('.', ')')
        if (deviceCode == null && "one-time code" in term.plain) deviceCode = DEVICE_RE.find(term.plain.substring(term.plain.indexOf("one-time code")))?.value
        val tail = term.plain.takeLast(300).toString().lowercase()
        state = when {
            state == State.DONE || state == State.FAILED -> state
            deviceCode != null -> State.WAITING_BROWSER // Codex: o código é digitado no site, não colado aqui
            CODE_RE.containsMatchIn(tail) -> State.WAITING_CODE
            url != null -> State.WAITING_BROWSER
            else -> state
        }
    }

    /**
     * Pergunta ativa de um assistente de terminal (clack: "◆ pergunta" + "● / ○ opções").
     * Permite mostrar a escolha e o campo de chave como controles nativos.
     */
    data class Prompt(val question: String, val options: List<String>, val selected: Int, val secret: Boolean)

    fun prompt(): Prompt? {
        val lines = term.screen().lines()
        val qi = lines.indexOfLast { it.trimStart().startsWith("◆") }
        if (qi < 0) return null
        val q = lines[qi].trimStart().removePrefix("◆").trim()
        val opts = ArrayList<String>(); var sel = 0
        for (l in lines.drop(qi + 1)) {
            val t = l.trimStart().removePrefix("│").trim()
            when {
                t.startsWith("●") -> { sel = opts.size; opts += t.removePrefix("●").trim() }
                t.startsWith("○") -> opts += t.removePrefix("○").trim()
                l.trimStart().startsWith("└") -> break
            }
        }
        val secret = q.contains("key", true) || q.contains("token", true) || q.contains("secret", true)
        return Prompt(q, opts, sel, secret)
    }

    /** Últimas linhas úteis da saída (para mostrar a causa real de uma falha, não só o fim do stack trace). */
    fun errorTail(): String = term.plain.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("│") }
        .takeLast(8).joinToString("\n").take(500)

    /** Credencial nova gravada desde o início do login? */
    fun credentialsWritten() = credFile.isFile && credFile.length() > 2 && credFile.lastModified() > credBefore &&
        credFile.lastModified() >= startedMs - 2000

    companion object {
        private val URL_RE = Regex("""https://[^\s"'<>\u001b]+""")
        private val DEVICE_RE = Regex("""\b[A-Z0-9]{4}-[A-Z0-9]{4,6}\b""")
        private val CODE_RE = Regex("""(paste|enter|cole|insira).{0,40}(code|código)|authorization code|code here""")
    }
}

/** Coordena logins: inicia o PTY, recebe eventos do núcleo, detecta conclusão. */
object Logins {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile var current: LoginSession? = null
        private set

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = main.post { listeners.forEach { it() } }
    val active get() = current?.let { it.state != LoginSession.State.DONE && it.state != LoginSession.State.FAILED } == true

    @Volatile private var appCtx: Context? = null

    fun start(ctx: Context, id: String, extraArgs: List<String> = emptyList()): LoginSession? {
        val spec = Agents.get(id) ?: return null
        appCtx = ctx.applicationContext
        cancel()
        val s = LoginSession(spec)
        current = s
        val env = spec.loginEnv.entries.joinToString("\n") { "${it.key}=${it.value}" }
        val r = NativeCore.ptyStart((spec.login + extraArgs).joinToString("\u0000"), env, Runtime.HOME)
        if (r.startsWith("error:")) { s.state = LoginSession.State.FAILED; s.error = r.removePrefix("error:") }
        else { s.ptyId = r; poll(s) }
        changed()
        return s
    }

    /** Verifica a credencial a cada 700 ms; ao aparecer, encerra o CLI (o Gemini seguiria para a TUI). */
    private fun poll(s: LoginSession) {
        main.postDelayed({
            if (current !== s || s.state == LoginSession.State.DONE || s.state == LoginSession.State.FAILED) return@postDelayed
            if (s.credentialsWritten()) {
                s.state = LoginSession.State.DONE
                main.postDelayed({ s.ptyId?.let { NativeCore.ptyKill(it) } }, 800)
                changed()
            } else poll(s)
        }, 700)
    }

    fun send(text: String) { current?.ptyId?.let { NativeCore.ptyWrite(it, text) } }
    fun submitCode(code: String) = send(code.trim() + "\r")

    fun cancel() {
        current?.ptyId?.let { NativeCore.ptyKill(it) }
        current = null
        changed()
    }

    /** Eventos "pty"/"pty_exit" vindos do núcleo Rust (qualquer thread). */
    fun onEvent(o: JSONObject) {
        val s = current ?: return
        if (o.optString("session") != s.ptyId) return
        when (o.optString("kind")) {
            "pty" -> s.onOutput(o.optString("data"))
            "pty_exit" -> if (s.state != LoginSession.State.DONE) {
                if (s.spec.statusCheck != null) {
                    // Confirma com o comando oficial (o CLI não tem arquivo de credencial fixo)
                    s.state = LoginSession.State.STARTING
                    Thread {
                        val ok = appCtx?.let { Agents.verifyStatus(it, s.spec) } ?: false
                        s.state = if (ok) LoginSession.State.DONE else LoginSession.State.FAILED
                        if (!ok) s.error = s.errorTail().ifEmpty { null }
                        changed()
                    }.start()
                } else if (s.credentialsWritten()) s.state = LoginSession.State.DONE
                else { s.state = LoginSession.State.FAILED; s.error = s.errorTail().ifEmpty { null } }
            }
        }
        changed()
    }
}
