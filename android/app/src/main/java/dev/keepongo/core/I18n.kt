// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import java.text.NumberFormat
import java.util.Locale

/**
 * Localização centralizada do KeepOnGo (0.7.6).
 *
 * - O texto-fonte da interface é o português brasileiro, escrito no próprio código e envolvido em [tr]/[trn].
 *   Ele é também a chave de busca (estilo gettext). Assim o código continua legível e o pt-BR não precisa de arquivo.
 * - Cada idioma tem um catálogo `assets/i18n/<tag>.tsv` (`chave<TAB>tradução`). Só o idioma ativo e o inglês
 *   (fallback) são carregados, sob demanda, sem bibliotecas nem serviços externos.
 * - Plurais seguem as categorias CLDR (`chave#one`, `chave#few`…); veja [pluralCategory].
 * - Não depende de Context: o núcleo, o serviço e os testes na JVM usam a mesma API.
 * - Nunca traduz conteúdo de usuários, respostas de agentes, saídas de ferramentas, comandos ou identificadores.
 */
object I18n {
    data class Lang(val tag: String, val native: String, val rtl: Boolean = false)

    /** Os dez idiomas com mais falantes totais (Ethnologue 2026), em seus próprios nomes. */
    val LANGS = listOf(
        Lang("en", "English"), Lang("zh-Hans", "简体中文"), Lang("hi", "हिन्दी"), Lang("es", "Español"),
        Lang("ar", "العربية", rtl = true), Lang("fr", "Français"), Lang("bn", "বাংলা"), Lang("pt-BR", "Português"),
        Lang("id", "Bahasa Indonesia"), Lang("ur", "اردو", rtl = true),
    )
    const val SOURCE = "pt-BR"
    const val FALLBACK = "en"
    const val SYSTEM = "system"

    /** Lê o conteúdo de um catálogo (assets no app, arquivo nos testes). null = inexistente. */
    @Volatile var loader: (String) -> String? = { null }

    @Volatile var lang: String = FALLBACK; private set
    @Volatile private var table: Map<String, String> = emptyMap()
    @Volatile private var fallback: Map<String, String>? = null

    /**
     * Idioma efetivo: a preferência salva, se for um idioma suportado. Sem preferência (ou "Idioma do sistema"),
     * o primeiro idioma do Android que tenha tradução; se nenhum tiver, inglês.
     */
    fun resolve(pref: String?, system: List<Locale>): String {
        if (pref != null && pref != SYSTEM && LANGS.any { it.tag == pref }) return pref
        for (l in system) match(l)?.let { return it }
        return FALLBACK
    }

    /** Correspondência de uma localidade do sistema com um idioma suportado. */
    fun match(l: Locale): String? = when (l.language) {
        "en" -> "en"; "hi" -> "hi"; "es" -> "es"; "ar" -> "ar"; "fr" -> "fr"; "bn" -> "bn"; "id", "in" -> "id"; "ur" -> "ur"
        "pt" -> "pt-BR" // único português disponível (texto de origem)
        // Só chinês simplificado: tradicional (Hant, TW, HK, MO) não é suportado e cai para o próximo idioma
        "zh" -> if (l.script == "Hant" || (l.script.isEmpty() && l.country in setOf("TW", "HK", "MO"))) null else "zh-Hans"
        else -> null
    }

    fun set(tag: String) {
        lang = if (LANGS.any { it.tag == tag }) tag else FALLBACK
        table = if (lang == SOURCE) emptyMap() else parse(loader(lang))
        if (lang != FALLBACK && fallback == null) fallback = parse(loader(FALLBACK))
    }

    fun locale(tag: String = lang): Locale = Locale.forLanguageTag(tag)
    val rtl get() = LANGS.firstOrNull { it.tag == lang }?.rtl == true

    /** Tradução de um texto da interface; `{0}`, `{1}`… são substituídos pelos argumentos. */
    fun tr(src: String, vararg args: Any?): String = fill(lookup(src) ?: src, args)

    /** Plural: [n] escolhe a forma (CLDR) e entra como `{0}` formatado conforme a localidade. */
    fun trn(n: Long, one: String, other: String, vararg args: Any?): String {
        val cat = pluralCategory(lang, n)
        val s = if (lang == SOURCE) (if (cat == "one") one else other)
        else table["$other#$cat"] ?: table["$other#other"]
            ?: fallback?.let { f -> f["$other#${pluralCategory(FALLBACK, n)}"] ?: f["$other#other"] }
            ?: (if (n == 1L) one else other)
        return fill(s, arrayOf(num(n), *args))
    }

    private fun lookup(src: String): String? =
        if (lang == SOURCE) null else table[src] ?: fallback?.get(src)

    /** Número com separadores e algarismos da localidade. */
    fun num(n: Number): String = NumberFormat.getInstance(locale()).format(n)
    fun dec(v: Double, digits: Int): String = NumberFormat.getInstance(locale()).apply {
        minimumFractionDigits = digits; maximumFractionDigits = digits
    }.format(v)

    private fun fill(s: String, args: Array<out Any?>): String {
        if (args.isEmpty() || !s.contains('{')) return s
        var r = s
        for ((i, a) in args.withIndex()) r = r.replace("{$i}", a?.toString() ?: "")
        return r
    }

    /** Catálogo TSV: `chave<TAB>valor`; `\n` e `\t` escapados; linhas com # no início são comentários. */
    fun parse(text: String?): Map<String, String> {
        if (text == null) return emptyMap()
        val m = HashMap<String, String>(1024)
        for (line in text.lineSequence()) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val t = line.indexOf('\t'); if (t <= 0) continue
            m[unescape(line.substring(0, t))] = unescape(line.substring(t + 1))
        }
        return m
    }
    fun unescape(s: String) = if (!s.contains('\\')) s else s.replace("\\n", "\n").replace("\\t", "\t")

    /** Regras de plural CLDR para números inteiros, nos dez idiomas suportados. */
    fun pluralCategory(tag: String, n: Long): String = when (tag.substringBefore('-')) {
        "zh", "id" -> "other"
        "ar" -> when {
            n == 0L -> "zero"; n == 1L -> "one"; n == 2L -> "two"
            n % 100 in 3..10 -> "few"; n % 100 in 11..99 -> "many"; else -> "other"
        }
        "fr", "hi", "bn" -> if (n == 0L || n == 1L) "one" else "other" // CLDR: i = 0,1 (fr) / n = 0..1 (hi, bn)
        "pt" -> if (n == 1L) "one" else "other" // pt-BR usual: "0 conversas" (o CLDR de pt trata 0 como singular)
        "es" -> if (n == 1L) "one" else if (n != 0L && n % 1_000_000 == 0L) "many" else "other"
        else -> if (n == 1L) "one" else "other" // en, ur
    }
}

fun tr(src: String, vararg args: Any?) = I18n.tr(src, *args)
fun trn(n: Number, one: String, other: String, vararg args: Any?) = I18n.trn(n.toLong(), one, other, *args)

/** Marca um texto-fonte declarado longe da exibição (traduzido depois com [tr]); só para a extração/testes. */
fun mark(src: String) = src
