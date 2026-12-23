// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.app.Dialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import dev.keepongo.core.*
import java.net.HttpURLConnection
import java.net.URL

/**
 * Folha de login com o fluxo OFICIAL do CLI rodando por baixo (num PTY):
 * abre a página de login no navegador e, se o CLI pedir, recebe o código colado.
 * OpenCode: provedor, método e chave viram controles nativos (o terminal fica em tr("Detalhes")).
 */
class LoginSheet(private val a: MainActivity, private val agent: String) {
    private val spec = Agents.get(agent)!!
    private val dialog = Dialog(a)
    private val step = a.text("", T.Body)
    private val hint = a.text("", T.Caption, Ui.p.muted)
    private val bar = ActivityBar(a)
    private val primary = a.vbox()
    private val codeRow = a.hbox()
    private val code = EditText(a)
    private val termBox = a.vbox()
    private val term = a.text("", T.Code, Ui.p.text)
    private var showTerm = false
    private var closing = false
    /** OpenCode antes de abrir o CLI: escolhendo o provedor. */
    private var choosingProvider = agent == "opencode" && Logins.current?.spec?.id != "opencode"
    private var providers: List<Agents.Provider>? = null
    private var providerFilter = ""
    /** Última pergunta renderizada (evita reconstruir a lista a cada byte do terminal). */
    private var lastPromptKey: String? = null

