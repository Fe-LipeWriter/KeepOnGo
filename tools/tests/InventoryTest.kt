// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Inventário do ambiente (KOG-014): leitura, grupos, proteção de essenciais e fim do catálogo na interface.
// A varredura real (tamanhos, donos, dependências) é testada em Rust: core/src/inventory.rs.
// uso: kotlinc tools/tests/InventoryTest.kt android/app/src/main/java/dev/keepongo/core/{Inventory,I18n}.kt -cp json.jar -include-runtime -d /tmp/inv.jar && java -cp /tmp/inv.jar:json.jar InventoryTestKt
import dev.keepongo.core.*
import java.io.File

var fails = 0
fun check(n: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + n); if (!ok) fails++ }

fun main() {
    val json = """[
      {"name":"bash","version":"5.3.20","origin":"termux","role":"base","size_bytes":4800000,"size_estimated":false,"essential":true,"removable":false,"required_by":[]},
      {"name":"openjdk-21","version":"21.0.13","origin":"termux","role":"dependency","size_bytes":254000000,"size_estimated":false,"essential":false,"removable":true,"required_by":["d8","kotlin"]},
      {"name":"rust","version":"1.100.1","origin":"termux","role":"added","size_bytes":599000000,"size_estimated":false,"essential":false,"removable":true,"required_by":[]},
      {"name":"libfoo","version":"1","origin":"termux","role":"added","size_bytes":null,"size_estimated":true,"essential":false,"removable":true,"required_by":[]},
      {"name":"@openai/codex","version":"0.179.0","origin":"agent","role":"agent","size_bytes":433000000,"size_estimated":false,"essential":true,"removable":false,"required_by":[]},
      {"name":"typescript","version":"5.9.0","origin":"npm","role":"added","size_bytes":23000000,"size_estimated":false,"essential":false,"removable":true,"required_by":[]},
      {"name":"requests","version":"2.32.0","origin":"pip","role":"added","size_bytes":200,"size_estimated":false,"essential":false,"removable":true,"required_by":[]}
    ]"""
    val items = Inventory.parse(json)!!
    check("lê todos os itens do núcleo", items.size == 7)
    check("campos: nome, versão, origem, tamanho e dependentes", items[1].let { it.version == "21.0.13" && it.origin == "termux" && it.sizeBytes == 254000000L && it.requiredBy == listOf("d8", "kotlin") })
    check("tamanho ausente fica nulo", items[3].sizeBytes == null && items[3].estimated)
    check("JSON inválido não quebra (null)", Inventory.parse("erro") == null && Inventory.parse("[]")!!.isEmpty())

    val g = Inventory.groups(items)
    check("grupos: adicionados / dependências / essenciais", g.added.map { it.name } == listOf("rust", "typescript", "requests", "libfoo") &&
        g.deps.map { it.name } == listOf("openjdk-21") && g.essential.map { it.name } == listOf("@openai/codex", "bash"))
    check("total de espaço", g.totalBytes == items.sumOf { it.sizeBytes ?: 0 })

    check("essencial não tem comando de remoção", Inventory.removeCommand(items[0], false) == null && Inventory.removeCommand(items[4], true) == null)
    check("remoção Termux usa pkg (com --force só após alerta)", Inventory.removeCommand(items[2], false) == "pkg remove rust" &&
        Inventory.removeCommand(items[1], true) == "pkg remove --force openjdk-21")
    check("remoção npm e pip pela própria ferramenta", Inventory.removeCommand(items[5], false) == "npm uninstall -g typescript" &&
        Inventory.removeCommand(items[6], false) == "python3 -m pip uninstall -y requests")
    val evil = items[2].copy(name = "rust; rm -rf ~")
    check("nomes com caracteres de shell são recusados", Inventory.removeCommand(evil, false) == null && Inventory.removeCommand(items[2].copy(name = "-rf"), false) == null)

    // Consistência: a base protegida no núcleo é a mesma instalada pelo app
    val root = File("android/app/src/main/java/dev/keepongo")
    val kBase = Regex("""val BASE = listOf\(([^)]*)\)""").find(File(root, "core/Bootstrap.kt").readText())!!.groupValues[1]
    val rBase = Regex("""ESSENTIAL_BASE: &\[&str] = &\[([^\]]*)]""").find(File("core/src/inventory.rs").readText())!!.groupValues[1]
    fun names(s: String) = Regex("\"([^\"]+)\"").findAll(s).map { it.groupValues[1] }.toSet()
    check("base essencial idêntica no Kotlin (Bootstrap) e no núcleo (inventory.rs)", names(kBase) == names(rBase) && names(kBase).size >= 10)
    val agents = File("core/src/inventory.rs").readText()
    check("os 4 agentes são protegidos (3 npm + Antigravity)", listOf("@anthropic-ai/claude-code-linux-arm64-musl", "@openai/codex", "opencode-linux-arm64-musl").all { agents.contains(it) } &&
        agents.contains("opt/antigravity") && agents.contains("essential: true, removable: false"))
    check("núcleo recusa remover essenciais/dependências sem --force", File("core/src/toolbox.rs").readText().let { it.contains("removal_block") && it.contains("--force") })

    // Interface: sem catálogo de instalação; inventário + terminal
    val panel = File(root, "ui/ToolsPanel.kt").readText()
    check("aba Ferramentas sem catálogo de instalação", !panel.contains("pkg packs") && !panel.contains("tr(\"Instalar\")") && !File(root, "core/Tools.kt").readText().contains("packs --json"))
    check("aba Ferramentas lê o inventário real", File(root, "core/Tools.kt").readText().contains("pkg inventory --json"))
    check("acesso ao terminal na aba", panel.contains("a.openTerminal()"))
    check("alerta de dependentes antes de remover", panel.contains("it.requiredBy.isNotEmpty()") && panel.contains("Remover mesmo assim"))
    check("essenciais mostram cadeado, sem botão", panel.contains("Icon.LOCK"))
    check("inventário não usa rede nem processos (só disco)", !File("core/src/inventory.rs").readText().let { it.contains("Command::new") || it.contains("https://") || it.contains(".index(") })
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails != 0) kotlin.system.exitProcess(1)
}
