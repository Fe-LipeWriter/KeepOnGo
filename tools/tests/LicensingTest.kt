// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Conformidade de licenciamento (KOG-A5): licença principal, SPDX, avisos no APK e inventário.
// uso: kotlinc tools/tests/LicensingTest.kt -include-runtime -d /tmp/lic.jar && java -jar /tmp/lic.jar (na raiz)
import java.io.File

var fails = 0
fun check(n: String, ok: Boolean) { println((if (ok) "ok   " else "FALHA ") + n); if (!ok) fails++ }

fun main() {
    val root = File(".").canonicalFile
    val lic = File(root, "LICENSE").readText()
    check("LICENSE é o texto oficial Apache-2.0", lic.contains("Apache License") && lic.contains("Version 2.0, January 2004") &&
        lic.contains("END OF TERMS AND CONDITIONS"))
    check("NOTICE presente e cita componentes não relicenciados", File(root, "NOTICE").readText().let { it.contains("NOT relicensed") })

    val src = root.walkTopDown().onEnter { it.name !in setOf("build", "target", ".git") }
        .filter { it.isFile && (it.extension in setOf("kt", "rs", "c", "sh", "py", "kts") || it.path.endsWith("tools/kog")) }.toList()
    val missing = src.filter { !it.readText().take(400).contains("SPDX-License-Identifier: Apache-2.0") }
    check("todos os ${src.size} fontes próprios com SPDX Apache-2.0 (faltando: ${missing.map { it.name }})", missing.isEmpty())
    check("Cargo.toml declara Apache-2.0", File(root, "core/Cargo.toml").readText().contains("license = \"Apache-2.0\""))

    val assets = File(root, "android/app/src/main/assets/licenses")
    val names = assets.list().orEmpty().toSet()
    for (f in listOf("NOTICES.txt", "Apache-2.0.txt", "GPL-3.0-or-later.txt", "LGPL-2.1-or-later.txt", "GPL-2.0-or-later.txt",
        "GCC-exception-3.1.txt", "musl-COPYRIGHT.txt", "bzip2-LICENSE.txt", "zlib-LICENSE.txt", "rust-crates.txt"))
        check("APK inclui licenses/$f", f in names)
    check("GPL-3.0 completo (não link)", File(assets, "GPL-3.0-or-later.txt").readText().contains("END OF TERMS AND CONDITIONS"))

    // Cada binário de terceiros empacotado pelo build aparece nos avisos do app e no inventário público.
    val notices = File(assets, "NOTICES.txt").readText()
    val tp = File(root, "THIRD_PARTY_NOTICES.md").readText()
    val build = File(root, "tools/build-apk.sh").readText()
    val third = listOf("libbash.so", "libgpgv.so", "libgcrypt.so", "libgpg-error.so", "libassuan.so", "libnpth.so",
        "libgpgbz2.so", "libgpgz.so", "libmuslstdcxx.so", "libmuslgcc.so", "libldmusl.so")
    for (so in third) check("$so: empacotado, nos avisos do app e no THIRD_PARTY_NOTICES", build.contains(so) && notices.contains(so) && tp.contains(so))
    check("avisos indicam a fonte correspondente separada", notices.contains("third-party-sources.tar"))

    // Crates Rust: cada crate do Cargo.lock linkado tem seção no arquivo de avisos
    val crates = File(assets, "rust-crates.txt").readText()
    for (c in listOf("tokio", "serde_json", "jni", "tar", "lzma-rs", "memchr", "foldhash", "libc"))
        check("aviso do crate $c", Regex("""(?m)^$c \d""").containsMatchIn(crates))

    // Interface: avisos acessíveis em Configurações > Sobre, com texto traduzido
    val settings = File(root, "android/app/src/main/java/dev/keepongo/ui/SettingsScreen.kt").readText()
    check("Sobre abre licenças de terceiros a partir dos assets", settings.contains("assets.list(\"licenses\")") && settings.contains("tr(\"Licenças de terceiros\")"))
    val en = File(root, "android/app/src/main/assets/i18n/en.tsv").readText()
    check("rótulo traduzido (en)", en.contains("Licenças de terceiros\tThird-party licenses"))
    println(if (fails == 0) "TUDO OK" else "$fails FALHA(S)")
    if (fails != 0) kotlin.system.exitProcess(1)
}
