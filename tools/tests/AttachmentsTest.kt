// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Testes da parte pura dos anexos (0.7.4r), na JVM, sem Android.
// uso: kotlinc tools/tests/AttachmentsTest.kt android/app/src/main/java/dev/keepongo/core/{Attachments,I18n}.kt -include-runtime -d /tmp/at.jar
import dev.keepongo.core.Attachment
import dev.keepongo.core.Attachments
import java.io.File

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

fun main() {
    // Nomes especiais
    check("remove caminho (../)", Attachments.safeName("../../etc/passwd") == "passwd")
    check("remove barra invertida", Attachments.safeName("C:\\Users\\x\\nota.txt") == "nota.txt")
    check("remove controles e quebras", Attachments.safeName("a\nb\tc\u0007.md") == "abc.md")
    check("troca caracteres reservados", Attachments.safeName("rel: \"final\"?.pdf") == "rel_ _final__.pdf")
    check("preserva acentos e espaços", Attachments.safeName("Relatório de vendas ção.xlsx") == "Relatório de vendas ção.xlsx")
    check("sem ponto inicial (oculto) nem hífen", Attachments.safeName(".env") == "env" && Attachments.safeName("-rf") == "rf")
    check("vazio, '.' e '..' viram 'arquivo'", listOf(null, "", ".", "..", "   ").all { Attachments.safeName(it) == "arquivo" })
    val long = "x".repeat(300) + ".kt"
    check("nome longo encurtado preservando a extensão", Attachments.safeName(long).let { it.length <= 120 && it.endsWith(".kt") })
    check("emoji preservado", Attachments.safeName("🙂 notas.txt") == "🙂 notas.txt")

    // Nomes únicos na pasta de envio
    check("nomes repetidos recebem sufixo", Attachments.uniqueNames(listOf("a.txt", "a.txt", "A.TXT", "b")) == listOf("a.txt", "a (2).txt", "A (3).TXT", "b"))
    check("sem extensão também", Attachments.uniqueNames(listOf("Makefile", "Makefile")) == listOf("Makefile", "Makefile (2)"))

    // Tipos
    check("tipo do provedor tem prioridade", Attachments.mime("image/heic", "x.jpg") == "image/heic")
    check("octet-stream → pela extensão", Attachments.mime("application/octet-stream", "main.rs") == "text/x-rust")
    check("sem tipo e extensão desconhecida", Attachments.mime(null, "dados.bin") == "application/octet-stream")
    check("rótulos", Attachments.kind("image/png", "a.png") == "Imagem" && Attachments.kind("application/pdf", "a.pdf") == "PDF" &&
        Attachments.kind("text/plain", "Main.kt") == "Código" && Attachments.kind("text/plain", "notas.txt") == "Texto" &&
        Attachments.kind("application/zip", "x.zip") == "Compactado" && Attachments.kind("application/octet-stream", "x.bin") == "Arquivo")
    check("tamanhos legíveis", Attachments.human(10) == "10 B" && Attachments.human(2048) == "2 KB" && Attachments.human(-1) == "tamanho desconhecido")

    // Linhas para o núcleo: sem TAB/quebra que corrompam o formato
    val tmp = kotlin.io.path.createTempDirectory("kogatt").toFile()
    val f = File(tmp, "a b.txt").apply { writeText("12345") }
    val lines = Attachments.jniLines(listOf(f to Attachment("content://x", "a\tb\n.txt", "text/plain", 5)))
    check("linha JNI: 4 campos, tamanho real do arquivo copiado", lines.split("\n").size == 1 && lines.split("\t").let { it.size == 4 && it[0] == f.path && it[3] == "5" })

    // Persistência (orientação/recriação) e URIs com caracteres especiais
    val list = listOf(Attachment("content://com.android.providers/doc/1%3A2", "Ação & teste.pdf", "application/pdf", 99), Attachment("content://z", "x", "", -1))
    check("encode/decode preserva a lista", Attachments.decode(Attachments.encode(list)) == list)
    check("decode vazio", Attachments.decode("").isEmpty() && Attachments.decode(null).isEmpty())

    // Limpeza de cópias antigas (não apaga as recentes)
    val root = File(tmp, "attachments").apply { mkdirs() }
    val old = File(root, "old").apply { mkdirs(); File(this, "x").writeText("1"); setLastModified(System.currentTimeMillis() - Attachments.KEEP_MS - 60_000) }
    val fresh = File(root, "fresh").apply { mkdirs(); File(this, "y").writeText("2") }
    check("limpeza remove só envios antigos", Attachments.prune(root) == 1 && !old.exists() && fresh.exists())
    check("limpeza tolera pasta inexistente", Attachments.prune(File(tmp, "nada")) == 0)
    tmp.deleteRecursively()

    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
