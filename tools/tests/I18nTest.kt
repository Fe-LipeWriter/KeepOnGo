// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes de internacionalização (0.7.6), na JVM, sem Android.
// uso: kotlinc tools/tests/I18nTest.kt android/app/src/main/java/dev/keepongo/core/{I18n,RowGeometry,Adaptive,Model,Attachments,QuotaModel}.kt -cp ~/.kogsdk/json.jar -include-runtime -d /tmp/i18n.jar && java -cp /tmp/i18n.jar:~/.kogsdk/json.jar I18nTestKt
// Lê os catálogos de android/app/src/main/assets/i18n e os textos-fonte do código (mesma regra de tools/i18n_extract.py).
import dev.keepongo.core.*
import java.io.File
import java.util.Locale

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

val ROOT = File(".")
val ASSETS = File(ROOT, "android/app/src/main/assets/i18n")
val SRC = File(ROOT, "android/app/src/main/java")

fun unq(s: String) = s.replace("\\\"", "\"").replace("\\n", "\n").replace("\\t", "\t").replace("\\$", "$").replace("\\\\", "\\")

/** Textos-fonte: tr("…"), mark("…") e trn(n, "um", "vários"). */
fun extract(): Pair<Set<String>, Map<String, String>> {
    val lit = "\"((?:[^\"\\\\]|\\\\.)*)\""
    val keys = HashSet<String>(); val plurals = HashMap<String, String>()
    SRC.walkTopDown().filter { it.name.endsWith(".kt") }.forEach { f ->
        val s = f.readText()
        Regex("""\b(?:tr|mark)\(\s*$lit""").findAll(s).forEach { keys += unq(it.groupValues[1]) }
        Regex("""\btrn\([^,()]*(?:\([^()]*\))?[^,()]*,\s*$lit\s*,\s*$lit""").findAll(s).forEach { plurals[unq(it.groupValues[2])] = unq(it.groupValues[1]) }
    }
    return keys to plurals
}

val CATS = mapOf("en" to listOf("one", "other"), "es" to listOf("one", "many", "other"), "fr" to listOf("one", "many", "other"),
    "zh-Hans" to listOf("other"), "hi" to listOf("one", "other"), "ar" to listOf("zero", "one", "two", "few", "many", "other"),
    "bn" to listOf("one", "other"), "id" to listOf("other"), "ur" to listOf("one", "other"))

fun ph(s: String) = Regex("""\{\d}""").findAll(s).map { it.value }.toSortedSet()

