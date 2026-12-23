# Licenciamento e inventário de terceiros (KOG-A5, v0.7.6r6)

> **Estado (2026-12-23):** a Direção autorizou e foi aplicada a **Apache-2.0** ao código próprio do
> KeepOnGo (`LICENSE` com o texto oficial, `NOTICE`, `SPDX-License-Identifier: Apache-2.0` em todos os
> fontes próprios, `license = "Apache-2.0"` no `Cargo.toml`). Componentes de terceiros **não** foram
> relicenciados. Este documento é inventário técnico, não parecer jurídico.

## 1. Licença principal e compatibilidade

- **Código próprio** (Kotlin, Rust, C de `runtime/kogexec`, scripts, catálogos i18n, ícones): Apache-2.0.
- **Dependências permissivas** (MIT, Apache-2.0, BSD, ISC, Zlib, Unlicense, Unicode-3.0): compatíveis;
  avisos preservados em `THIRD_PARTY_NOTICES.md` e no APK (`assets/licenses/`).
- **GPL/LGPL no APK** (Bash, gpgv, libgcrypt/libgpg-error/libassuan/nPth, runtime GCC): obras separadas,
  executadas como processos ou bibliotecas dinâmicas substituíveis; permanecem sob suas licenças.
  Obrigações atendidas na v0.7.6r6 (ver §5): textos completos no APK, avisos de copyright, e
  **código-fonte correspondente exato** em pacote separado da release, com receitas e patches.
- **Agentes e pacotes sob demanda** não são distribuídos pelo APK (§3).

## 2. Componentes efetivamente distribuídos no APK (v0.7.6r6)

| Componente no APK | Versão/origem | Licença | Uso/distribuição | Obrigações/restrições |
|---|---|---|---|---|
| `classes.dex` — código Kotlin próprio | repositório KeepOnGo; compilado com Kotlin 2.5.0 | Apache-2.0 (obra própria) | Executado pela JVM Android | — |
| `classes.dex` — `kotlin-stdlib` | Kotlin 2.5.0, JetBrains | Apache-2.0 | Incluída no dex pelo `kotlinc` | Preservar licença/aviso Apache-2.0 |
| `libkeepongo_core.so` | Compilado do `core/` Rust (rustc 1.100.1) + crates da seção 4 | Obra própria + crates MIT/Apache/Unlicense/Zlib/Unicode-3.0 | Biblioteca JNI no APK | Avisos dos crates; ver `THIRD_PARTY_NOTICES.md` |
| `libkogtool.so` | Compilado de `core/src/bin/kogtool.rs` + mesmos crates | Obra própria + crates acima | `pkg`/ferramentas no APK | Avisos dos crates |
| `libkogexec.so`, `libkogexec-musl.so` | Compilados de `runtime/kogexec/kogexec.c` (C próprio) | Apache-2.0 (obra própria) | Hooks de execução no APK | Não contêm libc linkada estaticamente; `libkogexec-musl.so` depende de `libc.musl-aarch64.so.1` |
| `libkogload.so` | Compilado de `runtime/kogexec/kogload.c` (C próprio) | Apache-2.0 (obra própria) | Carregador de ELF estático no APK | — |
| `libbash.so` | GNU Bash **5.3.20** (pacote Termux `bash=5.3.20`) | **GPL-3.0-or-later** | Interpretador empacotado como biblioteca executável | Licença completa `docs/licenses/GPL-3.0-or-later.txt`; copyright FSF; oferecer fonte correspondente do Bash 5.3.20 e preservar avisos |
| `libldmusl.so` | musl **1.2.6-r7**, Alpine 3.25.1 (`/lib/ld-musl-aarch64.so.1`) | **MIT** | Loader/libc musl no APK | Incluir copyright e texto MIT (`docs/licenses/MIT.txt`) |
| `libmuslstdcxx.so` | GNU libstdc++ **15.2.0-r9**, pacote Alpine (`libstdc++`) | Metadados Alpine: **GPL-2.0-or-later AND LGPL-2.1-or-later**; upstream GCC com GCC Runtime Library Exception | Runtime C++ musl para OpenCode/Claude | Incluir textos/avisos; revisar exceção GCC e oferta de fonte; não relicenciar como Apache-2.0 |
| `libmuslgcc.so` | GNU libgcc **15.2.0-r9**, pacote Alpine (`libgcc`) | Metadados Alpine: **GPL-2.0-or-later AND LGPL-2.1-or-later**; upstream GCC com GCC Runtime Library Exception | Runtime C musl | Idem acima |
| `libgpgv.so` | GnuPG `gpgv` **2.5.25** (pacote Termux `gpgv=2.5.25`) | **GPL-3.0-or-later** | Verificador OpenPGP independente (invocado como processo externo) | Preservar licença/copyright; fornecer código-fonte correspondente + receitas Termux em distribuição pública |
| `libgcrypt.so`, `libgpg-error.so`, `libassuan.so`, `libnpth.so` | Bibliotecas GnuPG (pacotes Termux `libgcrypt=1.12.5`, `libgpg-error=1.61`, `libassuan=3.0.2-1`, `libnpth=1.8`) | **LGPL-2.1-or-later** (e trechos GPL/BSD em ferramentas auxiliares não embutidas) | Bibliotecas dinâmicas usadas exclusivamente pelo `libgpgv.so` (`$PREFIX/lib/kog-gpg/`) | Preservar textos LGPL-2.1 (`docs/licenses/LGPL-2.1-or-later.txt`) e oferecer fonte correspondente |
| `libgpgbz2.so`, `libgpgz.so` | `bzip2` **1.0.8-8** e `zlib` **1.4** (pacotes Termux `libbz2`, `zlib`) | **bzip2-1.0.6** (BSD-style) e **Zlib** | Bibliotecas dinâmicas usadas exclusivamente pelo `libgpgv.so` (`libbz2.so.1.0`, `libz.so.1`) | Preservar avisos de copyright (`docs/licenses/Zlib.txt`, `THIRD_PARTY_NOTICES.md`) |
| Ícones vetoriais, recursos XML, fontes de UI | Código próprio em `android/app/src/main/res` | Obra própria | Desenhados em Canvas/XML, sem fontes ou imagens de terceiros | — |
| Catálogos i18n (`assets/i18n/*.tsv`) | Textos próprios gerados/revisados no projeto | Obra própria | 10 idiomas (9 traduzidos + pt-BR fonte) | Traduções geradas por IA sujeitas a revisão comunitária |

