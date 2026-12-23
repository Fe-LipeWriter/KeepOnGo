// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Teste de regressão das pastas de sessões (0.7.3), na JVM, sem Android.
// uso: kotlinc tools/tests/FoldersTest.kt android/app/src/main/java/dev/keepongo/core/Folders.kt -include-runtime -d /tmp/folders.jar
// 0.7.4: ordenação da lista unificada, arrastar entre pastas, migração da 0.7.3 e exclusão segura.
import dev.keepongo.core.Entry
import dev.keepongo.core.FolderStore

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    val s = FolderStore()
    val trabalho = s.create("  Trabalho   urgente ", id = "f1", now = 100)
    val estudos = s.create("Estudos", id = "f2", now = 200)
    val ideias = s.create("Ideias", id = "f3", now = 300)
    check("cria pastas normalizando nome", trabalho.name == "Trabalho urgente" && s.folders().map { it.id } == listOf("f1", "f2", "f3"))
    check("renomeia pasta", s.rename("f2", "Faculdade") && s.folder("f2")!!.name == "Faculdade")
    check("nome vazio não renomeia", !s.rename("f2", "   ") && s.folder("f2")!!.name == "Faculdade")

    check("adiciona conversa à pasta", s.move("conv-a", "f1") && s.folderOf("conv-a") == "f1")
    check("move entre pastas", s.move("conv-a", "f2") && s.folderOf("conv-a") == "f2" && s.count("f1") == 0 && s.count("f2") == 1)
    check("adiciona outras conversas", s.move("conv-b", "f2") && s.move("conv-c", "f3") && s.count("f2") == 2)
    check("conversa sem pasta fica na lista principal", s.folderOf("conv-livre") == null)
    check("retira conversa de pasta", s.move("conv-a", null) && s.folderOf("conv-a") == null && s.count("f2") == 1)
    check("não move para pasta inexistente", !s.move("conv-a", "nao-existe") && s.folderOf("conv-a") == null)

    // Persistência: recria do texto salvo e mantém pastas e atribuições.
    val encoded = s.encode()
    val s2 = FolderStore().also { it.load(encoded) }
    check("persistência preserva pastas", s2.folders().map { it.id to it.name } == s.folders().map { it.id to it.name })
    check("persistência preserva conversas nas pastas", s2.folderOf("conv-b") == "f2" && s2.folderOf("conv-c") == "f3" && s2.folderOf("conv-a") == null)
    check("persistência preserva acentos e caracteres", FolderStore().also { it.load(FolderStore().apply {
        create("Reunião / 2026: \"final\"", id = "x", now = 1)
    }.encode()) }.folder("x")?.name == "Reunião / 2026: \"final\"")

    // Excluir pasta devolve as conversas à lista principal, sem apagar sessões/conversas.
    val s3 = FolderStore().also { it.load(encoded) }
    val devolvidas = s3.delete("f2")
    check("excluir pasta devolve conversas", devolvidas == 1 && s3.folderOf("conv-b") == null && s3.folderOf("conv-c") == "f3")
    check("excluir pasta não afeta as outras pastas", s3.folder("f2") == null && s3.folderOf("conv-c") == "f3" && s3.count("f3") == 1)

    // Mudança da chave da conversa (id local → id da sessão do agente) preserva a pasta.
    val s4 = FolderStore()
    s4.create("Trabalho", id = "f1", now = 1)
    s4.move("claude-local-1", "f1")
    check("migra pasta ao mudar a chave da conversa", s4.renameKey("claude-local-1", "sessao-agente-9") && s4.folderOf("claude-local-1") == null && s4.folderOf("sessao-agente-9") == "f1")
    check("remover sessão excluída limpa atribuição", run { s4.removeSession("sessao-agente-9"); s4.folderOf("sessao-agente-9") == null })

    // Mover e excluir pasta só alteram atribuições; nenhuma conversa é removida de outra pasta.
    s2.move("conv-b", "f3"); s2.move("conv-b", null)
    check("retirar de pasta não afeta as demais", s2.folderOf("conv-b") == null && s2.folderOf("conv-c") == "f3")
    val devolvidasF3 = s2.delete("f3")
    check("excluir nova pasta devolve suas conversas", devolvidasF3 == 1 && s2.folderOf("conv-c") == null && s2.folders().none { it.id == "f3" } && s2.folder("f1") != null)


    ordering()
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}

fun FolderStore.rootTokens(keys: List<String>) = layout(keys).root.map { it.token }

