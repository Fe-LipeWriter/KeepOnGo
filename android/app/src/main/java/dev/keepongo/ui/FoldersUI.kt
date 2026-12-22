package dev.keepongo.ui

import android.view.View
import android.widget.Toast
import dev.keepongo.core.Folder
import dev.keepongo.core.SessionStore

/** Ações compartilhadas de pastas de sessões (Tarefas e Conversa). */
object FoldersUI {
    fun name(id: String?): String? = id?.let { fid -> SessionStore.folders().firstOrNull { it.id == fid }?.name }

    fun create(a: MainActivity, then: (Folder) -> Unit = {}) {
        Modal.input(a, "Nova pasta", "Organiza conversas dentro do app; não move arquivos do projeto.",
            hint = "Nome da pasta", confirmLabel = "Criar") { name ->
            val f = SessionStore.createFolder(name)
            Toast.makeText(a, "Pasta \"${f.name}\" criada", Toast.LENGTH_SHORT).show()
            then(f)
        }
    }

    fun rename(a: MainActivity, folder: Folder, done: () -> Unit = {}) {
        Modal.input(a, "Renomear pasta", "O nome muda só na lista do app.", initial = folder.name,
            hint = "Nome da pasta", confirmLabel = "Salvar") { name ->
            SessionStore.renameFolder(folder.id, name)
            done()
        }
    }

    fun delete(a: MainActivity, folder: Folder, done: () -> Unit = {}) {
        val n = SessionStore.folderCount(folder.id)
        val body = if (n == 0) "A pasta está vazia e será removida. Nenhuma conversa será apagada."
        else "As $n ${if (n == 1) "conversa volta" else "conversas voltam"} para a lista principal. Nenhuma sessão, histórico ou arquivo do projeto será apagado."
        Modal.confirm(a, "Excluir a pasta \"${folder.name}\"?", body, confirmLabel = "Excluir pasta", danger = true) {
            SessionStore.deleteFolder(folder.id)
            Toast.makeText(a, "Pasta excluída · conversas preservadas", Toast.LENGTH_SHORT).show()
            done()
        }
    }

    fun menu(a: MainActivity, anchor: View, folder: Folder, open: () -> Unit, done: () -> Unit) {
        a.menu(anchor, folder.name, listOf(
            MenuItem("Abrir pasta", "Ver as conversas guardadas aqui") { open() },
            MenuItem("Renomear pasta") { rename(a, folder, done) },
            MenuItem("Excluir pasta", "As conversas voltam para a lista principal", danger = true) { delete(a, folder, done) },
        ))
    }

    /** Submenu "Mover para pasta…": lista principal + pastas existentes + criar nova. */
    fun pick(a: MainActivity, anchor: View, key: String, done: () -> Unit = {}) {
        val cur = SessionStore.folderOf(key)
        val pop = Popover(a, anchor)
        pop.header("Mover conversa", "A execução, o contexto e o histórico não mudam")
        pop.item("Sem pasta (lista principal)", "Volta para a lista principal", selected = cur == null) {
            if (SessionStore.moveConversation(key, null)) {
                Toast.makeText(a, "Conversa movida para a lista principal", Toast.LENGTH_SHORT).show()
                done()
            }
        }
        for (f in SessionStore.folders()) {
            pop.item(f.name, "${SessionStore.folderCount(f.id)} ${if (SessionStore.folderCount(f.id) == 1) "conversa" else "conversas"}",
                selected = cur == f.id) {
                if (SessionStore.moveConversation(key, f.id)) {
                    Toast.makeText(a, "Conversa movida para \"${f.name}\"", Toast.LENGTH_SHORT).show()
                    done()
                }
            }
        }
        pop.divider()
        pop.item("Nova pasta…", icon = Icon.PLUS, tone = Ui.p.accent) {
            a.window.decorView.postDelayed({
                Modal.input(a, "Nova pasta", "A conversa será movida para a nova pasta.",
                    hint = "Nome da pasta", confirmLabel = "Criar e mover") { name ->
                    val f = SessionStore.createFolder(name)
                    SessionStore.moveConversation(key, f.id)
                    Toast.makeText(a, "Conversa movida para \"${f.name}\"", Toast.LENGTH_SHORT).show()
                    done()
                }
            }, 160)
        }
        pop.show()
    }
}
