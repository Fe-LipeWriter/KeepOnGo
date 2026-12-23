// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import dev.keepongo.core.CrashLog
import dev.keepongo.core.I18n
import java.util.Locale

/** Captura de falhas o mais cedo possível e idioma da interface (antes de qualquer Activity/Service). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Lang.init(this)
    }
}

/**
 * Idioma da interface (0.7.6): preferência salva em "ui"/"lang" ("system" ou ausente = idioma do Android).
 * Aplica o catálogo de textos e a localidade (direção RTL, formatos) aos Contexts do app.
 */
object Lang {
    private const val PREFS = "ui"; private const val KEY = "lang"
    @Volatile private var ready = false

    fun init(c: Context) {
        val app = c.applicationContext ?: c
        I18n.loader = { tag -> runCatching { app.assets.open("i18n/$tag.tsv").bufferedReader().use { it.readText() } }.getOrNull() }
        I18n.set(I18n.resolve(pref(app), systemLocales()))
        ready = true
    }

    fun pref(c: Context): String? = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    /** Salva a escolha ("system" ou uma tag) e aplica o catálogo; a Activity se recria para redesenhar. */
    fun choose(c: Context, tag: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
        I18n.set(I18n.resolve(tag, systemLocales()))
    }

    /** Idiomas do Android (a lista inteira, em ordem de preferência), independente do que o app aplicou. */
    fun systemLocales(): List<Locale> {
        val l = Resources.getSystem().configuration.locales
        return (0 until l.size()).map { l[it] }
    }

    /** Context com a localidade do app (textos do sistema, direção RTL e formatos coerentes com a interface). */
    /**
     * Sobreposição de configuração só com idioma e direção (delta). NÃO copia a configuração inteira:
     * uma cópia congelaria screenWidthDp/HeightDp/orientation do momento da criação e a Activity, que trata
     * rotação e multijanela em onConfigurationChanged, nunca mais veria as dimensões reais (regressão 0.7.6).
     */
    fun overrides(base: Context): Configuration {
        if (!ready) init(base)
        val loc = I18n.locale()
        return Configuration().apply { setLocale(loc); setLayoutDirection(loc) }
    }
}
