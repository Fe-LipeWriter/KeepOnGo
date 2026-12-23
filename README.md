# KeepOnGo

**Versão 0.7.6r5** · Android 10+ (arm64) · desenvolvimento e build inteiramente no celular, sem computador

> **Publicação:** preparação para a primeira Beta pública (GitHub) em andamento na KOG-A3. Nada foi
> publicado; a ramificação `_dev` não foi integrada a `master`. Licença principal e verificação de
> assinatura do índice de pacotes ainda pendentes de decisão da Direção (ver `docs/LICENSING.md` e
> `docs/PACKAGE_TRUST.md`).


## Finalidade

O KeepOnGo é uma IDE Android orientada a **agentes de IA de programação**, como Claude Code, Codex, Antigravity e OpenCode.
Não é um editor de código adaptado ao celular. Você descreve a tarefa, o agente trabalha numa pasta do aparelho
e você acompanha, aprova e responde por uma conversa pensada para tela pequena.

Prioridades do projeto, nesta ordem:
1. **Execução contínua em segundo plano**, inclusive com a tela bloqueada, e **recuperação de sessões** interrompidas.
2. Uso das **contas e assinaturas que você já tem** (login oficial de cada agente), sem chaves de API obrigatórias.
3. **Leveza:** APK de cerca de 7 MB, Views nativas e núcleo em Rust. Linguagens e ferramentas são instaladas só quando um projeto precisa.
4. **Autossuficiência:** desenvolver, compilar e manter projetos (inclusive o próprio KeepOnGo) sem depender de outro app.

## Legenda de estado

| Marca | Significado |
|---|---|
| ✅ **Validado** | Testado no aparelho (Xiaomi, Android 15), com evidência em [docs/RESULTS.md](docs/RESULTS.md) |
| 🧪 **Experimental** | Implementado e compilado, testado só em parte (camadas inferiores) ou nunca visto rodando na interface |
| ⏳ **Pendente** | Depende de conta do usuário, de teste real ou ainda não foi implementado |

## Agentes suportados

| Agente | Integração | Login | Modelo e esforço | Estado |
|---|---|---|---|---|
| **Claude Code** | `stream-json` + permissões pela interface (`--permission-prompt-tool stdio`) | `claude auth login` (Pro/Max) ou conta do Console | Catálogo dinâmico com esforço por modelo. O modelo é confirmado pelo agente; o esforço é aplicado, mas o agente não confirma qual usou | ✅ tarefas reais, permissões, troca de modelo na conversa |
| **Codex** | `codex exec --json` (sem aprovações interativas: o modo não interativo não oferece) | `codex login` pelo navegador ou por código de dispositivo | Catálogo via `codex app-server` (`model/list`) | ✅ **autenticado e executou comandos reais** (homologação da Direção) |
| **Antigravity** (substitui o Gemini CLI) | Servidor ACP oficial `antigravity acp` | `antigravity login --no-browser` (conta Google) | Catálogo ACP: modelos com esforço embutido no id (ex.: `...-high`) são diferenciados dos configuráveis; nenhum esforço separado é enviado quando já está no id | ✅ **operacional** (homologação da Direção); catálogo real e protocolo testados |
| **OpenCode** | ACP `opencode acp` | Tela nativa: provedor → método → navegador ou chave (com Colar) | Catálogo ACP + variantes; modelo e esforço confirmados pelo agente | ✅ tarefas reais, confirmação de esforço, troca de modelo na conversa |

O **Gemini CLI** foi descontinuado no app (o Google direcionou as contas pessoais ao Antigravity). As conversas antigas continuam legíveis.

**Homologações registradas pela Direção (2026-12):** os quatro agentes estão operacionais; o Codex
foi autenticado e executou comandos reais; a recuperação automática após atualização foi validada
com OpenCode; a interface adaptativa foi homologada no aparelho da Direção; a internacionalização
tem dez idiomas, com traduções ainda sujeitas a revisão comunitária. Essas evidências referem-se aos
aparelhos/contas testados e **não são extrapoladas para todos os dispositivos Android**.

## Funcionalidades

