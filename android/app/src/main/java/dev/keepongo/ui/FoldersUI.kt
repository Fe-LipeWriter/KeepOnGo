// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import dev.keepongo.core.tr
import dev.keepongo.core.trn
import dev.keepongo.core.I18n
import android.view.View
import android.widget.Toast
import dev.keepongo.core.Folder
import dev.keepongo.core.SessionStore

/** Ações compartilhadas de pastas de sessões (Tarefas e Conversa). */
object FoldersUI {
    fun name(id: String?): String? = id?.let { fid -> SessionStore.folders().firstOrNull { it.id == fid }?.name }

    fun create(a: MainActivity, then: (Folder) -> Unit = {}) {
        Modal.input(a, tr("Nova pasta"), tr("Organiza conversas dentro do app; não move arquivos do projeto."),
            hint = tr("Nome da pasta"), confirmLabel = tr("Criar")) { name ->
            val f = SessionStore.createFolder(name)
            Toast.makeText(a, tr("Pasta \"{0}\" criada", f.name), Toast.LENGTH_SHORT).show()
            then(f)
        }
    }

    fun rename(a: MainActivity, folder: Folder, done: () -> Unit = {}) {
        Modal.input(a, tr("Renomear pasta"), tr("O nome muda só na lista do app."), initial = folder.name,
            hint = tr("Nome da pasta"), confirmLabel = tr("Salvar")) { name ->
            SessionStore.renameFolder(folder.id, name)
            done()
        }
    }

    fun delete(a: MainActivity, folder: Folder, done: () -> Unit = {}) {
        val n = SessionStore.folderCount(folder.id)
        val body = if (n == 0) tr("A pasta está vazia e será removida. Nenhuma conversa será apagada.")
        else trn(n, "A conversa volta para a lista principal. Nenhuma sessão, histórico ou arquivo do projeto será apagado.",
            "As {0} conversas voltam para a lista principal. Nenhuma sessão, histórico ou arquivo do projeto será apagado.")
        Modal.confirm(a, tr("Excluir a pasta \"{0}\"?", folder.name), body, confirmLabel = tr("Excluir pasta"), danger = true) {
            SessionStore.deleteFolder(folder.id)
            Toast.makeText(a, tr("Pasta excluída · conversas preservadas"), Toast.LENGTH_SHORT).show()
            done()
        }
    }

    fun menu(a: MainActivity, anchor: View, folder: Folder, open: () -> Unit, done: () -> Unit) {
        a.menu(anchor, folder.name, listOf(
            MenuItem(tr("Abrir pasta"), tr("Ver as conversas guardadas aqui")) { open() },
            MenuItem(tr("Renomear pasta")) { rename(a, folder, done) },
            MenuItem(tr("Excluir pasta"), tr("As conversas voltam para a lista principal"), danger = true) { delete(a, folder, done) },
        ))
    }

    /** Submenu "Mover para pasta…": lista principal + pastas existentes + criar nova. */
    fun pick(a: MainActivity, anchor: View, key: String, done: () -> Unit = {}) {
        val cur = SessionStore.folderOf(key)
        val pop = Popover(a, anchor)
        pop.header(tr("Mover conversa"), tr("A execução, o contexto e o histórico não mudam"))
        pop.item(tr("Sem pasta (lista principal)"), tr("Volta para a lista principal"), selected = cur == null) {
            if (SessionStore.moveConversation(key, null)) {
                Toast.makeText(a, tr("Conversa movida para a lista principal"), Toast.LENGTH_SHORT).show()
                done()
            }
        }
        for (f in SessionStore.folders()) {
            pop.item(f.name, trn(SessionStore.folderCount(f.id), "{0} conversa", "{0} conversas"),
                selected = cur == f.id) {
                if (SessionStore.moveConversation(key, f.id)) {
                    Toast.makeText(a, tr("Conversa movida para \"{0}\"", f.name), Toast.LENGTH_SHORT).show()
                    done()
                }
            }
        }
        pop.divider()
        pop.item(tr("Nova pasta…"), icon = Icon.PLUS, tone = Ui.p.accent) {
            a.window.decorView.postDelayed({
                Modal.input(a, tr("Nova pasta"), tr("A conversa será movida para a nova pasta."),
                    hint = tr("Nome da pasta"), confirmLabel = tr("Criar e mover")) { name ->
                    val f = SessionStore.createFolder(name)
                    SessionStore.moveConversation(key, f.id)
                    Toast.makeText(a, tr("Conversa movida para \"{0}\"", f.name), Toast.LENGTH_SHORT).show()
                    done()
                }
            }, 160)
        }
        pop.show()
    }
}
