# KeepOnGo

**Versão 0.7.4** · Android 10+ (arm64) · desenvolvimento e build inteiramente no celular, sem computador

> **Situação:** pré-aprovado pela Direção, aguardando **testes de usabilidade em tarefas reais**.
> Projeto **não publicado** (nada vai a lojas, repositórios públicos ou CI sem autorização).
> A **autenticação do Codex permanece com problemas** (ver [Limitações](#limitações-conhecidas)).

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
| **Codex** | `codex exec --json` (sem aprovações interativas: o modo não interativo não oferece) | `codex login` pelo navegador ou por código de dispositivo | Catálogo via `codex app-server` (`model/list`) | ⚠️ **autenticação com problemas**; execução real ⏳ |
| **Antigravity** (substitui o Gemini CLI) | Servidor ACP oficial `antigravity acp` | `antigravity login --no-browser` (conta Google) | Catálogo ACP: modelos com esforço embutido no id (ex.: `...-high`) são diferenciados dos configuráveis; nenhum esforço separado é enviado quando já está no id | 🧪 catálogo real analisado (cache do CLI) e protocolo testado; login e tarefa real ⏳ |
| **OpenCode** | ACP `opencode acp` | Tela nativa: provedor → método → navegador ou chave (com Colar) | Catálogo ACP + variantes; modelo e esforço confirmados pelo agente | ✅ tarefas reais, confirmação de esforço, troca de modelo na conversa |

O **Gemini CLI** foi descontinuado no app (o Google direcionou as contas pessoais ao Antigravity). As conversas antigas continuam legíveis.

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

### 🧪 Experimentais (compilam e passam na verificação do APK; não foram vistas rodando)
- **Lista unificada (0.7.4):** pastas e conversas intercaladas na mesma lista, com cartões equivalentes; ao abrir uma pasta, suas conversas aparecem dentro dela (recuo e guia visual, expansão/contração animadas).
  - Pressionar e segurar inicia o **arraste**: reordenar pastas e conversas, reordenar dentro da pasta, arrastar para dentro, para fora ou entre pastas. Há linha de inserção, realce da pasta de destino e rolagem automática perto das bordas.
  - Botão **⋯** no canto direito de cada cartão (o submenu saiu do pressionar e segurar). **Deslizar** uma conversa para o lado continua abrindo "Mover para pasta".
  - A ordem e as pastas abertas são salvas; os dados da 0.7.3 migram sozinhos. Excluir uma pasta devolve as conversas à lista principal, no lugar dela.
  - Busca de sessões no topo da lista.
- **Interface adaptativa (0.7.4):** a composição é escolhida pelas dimensões da janela (inclusive multijanela e redimensionamento):
  - estreita (celular em pé): a experiência atual;
  - média (celular deitado, tablet em pé): lista lateral compacta e recolhível (☰) + conversa; Atividade sobreposta (◷);
  - ampla (tablet deitado, telas grandes): três painéis, com navegação, conversa e **Atividade** fixa e recolhível.
  - O painel **Atividade** mostra a linha do tempo de operações, os arquivos alterados, as permissões e seus estados, o agente, a pasta e a ramificação Git (lida de `.git/HEAD`). Exibe só eventos reais do log.
  - Girar a tela ou redimensionar a janela não recria a Activity: agentes, rascunhos, rolagem e a conversa aberta continuam. Se o sistema recriá-la, o estado é restaurado.
- Popovers compactos e animados para modelo, esforço e permissões, e menus ⋯ das conversas e dos agentes.
- Chips "Próxima mensagem: modelo · esforço" na conversa em faixa rolável (sem compressão), sempre acessíveis também pelo menu ⋯, inclusive durante a execução; chip de permissões sempre disponível.
- **Pastas de sessões (organizador interno):** criar, renomear e excluir pastas; abrir uma pasta; adicionar/mover/retirar conversas pelo submenu ⋯; pressionar e arrastar um cartão para uma pasta (com alvo destacado e animação), sem conflito com o pressionar-e-segurar do submenu. Excluir pasta devolve as conversas à lista principal e não apaga sessões nem arquivos. Persistência e movimentação testadas na JVM (sem tocar em sessão/log/processo); gesto e interface ainda **não vistos rodando no aparelho**.
- Modais compactos e personalizados (cantos arredondados, campo estilizado, animação e teclado) para renomear/criar/confirmar conversas e pastas, substituindo os diálogos legados; compilam, mas ainda não foram vistos rodando.
- Atualização dinâmica dos níveis de esforço e proteção contra esforço obsoleto/incompatível ao trocar de modelo, com confirmação explícita quando o novo modelo tem esforço embutido ou não aceita o nível anterior.
- Permissões no menu ⋯ da conversa, no cartão de permissão e na lista; renomear e excluir conversas (menu ⋯ e pressionar e segurar o cartão).
- Login nativo do OpenCode. O envio da chave pela linha de comando e a leitura das perguntas reais foram validados.
- Seção **Ferramentas de desenvolvimento** (instalar e remover conjuntos com o tamanho do download).
- Reforços no login do Codex:
  - abertura no navegador padrão;
  - colar o endereço de retorno `localhost:1455`;
  - mensagem de erro real do Codex;
  - instalação automática do que faltar no ambiente.
- Integração com o Antigravity (ACP, instalador oficial com verificação SHA-512, confirmação do login por `login --status`).
- Compilar o próprio KeepOnGo dentro do app (scripts preparados, não executados lá).

### ⏳ Pendentes
- **Testes de usabilidade em tarefas reais**, principal pendência para a aprovação final.
- Validar manualmente no aparelho as pastas de sessões (criar/mover/arrastar/excluir), os novos modais e os seletores roláveis da conversa; a lógica, persistência e protocolo já passam nos testes automáticos.
- Resolver o login do Codex; validar o esforço no Codex.
- Login, modelos, esforço (incluindo modelos com esforço embutido) e tarefa real do Antigravity com uma conta Google.
- Aprovações interativas no Codex (dependem do CLI).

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
| `docs/` | [Arquitetura](docs/ARCHITECTURE.md) · [Decisões (ADRs 1–25)](docs/DECISIONS.md) · [Resultados por fase](docs/RESULTS.md) · [Limitações](docs/LIMITATIONS.md) |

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

O projeto é desenvolvido e compilado **no próprio celular**, sem Gradle: cargo → kotlinc → d8 → aapt2 → zip alinhado → apksigner.

**No VSCodroid (ambiente atual, validado):**
```sh
python3 tools/kogpkg.py install rust openjdk-21 kotlin d8 aapt2 apksigner bash dash coreutils nodejs-lts npm git
sh tools/build-apk.sh                       # → build/KeepOnGo.apk
sh tools/kog sh -c 'cd core && cargo test --release'
```
Pré-requisitos: `android.jar` e `debug.keystore` em `/data/data/com.vscodroid/kogsdk/`; bibliotecas musl do Alpine em `kogsdk/alpine/`.
Scripts em diretórios de app não são executáveis diretamente (W^X): use sempre `sh <script>`. A ferramenta `tools/kog` roda comandos no mesmo ambiente limpo usado pelo app.

**Dentro do próprio KeepOnGo (✅ validado a partir da versão 0.7.2):**
```sh
pkg install rust c android python
mkdir -p ~/.kogsdk   # copie android.jar e a debug.keystore original (mesma assinatura = atualização no lugar)
sh tools/build-apk.sh
```
Os scripts detectam o prefixo do app e reaproveitam as bibliotecas musl do APK instalado. A chave original `debug.keystore` (alias `kog`) permanece em `~/.kogsdk/`, área privada do app.

**Verificação usada a cada versão:** build sem erros; carga de todas as classes no ART (`dalvikvm64`, 225/225 na 0.6.0); 10/10 símbolos JNI; `cargo test` (12 testes); testes JVM de respostas, pastas/ordenação, interface adaptativa/fabricantes e compatibilidade modelo/esforço (`tools/tests`, 92 verificações na 0.7.4). A carga no ART não roda dentro do sandbox do KeepOnGo (o `dalvikvm64` aborta) e foi feita só nas versões compiladas no VSCodroid; testes de agentes reais pelo supervisor (`kog`); hash, versão e certificado do APK conferidos no destino.

## Execução em segundo plano

- **Foreground Service** com notificação persistente enquanto houver agente, login ou instalação em andamento.
- **WakeLock e WifiLock** durante a execução; `START_STICKY` recria o serviço se o sistema o encerrar.
- **Retomada automática** de sessões mortas por sinal, a partir do log, com o mesmo modelo e esforço. Paradas pedidas por você nunca são retomadas.
- **Permissões pela notificação**, sem abrir o app.
- Orientação de bateria por fabricante na tela Agentes: específica só quando o fabricante do aparelho é reconhecido (Xiaomi, Samsung, Huawei/Honor, OnePlus/OPPO/realme, vivo); genérica nos demais.

## Limitações conhecidas

- **Autenticação do Codex com problemas.**
  - O login falha no uso real e a causa ainda não foi confirmada sem acesso a uma conta.
  - Nos testes, o fluxo chega ao servidor de tokens da OpenAI e o código de dispositivo é gerado.
  - Os reforços da 0.6.0 não foram validados com uma conta.
  - Enquanto isso, as opções são o login por **código de dispositivo** (exige ativar essa opção na segurança do ChatGPT) ou uma chave de API em Avançado.
- **Antigravity:** login, modelos, esforço e tarefas reais não foram testados com conta. Ele se atualiza sozinho, então uma versão nova pode mudar o comportamento.
- **Interface 0.6.0** (popovers, chips da conversa, login nativo do OpenCode, Ferramentas): ainda não vista rodando.
- **Claude:** o esforço efetivo não é confirmado pelo agente; a conversa o indica como "solicitado".
- **Codex:** sem aprovações interativas; age sempre dentro da pasta escolhida.
  - Por ser estático, só executa binários do prefixo por meio do `bash`.
- **Runtime:**
  - o hook musl só é recompilado onde existe o sysroot do Alpine;
  - `pkg remove` não remove dependências órfãs nem a base inicial;
  - não testados: Go, cmake, Ruby e PHP;
  - `kotlinc -version` falha (a compilação do app funciona).
- **Fabricantes agressivos com bateria** podem exigir ajustes manuais; a execução com tela bloqueada depende deles.
- Lista completa e histórico: [docs/LIMITATIONS.md](docs/LIMITATIONS.md) e [docs/RESULTS.md](docs/RESULTS.md).

## Próximos passos

1. Testes de usabilidade em tarefas reais com os quatro agentes (aprovação final da Direção).
2. Diagnóstico do login do Codex com conta real (registro completo da tentativa).
3. Validação do Antigravity com conta Google.
4. Build do KeepOnGo dentro do próprio KeepOnGo.