### ✅ Validadas
- **Execução em segundo plano:** Foreground Service (`specialUse`), WakeLock, WifiLock e `START_STICKY`. Agentes continuam com o app fechado.
- **Recuperação de sessões:**
  - log JSONL por sessão, reconstruído mesmo após a morte do processo;
  - retomada automática (até 3 seguidas, janela de 6 h), com o mesmo modelo e esforço da execução interrompida;
  - erros definitivos (ex.: falta de login) não geram retomadas em loop.
- **Runtime Linux sem root e sem o app Termux:** pacotes Termux relocados para o prefixo do app; um hook de exec contorna o W^X do Android 10+.
  - Programas musl (Claude Code, OpenCode) e estáticos (Codex) também executam.
- **Permissões pela interface:** cartões Permitir / Sempre / Negar na conversa e na notificação (Claude, OpenCode e agentes ACP).
- **Pastas do usuário:** projetos do app ou qualquer pasta do armazenamento interno (com "acesso a todos os arquivos"); Git funciona nelas.
- **Catálogo dinâmico de modelos e esforço:** consultado no próprio agente, guardado por 6 h e atualizado em segundo plano; níveis de esforço também podem ser atualizados sob demanda no próprio seletor.
- **Troca de modelo e esforço dentro de uma conversa,** sem perder histórico nem contexto. Testado com Claude (Haiku → Sonnet + low) e OpenCode (troca de modelo + high). Modelos com esforço embutido no identificador (Antigravity) não recebem parâmetro redundante; a compatibilidade das regras e do protocolo foi testada automaticamente.
- **Sem substituições automáticas:** se o agente recusa o modelo, ou se o modelo não oferece o esforço pedido, o turno termina **sem executar** e explica o motivo.
- **Instalação de ferramentas sob demanda** (`pkg`). Testados no aparelho: Git, Node.js, Python (venv e pip), C/clang, make, Rust (`cargo run`), Java 21, aapt2, d8 e curl.
- Copiar a resposta, a conversa inteira ou o caminho da pasta.

- **Modo de permissões ao vivo** (núcleo e JNI): trocar o modo no meio da tarefa aprova na hora os pedidos pendentes que o novo modo permite, sem reiniciar o agente (Claude e OpenCode; o Codex aplica na próxima mensagem).
- **Recuperação após atualização:** validada com OpenCode; a sessão retomada preserva contexto e continua a tarefa.
- **Interface adaptativa:** homologada no aparelho da Direção (celular/tablet/multijanela conforme o relato de homologação); ver `docs/RESULTS.md` para o escopo exato e os limites.
- **Quatro agentes operacionais:** Claude Code, Codex, OpenCode e Antigravity (homologação da Direção, sem generalização para todos os aparelhos/contas).

### 🧪 Experimentais / em validação incremental

> A interface adaptativa foi homologada no aparelho da Direção (ver acima). Os itens abaixo mantêm a
> marcação 🧪 quando dependem de validação manual adicional ou de outros dispositivos/contas.
- **Lista unificada (0.7.4):** pastas e conversas intercaladas na mesma lista, com cartões equivalentes; ao abrir uma pasta, suas conversas aparecem dentro dela (recuo e guia visual, expansão/contração animadas).
  - Pressionar e segurar inicia o **arraste**: reordenar pastas e conversas, reordenar dentro da pasta, arrastar para dentro, para fora ou entre pastas. Há linha de inserção, realce da pasta de destino e rolagem automática perto das bordas.
  - Botão **⋯** no canto direito de cada cartão (o submenu saiu do pressionar e segurar). **Deslizar** uma conversa para o lado continua abrindo "Mover para pasta".
  - A ordem e as pastas abertas são salvas; os dados da 0.7.3 migram sozinhos. Excluir uma pasta devolve as conversas à lista principal, no lugar dela.
  - Busca de sessões no topo da lista.
