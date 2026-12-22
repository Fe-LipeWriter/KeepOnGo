// Teste de regressão das pastas de sessões (0.7.3), na JVM, sem Android.
// uso: kotlinc tools/tests/FoldersTest.kt android/app/src/main/java/dev/keepongo/core/Folders.kt -include-runtime -d /tmp/folders.jar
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

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