Hashes de referência dos artefatos Alpine/Bash (verificados no aparelho):
`libldmusl.so` `4723e4ca…1e6d59141e`, `libmuslstdcxx.so` `3671d789…4a956a97037`,
`libmuslgcc.so` `b83bc14b…6e4e2cdb37b473`, `libkogexec-musl.so` `787bf7b9…862104d7` (12.968 bytes),
`libbash.so` `3fea50b4…9306ce4d7` (origem Termux Bash 5.3.20).

## 3. Ferramentas e componentes NÃO distribuídos no APK

| Categoria | Componentes e versões de referência | Licença/origem | Uso | Distribuição |
|---|---|---|---|---|
| Build Android | Android SDK Platform **36** `android.jar`, `aapt2` 16.0.0.4 / 2.20-android-16.0.0_r4, `d8`/`apksigner` 37.0.0 | Apache-2.0 / termos Android SDK | Compilação e empacotamento | Não embutidos no APK |
| Toolchain | rustc/cargo **1.100.1**, clang/LLVM **21.1.8**, OpenJDK **21.0.13.1**, Kotlin **2.5.0**, Python **3.14.11** | MIT/Apache-2.0; Apache-2.0; GPL-2.0 com Classpath Exception; Apache-2.0; PSF-2.0 | Compilação local | Não embutidos no APK |
| Teste JVM | `org.json:json:20240303` (`json.jar`, `3cf6cd68…b618414ed`) | Public Domain (JSON-java) | Testes; caminho de build/teste | Não embutido no APK |
| Runtime Termux base (instalado sob demanda) | dash, bash, coreutils, git, nodejs-lts, npm, ripgrep, findutils, grep, sed, diffutils, less, procps, ca-certificates, openssh, curl, tar, gzip | Licenças diversas (GPL/BSD/MIT/Apache/Artistic/MPL); cada pacote do repositório oficial Termux | Baixado para o aparelho pelo `Bootstrap` a pedido do usuário | **Não distribuído pelo APK**; o usuário instala na própria área do app |
| Conjuntos de ferramentas (`pkg`) | git, node, python, c, rust, go, java, kotlin, android, ruby, php, utils (e pacotes individuais) | Licenças upstream de cada pacote Termux | Instalados/removidos sob demanda | Não distribuídos pelo APK |
| Agentes (npm/manifesto oficial) | `@anthropic-ai/claude-code-linux-arm64-musl` 2.1.353 (licença proprietária `LICENSE.md`), `@openai/codex` 0.179.0 (Apache-2.0), `opencode-linux-arm64-musl` 1.19.6 (licença não declarada no pacote instalado), `@google/gemini-cli` 0.74.1 (Apache-2.0, legado), Antigravity CLI (binário oficial Google, termos proprietários) | Origem oficial de cada fornecedor | Instalados sob demanda pelo usuário na área privada | **Não distribuídos pelo APK**; sujeitos aos termos dos fornecedores |

