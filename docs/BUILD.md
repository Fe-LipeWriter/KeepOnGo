# Compilação portátil, testes e reprodutibilidade (KOG-A3)

O KeepOnGo é compilado **inteiramente em Android aarch64**, sem Gradle nem computador:
`cargo` → `kotlinc` → `d8` → `aapt2` → `zip` alinhado (`apkzip.py`) → `apksigner`.
O host de referência é o próprio app KeepOnGo (≥ 0.7.2) ou um runtime Android aarch64 compatível com
prefixo Termux de 31 bytes. **Não há suporte nesta etapa a compilação cruzada em Linux x86_64**:
os hooks dependem de `/system/bin/linker64`, do prefixo de 31 bytes e de clang nativo Android.

## 1. Versões de referência validadas (2026-12-23, 0.7.6r4)

| Ferramenta | Versão |
|---|---|
| Rust (`rustc`/`cargo`) | 1.100.1 |
| Clang/LLVM | 21.1.8 (`--target=aarch64-linux-android24`) |
| OpenJDK | 21.0.13.1 |
| Kotlin (`kotlinc`) | 2.5.0 |
| `aapt2` | 2.20-android-16.0.0_r4 (pacote Termux `aapt2=16.0.0.4-4`) |
| `d8` / `apksigner` | 37.0.0 |
| Python | 3.14.11 |
| `android.jar` de referência | SDK Platform 36 (SHA-256 `d9eb9da8…c59b59f9a`) |
| `org.json:json` (somente testes) | 20240303 (SHA-256 `3cf6cd68…b618414ed`) |

A versão de referência do `android.jar` pode ser obtida do Android SDK Platform 36
(`platforms/android-36/android.jar`). O `json.jar` de teste é
`https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar` (licença Public Domain).
Nenhum dos dois é distribuído no APK.

## 2. Pré-requisitos no aparelho/runtime

No KeepOnGo ou num runtime Android aarch64 com `pkg`:

```sh
pkg install rust c android python
```

Isso instala Rust/clang, OpenJDK 21, Kotlin, `d8`, `aapt2`, `apksigner`, `zip`, `unzip` e Python.
O `npm`/Node não são necessários para compilar o APK; a rede é necessária apenas para baixar crates
Rust que ainda não estejam no cache `CARGO_HOME`.

Diretório de SDK/configuração (fora do repositório):

```sh
export KOG_SDK="$HOME/.kogsdk"
mkdir -p "$KOG_SDK"
# Coloque seu android.jar (API 36) e sua chave de assinatura fora do clone:
#   $KOG_SDK/android.jar
#   $KOG_SDK/debug.keystore  (ou defina KOG_KEYSTORE)
mkdir -p "$KOG_SDK"
cp /caminho/plataformas/android-36/android.jar "$KOG_SDK/android.jar"
cp /caminho/json-20240303.jar "$KOG_SDK/json.jar"   # necessário só para os testes JVM
```

Não copie a chave privada para dentro do clone nem a versione. A receita pública usa **sua própria
chave** ou uma chave de desenvolvimento explícita (`KOG_NEW_KEY=1`, que gera uma assinatura
incompatível com atualizações da chave oficial).

## 3. Variáveis de ambiente

| Variável | Uso |
|---|---|
| `KOG_PREFIX` ou `PREFIX` | Prefixo do runtime aarch64 (31 bytes). Dentro do KeepOnGo já está definido como `/data/data/dev.keepongo.app/usr` |
| `KOG_HOME` | Home do runtime quando não é o `HOME` corrente (para relocação do bash) |
| `KOG_SDK` | Diretório com `android.jar` (e `debug.keystore` se `KOG_KEYSTORE` não for definido); padrão `$HOME/.kogsdk` |
| `KOG_ALPINE` | Raiz da árvore `alpine/` (padrão `$KOG_SDK/alpine`); ver §4 |
| `MUSL_ROOT` | Rootfs Alpine com `usr/include` para recompilar `libkogexec-musl.so`; se ausente, mantém o binário versionado |
| `KOG_HOST_PREFIX` / `KOG_HOST_HOME` | Prefixo/home do runtime host quando diferem de `KOG_PREFIX`/`HOME`; precisam ter 31/32 bytes para realocar o `bash` |
| `KOG_KEYSTORE` | Caminho do keystore (padrão `$KOG_SDK/debug.keystore`) |
| `KOG_KEY_ALIAS` | Alias da chave (padrão `kog`) |
| `KOG_KS_PASS` / `KOG_KEY_PASS` | Senhas fornecidas pelo usuário; nunca são gravadas no repositório |
| `KOG_NEW_KEY=1` | Autoriza explicitamente criar uma chave de desenvolvimento se o keystore não existir |
| `CARGO_TARGET_DIR` | Diretório de build Rust (dentro do app: padrão `$HOME/tmp/kog-target`; fora: `core/target`) |
| `VERSION_CODE` | Sobrescreve o `versionCode` padrão definido em `tools/build-apk.sh` (inteiro fixo, monotonicamente crescente por release, ex.: `179801000` na `0.7.6r5`, independente do relógio) |