fun ordering() {
    // Migração: texto salvo pela 0.7.3 (sem linhas R/I/E) vira pastas por criação + conversas soltas por atividade
    val legacy = FolderStore().apply { create("A", id = "fa", now = 1); create("B", id = "fb", now = 2); move("k2", "fa") }.encode()
        .lines().filter { it.startsWith("F") || it.startsWith("S") }.joinToString("\n")
    val keys = listOf("k1", "k2", "k3", "k4") // mais recente primeiro
    val m = FolderStore().also { it.load(legacy) }
    check("migração 0.7.3: pastas antes, conversas soltas por atividade", m.rootTokens(keys) == listOf("f:fa", "f:fb", "s:k1", "s:k3", "s:k4"))
    check("migração 0.7.3: conversa continua na pasta", m.layout(keys).children["fa"] == listOf("k2"))

    // Intercalar: conversa solta entre pastas, persistida
    check("coloca conversa entre pastas", m.place("s:k4", null, "f:fb", keys) && m.rootTokens(keys) == listOf("f:fa", "s:k4", "f:fb", "s:k1", "s:k3"))
    check("reordena pasta", m.place("f:fb", null, "f:fa", keys) && m.rootTokens(keys) == listOf("f:fb", "f:fa", "s:k4", "s:k1", "s:k3"))
    check("move pasta para o fim", m.place("f:fb", null, null, keys) && m.rootTokens(keys).last() == "f:fb")
    check("pasta não entra em pasta", !m.place("f:fa", "fb", null, keys))
    val saved = FolderStore().also { it.load(m.encode()) }
    check("ordem persiste após recarregar", saved.rootTokens(keys) == m.rootTokens(keys))

    // Dentro de pastas: arrastar para dentro, reordenar, mover entre pastas e retirar
    check("arrasta conversa para dentro da pasta", saved.place("s:k1", "fa", null, keys) && saved.folderOf("k1") == "fa" && saved.layout(keys).children["fa"] == listOf("k2", "k1"))
    check("reordena dentro da pasta", saved.place("s:k1", "fa", "s:k2", keys) && saved.layout(keys).children["fa"] == listOf("k1", "k2"))
    check("move entre pastas na posição", saved.place("s:k2", "fb", null, keys) && saved.folderOf("k2") == "fb" && saved.layout(keys).children["fa"] == listOf("k1") && saved.layout(keys).children["fb"] == listOf("k2"))
    check("retira da pasta para posição na lista", saved.place("s:k1", null, "s:k3", keys) && saved.folderOf("k1") == null && saved.rootTokens(keys).let { it.indexOf("s:k1") == it.indexOf("s:k3") - 1 })
    check("conversa não aparece em dois lugares", saved.layout(keys).let { l -> (l.root.filterIsInstance<Entry.S>().map { it.key } + l.children.values.flatten()).let { it.size == it.toSet().size && it.toSet() == keys.toSet() } })
    val reloaded = FolderStore().also { it.load(saved.encode()) }
    check("ordem interna das pastas persiste", reloaded.layout(keys).children == saved.layout(keys).children && reloaded.rootTokens(keys) == saved.rootTokens(keys))

    // Conversa nova (sem posição) aparece no topo, sem bagunçar a ordem personalizada
    val keys2 = listOf("k5") + keys
    check("conversa nova no topo", reloaded.rootTokens(keys2).first() == "s:k5" && reloaded.rootTokens(keys2).drop(1) == reloaded.rootTokens(keys))
    // Conversa excluída some da ordem
    reloaded.removeSession("k3")
    val b64k3 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("s:k3".toByteArray())
    check("excluída sai da ordem salva", "s:k3" !in reloaded.rootTokens(keys - "k3") && reloaded.encode().lines().none { it == "R\t$b64k3" })

    // Exclusão segura: as conversas voltam no lugar da pasta, na ordem interna dela
    val d = FolderStore().apply { create("X", id = "fx", now = 1) }
    val ks = listOf("a", "b", "c", "d")
    d.place("s:c", null, null, ks); d.place("s:a", "fx", null, ks); d.place("s:b", "fx", null, ks)
    d.place("f:fx", null, "s:d", ks)
    val before = d.rootTokens(ks)
    val n = d.delete("fx", ks)
    check("excluir pasta devolve conversas no lugar dela", n == 2 && d.rootTokens(ks) == before.flatMap { if (it == "f:fx") listOf("s:a", "s:b") else listOf(it) })
    check("excluir pasta não perde conversas", d.rootTokens(ks).map { it.substring(2) }.toSet() == ks.toSet())

    // Troca de chave (id local → id do agente) mantém a posição
    val r = FolderStore(); r.place("s:local", null, "s:x", listOf("x", "local")); val pos = r.rootTokens(listOf("x", "local"))
    r.renameKey("local", "agente")
    check("troca de chave preserva posição", r.rootTokens(listOf("x", "agente")) == pos.map { if (it == "s:local") "s:agente" else it })

    // Pastas abertas persistem; sessões em execução: reorganizar só mexe na organização
    val e = FolderStore().apply { create("Y", id = "fy", now = 1); setExpanded("fy", true) }
    check("pasta aberta persiste", FolderStore().also { it.load(e.encode()) }.isExpanded("fy"))
    val running = mapOf("k1" to "RUNNING", "k2" to "WAITING_YOU")
    val snapshot = running.toMap()
    val o = FolderStore().apply { create("Z", id = "fz", now = 1) }
    o.place("s:k1", "fz", null, listOf("k1", "k2")); o.place("s:k2", "fz", "s:k1", listOf("k1", "k2")); o.delete("fz", listOf("k1", "k2"))
    check("reorganizar sessões em execução não altera sessões", running == snapshot && o.rootTokens(listOf("k1", "k2")).toSet() == setOf("s:k1", "s:k2"))
}