- **Interface adaptativa (0.7.4, revisada na 0.7.4r; homologada no aparelho da Direção):** dois painéis, navegação e conversa, escolhidos pelas dimensões da janela (inclusive multijanela):
  - estreita (celular em pé): a experiência atual;
  - média (celular deitado, tablet em pé): lista lateral compacta e recolhível (☰) + conversa;
  - ampla: lista lateral fixa e mais larga + conversa.
  - Barra lateral compacta: identidade e "＋ Nova" numa linha, Tarefas/Agentes lado a lado. Em janelas baixas, tudo isso numa única linha, priorizando a lista de pastas e sessões.
  - O compositor se ajusta à altura disponível, inclusive com o teclado aberto: os agentes viram um seletor único e o campo mostra menos linhas. O botão de envio fica na linha do campo, sem invadir os controles. Em telas largas, todos os agentes ficam visíveis (com quebra de linha).
  - O painel Atividade da 0.7.4 foi **removido** por decisão da Direção: as operações já aparecem na conversa.
- **Iconografia (0.7.4r2):** ícones vetoriais próprios em Canvas (`ui/Icons.kt`), sem emojis como ícones de controles (ADR 38). Compositores com geometria explícita (`ComposerRow`): anexo, campo e envio em espaços independentes.
- **Anexos (0.7.4r):** botão de anexo (clipe vetorial) no compositor da nova tarefa e na resposta da conversa; seletor nativo de documentos com vários arquivos; cartões com nome, tipo e tamanho, removíveis um a um, preservados ao girar a tela.
  - No envio, os arquivos são copiados em streaming para `~/attachments/<envio>/` (cópias com mais de 7 dias são apagadas) e referenciados explicitamente na mensagem para todos os agentes.
  - Entrega nativa: Claude, com bloco de imagem e `--add-dir`; OpenCode e Antigravity (ACP), com `resource_link` e bloco de imagem quando o agente declara suporte.
  - Codex: só a referência por caminho.
  - Detalhes em [docs/RESULTS.md](docs/RESULTS.md) (fase 11).
### ⏳ Pendentes
- Revisão nativa das traduções (geradas por IA) pelos dez idiomas; textos longos/RTL em mais telas e dispositivos.
- Validar manualmente em outros aparelhos Android (as homologações atuais não cobrem todos os dispositivos); itens ainda marcados 🧪.
- Aprovações interativas no Codex (o `codex exec` não as oferece).
- Decisão da Direção sobre licença principal, avisos GPL/LGPL e autenticação assinada do índice Termux (ver `docs/LICENSING.md` e `docs/PACKAGE_TRUST.md`).
- Publicação no GitHub somente após revisão jurídica/editorial e autorização expressa.

## Arquitetura

```
┌──────────────── App Android (Kotlin, Views nativas, sem AndroidX) ────────────────┐
│ MainActivity ─ Tarefas · Agentes · Conversa · Popovers · LoginSheet · Ferramentas │
│ AgentService (Foreground Service + WakeLock) ─ notificações, retomada automática  │
│ SessionStore (eventos JSONL + pastas) · Catalog · Accounts/Logins (PTY) · Tools   │
└───────────────────────────────┬───────────────────────────────────────────────────┘
                                │ JNI (10 funções)
┌───────────────────────────────▼──────────── núcleo Rust (tokio) ──────────────────┐
│ supervisor: processos, PTY, log JSONL, proxy CONNECT (DNS para musl/estáticos)    │
│ protocolos: Claude stream-json · ACP (Antigravity, OpenCode) · Codex exec --json  │
│ models: catálogos dinâmicos · pkg/toolbox: instalador .deb relocado               │
└───────────────────────────────┬───────────────────────────────────────────────────┘
                                │ exec via /system/bin/sh + LD_PRELOAD
┌───────────────────────────────▼──────────── runtime ──────────────────────────────┐
│ libkogexec.so (bionic) / libkogexec-musl.so → linker64 / ld-musl / kogload        │
│ Prefixo /data/data/dev.keepongo.app/usr (pacotes Termux) · HOME …/home            │
└───────────────────────────────────────────────────────────────────────────────────┘
```

