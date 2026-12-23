# Avisos de terceiros — KeepOnGo 0.7.6r4 (rascunho para revisão)

Este arquivo reúne os avisos de licença dos componentes distribuídos no APK. O código próprio do
KeepOnGo ainda não possui licença principal definida (decisão reservada à Direção). Inventário
detalhado e análise de compatibilidade: [docs/LICENSING.md](docs/LICENSING.md).

## Componentes no APK

- **Kotlin standard library 2.5.0** — Copyright JetBrains s.r.o. e contribuidores. Licença Apache-2.0
  (`docs/licenses/Apache-2.0.txt`). Incluída no `classes.dex`.
- **Rust standard library e crates** listados em `docs/LICENSING.md` §4 — licenças MIT, Apache-2.0,
  BSD, ISC, Zlib, Unlicense e Unicode-3.0; textos em `docs/licenses/`. Compilados em
  `libkeepongo_core.so` e `libkogtool.so`.
- **GNU Bash 5.3.20** — Copyright Free Software Foundation, Inc. Licença GPL-3.0-or-later
  (`docs/licenses/GPL-3.0-or-later.txt`), distribuído como `libbash.so` a partir do pacote Termux
  `bash=5.3.20`. Código-fonte correspondente: https://ftpmirror.gnu.org/bash/bash-5.3.20.tar.gz
  (e receita/patch do pacote Termux em https://github.com/termux/termux-packages).
- **musl 1.2.6-r7** — Copyright Rich Felker e contribuidores. Licença MIT
  (`docs/licenses/MIT.txt`), distribuída como `libldmusl.so` a partir do Alpine 3.25.1.
- **GNU libstdc++ 15.2.0-r9 e libgcc 15.2.0-r9** — Copyright Free Software Foundation, Inc.
  Pacotes Alpine com licença declarada `GPL-2.0-or-later AND LGPL-2.1-or-later`
  (`docs/licenses/GPL-2.0-or-later.txt`, `docs/licenses/LGPL-2.1-or-later.txt`,
  `docs/licenses/GCC-exception-3.1.txt`). Distribuídos como `libmuslstdcxx.so` e `libmuslgcc.so`.
  Fonte upstream: https://gcc.gnu.org/ e https://gitlab.alpinelinux.org/alpine/aports.
- **`libkogexec.so`, `libkogexec-musl.so`, `libkogload.so`** — código C próprio do repositório
  (`runtime/kogexec/`); sem licença principal definida nesta etapa.

## Componentes obtidos sob demanda (não incluídos no APK)

Pacotes Termux (`dash`, `bash`, `coreutils`, `git`, `nodejs-lts`, `npm`, ferramentas e agentes
instalados pelo usuário) e agentes oficiais (Claude Code, Codex, OpenCode, Antigravity, Gemini CLI
legado) são baixados das fontes oficiais para o armazenamento privado do app. Suas licenças e termos
permanecem os dos respectivos autores; consulte `docs/LICENSING.md` §3. Se o KeepOnGo passar a
redistribuir esses arquivos, os avisos e obrigações correspondentes deverão ser reavaliados.

## Observação

Este rascunho atende ao inventário técnico da KOG-A3 e não substitui revisão jurídica. Em especial,
os componentes GPL/LGPL exigem confirmação das obrigações de fonte e avisos antes de distribuição
pública do APK.
