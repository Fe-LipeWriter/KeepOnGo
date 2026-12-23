# Auditoria do repositório KeepOnGo (KOG-A3, concluída na KOG-A5)

Data: 2026-12-23 · base: ramificação `_dev` a partir de `f72e606` (0.7.6r3) · sem reescrita de histórico.
Método: `git ls-files`, `git log --all --name-only`, `git grep`, varredura de todos os blobs dos
commits/refs disponíveis com `git cat-file --batch` e varredura do sistema de arquivos do projeto
(incluindo ignorados `build/` e `core/target/`), além de `git fsck --full`.

## 1. Estado do Git

- Ramificações: `_dev` (desenvolvimento) e `master` (histórico, parada em `4847754` / v0.7.4r2).
- Tags: `v0.6.0`, `v0.7.0`, `v0.7.1`, `v0.7.4r2`. Remotos: nenhum configurado.
- `git fsck --full`: sem erros; objetos íntegros.
- Autoria preservada em todo o histórico (identidade Git única do autor; ver §7).
- Nenhum commit antigo foi reescrito ou reordenado.

## 2. Credenciais, chaves e segredos

| Verificação | Resultado |
|---|---|
| Chaves privadas (`-----BEGIN … PRIVATE KEY-----`, OpenSSH) em arquivos rastreados e histórico | **Nenhuma** |
| Keystores/JKS/P12/PEM/ENV/`auth`/`id_rsa*` dentro do projeto (rastreados ou ignorados) | **Nenhum** |
| Padrões de tokens (Anthropic/OpenAI/Google/GitHub/Slack/AWS/JWT) em arquivos e histórico | Apenas literais sintéticos de teste/padrões de redação em `core/src/redact.rs`, `Redact.kt` e `SecurityTest.kt`; nenhum segredo real |
| Atribuições de variáveis de API com valor real | Nenhuma (apenas nomes de chaves e padrões) |
| Credenciais de agentes no aparelho (`~/.claude`, `~/.codex`, `~/.local/share/opencode`, `~/.gemini`) | Fora do repositório, na área privada do app; não copiadas nem versionadas |

A chave de assinatura oficial continua **fora do repositório** (`~/.kogsdk/debug.keystore`, área
privada do app, permissão 600). Nenhum valor de segredo foi exposto nesta auditoria.

## 3. Informações pessoais e caminhos de ambiente

- **Histórico (todas as versões):** nome/e-mail do autor nos commits (metadado Git normal; identidade
  preservada conforme instrução).
- **Histórico e documentação:** referências a caminhos de desenvolvimento/armazenamento do aparelho
  (`/data/data/com.vscodroid/...`, `/data/data/com.termux/...`, `/storage/emulated/0/Projetos`,
  `/sdcard/Download`) em `README.md`, `docs/RESULTS.md`, `docs/DECISIONS.md`, `docs/LIMITATIONS.md`,
  scripts antigos. Não são credenciais.
- **Scripts atuais saneados:** `tools/build-apk.sh`, `tools/kog`, `tools/kogpkg.py` e
  `runtime/kogexec/build.sh` não dependem mais do prefixo fixo do VSCodroid; usam
  `KOG_PREFIX`/`PREFIX`, `KOG_SDK`, `KOG_HOST_PREFIX`/`KOG_HOST_HOME` e valores derivados.
  Caminhos `/data/data/dev.keepongo.app/...` e o prefixo Termux de 31 bytes permanecem por requisito
  técnico do applicationId/relocação (documentados em `docs/BUILD.md`).
- **Se a Direção quiser remover esses dados do histórico público:** autorizar uma reescrita
  controlada (ex.: `git filter-repo` com `--mailmap` para identidade e `--replace-text` para caminhos
  locais em docs), recriar tags/ramos e coordenar a troca do repositório remoto. **Não foi feito**
  nesta etapa.

## 4. Artefatos e `.gitignore`

- **Removidos do controle de versão:** dois arquivos vazios acidentais
  `runtime/kogexec/kogexec.o.device-1797804690636` e `...637` (rastreados desde a baseline).
- **Mantido intencionalmente versionado:** `runtime/kogexec/libkogexec-musl.so` (hook musl para
  compilar dentro do app sem sysroot Alpine). Procedência, receita reproduzível e hash estão em
  `docs/BUILD.md`; o binário foi recompilado a partir de `kogexec.c` atual e confere com o build de
  dois clones limpos (`787bf7b9…862104d7`).