| Pasta | Conteúdo |
|---|---|
| `core/` | Núcleo Rust: supervisor, adaptadores (`adapters/`), protocolos, catálogos (`models.rs`), `pkg` (`toolbox.rs`), instalador .deb, ponte JNI. Binários `kog` (testes de agentes pela linha de comando) e `kogtool` (`pkg` dentro do app) |
| `runtime/kogexec/` | Hooks de exec (bionic/musl) e `kogload` (carregador de ELF estático) |
| `android/` | App Kotlin: serviço, telas, login, catálogo, ferramentas |
| `tools/` | `build-apk.sh`, `kog` (ambiente limpo), `kogpkg.py`, `apkzip.py` |
| `docs/` | [Compilação/portabilidade](docs/BUILD.md) · [Arquitetura](docs/ARCHITECTURE.md) · [Decisões (ADRs)](docs/DECISIONS.md) · [Resultados](docs/RESULTS.md) · [Limitações](docs/LIMITATIONS.md) · [Licenciamento](docs/LICENSING.md) · [Confiança dos pacotes](docs/PACKAGE_TRUST.md) · [Auditoria do repositório](docs/REPOSITORY_AUDIT.md) · [Cotas](docs/QUOTAS.md) |

Decisões-chave: o prefixo tem 31 bytes, como o do Termux, o que permite relocar binários trocando bytes no lugar; por isso o pacote é `dev.keepongo.app`. Os agentes são lançados pelo `sh` do sistema para herdar o hook. Há um proxy DNS no supervisor porque o musl não encontra `resolv.conf` no Android. O login sempre usa os fluxos oficiais dos CLIs, rodando num PTY.

## Instalação (usuário)

1. Abra `KeepOnGo.apk` (em `Download/`) e permita a instalação de fontes desconhecidas. Versões novas instalam por cima e mantêm dados e logins.
2. Em **Agentes**, toque em **Instalar** no agente desejado. O app baixa o runtime (cerca de 100 MB na primeira vez) e o agente.
3. Toque em **Entrar** e conclua o login oficial (navegador, código ou chave, conforme o agente).
4. Em **Execução contínua**, libere a bateria sem restrições e as notificações. Se o fabricante do aparelho tiver uma economia de energia própria, a tela Agentes mostra a orientação específica dele (ou uma genérica).
5. Em **Tarefas**, escolha a pasta, o modelo, o esforço e as permissões, descreva a tarefa e envie.

## Ferramentas de desenvolvimento (`pkg`)

Conjuntos disponíveis: `git`, `node`, `python`, `c`, `rust`, `go`, `java`, `kotlin`, `android`, `ruby`, `php` e `utils`.
Você instala pela seção **Ferramentas** ou pelo terminal dos agentes:

```sh
pkg install python        # conjunto ou pacote Termux
pkg search ripgrep  ·  pkg list  ·  pkg packs  ·  pkg remove jq  ·  pkg update | upgrade
```

Quando falta um comando, o agente recebe a dica `pkg install …`. Os tamanhos instalados mostram por que nada vai embutido no APK:
Rust ocupa 572 MB, Java 243 MB, Go 219 MB e clang 182 MB.

## Ambiente de desenvolvimento e compilação

O projeto é compilado **no próprio celular** (Android aarch64), sem Gradle: cargo → kotlinc → d8 → aapt2 → zip alinhado → apksigner. A receita completa — versões das ferramentas, SDK, árvore Alpine/musl, assinatura independente, testes e validação em clone limpo — está em **[docs/BUILD.md](docs/BUILD.md)**.

**Dentro do próprio KeepOnGo (validado a partir da 0.7.2; usado na 0.7.6r4):**
```sh
pkg install rust c android python
mkdir -p ~/.kogsdk   # coloque android.jar (API 36) e SUA chave de assinatura fora do repositório
sh tools/build-apk.sh
sh tools/run-tests.sh
```
Os scripts detectam o prefixo do app e reaproveitam as bibliotecas musl do APK instalado quando não há árvore Alpine local. Nenhuma chave é gerada sem `KOG_NEW_KEY=1`; a chave original da Direção permanece privada e fora do clone.

**Em runtime Android aarch64 compatível (Termux ou similar):** instale `rust`, `clang`, `openjdk-21`, `kotlin`, `d8`, `aapt2`, `apksigner`, `python`, `bash`, `coreutils`; defina `KOG_PREFIX`/`PREFIX`, `KOG_SDK` e (para build 100% isolado) a árvore `KOG_ALPINE` descrita em `docs/BUILD.md`. Scripts em diretórios de app não são executáveis diretamente (W^X): use sempre `sh <script>`.

