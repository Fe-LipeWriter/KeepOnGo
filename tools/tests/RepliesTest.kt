// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Teste de regressão da integridade das respostas (0.7.2), na JVM, sem Android.
// uso: kotlinc tools/tests/RepliesTest.kt android/app/src/main/java/dev/keepongo/core/Replies.kt -include-runtime -d /tmp/r.jar
//      java -jar /tmp/r.jar [log.jsonl ...]
// Com logs: reconstrói cada turno como a conversa faz (mensagens + cartão summary) e confere
// que o texto exibido/copiado é exatamente a mensagem armazenada, uma única vez.
import dev.keepongo.core.Replies
import java.io.File

var fails = 0
fun check(name: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + name); if (!ok) fails++ }

/** Mesmo corte da 0.7.1 (event.rs `clip`): N code points + "…". */
fun clip071(s: String, max: Int): String {
    val cps = s.codePoints().toArray()
    return if (cps.size <= max) s else String(cps, 0, max) + "…"
}

/** Mínimo do JSON de evento necessário aqui (kind, text, delta, summary), sem bibliotecas. */
fun field(line: String, key: String): String? {
    val i = line.indexOf("\"$key\":"); if (i < 0) return null
    var j = i + key.length + 3
    if (line[j] != '"') return line.substring(j).takeWhile { it != ',' && it != '}' }
    val sb = StringBuilder(); j++
    while (line[j] != '"') {
        if (line[j] == '\\') { j++
            when (line[j]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                'u' -> { sb.append(line.substring(j + 1, j + 5).toInt(16).toChar()); j += 4 }
                else -> sb.append(line[j]) }
        } else sb.append(line[j])
        j++
    }
    return sb.toString()
}

fun main(args: Array<String>) {
    val long = (0 until 5000).joinToString("") { listOf("á", "b", "ç", "🙂", " ", "palavra")[it % 6] }
    check("eco inteiro é ocultado", Replies.isEcho(long, long))
    check("eco cortado pela 0.7.1 é ocultado (log antigo)", Replies.isEcho(clip071(long, 500), long))
    check("eco com espaços nas pontas", Replies.isEcho("\n$long  ", long))
    check("resumo diferente aparece", !Replies.isEcho("Outro texto", long))
    check("resumo sem mensagem aparece", !Replies.isEcho(long, null))
    check("prefixo sem reticências não é eco", !Replies.isEcho(long.take(500), long))
    check("reticências legítimas iguais à mensagem", Replies.isEcho("Fim…", "Fim…"))

    for (path in args) {
        var last: String? = null; var turn = 0
        File(path).forEachLine { l ->
            when (field(l, "kind")) {
                "message" -> { val t = field(l, "text") ?: ""; last = if (field(l, "delta") == "true" && last != null) last + t else t }
                "finished" -> { turn++
                    val shown = mutableListOf<String>()
                    last?.takeIf { it.isNotBlank() }?.let { shown += it.trim() }
                    val s = field(l, "summary")
                    if (s != null && s != "null" && s.isNotBlank() && !Replies.isEcho(s, last)) shown += s.trim()
                    val copied = shown.lastOrNull()
                    check("${File(path).name} turno $turn: 1 resposta exibida (${shown.size}), copiada = armazenada (${last?.trim()?.length} chars)",
                        shown.size == 1 && copied == last?.trim())
                }
            }
        }
    }
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails > 0) kotlin.system.exitProcess(1)
}