fun main() {
    I18n.loader = { tag -> File(ASSETS, "$tag.tsv").takeIf { it.isFile }?.readText() }

    // ── Detecção automática e fallback ─────────────────────────────────────────────
    fun sys(vararg tags: String) = tags.map { Locale.forLanguageTag(it) }
    check("sem preferência + Android em pt-BR → pt-BR", I18n.resolve(null, sys("pt-BR")) == "pt-BR")
    check("pt-PT (sem catálogo próprio) → pt-BR", I18n.resolve(null, sys("pt-PT")) == "pt-BR")
    check("Android em alemão (não suportado) → inglês", I18n.resolve(null, sys("de-DE")) == "en")
    check("lista do sistema: alemão, francês → francês (1º suportado)", I18n.resolve(null, sys("de-DE", "fr-CA")) == "fr")
    check("zh-CN e zh-Hans-SG → zh-Hans", I18n.resolve(null, sys("zh-CN")) == "zh-Hans" && I18n.resolve(null, sys("zh-Hans-SG")) == "zh-Hans")
    check("chinês tradicional (zh-TW, zh-Hant) não vira simplificado → inglês", I18n.resolve(null, sys("zh-TW")) == "en" && I18n.resolve(null, sys("zh-Hant-HK")) == "en")
    check("indonésio com código legado \"in\" → id", I18n.match(Locale("in", "ID")) == "id")
    check("árabe, urdu, hindi, bengali, espanhol (variantes regionais)", I18n.resolve(null, sys("ar-EG")) == "ar" && I18n.resolve(null, sys("ur-PK")) == "ur" &&
        I18n.resolve(null, sys("hi-IN")) == "hi" && I18n.resolve(null, sys("bn-BD")) == "bn" && I18n.resolve(null, sys("es-MX")) == "es")
    check("lista vazia → inglês", I18n.resolve(null, emptyList()) == "en")
    // ── Persistência da preferência / migração ─────────────────────────────────────
    check("preferência salva tem prioridade sobre o sistema", I18n.resolve("ar", sys("pt-BR")) == "ar")
    check("\"Idioma do sistema\" segue o Android", I18n.resolve(I18n.SYSTEM, sys("es-ES")) == "es")
    check("preferência inválida/antiga → idioma do sistema", I18n.resolve("xx", sys("fr-FR")) == "fr")
    check("migração 0.7.5 → 0.7.6: sem chave salva = idioma do sistema (pt-BR mantém a interface)", I18n.resolve(null, sys("pt-BR")) == "pt-BR")
    val app = File(SRC, "dev/keepongo/App.kt").readText()
    check("preferência persistida em SharedPreferences \"ui\"/\"lang\"", app.contains("PREFS = \"ui\"") && app.contains("KEY = \"lang\"") && app.contains(".putString(KEY, tag)"))
    val settings = File(SRC, "dev/keepongo/ui/SettingsScreen.kt").readText()
    check("execução contínua usa as MESMAS preferências de antes (prefs/auto_resume)", settings.contains("getSharedPreferences(\"prefs\"") && settings.contains("getBoolean(\"auto_resume\", true)"))
    check("controles de execução contínua saíram da aba Agentes", !File(SRC, "dev/keepongo/ui/AgentsScreen.kt").readText().contains("auto_resume"))
    check("versão na tela Sobre vem do pacote (sem número fixo)", settings.contains("getPackageInfo(a.packageName") && !Regex("""\d+\.\d+\.\d+""").containsMatchIn(settings.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }.joinToString("\n")))
    check("os dez idiomas em seus próprios nomes", I18n.LANGS.map { it.native } == listOf("English", "简体中文", "हिन्दी", "Español", "العربية", "Français", "বাংলা", "Português", "Bahasa Indonesia", "اردو"))

    // ── Completude dos catálogos ───────────────────────────────────────────────────
    val (keys, plurals) = extract()
    check("textos-fonte extraídos (${keys.size} textos, ${plurals.size} plurais)", keys.size > 400 && plurals.size >= 7)
    for (l in I18n.LANGS.map { it.tag }.filter { it != I18n.SOURCE }) {
        val f = File(ASSETS, "$l.tsv")
        if (!f.isFile) { check("catálogo $l existe", false); continue }
        val m = I18n.parse(f.readText())
        val missing = keys.filter { it !in m }
        val badPh = keys.filter { it in m && ph(it) != ph(m.getValue(it)) }
        val missingPl = plurals.keys.flatMap { k -> CATS.getValue(l).map { c -> "$k#$c" } }.filter { it !in m }
        val empty = m.filterValues { it.isBlank() }.keys
        val stale = m.keys.filter { k -> k.substringBefore('#') !in keys && k.substringBefore('#') !in plurals.keys }
        check("$l: todos os textos traduzidos" + if (missing.isEmpty()) "" else " — faltam ${missing.size}: ${missing.take(3)}", missing.isEmpty())
        check("$l: marcadores {0}/{1} preservados" + if (badPh.isEmpty()) "" else " — ${badPh.take(3)}", badPh.isEmpty())
        check("$l: plurais com todas as categorias CLDR ${CATS[l]}" + if (missingPl.isEmpty()) "" else " — ${missingPl.take(3)}", missingPl.isEmpty())
        check("$l: sem traduções vazias nem chaves obsoletas" + if (empty.isEmpty() && stale.isEmpty()) "" else " — ${empty.take(2)} ${stale.take(2)}", empty.isEmpty() && stale.isEmpty())
    }
    // Termos que NÃO podem ser traduzidos (marcas, comandos, caminhos)
    I18n.set("zh-Hans")
    check("marcas e comandos preservados (OpenCode, pkg, localhost)", tr("Abrir o assistente do OpenCode").contains("OpenCode") &&
        tr("Instale só o que seus projetos usam. Os agentes também podem instalar sozinhos com o comando {0} (ex.: {1}).", "pkg", "pkg install python").contains("pkg install python"))
    check("texto desconhecido (mensagem de agente) passa intacto", tr("Agent output: build OK ✓") == "Agent output: build OK ✓")

    // ── Pluralização e formatação ──────────────────────────────────────────────────
    I18n.set("ar")
    val ar = (listOf(0, 1, 2, 3, 11, 100)).map { trn(it, "{0} conversa", "{0} conversas") }
    check("árabe: 6 formas distintas (0, 1, 2, 3–10, 11–99, 100)", ar.toSet().size == 6)
    check("árabe: números com a localidade (${I18n.num(1234567)})", I18n.num(1234567).isNotEmpty() && I18n.rtl)
    I18n.set("fr"); check("francês: 0 e 1 no singular, 2 no plural", trn(0, "{0} conversa", "{0} conversas") == "0 conversation" && trn(2, "{0} conversa", "{0} conversas") == "2 conversations")
    check("francês: separador de milhar da localidade", I18n.num(12345).replace('\u202F', ' ').replace('\u00A0', ' ') == "12 345")
    I18n.set("en"); check("inglês: 1 file / 3 files", trn(1, "{0} arquivo", "{0} arquivos") == "1 file" && trn(3, "{0} arquivo", "{0} arquivos") == "3 files")
    check("inglês: 1,234 e decimal 2.5", I18n.num(1234) == "1,234" && I18n.dec(2.5, 1) == "2.5")
    I18n.set("pt-BR"); check("pt-BR (texto-fonte): 0 conversas, 1 conversa", trn(0, "{0} conversa", "{0} conversas") == "0 conversas" && trn(1, "{0} conversa", "{0} conversas") == "1 conversa")
    check("pt-BR: decimal com vírgula (2,5 MB)", Attachments.human(2_621_440) == "2,5 MB")
    I18n.set("zh-Hans"); check("chinês: sem plural (forma única)", trn(1, "{0} arquivo", "{0} arquivos") == "1 个文件" && trn(5, "{0} arquivo", "{0} arquivos") == "5 个文件")
    I18n.set("es"); check("tempo relativo traduzido (há 5 min → hace 5 min)", QuotaLogic.formatAge(1_000, 301_000) == "hace 5 min")
    I18n.set("en"); check("renovação de cota traduzida", QuotaLogic.formatReset(65_000L, 0L) == "renews in 1 min")
    check("rótulo de janela de cota traduzido só na exibição (dado salvo em pt)", QuotaLogic.displayLabel(QuotaWindow("weekly", "Semanal", 1.0)) == "Weekly" &&
        QuotaLogic.displayLabel(QuotaWindow("x-prov", "Gemini Models", 1.0)) == "Gemini Models")
    check("erro de cota: texto do app traduzido, detalhe HTTP intacto", QuotaLogic.displayError("Cota indisponível (HTTP 503)") == "Quota unavailable (HTTP 503)")
    I18n.set("hi"); check("hindi carregado sob demanda e com fallback inglês disponível", tr("Configurações") == "सेटिंग्स")

    // ── RTL ───────────────────────────────────────────────────────────────────────
    I18n.set("ur"); check("urdu e árabe são RTL; os demais não", I18n.rtl && run { I18n.set("ar"); I18n.rtl } && run { I18n.set("hi"); !I18n.rtl })
    val w = 1000; val b = 120; val gap = 16
    val g = RowGeometry.compute(w, b, b, gap)
    val ltr = listOf(g.leadingLeft to b, g.fieldLeft to g.fieldWidth, g.trailingLeft to b)
    val rtl = ltr.map { (l, wd) -> RowGeometry.mirror(l, wd, w) to wd }
    check("compositor RTL: anexo à direita, envio à esquerda", rtl[0].first == w - b && rtl[2].first == 0)
    check("compositor RTL: sem sobreposição e dentro dos limites", rtl.sortedBy { it.first }.zipWithNext().all { (x, y) -> x.first + x.second <= y.first } && rtl.all { it.first >= 0 && it.first + it.second <= w })
    val theme = File(SRC, "dev/keepongo/ui/Theme.kt").readText()
    check("margens relativas (início/fim) para espelhamento", theme.contains("marginStart = l; marginEnd = r"))
    check("FlowRow espelha em RTL", theme.contains("LAYOUT_DIRECTION_RTL"))
    check("código/comandos sempre LTR dentro de interface RTL", theme.contains("TEXT_DIRECTION_LTR"))
    check("manifesto declara supportsRtl", File(ROOT, "android/app/src/main/AndroidManifest.xml").readText().contains("android:supportsRtl=\"true\""))
    val icons = File(SRC, "dev/keepongo/ui/Icons.kt").readText()
    check("ícones direcionais espelhados em RTL; engrenagem vetorial própria", icons.contains("DIRECTIONAL") && icons.contains("Icon.GEAR ->"))

    // ── Dimensionamento: compositor e chips ───────────────────────────────────────
    val (bt, ft) = RowGeometry.vertical(132, 132, 112)
    check("uma linha: campo centralizado na faixa dos botões", bt == 0 && ft == 10)
    val (bt2, ft2) = RowGeometry.vertical(300, 132, 300)
    check("várias linhas: campo cresce para cima, botões na base", bt2 == 168 && ft2 == 0)
    val tasks = File(SRC, "dev/keepongo/ui/TasksScreen.kt").readText()
    check("chips: altura padronizada (CHIP_H) e espaçamento simétrico", tasks.contains("LinearLayout.LayoutParams(WRAP, a.dp(CHIP_H)).margins(l = a.dp(CHIP_GAP / 2), r = a.dp(CHIP_GAP / 2))"))
    check("chips: centralizados quando cabem, roláveis quando excedem", tasks.contains("isFillViewport = true") && tasks.contains("gravity = Gravity.CENTER\n                for ((chip, act) in"))
    check("campo da tela inicial com texto centralizado verticalmente", tasks.contains("gravity = Gravity.CENTER_VERTICAL or Gravity.START"))
    check("escritas altas (devanágari, bengali, árabe) com respiro da fonte", theme.contains("includeFontPadding = tallScript"))

    // ── Preservação do estado ao trocar de idioma ─────────────────────────────────
    val main = File(SRC, "dev/keepongo/ui/MainActivity.kt").readText()
    val apply = main.substringAfter("fun applyLanguage(").substringBefore("\n    }\n")
    check("troca de idioma captura e devolve o estado da interface", apply.contains("val st = snapshot()") && apply.contains("start(st)"))
    check("troca de idioma não para agentes nem reenvia nada", !apply.contains("stop") && !apply.contains("AgentService.start") && !apply.contains("send("))
    check("troca de idioma não recria a Activity nem exige reinstalação", !apply.contains("recreate()"))
    val st = UiState(1, "conv-1", "rascunho da tarefa ✓", "resposta em composição", false, "busca",
        listOf(Attachment("content://a/1", "a.png", "image/png", 10)), listOf(Attachment("content://b/2", "b.txt", "text/plain", 20)))
    check("estado (rascunhos, anexos, conversa, busca) sobrevive ao encode/decode", UiState.decode(st.encode()) == st)
    check("rascunhos de outras conversas ficam na Activity (não são recriados)", main.contains("private val drafts = HashMap") && !apply.contains("drafts.clear"))

    println(if (fails == 0) "\nTODOS OS TESTES PASSARAM" else "\n$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