`npm`/`corepack` e dependências transitivas npm também são baixados sob demanda e não entram no APK.

## 4. Dependências Rust efetivamente compiladas no alvo Android

Tabela gerada a partir de `Cargo.lock`/`cargo tree --target aarch64-linux-android` (2026-12-23).
Crates listados em `Cargo.lock` só para Windows/WASM não são linkados no APK.

| Crate | Versão | Licença declarada | Repositório |
|---|---|---|---|
| `anyhow` | 1.0.105 | MIT OR Apache-2.0 | https://github.com/dtolnay/anyhow |
| `jni` | 0.21.1 | MIT/Apache-2.0 | https://github.com/jni-rs/jni-rs |
| `cesu8` | 1.1.0 | Apache-2.0/MIT | https://github.com/emk/cesu8-rs |
| `cfg-if` | 1.0.5 | MIT OR Apache-2.0 | https://github.com/rust-lang/cfg-if |
| `combine` | 4.6.10 | MIT | https://github.com/Marwes/combine |
| `bytes` | 1.12.2 | MIT | https://github.com/tokio-rs/bytes |
| `memchr` | 2.8.4 | Unlicense OR MIT | https://github.com/BurntSushi/memchr |
| `jni-sys` | 0.3.1 / 0.4.1 | MIT OR Apache-2.0 | https://github.com/jni-rs/jni-sys |
| `jni-sys-macros` | 0.4.1 | MIT OR Apache-2.0 | https://github.com/jni-rs/jni-sys |
| `quote` | 1.0.47 | MIT OR Apache-2.0 | https://github.com/dtolnay/quote |
| `proc-macro2` | 1.0.107 | MIT OR Apache-2.0 | https://github.com/dtolnay/proc-macro2 |
| `unicode-ident` | 1.0.27 | (MIT OR Apache-2.0) AND Unicode-3.0 | https://github.com/dtolnay/unicode-ident |
| `syn` | 2.0.119 / 3.0.10 | MIT OR Apache-2.0 | https://github.com/dtolnay/syn |
| `log` | 0.4.35 | MIT OR Apache-2.0 | https://github.com/rust-lang/log |
| `thiserror` / `thiserror-impl` | 1.0.69 | MIT OR Apache-2.0 | https://github.com/dtolnay/thiserror |
| `walkdir` | 2.5.1 | Unlicense/MIT | https://github.com/BurntSushi/walkdir |
| `same-file` | 1.0.6 | Unlicense/MIT | https://github.com/BurntSushi/same-file |
| `libc` | 0.2.192 | MIT OR Apache-2.0 | https://github.com/rust-lang/libc |
| `lzma-rs` | 0.3.0 | MIT | https://github.com/gendx/lzma-rs |
| `byteorder` | 1.5.1 | Unlicense OR MIT | https://github.com/BurntSushi/byteorder |
| `crc` | 3.4.0 | MIT OR Apache-2.0 | https://github.com/mrhooray/crc-rs |
| `crc-catalog` | 2.5.0 | MIT OR Apache-2.0 | https://github.com/akhilles/crc-catalog |
| `once_cell` | 1.21.4 | MIT OR Apache-2.0 | https://github.com/matklad/once_cell |
| `serde`, `serde_core`, `serde_derive` | 1.0.230 | MIT OR Apache-2.0 | https://github.com/serde-rs/serde |
| `serde_json` | 1.0.157 | MIT OR Apache-2.0 | https://github.com/serde-rs/json |
| `foldhash` | 0.2.0 | Zlib | https://github.com/orlp/foldhash |
| `indexmap` | 2.15.0 | Apache-2.0 OR MIT | https://github.com/indexmap-rs/indexmap |
| `equivalent` | 1.0.3 | Apache-2.0 OR MIT | https://github.com/indexmap-rs/equivalent |
| `hashbrown` | 0.17.2 | MIT OR Apache-2.0 | https://github.com/rust-lang/hashbrown |
| `itoa` | 1.0.19 | MIT OR Apache-2.0 | https://github.com/dtolnay/itoa |
| `zmij` | 1.0.23 | MIT | https://github.com/dtolnay/zmij |
| `tar` | 0.4.47 | MIT OR Apache-2.0 | https://github.com/composefs/tar-rs |
| `filetime` | 0.2.30 | MIT/Apache-2.0 | https://github.com/alexcrichton/filetime |
| `tokio` / `tokio-macros` | 1.55.0 / 2.7.2 | MIT | https://github.com/tokio-rs/tokio |
| `mio` | 1.2.6 | MIT | https://github.com/tokio-rs/mio |
| `pin-project-lite` | 0.2.19 | Apache-2.0 OR MIT | https://github.com/taiki-e/pin-project-lite |
| `signal-hook-registry` | 1.4.9 | MIT OR Apache-2.0 | https://github.com/vorner/signal-hook |
| `errno` | 0.3.15 | MIT OR Apache-2.0 | https://github.com/lambda-fairy/rust-errno |
| `socket2` | 0.6.7 | MIT OR Apache-2.0 | https://github.com/rust-lang/socket2 |

