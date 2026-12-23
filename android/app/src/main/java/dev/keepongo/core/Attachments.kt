// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import java.io.File

/**
 * Arquivo escolhido para anexar a uma mensagem (0.7.4r). Antes do envio só guardamos a URI do seletor
 * de documentos do Android (com permissão de leitura): nada é copiado nem transmitido. No envio, o
 * conteúdo é copiado em streaming para uma pasta do app que os agentes conseguem ler.
 */
data class Attachment(val uri: String, val name: String, val mime: String, val size: Long)

/** Parte pura (testada na JVM em tools/tests/AttachmentsTest.kt). */
object Attachments {
    /** Acima disto o envio é recusado (evita encher o armazenamento com cópias grandes). */
    const val MAX_BYTES = 200L * 1024 * 1024
    /** Cópias de envio mais antigas que isto são apagadas (o agente pode reler o arquivo em respostas seguintes). */
    const val KEEP_MS = 7L * 24 * 3600 * 1000

    private val EXT_MIME = mapOf(
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
        "svg" to "image/svg+xml", "pdf" to "application/pdf", "txt" to "text/plain", "md" to "text/markdown",
        "json" to "application/json", "csv" to "text/csv", "xml" to "text/xml", "html" to "text/html", "zip" to "application/zip",
        "kt" to "text/x-kotlin", "java" to "text/x-java", "rs" to "text/x-rust", "py" to "text/x-python", "js" to "text/javascript",
        "ts" to "text/x-typescript", "c" to "text/x-c", "h" to "text/x-c", "cpp" to "text/x-c++", "go" to "text/x-go", "sh" to "text/x-shellscript",
        "yaml" to "text/yaml", "yml" to "text/yaml", "toml" to "text/x-toml", "gradle" to "text/x-groovy", "log" to "text/plain",
    )
    private val CODE_EXT = setOf("kt", "kts", "java", "rs", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "go", "sh", "rb", "php",
        "swift", "cs", "gradle", "toml", "yaml", "yml", "json", "xml", "html", "css", "sql")

    fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

    /** Tipo real informado pelo provedor; se vier vazio ou genérico, deduz pela extensão. */
    fun mime(reported: String?, name: String): String {
        val r = reported?.trim().orEmpty()
        if (r.isNotEmpty() && r != "application/octet-stream") return r
        return EXT_MIME[ext(name)] ?: r.ifEmpty { "application/octet-stream" }
    }

    /** Rótulo curto para o cartão do anexo. */
    fun kind(mime: String, name: String): String {
        val e = ext(name)
        return when {
            mime.startsWith("image/") -> tr("Imagem")
            mime == "application/pdf" -> "PDF"
            e in CODE_EXT -> tr("Código")
            mime.startsWith("text/") -> tr("Texto")
            mime.contains("zip") || mime.contains("tar") || mime.contains("compressed") || e in setOf("zip", "gz", "tgz", "7z", "rar") -> tr("Compactado")
            mime.startsWith("audio/") -> tr("Áudio")
            mime.startsWith("video/") -> tr("Vídeo")
            mime.contains("word") || mime.contains("document") || mime.contains("sheet") || mime.contains("presentation") -> tr("Documento")
            else -> tr("Arquivo")
        }
    }

    fun human(n: Long): String = when {
        n < 0 -> tr("tamanho desconhecido")
        n >= 1 shl 20 -> I18n.dec(n / 1048576.0, 1) + " MB"
        n >= 1024 -> I18n.num(n / 1024) + " KB"
        else -> I18n.num(n) + " B"
    }

    /**
     * Nome seguro para o sistema de arquivos e para a linha de comando do agente: sem separadores, controles,
     * "." / "..", nem nomes enormes (preserva a extensão). Acentos e espaços ficam.
     */
    fun safeName(raw: String?): String {
        var n = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
            .filter { it >= ' ' && it != '\u007f' && it !in "\t\n\r" }
            .replace(Regex("[:*?\"<>|]"), "_").trim().trimStart('.', '-')
        if (n.isEmpty() || n == "." || n == "..") n = "arquivo"
        if (n.length > 120) {
            val e = ext(n).take(12)
            n = n.take(120 - e.length - 1).trimEnd() + if (e.isNotEmpty()) ".$e" else ""
        }
        return n
    }

    /** Nomes únicos dentro da pasta de envio ("a.txt", "a (2).txt"…). */
    fun uniqueNames(names: List<String>): List<String> {
        val used = HashSet<String>()
        return names.map { raw ->
            val base = safeName(raw)
            var n = base; var i = 2
            while (!used.add(n.lowercase())) {
                val e = ext(base)
                // Extensão original (com a caixa original: "A.TXT" → "A (3).TXT")
                n = if (e.isNotEmpty()) base.dropLast(e.length + 1) + " ($i)." + base.takeLast(e.length) else "$base ($i)"
                i++
            }
            n
        }
    }

    /** Linhas para a ponte JNI: caminho, nome, tipo, tamanho (sem TAB/quebra nos campos). */
    fun jniLines(staged: List<Pair<File, Attachment>>): String = staged.joinToString("\n") { (f, a) ->
        listOf(f.path, a.name, a.mime, f.length().toString()).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
    }

    // ───────────── serialização (estado da interface) ─────────────

    fun encode(list: List<Attachment>): String = list.joinToString("\u0001") { a ->
        listOf(a.uri, a.name, a.mime, a.size.toString()).joinToString("\u0002")
    }

    fun decode(s: String?): List<Attachment> = s.orEmpty().split("\u0001").mapNotNull { e ->
        val p = e.split("\u0002")
        if (p.size == 4 && p[0].isNotEmpty()) Attachment(p[0], p[1], p[2], p[3].toLongOrNull() ?: -1) else null
    }

    /** Apaga pastas de envio antigas. Retorna quantas foram removidas. */
    fun prune(root: File, now: Long = System.currentTimeMillis(), keepMs: Long = KEEP_MS): Int {
        var n = 0
        for (d in root.listFiles().orEmpty()) {
            if (d.isDirectory && now - d.lastModified() > keepMs && d.deleteRecursively()) n++
        }
        return n
    }
}