**Verificação usada a cada versão (0.7.6r4):** build 6/6 sem erros; `cargo test --release` **31/31** (17 unidade + 6 adaptadores + 1 modelos + 7 protocolo); **275 verificações JVM** em 11 suítes (`tools/run-tests.sh`); assinatura v3 com o certificado original da Direção; hash, versão, tamanho e conteúdo do APK conferidos no destino. A carga no ART (`dalvikvm64`) foi feita em versões anteriores no VSCodroid e não executa dentro do sandbox do KeepOnGo; o dex é validado por `d8`, `aapt2`, `apksigner` e testes JVM.

## Execução em segundo plano

- **Foreground Service** com notificação persistente enquanto houver agente, login ou instalação em andamento.
- **WakeLock e WifiLock** durante a execução; `START_STICKY` recria o serviço se o sistema o encerrar.
- **Retomada automática** de sessões mortas por sinal, a partir do log, com o mesmo modelo e esforço. Paradas pedidas por você nunca são retomadas.
- **Permissões pela notificação**, sem abrir o app.
- Orientação de bateria por fabricante na tela Agentes: específica só quando o fabricante do aparelho é reconhecido (Xiaomi, Samsung, Huawei/Honor, OnePlus/OPPO/realme, vivo); genérica nos demais.

## Limitações conhecidas

- **Quatro agentes operacionais** (homologação da Direção): Claude Code, Codex, OpenCode e Antigravity. Codex está autenticado e executou comandos reais; continua sem aprovações interativas no modo `exec`. Antigravity se atualiza sozinho, então uma versão nova pode mudar o comportamento/ACP; o esforço embutido no id é tratado pelo núcleo.
- **Interface adaptativa:** homologada no aparelho da Direção; outros fabricantes/tamanhos de tela e multijanela ainda exigem validação própria. Itens marcados 🧪 no README continuam sujeitos a homologação específica.
- **Idiomas:** dez idiomas com traduções geradas por IA, ainda sujeitas a revisão de falantes nativos; RTL e textos longos não foram vistos em todos os dispositivos.
- **Claude:** o esforço efetivo não é confirmado pelo agente; a conversa o indica como "solicitado".
- **Codex:** sem aprovações interativas; age sempre dentro da pasta escolhida.
  - Por ser estático, só executa binários do prefixo por meio do `bash`.
- **Runtime:**
  - `pkg remove` não remove dependências órfãs nem a base inicial;
  - `kotlinc -version` falha (a compilação do app funciona);
  - a verificação criptográfica do índice Termux está investigada/documentada, mas ainda não implementada (`docs/PACKAGE_TRUST.md`).
- **Fabricantes agressivos com bateria** podem exigir ajustes manuais; a execução com tela bloqueada depende deles.
- Lista completa, auditoria e histórico: [docs/LIMITATIONS.md](docs/LIMITATIONS.md), [docs/REPOSITORY_AUDIT.md](docs/REPOSITORY_AUDIT.md) e [docs/RESULTS.md](docs/RESULTS.md).

## Próximos passos

1. Revisão editorial final do README e publicação da Beta no GitHub, com autorização da Direção.
2. Decisão de licença principal e cumprimento dos avisos/licenças de terceiros (`docs/LICENSING.md`).
3. Implementar a autenticação assinada do índice Termux conforme alternativa aprovada (`docs/PACKAGE_TRUST.md`).
4. Revisão nativa das traduções e homologação em mais dispositivos Android.

## Idiomas e configurações (0.7.6)
Interface em 10 idiomas (English, 简体中文, हिन्दी, Español, العربية, Français, বাংলা, Português, Bahasa Indonesia, اردو), com RTL para árabe e urdu. Na primeira abertura usa o idioma do sistema, se suportado; senão inglês. A engrenagem no topo abre Configurações: Idioma, Execução contínua (movida da aba Agentes) e Sobre (versão lida do pacote). Catálogos em `android/app/src/main/assets/i18n/<tag>.tsv`; o texto pt-BR do código é a chave. Para novas strings: envolver em `tr()`/`trn()`, rodar `python3 tools/i18n_extract.py` e acrescentar as linhas nos TSVs (o `I18nTest` aponta chaves faltantes).
