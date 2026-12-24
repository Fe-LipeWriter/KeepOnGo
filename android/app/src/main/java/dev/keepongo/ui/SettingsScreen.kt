// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.keepongo.Lang
import dev.keepongo.core.*

/**
 * Configurações do KeepOnGo (0.7.6), abertas pela engrenagem.
 * A) Idioma: "Idioma do sistema" + os dez idiomas em seus próprios nomes.
 * B) Execução contínua: bateria, notificações, retomada automática e orientação do fabricante
 *    (transferidos da aba Agentes; mesmas preferências: "prefs"/"auto_resume").
 * C) Sobre: nome e versão lidos dos metadados do pacote instalado (nada fixo no código).
 * Em uma coluna rolável com largura máxima legível: funciona em pé, deitado, tablet e multijanela.
 */
class SettingsScreen(private val a: MainActivity) : Overlay {
    private val prefs = a.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private val langBox = a.vbox()
    private val bgBox = a.vbox()
    private val back = IconView(a, Icon.BACK, Ui.p.text, 24).apply {
        background = a.touchable(null, 999f); contentDescription = tr("Voltar")
        onTap { a.closeSettings() }
    }

    override val view: View = a.vbox().apply {
        addView(a.hbox(8, 8).apply {
            addView(back, LinearLayout.LayoutParams(a.dp(44), a.dp(44)))
            addView(a.text(tr("Configurações"), T.Title, lines = 1), lp(0, WRAP, 1f).margins(l = a.dp(6)))
        })
        addView(ScrollView(a).apply {
            isFillViewport = true
            addView(FrameLayout(a).apply {
                // Coluna centralizada com largura máxima (telas largas não esticam os textos)
                addView(a.vbox(16, 0).apply {
                    setPadding(a.dp(16), a.dp(4), a.dp(16), a.dp(28))
                    addView(section(Icon.GLOBE, tr("Idioma")))
                    addView(langBox)
                    addView(section(Icon.BATTERY, tr("Execução contínua")), lp().margins(t = a.dp(22)))
                    addView(bgBox)
                    addView(section(Icon.INFO, tr("Sobre")), lp().margins(t = a.dp(22)))
                    addView(about())
                }, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_HORIZONTAL).apply { width = MATCH })
                addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
                    if (r - l != or - ol) v.post {
                        val max = a.dp(640); val child = (v as FrameLayout).getChildAt(0)
                        val lpc = child.layoutParams as FrameLayout.LayoutParams
                        val w = if (v.width > max) max else MATCH
                        if (lpc.width != w) { lpc.width = w; child.layoutParams = lpc }
                    }
                }
            })
        }, lp(h = 0, weight = 1f))
    }

    /** Celular: tela inteira com "voltar"; telas largas: painel central (a lista lateral continua visível). */
    override fun setChrome(spec: PaneSpec) { back.visibility = View.VISIBLE }

    override fun update() {
        bindLanguages()
        bindBackground()
    }

    private fun section(icon: Icon, title: String) = a.text(title, T.Headline).apply {
        leadingIcon(icon, Ui.p.accent, 18, 8)
        setPaddingRelative(a.dp(4), a.dp(8), 0, a.dp(8))
    }

    // ───────────── A) idioma ─────────────

    private fun bindLanguages() {
        langBox.removeAllViews()
        val pref = Lang.pref(a) ?: I18n.SYSTEM
        val c = a.card(6, 6)
        val sys = I18n.resolve(null, Lang.systemLocales())
        val sysName = I18n.LANGS.first { it.tag == sys }.native
        c.addView(option(tr("Idioma do sistema"), tr("Atualmente: {0}", sysName), pref == I18n.SYSTEM, null) { choose(I18n.SYSTEM) })
        for (l in I18n.LANGS) {
            c.addView(View(a).apply { setBackgroundColor(Ui.p.outline) }, LinearLayout.LayoutParams(MATCH, 1).margins(l = a.dp(14), r = a.dp(14)))
            c.addView(option(l.native, null, pref == l.tag, l) { choose(l.tag) })
        }
        langBox.addView(c)
        langBox.addView(a.text(tr("Os agentes respondem no idioma em que você escrever; esta opção muda só a interface."),
            T.Caption, Ui.p.muted), lp().margins(a.dp(4), a.dp(8), a.dp(4), 0))
    }

    /** Linha de idioma: nome no próprio idioma (com a direção da sua escrita) e marca de seleção. */
    private fun option(title: String, sub: String?, selected: Boolean, lang: I18n.Lang?, f: () -> Unit) = a.hbox(14, 10).apply {
        minimumHeight = a.dp(48)
        background = a.touchable(if (selected) a.shape(Ui.p.tint(Ui.p.accent, 0x1C), 12f) else null, 12f)
        addView(a.vbox().apply {
            addView(a.text(title, T.Body, if (selected) Ui.p.text else Ui.p.text, lines = 1).apply {
                if (selected) typeface = Ui.medium
                if (lang != null) textLocale = I18n.locale(lang.tag) // fontes certas para cada escrita (ex.: chinês simplificado)
            })
            if (sub != null) addView(a.text(sub, T.Caption, Ui.p.muted, lines = 1), lp().margins(t = a.dp(2)))
        }, lp(0, WRAP, 1f))
        addView(IconView(a, Icon.CHECK, Ui.p.accent, 18).apply { visibility = if (selected) View.VISIBLE else View.INVISIBLE },
            LinearLayout.LayoutParams(a.dp(24), a.dp(24)))
        contentDescription = title + if (selected) " · " + tr("selecionado") else ""
        onTap(haptic = true) { if (!selected) f() }
    }

    private fun choose(tag: String) = a.applyLanguage(tag)

    // ───────────── B) execução contínua ─────────────

    private fun bindBackground() {
        bgBox.removeAllViews()
        val c = a.card(16, 14)
        val pm = a.getSystemService(PowerManager::class.java)
        val battery = pm.isIgnoringBatteryOptimizations(a.packageName)
        val notif = Build.VERSION.SDK_INT < 33 ||
            a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        c.addView(check(tr("Bateria sem restrições"), tr("Os agentes seguem com a tela bloqueada"), battery, tr("Permitir")) {
            a.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}")))
        })
        c.addView(check(tr("Notificações"), tr("Progresso, conclusões e retomadas"), notif, tr("Ativar")) {
            a.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName))
        }, lp().margins(t = a.dp(12)))
        c.addView(check(tr("Retomar tarefas interrompidas"), tr("Se o sistema encerrar um agente, ele continua sozinho"),
            prefs.getBoolean("auto_resume", true), null, toggle = { v -> prefs.edit().putBoolean("auto_resume", v).apply() }),
            lp().margins(t = a.dp(12)))
        // Instrução específica só para o fabricante identificado; nos demais, orientação genérica (sem coleta de dados)
        val tip = VendorTips.forDevice(Build.MANUFACTURER, Build.BRAND)
        c.addView(a.text(tip.text, T.Caption, Ui.p.muted), lp().margins(t = a.dp(14)))
        c.addView(a.button(tr("Abrir ajustes do app"), Btn.Tonal) {
            runCatching { a.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}"))) }
        }, lp(WRAP).margins(t = a.dp(10)))
        bgBox.addView(c)
    }

    private fun check(title: String, sub: String, ok: Boolean, action: String?, toggle: ((Boolean) -> Unit)? = null, f: () -> Unit = {}) =
        a.hbox().apply {
            addView(IconView(a, if (ok) Icon.CHECK else Icon.ALERT, if (ok) Ui.p.success else Ui.p.warn, 18).apply {
                background = a.shape(Ui.p.tint(if (ok) Ui.p.success else Ui.p.warn, 0x22), 999f)
            }, LinearLayout.LayoutParams(a.dp(32), a.dp(32)))
            addView(a.vbox().apply {
                addView(a.text(title, T.Label)); addView(a.text(sub, T.Caption, Ui.p.muted), lp().margins(t = a.dp(2)))
            }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(8)))
            when {
                toggle != null -> addView(Switch(a).apply { isChecked = ok; setOnCheckedChangeListener { _, v -> toggle(v); update() } })
                !ok && action != null -> addView(a.button(action, Btn.Tonal, f))
            }
        }

    // ───────────── C) sobre ─────────────

    private fun about() = a.card(16, 14).apply {
        val info = runCatching { a.packageManager.getPackageInfo(a.packageName, 0) }.getOrNull()
        addView(a.hbox().apply {
            addView(IconView(a, Icon.LOGO, Ui.p.accent, 22), LinearLayout.LayoutParams(a.dp(28), a.dp(28)))
            addView(a.text("KeepOnGo", T.Label), lp(0, WRAP, 1f).margins(l = a.dp(8)))
            // Versão do pacote instalado (versionName/versionCode do manifesto gerado no build)
            addView(a.text(info?.let { tr("Versão {0}", it.versionName ?: "?") } ?: "", T.Caption, Ui.p.muted).apply {
                textDirection = View.TEXT_DIRECTION_LOCALE
            })
        })
        // Licença do projeto e avisos de terceiros (textos em assets/licenses, mostrados sem tradução)
        addView(a.text(tr("Código aberto sob a licença {0}.", "Apache-2.0"), T.Caption, Ui.p.muted), lp().margins(t = a.dp(10)))
        addView(a.text(tr("Licenças de terceiros"), T.Label, Ui.p.accent).apply {
            minHeight = a.dp(40); gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(0, a.dp(6), a.dp(8), a.dp(6))
            background = a.touchable(null, 12f)
            onTap { licenses() }
        }, lp(WRAP).margins(t = a.dp(4)))
    }

    private fun licenses() {
        val files = runCatching { a.assets.list("licenses")?.sorted().orEmpty() }.getOrDefault(emptyList())
            .sortedBy { if (it == "NOTICES.txt") "" else it }
        if (files.isEmpty()) return
        Modal.choose(a, tr("Licenças de terceiros"), tr("Componentes incluídos no aplicativo e seus termos."),
            files.map { Modal.Choice(it.removeSuffix(".txt"), icon = Icon.INFO) }) { i ->
            val body = runCatching { a.assets.open("licenses/" + files[i]).bufferedReader().use { it.readText() } }.getOrDefault("")
            Modal.message(a, files[i].removeSuffix(".txt"), body, mono = true)
        }
    }
}