    init {
        val content = a.vbox(20, 18).apply {
            background = a.shape(Ui.p.surface, 28f)
            addView(View(a).apply { background = a.shape(Ui.p.outline, 999f) },
                LinearLayout.LayoutParams(a.dp(36), a.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = a.dp(16) })
            addView(a.hbox().apply {
                addView(Avatar(a, spec.color, spec.glyph, 44))
                addView(a.vbox().apply {
                    addView(a.text(if (agent == "opencode") tr("Conectar provedor ao {0}", "OpenCode") else tr("Entrar no {0}", spec.name), T.Title))
                    addView(a.text(spec.tagline, T.Caption, Ui.p.muted), lp().margins(t = a.dp(3)))
                }, lp(0, WRAP, 1f).margins(l = a.dp(14)))
            })
            addView(step, lp().margins(t = a.dp(20)))
            addView(hint, lp().margins(t = a.dp(6)))
            addView(bar, lp().margins(t = a.dp(14)))
            addView(codeRow.apply {
                code.apply {
                    setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); typeface = Ui.mono; textSize = 14f
                    setSingleLine()
                    background = a.shape(Ui.p.surface2, 14f); setPadding(a.dp(12), a.dp(11), a.dp(12), a.dp(11))
                }
                addView(code, lp(0, WRAP, 1f))
                addView(a.button(tr("Colar"), Btn.Tonal) { paste() }, lp(WRAP).margins(l = a.dp(8)))
            }, lp().margins(t = a.dp(14)))
            addView(primary, lp().margins(t = a.dp(16)))
            addView(termBox.apply {
                addView(HorizontalScrollView(a).apply {
                    addView(term.apply { setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10)) })
                    background = a.shape(Ui.p.bg, 14f)
                }, lp())
                addView(keys(), lp().margins(t = a.dp(8)))
            }, lp().margins(t = a.dp(14)))
            addView(a.hbox().apply {
                addView(a.button(tr("Detalhes"), Btn.Ghost) { showTerm = !showTerm; update() })
                addView(View(a), lp(0, 1, 1f))
                if (agent == "claude") addView(a.button(tr("Conta do Console"), Btn.Ghost) { a.openLogin(agent, listOf("--console")) })
                if (agent == "codex") addView(a.button(tr("Usar código"), Btn.Ghost) { a.openLogin(agent, listOf("--device-auth")) })
                addView(a.button(tr("Cancelar"), Btn.Ghost) { Logins.cancel(); dismiss() })
            }, lp().margins(t = a.dp(8)))
        }
        dialog.setContentView(ScrollView(a).apply { addView(content); layoutDirection = if (I18n.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR })
        dialog.setOnCancelListener { Logins.cancel() }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            attributes = attributes.apply { dimAmount = 0.5f; width = ViewGroup.LayoutParams.MATCH_PARENT }
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            decorView.setPadding(a.dp(8), 0, a.dp(8), a.dp(8))
        }
        if (choosingProvider) Thread {
            val list = runCatching { Agents.opencodeProviders(a) }.getOrDefault(emptyList())
            a.runOnUiThread { providers = list; update() }
        }.start()
        update()
    }

    fun show() = dialog.show()
    fun dismiss() { if (dialog.isShowing) dialog.dismiss(); if (a.login === this) a.login = null }

    private fun keys() = a.hbox().apply {
        for ((label, seq) in listOf("↑" to "\u001b[A", "↓" to "\u001b[B", "Enter" to "\r", "Esc" to "\u001b", tr("Espaço") to " ", "⌫" to "\u007f")) {
            addView(a.text(label, T.Label).apply {
                gravity = Gravity.CENTER; setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9))
                background = a.touchable(a.shape(Ui.p.surface2, 12f), 12f)
                onTap(haptic = true) { Logins.send(seq) }
            }, lp(WRAP).margins(r = a.dp(6)))
        }
    }

    /**
     * Abre no NAVEGADOR padrão, não em um app que reivindique o domínio (ex.: o app do ChatGPT
     * capturando auth.openai.com e quebrando o retorno para o CLI).
     */
    private fun openUrl(url: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        val browser = a.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            ?.takeIf { it != "android" }
            ?: a.packageManager.queryIntentActivities(probe, 0).firstOrNull()?.activityInfo?.packageName
        if (browser != null) i.setPackage(browser)
        runCatching { a.startActivity(i) }
            .recoverCatching { i.setPackage(null); a.startActivity(i) }
            .onFailure { Toast.makeText(a, tr("Nenhum navegador encontrado"), Toast.LENGTH_LONG).show() }
    }

    private fun clip(): String? = a.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(a)?.toString()?.trim()

    private fun paste() {
        val t = clip()
        if (!t.isNullOrEmpty()) { code.setText(t); code.setSelection(t.length) }
    }

    /** Ao voltar do navegador com um código/endereço copiado, já sugere o conteúdo. */
    fun onResumeCheckClipboard() {
        val s = Logins.current ?: return
        if (code.text.isNotEmpty() || codeRow.visibility != View.VISIBLE) return
        val t = clip() ?: return
        val wantsUrl = agent == "codex" && s.deviceCode == null
        if (wantsUrl && t.contains("/auth/callback")) { code.setText(t); return }
        if (s.state == LoginSession.State.WAITING_CODE && t.length in 12..600 && !t.contains(' ') && !t.startsWith("http")) {
            code.setText(t); code.setSelection(t.length)
        }
    }

    private fun field(hintText: String, secret: Boolean) {
        codeRow.visibility = View.VISIBLE
        if (code.hint?.toString() != hintText) {
            code.hint = hintText
            code.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
            code.typeface = Ui.mono
        }
    }

    fun update() {
        primary.removeAllViews()
        if (Logins.current?.state != LoginSession.State.DONE) step.leadingIcon(null)
        codeRow.visibility = View.GONE
        bar.visibility = View.GONE
        if (choosingProvider) { providerStep(); termBox.visibility = View.GONE; return }
        val s = Logins.current
        termBox.visibility = if (showTerm) View.VISIBLE else View.GONE
        if (s == null || s.spec.id != agent) { if (!closing) step.text = tr("Login cancelado."); return }
        term.text = s.term.screen()
        val u0 = s.url
        if (u0 != null && !s.urlOpened && (s.state == LoginSession.State.WAITING_BROWSER || s.state == LoginSession.State.WAITING_CODE)) {
            s.urlOpened = true; openUrl(u0)
        }
        when (s.state) {
            LoginSession.State.STARTING -> {
                val p = if (agent == "opencode") s.prompt() else null
                if (p != null) promptStep(p) else {
                    step.text = tr("Preparando o login oficial…"); hint.text = ""
                    bar.visibility = View.VISIBLE; bar.progress = -1f
                }
            }
            LoginSession.State.WAITING_BROWSER -> if (s.deviceCode != null) {
                val c = s.deviceCode!!
                step.text = tr("Digite este código na página da OpenAI:")
                hint.text = c + "\n\n" + tr("Ele vale por 15 minutos. Se a página disser que o login por código está desativado, ative \"Autorização por código de dispositivo\" nas configurações de segurança do ChatGPT.")
                primary.addView(a.button(tr("Copiar código e abrir página"), Btn.Primary) {
                    a.getSystemService(ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("code", c))
                    s.url?.let { openUrl(it) }
                })
                bar.visibility = View.VISIBLE; bar.progress = -1f
            } else {
                step.text = tr("Autorize o acesso na página oficial.")
                bar.visibility = View.VISIBLE; bar.progress = -1f
                s.url?.let { u -> primary.addView(a.button(tr("Abrir página de login"), Btn.Primary) { openUrl(u) }) }
                when {
                    agent == "codex" -> {
                        // Retorno ao CLI: o navegador chama http://localhost:1455/auth/callback. Se a página
                        // de retorno não abrir, o endereço dela pode ser colado aqui e o app entrega ao CLI.
                        hint.text = tr("Depois de autorizar, volte para cá: a conexão termina sozinha.") + "\n\n" +
                            tr("Se o navegador mostrar \"não foi possível acessar localhost\", copie o endereço da barra (começa com {0}) e cole abaixo.", "http://localhost:1455")
                        field("http://localhost:1455/auth/callback?code=…", false)
                        primary.addView(a.button(tr("Concluir com o endereço colado"), Btn.Tonal) { deliverCallback() }, lp().margins(t = a.dp(8)))
                    }
                    agent == "opencode" -> { hint.text = tr("Depois de autorizar, volte para cá. A conexão termina sozinha.") }
                    else -> { hint.text = tr("Depois de autorizar, copie o código mostrado e volte para cá."); field(tr("Cole o código aqui"), false) }
                }
                if (agent == "opencode") s.prompt()?.takeIf { it.options.isNotEmpty() || it.secret }?.let { promptStep(it) }
            }
            LoginSession.State.WAITING_CODE -> {
                step.text = tr("Cole o código de autorização.")
                hint.text = tr("Ele aparece na página depois que você autoriza o acesso.")
                field(tr("Cole o código aqui"), false)
                primary.addView(a.button(tr("Confirmar"), Btn.Primary) {
                    val c = code.text.toString().trim()
                    if (c.isEmpty()) { paste(); return@button }
                    Logins.submitCode(c); code.setText("")
                    step.text = tr("Verificando…")
                })
                s.url?.let { u -> primary.addView(a.button(tr("Abrir página de novo"), Btn.Ghost) { openUrl(u) }, lp(WRAP).margins(t = a.dp(6))) }
            }
            LoginSession.State.DONE -> {
                step.text = tr("Conectado"); step.leadingIcon(Icon.CHECK, Ui.p.success, 18, 6); step.setTextColor(Ui.p.success)
                hint.text = tr("{0} já pode trabalhar com a sua conta.", spec.name)
                if (!closing) { closing = true; step.postDelayed({ Logins.cancel(); dismiss(); a.goToTasks() }, 1300) }
            }
            LoginSession.State.FAILED -> {
                step.text = tr("Não foi possível entrar."); step.setTextColor(Ui.p.danger)
                hint.text = (s.error ?: tr("Tente novamente.")) + hintFor(s.error)
                primary.addView(a.button(tr("Tentar de novo"), Btn.Primary) { a.openLogin(agent) })
                if (agent == "codex") primary.addView(a.button(tr("Entrar com código de dispositivo"), Btn.Tonal) { a.openLogin(agent, listOf("--device-auth")) }, lp().margins(t = a.dp(8)))
            }
        }
    }

    /** Dica prática conforme a mensagem real do CLI. */
    private fun hintFor(err: String?): String {
        val e = err?.lowercase() ?: return ""
        return when {
            "device code" in e || "device_code" in e -> "\n\n" + tr("Ative o login por código de dispositivo nas configurações de segurança do ChatGPT, ou use o login pelo navegador.")
            "state" in e && "mismatch" in e -> "\n\n" + tr("O retorno veio de um login anterior. Toque em \"Tentar de novo\" e use apenas a página aberta agora.")
            "error sending request" in e || "dns" in e || "connect" in e -> "\n\n" + tr("Falha de rede ao falar com a OpenAI. Verifique a conexão e tente de novo.")
            "401" in e || "unauthorized" in e -> "\n\n" + tr("A OpenAI recusou o código (expirado ou já usado). Tente de novo.")
            else -> ""
        }
    }

    /** Entrega ao servidor local do Codex o endereço de retorno colado pelo usuário. */
    private fun deliverCallback() {
        val raw = code.text.toString().trim().ifEmpty { clip() ?: "" }
        val i = raw.indexOf("/auth/callback")
        if (i < 0) { Toast.makeText(a, tr("Cole o endereço que começa com {0}", "http://localhost:1455/auth/callback"), Toast.LENGTH_LONG).show(); return }
        step.text = tr("Entregando ao Codex…")
        Thread {
            val r = runCatching {
                val c = URL("http://127.0.0.1:1455" + raw.substring(i)).openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 30000
                val code = c.responseCode
                val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
                if (code < 400) null else tr("o Codex respondeu {0}: {1}", code, body.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim().take(160))
            }.getOrElse { tr("o Codex não está mais esperando ({0}). Toque em Tentar de novo.", it.message) }
            a.runOnUiThread { if (r != null) { step.text = tr("Não foi possível concluir: {0}", r) }; update() }
        }.start()
    }

    // ───────────── OpenCode nativo ─────────────

    private fun providerStep() {
        step.text = tr("Escolha o provedor")
        hint.text = tr("Assinaturas (ChatGPT, Copilot) entram pelo navegador; outros pedem uma chave de API.")
        val list = providers
        if (list == null) { bar.visibility = View.VISIBLE; bar.progress = -1f; return }
        if (list.isEmpty()) {
            hint.text = tr("Não foi possível ler os provedores do OpenCode. Verifique a conexão.")
            primary.addView(a.button(tr("Abrir o assistente do OpenCode"), Btn.Tonal) { choosingProvider = false; Logins.start(a, agent); showTerm = true; update() })
            return
        }
        val search = EditText(a).apply {
            hint = tr("Buscar (ex.: {0})", "deepseek, groq, openrouter"); setHintTextColor(Ui.p.muted); setTextColor(Ui.p.text); textSize = 14f
            setSingleLine(); background = a.shape(Ui.p.surface2, 14f); setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
            setText(providerFilter); setSelection(providerFilter.length)
        }
        val box = a.vbox()
        fun fill() {
            box.removeAllViews()
            val f = providerFilter.lowercase()
            val shown = list.filter { f.isEmpty() || it.name.lowercase().contains(f) || it.id.contains(f) }.take(if (f.isEmpty()) 12 else 40)
            for (p in shown) box.addView(a.hbox(12, 10).apply {
                background = a.touchable(a.shape(Ui.p.surface2, 14f), 14f)
                addView(a.text(p.name, T.Body), lp(0, WRAP, 1f))
                addView(a.text(if (p.connected) tr("conectado") else p.id, T.Caption, if (p.connected) Ui.p.success else Ui.p.muted))
                onTap(haptic = true) { choosingProvider = false; Logins.start(a, agent, listOf("-p", p.id)); update() }
            }, lp().margins(t = a.dp(6)))
            if (shown.isEmpty()) box.addView(a.text(tr("Nenhum provedor encontrado."), T.Caption, Ui.p.muted), lp().margins(t = a.dp(8)))
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) { providerFilter = e.toString(); fill() }
        })
        primary.addView(search)
        primary.addView(box)
        fill()
    }

    /** Pergunta do assistente do OpenCode como controle nativo: lista de opções ou campo (chave com colar). */
    private fun promptStep(p: LoginSession.Prompt) {
        step.text = p.question.replace("Enter your API key", tr("Cole sua chave de API")).replace("Login method", tr("Como entrar?"))
            .replace("Select GitHub deployment type", tr("Tipo de conta do GitHub"))
        bar.visibility = View.GONE
        if (p.options.isNotEmpty()) {
            hint.text = ""
            for ((i, o) in p.options.withIndex()) primary.addView(a.hbox(14, 12).apply {
                background = a.touchable(a.shape(if (i == p.selected) Ui.p.tint(Ui.p.accent, 0x1C) else Ui.p.surface2, 14f), 14f)
                addView(a.text(o.replace("Manually enter API Key", tr("Digitar chave de API")), T.Body), lp(0, WRAP, 1f))
                onTap(haptic = true) {
                    val d = i - p.selected
                    val arrows = (if (d > 0) "\u001b[B" else "\u001b[A").repeat(kotlin.math.abs(d))
                    Logins.send(arrows); primary.postDelayed({ Logins.send("\r") }, 150)
                    step.text = "…"
                }
            }, lp().margins(t = a.dp(6)))
        } else {
            hint.text = if (p.secret) tr("A chave fica salva só neste aparelho, no arquivo de credenciais do próprio OpenCode.") else ""
            field(if (p.secret) tr("Cole a chave aqui") else tr("Digite e confirme"), p.secret)
            if (lastPromptKey != p.question) { code.setText(""); lastPromptKey = p.question }
            primary.addView(a.button(tr("Confirmar"), Btn.Primary) {
                val v = code.text.toString().trim()
                if (v.isEmpty()) { paste(); return@button }
                Logins.send(v); primary.postDelayed({ Logins.send("\r") }, 120)
                code.setText(""); step.text = tr("Salvando…")
            })
        }
    }
}