## 4. Árvore musl/Alpine para clone limpo

O build dentro do KeepOnGo pode reaproveitar as bibliotecas musl do APK instalado
(`KOG_MUSL_LDSO`). Para um build isolado, sem artefatos de builds anteriores, monte
`$KOG_SDK/alpine` a partir dos pacotes oficiais Alpine 3.25.1:

| Item | Origem oficial | SHA-256 verificado |
|---|---|---|
| `alpine-minirootfs-3.25.1-aarch64.tar.gz` | `https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/` | `ec3045bc27d4fdb0a6f4405f7f8a71058477832225c03f853f062e949d442964` |
| `musl-dev-1.2.6-r7.apk` | `.../main/aarch64/` (cabeçalhos para o hook musl) | `65ae46cabebe8c72e99a81ffcdff53529b4850877dc362e4571f4879e9693cd7` |
| `libstdc++-15.2.0-r9.apk` | `.../main/aarch64/` | `c43039a3fcb19da9d81497b1a6143e77815ad84ec473ca3b63e11de5d8704775` |
| `libgcc-15.2.0-r9.apk` | `.../main/aarch64/` | `d6f0e4e381dc6b91d80d5d9b4754737d31b91397e708a02709eb4bec4fc0c30d` |

Layout esperado:

```text
$KOG_SDK/alpine/
  root/                     # conteúdo do minirootfs + headers do musl-dev
    lib/ld-musl-aarch64.so.1
    usr/include/...
  ext/usr/lib/
    libstdc++.so.6          # symlink + libstdc++.so.6.0.34
    libgcc_s.so.1
```

Receita resumida (host com `curl` e `tar`):

```sh
mkdir -p "$KOG_SDK/alpine/root" "$KOG_SDK/alpine/ext"
curl -fsSLO https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.1-aarch64.tar.gz
echo "ec3045bc27d4fdb0a6f4405f7f8a71058477832225c03f853f062e949d442964  alpine-minirootfs-3.25.1-aarch64.tar.gz" | sha256sum -c -
tar -xzf alpine-minirootfs-3.25.1-aarch64.tar.gz -C "$KOG_SDK/alpine/root"
# musl-dev: baixe de .../main/aarch64/musl-dev-1.2.6-r7.apk, confira o SHA-256 acima e extraia sobre root/
# libstdc++/libgcc: baixe os .apk, confira os SHA-256 e extraia usr/lib de cada um em ext/
```

O pacote `musl-dev` fornece `usr/include` e o symlink `libc.musl-aarch64.so.1`; os `.apk` são
arquivos `tar.gz` com `.PKGINFO` e `.SIGN`.

### Hook musl versionado (`runtime/kogexec/libkogexec-musl.so`)

Procedência: compilado de `runtime/kogexec/kogexec.c` por `runtime/kogexec/build.sh` com clang 21.1.8
(`--target=aarch64-linux-musl`), headers musl 1.2.6-r7 e `ld.lld` do runtime Android. O binário
versionado tem **12.968 bytes** e SHA-256
`787bf7b992ec96bd6d7ed47cf9650c7402833859a0611a264ab56bcf862104d7`; dois clones limpos e um rebuild
direto produziram o mesmo hash. Para recompilar:

```sh
export MUSL_ROOT="$KOG_SDK/alpine/root"
sh runtime/kogexec/build.sh
# gera libkogexec.so (bionic), kogload e libkogexec-musl.so (musl)
```

`libkogexec.so` e `kogload` não são versionados (gerados no build). `libkogexec-musl.so` é mantido
no Git porque o build dentro do app pode não ter o sysroot Alpine; o rebuild acima comprova a receita.

## 5. Compilação do APK

Dentro do KeepOnGo ou em runtime compatível:

```sh
export KOG_SDK="$HOME/.kogsdk"       # com android.jar e keystore fora do clone
# Opcional para clone limpo: KOG_ALPINE/MUSL_ROOT apontando para a árvore §4
sh tools/build-apk.sh                 # -> build/KeepOnGo.apk
```

O script:

1. compila `runtime/kogexec` (bionic, `kogload` e musl se `MUSL_ROOT` existir);
2. copia as bibliotecas musl da árvore Alpine ou, dentro do app sem `KOG_ALPINE`, do APK instalado;
3. reloca o `bash` do prefixo host para o prefixo do app (31/32 bytes);
4. compila o núcleo Rust (`libkeepongo_core.so` e `kogtool`/`libkogtool.so`);
5. compila todo o Kotlin com `kotlinc -no-reflect -no-jdk` contra `android.jar`;
6. gera `classes.dex` via `d8`, recursos via `aapt2`, alinha `.so` e assina com `apksigner`.

