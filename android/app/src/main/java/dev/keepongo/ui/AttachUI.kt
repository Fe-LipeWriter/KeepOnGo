package dev.keepongo.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import dev.keepongo.core.Attachment
import dev.keepongo.core.Attachments
import dev.keepongo.core.Runtime
import java.io.File

/**
 * Anexos do compositor (0.7.4r): botão 📎 discreto + cartões com nome, tipo, tamanho e ✕.
 * Antes do envio só existem URIs com permissão de leitura; nada é copiado nem enviado.
 */
class AttachBar(private val a: MainActivity, private val target: String) {
    val items = ArrayList<Attachment>()
    var onChange: () -> Unit = {}
    private val row = a.hbox()
    val view: View = HorizontalScrollView(a).apply {
        isHorizontalScrollBarEnabled = false; clipToPadding = false
        addView(row); visibility = View.GONE
    }

    /** Botão 📎 (abre o seletor de documentos do Android, várias seleções). */
    fun button(sizeDp: Int = 40) = a.text("📎", T.Title, Ui.p.muted).apply {
        gravity = Gravity.CENTER; contentDescription = "Anexar arquivos"
        background = a.touchable(null, 999f)
        onTap { a.pickFiles(target) }
        layoutParams = LinearLayout.LayoutParams(a.dp(sizeDp), a.dp(sizeDp))
    }

    fun add(list: List<Attachment>) {
        for (x in list) if (items.none { it.uri == x.uri }) items += x
        render(); onChange()
    }

    fun set(list: List<Attachment>) { items.clear(); items.addAll(list); render() }

    /** Depois do envio: libera as permissões persistentes e limpa a barra. */
    fun clear(releasePermissions: Boolean = true) {
        if (releasePermissions) FileStage.release(a, items)
        items.clear(); render(); onChange()
    }

    private fun render() {
        row.removeAllViews()
        view.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        for (x in items.toList()) row.addView(a.hbox(10, 6).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = a.shape(Ui.p.surface2, 14f, Ui.p.outline)
            addView(a.vbox().apply {
                addView(a.text(x.name, T.Label, lines = 1).apply { maxWidth = a.dp(180); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                addView(a.text(Attachments.kind(x.mime, x.name) + " · " + Attachments.human(x.size), T.Caption, Ui.p.muted, lines = 1))
            })
            addView(a.text("✕", T.Label, Ui.p.muted).apply {
                gravity = Gravity.CENTER; contentDescription = "Remover ${x.name}"
                background = a.touchable(null, 999f)
                onTap { FileStage.release(a, listOf(x)); items.remove(x); render(); onChange() }
            }, LinearLayout.LayoutParams(a.dp(32), a.dp(32)).margins(l = a.dp(4)))
        }, lp(WRAP).margins(r = a.dp(6)))
    }
}

/** Leitura de metadados e cópia dos anexos no momento do envio. */
object FileStage {
    fun root() = File(Runtime.HOME, "attachments")

    /** Metadados pela URI (nome de exibição, tamanho, tipo), sem abrir o conteúdo. */
    fun describe(ctx: Context, uri: Uri): Attachment {
        var name: String? = null; var size = -1L
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val n = Attachments.safeName(name ?: uri.lastPathSegment)
        return Attachment(uri.toString(), n, Attachments.mime(runCatching { ctx.contentResolver.getType(uri) }.getOrNull(), n), size)
    }

    fun keep(ctx: Context, uri: Uri) {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun release(ctx: Context, list: List<Attachment>) {
        for (x in list) runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(x.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Copia em streaming (buffer de 64 KB, sem carregar o arquivo em memória) para
     * ~/attachments/<envio>/. Retorna as linhas para o núcleo ou a mensagem de erro (nada é enviado se falhar).
     * Chamar fora da thread principal.
     */
    fun stage(ctx: Context, list: List<Attachment>): Result<String> {
        if (list.isEmpty()) return Result.success("")
        Attachments.prune(root())
        val dir = File(root(), "${System.currentTimeMillis()}-${(1000..9999).random()}")
        if (!dir.mkdirs()) return Result.failure(IllegalStateException("não foi possível criar a pasta de anexos"))
        val names = Attachments.uniqueNames(list.map { it.name })
        val staged = ArrayList<Pair<File, Attachment>>()
        for ((i, x) in list.withIndex()) {
            val f = File(dir, names[i])
            val err = runCatching {
                val input = ctx.contentResolver.openInputStream(Uri.parse(x.uri)) ?: error("indisponível")
                input.use { inp -> f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var total = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        total += n
                        if (total > Attachments.MAX_BYTES) error("maior que ${Attachments.human(Attachments.MAX_BYTES)}")
                        out.write(buf, 0, n)
                    }
                } }
            }.exceptionOrNull()
            if (err != null) {
                dir.deleteRecursively()
                val why = when (err) { is SecurityException -> "sem permissão de leitura (escolha de novo)"; is java.io.FileNotFoundException -> "arquivo indisponível ou removido"; else -> err.message ?: "erro de leitura" }
                return Result.failure(IllegalStateException("\"${x.name}\": $why"))
            }
            staged += f to x.copy(name = names[i])
        }
        return Result.success(Attachments.jniLines(staged))
    }

    /** Envio com anexos: cópia em segundo plano, depois `go(linhas)` na thread principal. */
    fun sendWith(a: MainActivity, bar: AttachBar, go: (String) -> Unit) {
        val list = bar.items.toList()
        if (list.isEmpty()) { go(""); return }
        Toast.makeText(a, "Preparando ${list.size} ${if (list.size == 1) "anexo" else "anexos"}…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = stage(a, list)
            a.runOnUiThread {
                r.fold(onSuccess = { lines -> go(lines); bar.clear() },
                    onFailure = { e -> Toast.makeText(a, "Anexo não enviado: ${e.message}. A mensagem não foi enviada.", Toast.LENGTH_LONG).show() })
            }
        }.start()
    }
}