Textos de licença aplicáveis foram separados em `docs/licenses/` (Apache-2.0, MIT, BSD-3-Clause,
ISC, Zlib, Unlicense, Unicode-3.0, GPL-3.0-or-later, GPL-2.0-or-later, LGPL-2.1-or-later,
GCC-exception-3.1). Os avisos consolidados estão em `THIRD_PARTY_NOTICES.md` na raiz.

## 5. Cumprimento das obrigações (KOG-A5)

| Obrigação | Como foi atendida | Evidência |
|---|---|---|
| Texto das licenças acompanhando o binário | `assets/licenses/` no APK: GPL-3.0, GPL-2.0, LGPL-2.1, GCC-exception-3.1, Apache-2.0, Unlicense, Unicode-3.0, Zlib, `musl-COPYRIGHT`, `bzip2-LICENSE`, `zlib-LICENSE`, `rust-crates.txt` (arquivos de licença de cada crate), `NOTICES.txt` | `LicensingTest`; Configurações → Sobre → Licenças de terceiros |
| Avisos de copyright | `NOTICES.txt` (app) e `THIRD_PARTY_NOTICES.md` (repositório) | idem |
| Código-fonte correspondente (GPL-3.0 §6, LGPL-2.1 §6) | Arquivo `KeepOnGo-0.7.6r6-third-party-sources.tar` (135.383.040 bytes) a publicar na mesma página da release, com tarballs upstream exatos, patches oficiais do Bash 001–020, receitas Termux (commit fixado, incluindo `scripts/build`) e Alpine aports (gcc/musl), chaves upstream, `SHA256SUMS` e `SOURCES.md` | Assinaturas OpenPGP upstream conferidas; SHA-256/512 iguais aos das receitas; ver `docs/release/v0.7.6r6.md` |
| Correspondência binário ↔ fonte | Os 11 binários de terceiros do APK foram comparados com os arquivos dos pacotes oficiais Termux/Alpine: 10 idênticos byte a byte; `libbash.so` idêntico após a relocação de prefixo de mesmo tamanho feita por `tools/build-apk.sh` | `docs/RESULTS.md` (KOG-A5) |
| Modificações declaradas | Única modificação: troca de strings de prefixo no `libbash.so` (script público `tools/build-apk.sh`) | `SOURCES.md` |
| Oferta escrita | Em `NOTICES.txt` e `THIRD_PARTY_NOTICES.md` (3 anos) | — |
| LGPL: substituibilidade | Bibliotecas GnuPG carregadas dinamicamente de `$PREFIX/lib/kog-gpg/` | — |

### Pendências remanescentes
1. Publicar o arquivo de fontes **na mesma release** do APK (a oferta depende disso).
2. Confirmar termos de Claude Code e Antigravity (proprietários) e a licença upstream do OpenCode para
   o fluxo de instalação sob demanda (não distribuídos pelo KeepOnGo).
3. Revisão jurídica opcional recomendada antes da Google Play (etapa separada).