- **Ignorados e não versionados:** `build/` (~28 MB), `core/target/` (~345 MB), `runtime/kogexec/*.so`
  gerados, `runtime/kogexec/kogload`, `*.o`, `*.o.*`, `*.part`, `*.apk`, `*.idsig`.
- **`.gitignore` reforçado:** passou a cobrir `*.apk`, `*.idsig`, `*.part`, `*.o.*` e padrões de
  chaves/segredos locais (`*.keystore`, `*.jks`, `*.p12`, `*.pem`, `*.key`, `.env`).
- Nenhum arquivo necessário à compilação foi removido; o clone limpo compila sem `build/` ou
  `core/target/` (ver `RESULTS.md`, Fase 14).

## 5. Pacotes de terceiros e procedência

Inventário completo: `docs/LICENSING.md`; avisos: `THIRD_PARTY_NOTICES.md`; confiança dos repositórios:
`docs/PACKAGE_TRUST.md`. Não há outro repositório Git, submódulo ou LFS no projeto.

## 6. Varredura de segredos concluída (KOG-A5, 2026-12-23)

- **Escopo:** todos os objetos do repositório — 357 blobs, 245 árvores, 19 commits e 4 tags anotadas
  (`git cat-file --batch-all-objects`), refs `_dev`, `master`, `v0.6.0`, `v0.7.0`, `v0.7.1`,
  `v0.7.4r2`; `git fsck --full` sem erros. Também o workspace, incluindo arquivos ignorados (`build/`),
  exceto `core/target/` (artefatos de compilação Rust).
- **Padrões:** chaves privadas PEM/OpenSSH/PGP, keystore JKS (magic), tokens Anthropic (`sk-ant-`),
  OpenAI (`sk-`/`sk-proj-`), Google API (`AIza`), OAuth Google (`ya29.`, `GOCSPX-`), GitHub
  (`ghp_`… / `github_pat_`), Slack, AWS (`AKIA`), JWT, npm (`npm_`, `_authToken`) e atribuições
  `password/secret/api_key = "…"`. Detector validado com controle positivo sintético.
- **Resultado:** **nenhuma ocorrência** no histórico nem no workspace. Nenhum keystore, `.env`, `.pem`,
  `.p12`, `.jks` ou `.key` no projeto. A chave de assinatura continua fora do repositório.
- **`tools/npmrc`:** rastreado desde o commit-base `07fada0` (único commit que o altera). Contém
  apenas três opções públicas do npm (`fund`, `audit`, `update-notifier`), **sem credenciais, tokens
  ou registro privado**. É usado por `tools/kog` como `NPM_CONFIG_USERCONFIG`. Pode ser publicado.
- **Caminhos:** os arquivos rastreados atuais só contêm caminhos técnicos públicos (prefixo Termux
  `/data/data/com.termux/files/...` e o do próprio app). Documentos históricos (`docs/RESULTS.md`)
  citam `/sdcard/Download` e, em versões antigas do histórico, caminhos do ambiente de
  desenvolvimento anterior; não são credenciais.

## 7. Dados de autoria que ficarão públicos

Ao publicar o histórico atual no GitHub, ficarão visíveis em **todos os 19 commits e nas 4 tags
anotadas**: o nome de autor/committer Git `felipesantos.writer` e o **endereço de e-mail pessoal**
associado (Gmail), além das datas/fusos dos commits. Os commits feitos com assistência também trazem
a linha `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. A conta de publicação
(`Fe-LipeWriter`) é diferente do nome nos commits. **Nada foi reescrito.** Se a Direção não quiser o
e-mail público, as opções são: reescrita autorizada com `git filter-repo --mailmap` (muda todos os
hashes e tags) ou publicar um histórico novo a partir de um único commit; ambas exigem autorização.

## 8. Pendências remanescentes à publicação

1. ~~Licença principal~~ — Apache-2.0 aplicada (KOG-A5).
2. ~~Obrigações GPL/LGPL~~ — avisos no APK e fonte correspondente preparada (KOG-A5); falta publicar o
   arquivo de fontes junto do APK. Termos dos agentes sob demanda continuam a confirmar.
3. ~~Autenticação do índice Termux~~ — implementada na v0.7.6r5 e validada ponta a ponta na KOG-A5.
4. Decidir se o e-mail pessoal permanecerá no histórico público (§7; requer autorização para mudar).
5. Revisão nativa das traduções (10 idiomas) antes de considerar o acabamento final.
6. Homologação em outros dispositivos Android; as validações atuais referem-se ao aparelho de teste
   e às homologações registradas pela Direção, não a todos os aparelhos.