O build **não gera chave silenciosamente**: sem keystore e sem `KOG_NEW_KEY=1`, aborta. A chave
original da Direção nunca é copiada para o repositório; para publicar/atualizar o APK oficial use o
keystore privado externo e preserve o certificado histórico
`b65f42528ddaac0e3dfef729332f555a43b7d0b1fa607ecbd957131ac4669971` (verifique com
`apksigner verify --print-certs`). Uma chave de desenvolvimento gera certificado diferente e exige
desinstalação para testar.

## 6. Testes

```sh
sh tools/run-tests.sh
```

O script descobre e executa todas as suítes versionadas:

- `cargo test --release` (núcleo Rust, adaptadores, modelos, protocolo, relocação, redação, permissões);
- testes JVM Kotlin em `tools/tests/`: `AdaptiveTest`, `AdaptiveTransitionTest`, `AttachmentsTest`,
  `FoldersTest`, `I18nTest`, `LayoutTest`, `ModelSelectionTest`, `QuotasTest`, `RecoveryTest`,
  `RepliesTest`, `SecurityTest`.

Requer `json.jar` (org.json 20240303) em `${KOG_SDK:-$HOME/.kogsdk}/json.jar` ou `KOG_JSON_JAR`.
O `tools/kog` prepara `PATH`/ambiente do runtime para `cargo`, `kotlinc`, `java` e testes.

## 7. Validação em clone limpo e reprodutibilidade

Procedimento usado na KOG-A3 (dois clones independentes, sem `build/` nem `core/target/`, targets
Rust separados, mesma árvore Alpine e mesmo `VERSION_CODE=179800999`):

```sh
git clone --branch _dev --single-branch /caminho/KeepOnGo "$HOME/tmp/kog-clean-1"
cd "$HOME/tmp/kog-clean-1"
export KOG_SDK="$HOME/tmp/kogsdk-clean"
export KOG_ALPINE="$KOG_SDK/alpine" MUSL_ROOT="$KOG_SDK/alpine/root"
export CARGO_TARGET_DIR="$HOME/tmp/kog-clean-target-1"
export VERSION_CODE=179800999
sh tools/build-apk.sh
```

Resultado registrado (dois clones, targets e diretórios de trabalho distintos): APK de **7.595.597
bytes**, `versionName 0.7.6r4`, `versionCode 179800999`, SHA-256
`7f301c24eaf9916bf115184fc3da39d90a5a51ead778d56b46a808f051043fd5` **idêntico nos dois builds**; hooks
`libkogexec-musl.so` (`787bf7b9…`), `libkogexec.so` (`3cc2c4c2…`) e `kogload` (`7f9e8010…`) também
idênticos. Sob **condições equivalentes** (mesmo commit, toolchain, SDK/Alpine, chave e
`VERSION_CODE` fixo) a identidade binária foi reproduzida. Sem `VERSION_CODE` fixo, o valor padrão
muda com o relógio e o APK muda de hash; isso é mudança de identidade de versão, não divergência
funcional. Testes também passaram no clone limpo (`tools/run-tests.sh`).

## 8. Signing

### Artefato atual (Beta por APK, sideload)
- Assinado com a chave histórica do projeto (keystore privado, fora do repositório), esquema **v3**
  apenas; certificado SHA-256 `b65f42528ddaac0e3dfef729332f555a43b7d0b1fa607ecbd957131ac4669971`.
- O keystore foi criado como chave de **depuração** de longo prazo (nome de arquivo `debug.keystore`),
  mas o APK **não é `debuggable`** (o manifesto não declara `android:debuggable`; `aapt2 dump badging`
  não mostra `application-debuggable`). O certificado é o que garante a continuidade de atualizações
  das instalações existentes; trocá-lo obrigaria todos a desinstalar (perdendo dados do app).
- Não há v1/v2: o `minSdk` 29 aceita v3. Não há assinatura v4 (`.idsig`).

### Distribuição pública futura
- **GitHub Releases:** pode continuar usando o mesmo certificado, desde que o keystore seja
  guardado com cópia de segurança offline, senha forte e acesso restrito; recomenda-se registrar a
  impressão digital acima nas notas de cada release.
- **Google Play:** exige Android App Bundle (`.aab`) e **Play App Signing**; o Google re-assina com a
  chave de app gerenciada por ele, e o desenvolvedor assina só com uma chave de upload. Os APKs da
  Play terão **certificado diferente** do Beta por sideload: não atualizam por cima de uma instalação
  feita por APK (e vice-versa), salvo se a chave atual for enviada como chave de app para o Play
  (opção do Play Console). A Play também exige justificativa de `FOREGROUND_SERVICE_SPECIAL_USE` e de
  `MANAGE_EXTERNAL_STORAGE`, além de revisão das políticas sobre download de código executável —
  questões de conformidade ainda abertas (etapa separada).
- **Rotação de chave:** o esquema v3.1 permite rotação com linhagem de prova; não foi usado. Nenhuma
  chave nova foi gerada sem autorização.
