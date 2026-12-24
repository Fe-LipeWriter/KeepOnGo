# Resultados — fase 2: primeiro APK compilado no próprio aparelho

Data: 2026-12-20 · Aparelho: Xiaomi, Android 15 (API 35), aarch64 · Host: VSCodroid (sem root, sem PC)

## 1. Resumo

| Objetivo | Estado |
|---|---|
| Compilar sem computador | ✅ Toolchain completa no aparelho (rustc 1.100, kotlinc 2.5, d8, aapt2, apksigner, openjdk 21) |
| APK instalável | ✅ `build/KeepOnGo.apk` (6,4 MB, assinatura v3 verificada), copiado para `/sdcard/Download/` |
| Agentes reais no Android | ✅ Claude Code e OpenCode executaram tarefas reais com ferramentas · ⚠️ Gemini e Codex iniciam e reportam erro de autenticação (sem chaves disponíveis para o teste) |
| Recuperação de sessão interrompida | ✅ Validada com Claude Code: kill -9 no meio da tarefa → evento `killed` → retomada com contexto → tarefa concluída |
| Execução em segundo plano / tela bloqueada | ⚠️ **Implementada, mas não testada dentro do app.** Instalar o APK e rodar uma tarefa é o próximo passo (roteiro na seção 5) |

## 2. Descobertas técnicas (verificadas neste aparelho)

1. **W^X**: `execve()` de qualquer arquivo no diretório do app é negado (SELinux), inclusive scripts.
   **`/system/bin/linker64 <elf>` funciona**: o loader do sistema pode mapear ELFs do app.
2. **Hook `kogexec` (LD_PRELOAD)**: redireciona cada `execve` para o loader certo, interpreta shebangs,
   reescreve caminhos do Termux e falsifica `/proc/self/exe` (sob `linker64`, ele aponta para o loader, o que fazia o clang
   procurar headers no lugar errado e o rustc perder o sysroot). Com ele, `bash → cargo → rustc → cc → ld.lld` e
   `npm → node → postinstall` funcionam sem modificação.
3. **Relocação por troca de bytes de mesmo tamanho**: `/data/data/com.termux/files/usr` e `/data/data/dev.keepongo.app/usr`
   têm ambos 31 bytes, então os pacotes `.deb` do Termux funcionam depois da troca no lugar. O clang do Termux espera
   `<sysroot>/usr/lib`, o que reforça usar um prefixo terminado em `/usr`.
4. **Três tipos de binário de agente**, cada um com um caminho:

   | Agente | Binário disponível | Como roda |
   |---|---|---|
   | Claude Code 2.1.353 | `linux-arm64-musl` (não há build Android no npm) | `ld-musl --preload libkogexec-musl.so` |
   | OpenCode 1.19.6 | `opencode-linux-arm64-musl` (+ libstdc++/libgcc do Alpine) | idem, com `--library-path` musl |
   | Gemini CLI 0.74.1 | JS puro | node do Termux (exige `TERMUX_VERSION` por causa do `clipboardy`) |
   | Codex 0.179.0 | musl **estático** (`ET_EXEC`) | **`kogload`**: carregador ELF em espaço de usuário escrito para isso |
5. **DNS em processos musl**: musl lê `/etc/resolv.conf`, que não existe no Android (EAI_AGAIN). Solução: um proxy
   HTTP CONNECT dentro do supervisor Rust, que resolve nomes pelo bionic, com token, porque o loopback é compartilhado entre apps.
   Os agentes recebem `HTTPS_PROXY`. Antes, o Claude falhava após 10 tentativas; depois, passou a funcionar.
6. Um processo musl não carrega um hook bionic (`__errno: symbol not found`), e vice-versa. Por isso há duas variantes do hook,
   que passam o controle uma à outra a cada exec (testado: Claude musl → bash bionic do prefixo, com o hook ativo).

## 3. Testes realizados (reais, neste aparelho)

| # | Teste | Resultado |
|---|---|---|
| T1 | `cargo test --release` do núcleo (5 testes: adaptadores + relocação) | ✅ 5/5 |
| T2 | Ponte JNI compila para `aarch64-linux-android` | ✅ (é o próprio host) |
| T3 | Claude Code via supervisor: Bash + Write | ✅ eventos `session_started → tool_call → file_change → tool_result → message → usage → finished`; arquivo criado; US$ 0,003 |
| T4 | Hook dentro do processo musl: o Claude executou `$PREFIX/bin/bash` | ✅ |
| T5 | Retomada (`--resume`) recupera o contexto | ✅ ("banana") |
| T6 | **kill -9 do agente no meio de `sleep 25`** | ✅ supervisor emite `killed signal=9` |
| T7 | Retomada da T6 com o prompt de recuperação automática | ✅ agente verificou o estado, refez o passo e criou `done.txt` |
| T8 | OpenCode (modelo gratuito) via supervisor: bash + write | ✅ |
| T9 | Gemini CLI headless sem credencial | ✅ inicia; `finished ok=false "código 41: Please set an Auth method…"` |
| T10 | Codex headless sem credencial | ✅ inicia via `kogload`; `finished ok=false "Not logged in"` |
| T11 | APK: `aapt2 dump badging`, `apksigner verify` | ✅ `dev.keepongo.app`, min 29 / target 35, v3 |

Bugs encontrados pelos testes e corrigidos: saída com código de erro era tratada como `killed`, o que levaria a retomadas automáticas em loop
num erro de autenticação; saída limpa sem evento final era tratada como falha; evento `created` emitido antes da closure
de emissão; extração silenciosamente incompleta do `ndk-sysroot`.

## 4. O que NÃO foi testado

- **O app instalado.** A instalação exige um toque do usuário (o `am` não é permitido ao VSCodroid). Portanto não foram verificados
  em execução: a UI, o bootstrap dentro do sandbox do app, o Foreground Service, o WakeLock, o comportamento com a tela bloqueada, o
  START_STICKY e a retomada automática disparada pelo serviço.
- Execução de comandos pelo Codex guiada por modelo (sem chave OpenAI). Processos sem hook (Codex é estático) só conseguem executar
  binários do APK: por isso `bash` vai no APK como `libbash.so`, e `$PREFIX/bin/bash` aponta para ele.
- Gemini com credencial real.

## 5. Roteiro de validação no aparelho (próximo passo)

1. Instalar `Download/KeepOnGo.apk` (permitir "instalar apps desconhecidos" para o app Arquivos).
2. Abrir → **Ambiente** → conceder notificações → "Permitir execução contínua" (isenção de bateria).
   No HyperOS: Ajustes do app → Economia de bateria → **Sem restrições**; ativar **Início automático**.
3. Marcar Claude Code → **Instalar / atualizar** (baixa cerca de 60 MB de pacotes + cerca de 330 MB do Claude). Acompanhar o log.
4. Colar `CLAUDE_CODE_OAUTH_TOKEN` (gerado com `claude setup-token`) ou `ANTHROPIC_API_KEY` e reiniciar o app.
5. Tarefa de teste: *"Rode `for i in $(seq 1 30); do date; sleep 20; done` e depois crie relatorio.txt com o horário final"* (cerca de 10 min).
   Bloquear a tela imediatamente e não tocar no aparelho. Verificar ao final: a tarefa concluiu e não há lacunas maiores que cerca de 20 s nos horários.
6. Recuperação: durante uma tarefa, em Ajustes → Apps → KeepOnGo → **Forçar parada**. Reabrir: a sessão deve aparecer
   como interrompida. Com "Retomar automaticamente", o serviço só volta sozinho se o sistema (e não o usuário) matou o processo.
   Forçar parada desativa START_STICKY por design do Android, então nesse caso use "Continuar" manualmente.

---

# Fase 3 — login oficial, configuração simplificada e nova identidade visual (v0.3.0)

Data: 2026-12-21 · APK: `Download/KeepOnGo.apk` (5,8 MB; dex 134 KB)

## Login com as contas existentes (sem chave de API)
Cada agente usa **o próprio fluxo oficial do CLI**, rodando num pseudo-terminal criado pelo núcleo Rust (`core/src/pty.rs`).
Ele passa pelo supervisor, portanto com os hooks e o proxy de DNS. O app só faz a ponte: abre a página oficial no navegador e, quando o CLI pede, entrega o código colado.

| Agente | Comando oficial | Como conclui | Verificado no aparelho |
|---|---|---|---|
| Claude Code | `claude auth login` (assinatura Pro/Max; opção Console) | cola o código mostrado pela claude.ai | URL + pedido de código detectados |
| Codex | `codex login` | **sozinho**: o navegador do celular chama o servidor de callback do CLI em `127.0.0.1:1455` | URL detectada; servidor sobe |
| Gemini CLI | `gemini` interativo com `NO_BROWSER=true` + `selectedType=oauth-personal` | cola o código do Google | URL + pedido de código detectados (só funciona com TTY: por isso o PTY) |
| OpenCode | `opencode auth login` | menu do próprio CLI (ChatGPT, Copilot, Anthropic…) com teclas na tela | menu renderizado corretamente pelo emulador VT |

- A conclusão é detectada pelo **arquivo de credenciais** que cada CLI grava (`~/.claude/.credentials.json`, `~/.codex/auth.json`,
  `~/.gemini/oauth_creds.json`, `~/.local/share/opencode/auth.json`), e não por interpretação de texto.
- Durante o login, o **Foreground Service fica ativo**: o usuário vai ao navegador, e sem isso o Android poderia congelar o app
  e o servidor de callback do Codex.
- Chaves de API continuam possíveis, mas escondidas em "Avançado".
- Teste: as saídas reais dos 4 CLIs foram capturadas pelo PTY do supervisor e processadas pelo `Terminal` + detectores no JVM (veja a tabela).
  **Um login completo não foi feito**: exige suas contas e o navegador.

## Configuração simplificada
- Tela **Agentes**: um cartão por agente com um único próximo passo (Instalar → Entrar → Conectado), progresso em
  linguagem simples ("Preparando o ambiente 42%", "Baixando Claude Code…"), sem log técnico (ele fica em Avançado → Registro).
- **Execução contínua** como checklist (bateria, notificações, retomada automática) e dica específica do fabricante (Xiaomi/Samsung/Huawei).
- Na primeira abertura, o app vai direto para Agentes; em Tarefas, avisos contextuais ("Conecte um agente", "Permita a execução contínua").

## Identidade visual e desempenho
- Design system próprio em Views nativas (`ui/Theme.kt`): tema claro/escuro conforme o sistema, cor de destaque em degradê violeta→ciano,
  cartões arredondados, avatares por agente com indicador "ao vivo", ripple e haptics, ícone adaptativo "»" (com versão monocromática
  para ícones temáticos) e ícone próprio na barra de status.
- **Conversas**: a tarefa e todas as continuações/retomadas aparecem num fio só; resposta direta no rodapé (continua a sessão do agente
  com contexto); retomadas automáticas aparecem como nota discreta; detalhes técnicos (stderr/bruto) ocultos por padrão (menu ⋯).
- Compositor flutuante com seleção de agente, pasta do projeto (inclui **criar pasta** e **clonar repositório Git**) e sugestões no estado vazio.
- Desempenho: telas construídas uma vez e listas recicladas (ListView), em vez de reconstruir tudo a cada evento; atualizações de UI
  coalescidas por quadro; o serviço reavalia notificação/WakeLock no máximo 1x/s; **R8** reduziu o dex de 2,4 MB para 134 KB;
  a barra de atividade só anima enquanto visível.

## Limitações desta fase
- **Interface e logins não testados no app instalado** (nenhuma tela foi vista rodando; não há emulador aqui). Há risco de ajustes visuais.
- Login do Claude: a página pode mostrar o código para copiar ou redirecionar sozinha. Os dois casos são tratados, mas só o primeiro foi observado.
- O OpenCode exige navegar no menu do CLI com as teclas da tela; é funcional, mas menos polido que os outros.
- O Gemini usa o modo interativo só para o login; depois de salvar a credencial, o app encerra o CLI.
- "Sair" no OpenCode apaga todas as credenciais dele (o CLI não tem logout não interativo por provedor).
- A cópia do código no navegador depende do usuário; o app sugere o conteúdo da área de transferência ao voltar (Android mostra o aviso de colagem).

---

# Fase 3.1 — correção de estabilidade (v0.3.1)

Data: 2026-12-21 · Relato: a v0.3.0 fechava ao abrir; o APK não foi encontrado em Downloads.

## Investigação (testes reais neste aparelho)
O `logcat` só mostra processos do próprio VSCodroid: **não foi possível ler o crash do KeepOnGo**. Em vez de supor,
o APK da v0.3.0 foi examinado no **ART real** do Android 15 (`/apex/com.android.art/bin/dalvikvm64`, `dexdump`):

| Verificação | v0.3.0 (R8) | v0.3.1 (d8) |
|---|---|---|
| Carga + verificação de todas as classes do app | 69/69 OK | 123/123 OK |
| Referências externas do dex resolvidas no runtime do aparelho | 528/528 OK¹ | 1338/1338 OK |
| `dlopen` de `libkeepongo_core.so` / `libkogexec.so` | OK | OK |
| `NativeCore.<clinit>` + `NativeCore.init` (supervisor Rust, proxy) no ART | OK | OK |
| Listener JNI `onEvent` presente após R8 | sim (R8 fundiu as lambdas em `Agents$0`) | n/a |
| R8 sem `-dontwarn` | só faltam `org.jetbrains.annotations.*` (inofensivo) | n/a |

¹ 13 "ausentes" eram falsos positivos do extrator (chamadas de método classificadas como campo); corrigido na v0.3.1.

Tentativa adicional: executar as telas reais fora do app registrando os nativos do framework (`AndroidRuntime::startReg`)
numa cópia do ART. Isso esbarrou no isolamento de namespaces do linker (`libbase` do ART vs. do sistema) e foi interrompido.

**Conclusão honesta:** a causa raiz **não foi confirmada**. O dex, as referências e a camada nativa foram descartados
com execução real. O crash está na lógica executada com o framework completo (UI/serviço), que não pode ser reproduzida aqui.

## Correções na v0.3.1
1. **R8 removido do build padrão** (volta ao `d8`, o pipeline da v0.2, que funcionava). O R8 fica opcional (`USE_R8=1`),
   e o filtro de log quebrado após ele foi corrigido (`grep` do Android não aceita `\s`).
2. **Captura de falhas** (`CrashLog` + `App`): qualquer exceção não tratada é gravada em `files/crash.txt` e exportada
   para **`Download/KeepOnGo-erro.txt`** via MediaStore (sem permissão).
3. **Abertura protegida**: se a montagem da interface falhar, o app mostra uma tela simples com o erro e o botão "Continuar",
   em vez de fechar. Uma falha registrada antes também é exibida na abertura seguinte, o que evita loop de crash.
4. Entrega do APK: a cópia antiga é removida antes de copiar (o arquivo é recriado e reindexado). Verificado no destino:
   SHA-256 idêntico ao build, `versionName 0.3.1`, assinatura v3 válida, mesmo certificado da v0.3.0 (atualização preserva os dados).

## Limitações
- Se o crash era causado pelo R8, a v0.3.1 abre normalmente. Se a causa estiver em outro ponto da UI, a v0.3.1
  **não fecha mais**: mostra o erro e grava `Download/KeepOnGo-erro.txt`, cujo conteúdo permite a correção definitiva.
- Sem R8, o dex voltou a 2,4 MB (como na v0.2): estabilidade antes de tamanho.

---

# Fase 4 — v0.4.0: correções, permissões interativas, modelos, cópia e pastas do usuário

Data: 2026-12-21 · APK: `Download/KeepOnGo.apk` (SHA-256 `23094d3b…015b9`, mesmo certificado → atualiza preservando dados)

## Causas raiz encontradas
| Problema | Causa (evidência) | Correção |
|---|---|---|
| Crash ao abrir (0.3.x) | `NullPointerException` em `PhoneWindow.getInsetsController()`: `setupWindow()` rodava antes do `setContentView`, quando a DecorView ainda não existe (Xiaomi/Android 15; log do usuário). O R8 era inocente. | `setupWindow()` após `setContentView` e `window.decorView` garantida antes |
| Login do Codex falha | Reproduzido simulando o callback do navegador: "Token exchange error: error sending request". O proxy funcionava (CONNECT 200 em 67 ms); faltavam **certificados raiz**: o Codex estático procura `/etc/ssl`, inexistente no Android | `SSL_CERT_FILE`/`SSL_CERT_DIR` → `$PREFIX/etc/tls`. Depois disso, `codex login --device-auth` gerou um código real |
| Gemini sai com código 55 | Reproduzido: "not running in a trusted directory" (folder trust) | `--skip-trust` no lançamento (a pasta é escolhida pelo usuário); validado: o Gemini passa a chegar à API |
| Git em pastas compartilhadas | Reproduzido: "dubious ownership" (arquivos pertencem ao provedor de mídia) | `~/.gitconfig` com `safe.directory=*` e `core.fileMode=false`; validado: commit criado em `/sdcard/Documents/...` |

## Novas funcionalidades
- **Permissões interativas**, com o protocolo nativo de cada agente, no núcleo Rust (`core/src/protocol.rs`):
  Claude Code → protocolo de controle (`--permission-prompt-tool stdio`, `can_use_tool`);
  Gemini CLI e OpenCode → **ACP** (`session/request_permission`). Cartões com **Permitir / Sempre / Negar** na conversa e
  **na notificação** (funciona com a tela bloqueada); o agente fica aguardando. Modos: Perguntar / Edições livres / Autonomia total.
- **Modelos por agente**: lista real lida do CLI (Gemini e OpenCode via ACP), apelidos oficiais do Claude (opus/sonnet/haiku),
  "Padrão" e "Outro…" para todos (o Codex não oferece listagem não interativa).
- **Copiar**: "Copiar" em cada resposta, e no menu ⋯ "Copiar conversa inteira" (Markdown) e "Copiar última resposta".
- **Pastas do usuário**: navegador de pastas (projetos do app + armazenamento interno com "Acesso a todos os arquivos").
- Codex: login alternativo por **código de dispositivo**, com cópia do código.
- Mensagens de erro do ACP legíveis (ex.: "API key not valid…" em vez de JSON aninhado).

## Testes realizados (reais, neste aparelho)
| # | Teste | Resultado |
|---|---|---|
| 1 | OpenCode (ACP) via supervisor, modo "perguntar": permitir | ✅ pedido → permitido → arquivo criado |
| 2 | OpenCode: negar | ✅ agente recebeu "rejected"; arquivo **não** criado |
| 3 | Claude Code (stdio) via supervisor: permitir | ✅ arquivo criado |
| 4 | Claude Code: negar | ✅ "O usuário negou…"; agente respondeu NEGADO; arquivo não criado |
| 5 | Claude Code: aprovação **60 s depois** do pedido | ✅ o agente esperou e concluiu |
| 6 | Gemini (ACP) em pasta nunca marcada como confiável | ✅ sessão criada, prompt chegou à API (chave falsa → erro legível) |
| 7 | Descoberta de modelos | ✅ OpenCode 40, Gemini 6 (`auto`, `gemini-3.1-pro-preview`…) |
| 8 | Claude criando arquivo + `git commit` em `/sdcard/Documents/...` | ✅ (após correção do safe.directory) |
| 9 | Codex: troca de token com certificados | ✅ device-auth gerou código; ❌ antes da correção |
| 10 | **Caminho JNI do APK no ART**: `init` → `start(ask)` → `permission(allow)` → fim; `models()` | ✅ com o dex e a `.so` do APK 0.4.0 |
| 11 | APK: 152/152 classes verificadas no ART; 1358/1358 referências; 10/10 métodos JNI com símbolo; `dlopen` | ✅ |
| 12 | `cargo test` | ✅ 6/6 |

## NÃO testado (não considerar validado)
- **A interface no aparelho**: cartões de permissão, botões da notificação, seletores de modelo/modo/pasta, cópia,
  tela de login do Codex por código. Compilam e as camadas abaixo foram testadas, mas nenhuma tela foi vista rodando.
- **A correção do crash de abertura** só será confirmada quando você abrir o app (a causa foi identificada pelo seu log).
- Login completo do Codex e do Gemini com conta real (precisa das suas contas); Gemini executando tarefa real.
- Concessão de "Acesso a todos os arquivos" e trabalho em pastas compartilhadas **dentro do app** (validado só pelo supervisor no VSCodroid).
- Codex: sem aprovações interativas (o `codex exec` não oferece); ele sempre age na pasta escolhida.

---

# Fase 5 — v0.5.0: modelos e esforço de raciocínio dinâmicos

Data: 2026-12-21 · APK: `Download/KeepOnGo.apk` (mesmo certificado → atualiza preservando dados)

## Fontes dinâmicas (nada de listas fixas) — `core/src/models.rs`
| Agente | Modelos (ID exato + nome) | Esforço por modelo | Aplicação na execução | Confirmação |
|---|---|---|---|---|
| Claude Code | control_request `initialize` → `models` (`resolvedModel`, `displayName`) | `supportedEffortLevels` (ex.: Opus 4.6 sem `xhigh`; Haiku 4.5 sem esforço) | `--model <id> --effort <nível>` | modelo ecoado no `init`; o esforço **não** é ecoado (só `per_turn_effort_active`); o CLI valida e rejeita valores inválidos |
| Codex | `codex app-server` → `model/list` (paginado) | `supportedReasoningEfforts` + `defaultReasoningEffort` | `-m <id> -c model_reasoning_effort="<nível>"` | **não verificado** (sem login, o Codex para antes) |
| Gemini CLI | ACP `session/new` → `models.availableModels` | **não oferecido** pelo CLI (thinking fixo internamente) → o app não mostra opção | `-m <id>` | `currentModelId` ecoado |
| OpenCode | ACP `configOptions[model]` + `opencode models --verbose` | `variants` do modelo | ACP `session/set_config_option` (model → effort) | `currentValue` ecoado |

## Testes realizados
| Teste | Resultado |
|---|---|
| Catálogo dos 4 agentes pelo supervisor | ✅ Claude 12, Codex 12, Gemini 6, OpenCode 10 modelos, com esforços por modelo |
| OpenCode `deepseek…free` + `high` | ✅ agente confirmou `effort: high` |
| OpenCode modelo sem variantes + `high` | ✅ aviso na conversa, esforço padrão (não aplica o que não é suportado) |
| Gemini `-m gemini-2.5-pro` | ✅ agente confirmou o modelo |
| Claude `claude-haiku-5-5` + `low` | ✅ modelo confirmado; flag de esforço aceita (valor inválido gera aviso do CLI) |
| Parser de variantes com saída real do OpenCode | ✅ teste automatizado (`tests/models.rs`) |
| JNI no ART com o APK: `start(…, effort="max")` → `config confirmed max` → permissão → fim; `models()` | ✅ |
| APK: 161/161 classes, 1363/1363 referências, 10/10 JNI; `cargo test` 7/7 | ✅ |

Bugs achados e corrigidos nos testes: variantes do OpenCode vazias (stdin em pipe aberto); ordem dos níveis (agora preserva a do CLI).

## Interface (compila; não testada visualmente)
- Seletor de modelo com **nome + ID exato + descrição**, "Padrão do agente — <modelo>", modelos anteriores no fim, "Atualizar lista" e "Outro…".
- Seletor de esforço logo após escolher o modelo, **só com os níveis daquele modelo** (rótulo em português + valor exato); chip ⚡ no compositor some quando não há suporte (Gemini, modelos sem variantes).
- Cabeçalho de cada conversa: "Nome · id-exato · esforço … · confirmado pelo agente | modelo confirmado; esforço solicitado | solicitado". O modelo também aparece na lista de tarefas.
- Catálogo em cache por 6 h, atualizado em segundo plano.

## Limitações
- Codex: aplicação do esforço não comprovada sem conta (o argumento é o documentado pelo CLI).
- Claude: o esforço efetivo não é ecoado pelo CLI; a conversa o indica como "solicitado".
- Gemini: sem ajuste de esforço (limitação do próprio CLI).

# Fase 6 — autenticação, Antigravity, popovers, troca de modelo na conversa e autossuficiência (v0.6.0)

APK: `/sdcard/Download/KeepOnGo.apk` · versão **0.6.0** · SHA-256 `a141313a…3cf40f98` (idêntico ao do build) · mesmo certificado (`b65f4252…669971`) → instala por cima, com dados e logins preservados.

## Autenticação
| Item | O que foi feito | Validação |
|---|---|---|
| Codex | Login pelo navegador reproduzido com um callback simulado: a rede e os certificados chegam ao endpoint de tokens da OpenAI (401 com código falso, como esperado). Sem a conta não dá para fechar o ciclo. Reforços: abre o **navegador padrão** (evita que um app como o do ChatGPT capture `auth.openai.com`); campo para **colar o endereço de retorno** (`localhost:1455/...`), que o app entrega ao CLI; mensagem **real** do CLI na falha, com dica; atalho para o código de dispositivo; a base do runtime se **completa sozinha** (certificados/curl) em instalações antigas | ✅ fluxo até o endpoint de tokens; ✅ `--device-auth` gera código; ❌ login completo (precisa da sua conta) |
| OpenCode | Login **nativo**: lista de provedores (catálogo do próprio OpenCode, com busca e "conectado ✓"); `opencode auth login -p <provedor>`; as perguntas do CLI viram **opções nativas** e **campo de chave com Colar**; a chave vai para o CLI, que grava `auth.json` | ✅ chave gravada pelo CLI no fluxo por PTY; ✅ parser no ART com a saída real (menu da OpenAI com 3 métodos; chave da Anthropic marcada como secreta); ❌ telas não vistas |
| Antigravity | Ver abaixo | |

## Antigravity (substitui o Gemini CLI)
| Verificação | Resultado |
|---|---|
| Build oficial para Android no manifesto do instalador do Google (`android_arm64`, v1.6.1) | ✅ SHA-512 confere; ELF bionic (`/system/bin/linker64`, NDK r29) |
| Executa pelo hook do KeepOnGo (`--version`, `--help`) | ✅ |
| `antigravity acp`: `initialize` | ✅ `loadSession`, retomada, permissões; métodos de login: conta Google, chave Gemini, Agent Platform |
| `session/new` sem login | ✅ "Authentication required" → mensagem amigável; o supervisor encerra sem retomar em loop |
| Login oficial `antigravity login --no-browser` | ✅ mostra a URL do Google e pede o código (mesmo fluxo de colar código do app); sucesso confirmado por `login --status` |
| Instalador do app (manifesto → download → SHA-512 → extração → `bin/antigravity`) | ✅ executado no prefixo de desenvolvimento |
| Modelos, esforço e tarefa real | ❌ exigem login com sua conta; o catálogo é lido do ACP e o esforço só aparece se o agente expuser a opção |

## Modelo e esforço
| Teste | Resultado |
|---|---|
| Claude: Haiku → **Sonnet + low** na mesma conversa (`--resume`) | ✅ mesmo ID de sessão; respondeu a palavra combinada no turno anterior; modelo confirmado |
| OpenCode: big-pickle → **deepseek + high** na mesma conversa (`session/load`) | ✅ mesmo ID de sessão; respondeu a cor combinada antes; `config confirmed high` |
| OpenCode: esforço não oferecido (big-pickle + high) | ✅ **recusado sem executar**, com explicação (antes caía no padrão) |
| Retomada automática | usa exatamente o modelo/esforço da execução interrompida (antes podia herdar o padrão global) |

## Autossuficiência
| Ferramenta (via `pkg`, mesmo mecanismo do app) | Resultado |
|---|---|
| `pkg install jq` → executar → `pkg remove jq` | ✅ dependências resolvidas, binário funcional, arquivos removidos |
| Git (init/commit/log), Node.js, clang (C), Rust (`cargo new` + `cargo run`), Java 21, aapt2, d8, curl | ✅ |
| Python 3.14 + venv + `pip install` | ✅ após incluir `python-ensurepip-wheels` no conjunto (o Termux remove o wheel do pip) |
| make | ✅ |
| Go, Kotlin CLI (`kotlinc -version` falha no jansi/glibc, mas compila o app), cmake, Ruby, PHP | ⚠️ não testados nesta fase (Go 219 MB) ou só parcialmente |

**Bug de runtime encontrado e corrigido:** executar programas por caminho relativo (`./hello`, `target/debug/app`) falhava ("expected absolute path"), porque o `linker64` exige caminho absoluto. Isso quebrava `make`, `cargo run` e scripts de build. O hook agora prefixa o diretório atual.

Interface: seção **Ferramentas de desenvolvimento** em Agentes (conjuntos com tamanho, instalar/remover em segundo plano). Os agentes recebem uma dica quando falta um comando ("instale com: pkg install python").

**Compilar o próprio KeepOnGo dentro do KeepOnGo:** `tools/build-apk.sh`, `tools/kog` e `runtime/kogexec/build.sh` detectam o prefixo do app e reaproveitam as bibliotecas musl do APK instalado. Pré-requisitos: `pkg install rust c android python`; `android.jar` e `debug.keystore` em `~/.kogsdk/` (copie a keystore atual para manter a mesma assinatura). O build no VSCodroid continua funcionando (o APK entregue saiu dele). **Não executado dentro do app** (exige o APK instalado).

## Interface (compila; ❌ não vista rodando)
- Popovers compactos para modelo, esforço e permissões: abrem com escala/fade a partir do chip e fecham ao escolher.
- Modelo: nome + ID + descrição, "Versões anteriores", "Atualizar lista", "Outro identificador…". Um modelo que sumiu da lista do agente fica marcado ⚠ e **mantido** até você trocar.
- Troca de modelo cujo esforço atual não existe → o popover pede o novo nível; fechar sem escolher não muda nada.
- Conversa: chips **"Próxima mensagem: ◆ modelo ⚡ esforço"** acima da resposta (destacados quando diferentes do turno anterior); menu ⋯ em popover (copiar conversa, última resposta, pasta; detalhes técnicos).
- Menu ⋯ dos agentes em popover (sair da conta em vermelho, separado).

## Verificações do APK
- ART: **225/225** classes carregam e verificam; parser do OpenCode com saída real; lista de agentes `claude codex antigravity opencode`; nome legado "Gemini CLI" para conversas antigas.
- 10/10 símbolos JNI; `libkogtool.so` no APK; `cargo test` ok (incluindo o teste com saída real do OpenCode).

Erros meus encontrados e corrigidos durante a fase: ordem de declaração (instalador do Antigravity), `set -e` no script de build, testes iniciais que não passavam as variáveis pelo `env -i` do `tools/kog` (refeitos).

# Fase 7 — permissões ao vivo, renomear e excluir conversas (v0.7.0)

APK: `/sdcard/Download/KeepOnGo.apk` · **0.7.0** · SHA-256 `463bb39d…9570e809` (idêntico ao build) · mesmo certificado (`b65f4252…669971`).

## Como funciona
- **Política de permissões no núcleo:** as CLIs agora rodam sempre no modo mais restrito (Claude `default`, OpenCode tudo `ask`, Antigravity sem `--dangerously-skip-permissions`). O supervisor decide cada pedido pelo modo **atual** da sessão:
  - `ask`: pergunta sempre;
  - `edits`: aprova Edit, Write, MultiEdit e semelhantes e pergunta o resto;
  - `auto`: aprova tudo.
- **Troca ao vivo:** `setMode` (JNI) envia o novo modo ao laço da sessão, que registra um evento `mode` no log e aprova na hora os pedidos **pendentes** que o novo modo permite. Os pedidos futuros seguem o novo modo. O processo não é reiniciado e o contexto continua o mesmo.
- **Pedidos aprovados pelo modo:** são registrados como `decision: "auto"` e aparecem como "Aprovado pelo modo de permissões".
- **Por conversa:** o modo escolhido vale também para as próximas mensagens e para a retomada automática (antes, as duas usavam o padrão global).
- **Codex:** não oferece aprovações interativas no modo não interativo, então a troca de modo vale a partir da próxima mensagem (o app avisa).
- **Renomear:** muda só um rótulo local da conversa; execução, histórico e sessão do agente não mudam.
- **Excluir:** encerra as sessões em execução, guarda os ids como excluídos (o que impede a retomada automática e faz eventos tardios serem ignorados) e apaga os logs. A pasta do projeto não é tocada.

## Testes realizados
| Teste | Resultado |
|---|---|
| Claude, modo `ask`: Write pendente → troca para `edits` | ✅ aprovado na hora (`decision: auto`); tarefa concluída sem reinício; arquivo criado |
| Claude, modo `ask`: Bash pendente → `edits` (continua pendente) → `auto` | ✅ só aprovado ao passar para `auto` |
| OpenCode em `auto` com a CLI em `ask` | ✅ pedido `edit` aprovado pelo supervisor; arquivo criado |
| **JNI no ART com o código do APK:** `start(ask)` → pedido Bash → `setMode(auto)` → resolvido → `finished ok` | ✅; `setMode` em sessão inexistente devolve `false` |
| Teste unitário `permission_modes` | ✅ (`cargo test`: 8 testes) |
| APK: 244/244 classes no ART; 11/11 símbolos JNI (novo: `setMode`) | ✅ |

## Interface (compila; ❌ não vista rodando)
- **Conversa:**
  - chip "◎ modo" sempre visível, inclusive com o agente trabalhando (o rótulo muda para "Agora:");
  - menu ⋯ com "Permissões: …", "Renomear conversa" e "Excluir conversa" (com confirmação);
  - na timeline, uma nota "◎ Permissões: …" a cada troca.
- **Cartão de permissão:** link "◎ modo · alterar modo", que abre o mesmo popover. Trocar de modo resolve o cartão se o novo modo permitir.
- **Lista de tarefas:** pressionar e segurar um cartão abre o popover (com vibração) com Abrir, Renomear, Permissões e Excluir. A exclusão pede confirmação.
- O nome dado pelo usuário aparece na lista e no cabeçalho da conversa.

## Limitações
- Codex: troca de modo só na próxima mensagem.
- Claude no modo `edits`: antes, o próprio `acceptEdits` do Claude aprovava também alguns comandos de arquivo (ex.: `mkdir`). Agora só as ferramentas de edição são aprovadas sem perguntar; comandos Bash são perguntados.
- Uma notificação de permissão de uma conversa excluída pode continuar visível até ser dispensada; tocar nela não tem efeito.

# Correção 0.7.1 — "No suitable shell found" no Claude Code

APK: `/sdcard/Download/KeepOnGo.apk` · **0.7.1** · SHA-256 `88f5df24…5b576dd1` (idêntico ao build) · mesmo certificado.

## Causa raiz (reproduzida)
1. `$PREFIX/bin/bash` é um **symlink** para `libbash.so` no `nativeLibraryDir` do APK, que é necessário para o Codex (estático, sem hook) executar o shell.
2. O Android **muda o caminho** do `nativeLibraryDir` (`/data/app/~~aleatório==/…`) a cada atualização do app. Depois de atualizar, o link fica quebrado.
3. A religação (`Runtime.linkNative`) só rodava se `Runtime.isReady()` fosse verdadeiro, e `isReady()` exigia que `bin/bash` existisse. Um link quebrado "não existe", então o link **nunca era refeito**: era um bloqueio permanente.
4. Sem shell válido, o Claude rejeita `SHELL` ("not a valid bash/zsh path"), não encontra alternativa e falha em todo comando de terminal. Leitura e edição continuam funcionando porque não usam shell.

Reprodução: com `SHELL` apontando para um link quebrado para `libbash.so`, o Claude 2.1.353 devolveu exatamente "No suitable shell found. Claude CLI requires a Posix shell environment…". Com o link válido, com o ambiente do app reproduzido variável por variável, e até com `BASH_ENV`, o comando funcionou. Isso descartou as outras hipóteses (symlink para `.so`, `BASH_ENV`, versão do Claude).

## Correção
- `Runtime.isReady()` passa a depender só do runtime instalado (`bin/node`). Os links do APK (bash, pkg, kogtool, libs musl) são refeitos a cada inicialização, mesmo quebrados.
- `Runtime.linksBroken()` é verificado antes de cada tarefa: se algum link estiver quebrado, ele é religado.
- `Bootstrap.healBase` religa ao terminar, porque o pacote `bash` reinstalado substituiria o link por um arquivo comum, que o Codex não consegue executar.

## Testes
| Teste | Resultado |
|---|---|
| Link quebrado para `libbash.so` (cenário pós-atualização) | ✅ erro original reproduzido |
| Claude com o ambiente exato do app e link válido | ✅ `echo SHELL_OK` |
| Claude via Bash: `make` + `./hello` (C), `python3`, `git init/commit/log` | ✅ C_OK, PY_OK, commit criado |
| OpenCode via bash: clang + `./h`, `python3`, `git`, `node` (Python instalado por `pkg`) | ✅ C_OK, PY_OK, git 2.56.1, NODE_OK |
| APK: 244/244 classes no ART | ✅ |
| Codex e Antigravity executando comandos | ❌ não testável sem login. O Codex depende do mesmo link do bash, agora religado |
| Religação dentro do app após uma atualização real | ❌ não testável aqui (exige instalar por cima no aparelho). Verifique ao instalar a 0.7.1: o primeiro comando do Claude deve funcionar |

---

# Fase 8 — v0.7.2: regularização do repositório, assinatura original e integridade das respostas

Data: 2026-12-21 · APK: `/sdcard/Download/KeepOnGo.apk` (`dev.keepongo.app`, versionName **0.7.2**, versionCode `179785355`)

## Transferência e histórico
- `SHA256SUMS.txt` conferido: `KeepOnGo-historico.bundle`, `debug.keystore`, `alteracoes-antigravity.patch` e `novos-arquivos.tar` — **4/4 OK**.
- Histórico restaurado do bundle em `master`: `07fada0` (v0.6.0), `193334e` (v0.7.0), `3adadae` (v0.7.1); tags `v0.6.0`, `v0.7.0` e `v0.7.1`. `git fsck --full` sem erros; `origin` removido.
- Ramificação `_dev` criada a partir de `v0.7.1`; `master` permaneceu em `3adadae` (sem integração).
- Alterações pendentes da KOG-009 preservadas e commitadas em `a2bbd23`:
  - `core/src/adapters/claude.rs`: resposta final inteira + teste de regressão;
  - `android/.../ui/SessionScreen.kt`: ajuste da conversa;
  - `android/.../core/Replies.kt` e `tools/tests/RepliesTest.kt`: novos;
  - `tools/build-apk.sh`: versão 0.7.2 e alvo em `$HOME/tmp/kog-target`.
  - `.gitignore` e `README.md` da raiz já existiam e foram mantidos; `libkogexec-musl.so` teve só o bit de permissão alterado (conteúdo idêntico).
- Pasta `_transferencia/` removida antes do commit; nenhum keystore, bundle ou patch entrou no repositório.

## Chave de assinatura original
- Chave original transferida para `~/.kogsdk/debug.keystore` (permissão `600`), alias `kog`. Nenhuma chave nova foi gerada.
- SHA-256 do certificado: `B6:5F:42:52:8D:DA:AC:0E:3D:FE:F7:29:33:2F:55:5A:43:B7:D0:B1:FA:60:7E:CB:D9:57:13:1A:C4:66:99:71`
  (`b65f42528ddaac0e3dfef729332f555a43b7d0b1fa607ecbd957131ac4669971`) — idêntico ao das versões anteriores (0.6.0, 0.7.0 e 0.7.1).

## Testes e build
| Verificação | Resultado |
|---|---|
| `cargo test --release` (núcleo) | ✅ 9/9 (lib 4 + adapters 4 + models 1), incluindo `long_result_is_not_clipped` |
| `RepliesTest.kt` na JVM (7 verificações) | ✅ 7/7, `TUDO OK` |
| `tools/build-apk.sh` dentro do KeepOnGo | ✅ build 6/6 concluído |
| Assinatura do APK (`apksigner verify`) | ✅ v3 válida, certificado `b65f4252…669971` (compatível com versões anteriores) |
| Conteúdo do APK | ✅ `dev.keepongo.app`, `versionName 0.7.2`, `targetSdkVersion 35` |
| SHA-256 do `build/KeepOnGo.apk` | `654c095ff5e96fc381cd638637cdd70357bad1117bf0fa5bbd0b0273004222c2` |
| Cópia em `/sdcard/Download/KeepOnGo.apk` | ✅ SHA-256, versão e certificado idênticos ao build |

O APK em Downloads que estava assinado com a chave provisória incorreta foi substituído somente após a confirmação do certificado original. Nada foi publicado e a ramificação `_dev` não foi integrada a `master`.

---

# Fase 9 — v0.7.3: pastas de sessões, modais compactos e esforço por modelo

Data: 2026-12-21 · APK: `/sdcard/Download/KeepOnGo.apk` (`dev.keepongo.app`, versionName **0.7.3**, versionCode `179790596`)

## Implementado
- **Pastas de sessões (organizador interno, não diretórios de projeto):**
  - criar, renomear e excluir pastas; abrir uma pasta para ver suas conversas;
  - adicionar/mover/retirar conversas pelo submenu ⋯ da sessão (na lista e na conversa);
  - pressionar e arrastar o cartão para uma pasta ou para a lista principal, com alvo destacado, sombra, haptic e transições suaves;
  - `DragListView` + arme por breve pressão separa o arraste do pressionar-e-segurar (submenu), sem sequestrar a rolagem imediata;
  - persistência em `SharedPreferences` (`conversations/folders_v1`) via `FolderStore` puro; ao mudar a chave da conversa (`id local → id do agente`) a pasta é migrada;
  - excluir pasta remove só a atribuição: as conversas retornam à lista principal e sessão, log, contexto, execução e arquivos do projeto não são tocados.
- **Modais compactos próprios (`Modal`):** cantos arredondados, campo estilizado, animação de entrada/saída, ajuste ao teclado e IME "concluir"; usados em renomear conversa/pasta, criar pasta, confirmar exclusões, URL de clone, identificador de modelo e escolha de pastas/provedores. Os `AlertDialog` legados da lista de tarefas/seletores/registro foram substituídos.
- **Seletores de modelo/esforço na conversa:** faixa horizontal rolável com limite de largura e reticências (não comprime nem some), sempre visíveis inclusive com o agente trabalhando; acesso permanente também pelo menu ⋯ (Modelo, Esforço, Permissões e Pasta). Permissões continuam ajustáveis ao vivo durante a execução.
- **Esforço dinâmico e embutido:**
  - nova opção "↻ Atualizar níveis de esforço" no seletor de esforço (reconsulta o CLI e reabre o seletor);
  - `ModelInfo.effortMode` (`configurable`/`embedded`/`none`) e `embeddedEffort`; modelos como `gemini-4-neon-high` (Antigravity, catálogo real em cache) são reconhecidos como esforço embutido no id;
  - protocolo ACP não envia `set_config_option` de esforço para modelo com esforço embutido e não bloqueia a execução por um esforço antigo; modelo configurável continua aplicando o nível escolhido;
  - trocar de modelo não reutiliza esforço incompatível: pede novo nível ou confirma explicitamente a remoção; override explícito de "padrão" não volta ao esforço antigo da última execução.

## Testes e build
| Verificação | Resultado |
|---|---|
| `cargo test --release` (núcleo) | ✅ **12/12** (lib 5 + adapters 4 + models 1 + protocol 2: novo `embedded_effort_from_model_id` e 2 testes ACP de esforço embutido/configurável) |
| `tools/tests/FoldersTest.kt` (JVM) | ✅ **18/18**, `TUDO OK` (criação, renomeação, persistência, acentos, movimentação, retirada, exclusão de pasta devolvendo conversas, migração de chave) |
| `tools/tests/ModelSelectionTest.kt` (JVM) | ✅ **18/18**, `TUDO OK` (detecção de esforço no id, cache legado, níveis configuráveis, confirmação de remoção, override explícito nulo) |
| `tools/tests/RepliesTest.kt` (JVM, regressão 0.7.2) | ✅ **7/7**, `TUDO OK` |
| `tools/build-apk.sh` dentro do KeepOnGo | ✅ build 6/6 concluído |
| Assinatura (`apksigner verify`) | ✅ v3 válida; certificado `b65f4252…669971`, mesma chave original (alias `kog`, sem gerar outra chave) |
| Conteúdo do APK | ✅ `dev.keepongo.app`, `versionName 0.7.3`, `targetSdkVersion 35`, `versionCode 179790596` |
| SHA-256 do `build/KeepOnGo.apk` | `59010184be0e24f4b5312f49554e5777b9c58f0d20a3412c83731dd885c56394` |
| Cópia em `/sdcard/Download/KeepOnGo.apk` | verificada com mesmo SHA-256, versão e certificado do build |

## Aguardando validação manual no aparelho
- Interface e gestos das pastas (arrastar cartão, alvo de soltura, abrir/renomear/excluir pasta), animações e responsividade em telas estreitas.
- Modais personalizados com teclado real (abertura, foco, IME, ajuste de tela).
- Seletores roláveis e acesso pelo menu ⋯ durante execução real de um agente.
- Antigravity com conta Google: execução usando modelos com esforço embutido e atualização dinâmica dos níveis pelo ACP real.
- Compatibilidade de instalação por cima da 0.7.1/0.7.2 preservando dados e assinatura.

Nada foi publicado, a ramificação `_dev` não foi integrada a `master` e o APK não foi instalado automaticamente.

# Fase 10 — lista unificada, interface adaptativa e generalização (v0.7.4)

Data: 2026-12-22 · Compilado e testado **dentro do KeepOnGo** · APK: `/sdcard/Download/KeepOnGo.apk` (`dev.keepongo.app`, versionName **0.7.4**, versionCode `179791746`)

## Implementado
- **Lista unificada** (`ui/OrgList.kt`, `core/Folders.kt`): pastas e conversas intercaladas; pasta expansível com as conversas dentro (recuo e guia, animação escalonada ao abrir e fade/deslize ao fechar, chevron girando). A faixa de pastas no topo foi removida.
  - Pressionar e segurar → arrastar: sombra flutuante, linha de inserção (recuada dentro de pastas), realce da pasta de destino e rolagem automática proporcional nas bordas. Permite reordenar livremente pastas e conversas, dentro das pastas, e entrar, sair ou trocar de pasta.
  - Botão ⋯ no canto direito de pastas e conversas; deslizar uma conversa na horizontal abre "Mover para pasta" (alternativa preservada).
  - Ordem, ordem interna e pastas abertas persistidas em `folders_v1` (linhas novas `R`/`I`/`E`, ignoradas por versões antigas); migração automática da 0.7.3.
  - Excluir uma pasta devolve as conversas no lugar dela, na ordem interna. Busca de sessões.
- **Interface adaptativa** (`core/Adaptive.kt`, `ui/MainActivity.kt`, `ui/ActivityPanel.kt`): composição compacta, média ou de três painéis, escolhida por `screenWidthDp/screenHeightDp`.
  - Barra lateral com identidade, Tarefas/Agentes, "Nova tarefa" em gradiente, busca e lista hierárquica (cartões compactos, destaque discreto da conversa aberta e estado em execução).
  - Conversa com pasta do projeto e branch no cabeçalho.
  - Atividade com linha do tempo, arquivos alterados, permissões, agente, pasta, branch, tokens e custo, fixa ou sobreposta e recolhível. Cartões passam a guardar o `ts_ms` do evento.
  - `configChanges` ampliado (`smallestScreenSize`, `keyboard`, `navigation`) + `onConfigurationChanged` remontando as mesmas Views. `UiState` no `onSaveInstanceState` (aba, conversa aberta, rascunhos, painéis, busca). Rascunhos de resposta por conversa.
- **Generalização:** dica de bateria por fabricante só para o fabricante identificado (Xiaomi, Samsung, Huawei/Honor, OnePlus/OPPO/realme, vivo); genérica para Motorola, Pixel e os demais, sempre com "Abrir ajustes do app".
  - Raiz do armazenamento perguntada ao sistema (antes `/storage/emulated/0` fixo).
  - Comentário e documentos sem pressupor Xiaomi.
  - Mantidos por necessidade técnica: prefixo de 31 bytes, hooks, ABI arm64 e o manifesto arm64 do Antigravity.
- **Build:** `build-apk.sh` não gera mais chave nova em silêncio (exige `KOG_NEW_KEY=1`).

## Testes e build
| Verificação | Resultado |
|---|---|
| `cargo test --release` (núcleo) | ✅ **12/12** |
| `tools/tests/FoldersTest.kt` (JVM) | ✅ **38/38**: os 18 anteriores + ordenação intercalada, reordenar pastas, pasta não entra em pasta, persistência da ordem e da ordem interna, arrastar para dentro, reordenar dentro, mover entre pastas na posição, retirar para posição, conversa nunca duplicada, conversa nova no topo, exclusão sai da ordem salva, **migração 0.7.3**, **exclusão segura** (devolve no lugar da pasta), troca de chave preservando a posição, pasta aberta persistida, **sessões em execução não alteradas** |
| `tools/tests/AdaptiveTest.kt` (JVM, novo) | ✅ **29/29**: **seleção de layout** (celular em pé/deitado, tablet em pé/deitado, multijanela, janela larga e baixa, dobrável, conversa ≥ 340 dp de 600 a 2000 dp); **fabricantes** (específica só para o identificado, genérica para Motorola/Pixel/desconhecido, ninguém além da Xiaomi vê Xiaomi); atividade só com eventos reais; branch Git (pasta, subpasta, worktree, sem Git); **estado da interface** (encode/decode, corrompido → padrão) |
| `tools/tests/ModelSelectionTest.kt` / `RepliesTest.kt` | ✅ 18/18 · 7/7 |
| `tools/build-apk.sh` dentro do KeepOnGo | ✅ 6/6 (Rust, Kotlin, d8, aapt2, zip, apksigner) |
| Símbolos JNI | ✅ 11 `Java_*` |
| Assinatura | ✅ v3, certificado `b65f4252…669971`, **idêntico ao da 0.7.3 instalada** (instala por cima) |
| Tamanho | **7,365,439 bytes** (~7,37 MB; 0.7.3: 7.333.809 bytes → +31,6 KB, sem dependências novas) |
| SHA-256 | `eb25365a8ed7be9fc8d6a1b1bb5b78272e69aab129e95a21292964404f68626c` |
| Carga das classes no ART (`dalvikvm64`) | ⚠️ não executável no sandbox do KeepOnGo (o processo aborta sem mensagem); não substituído por suposição |

## Aguardando homologação visual e manual
- Arrastar e soltar em todas as variações (inclusive com rolagem automática), deslizar para mover, ⋯, animações de pasta.
- Composições média e de três painéis em celular deitado, tablet e multijanela; Atividade fixa e sobreposta; ☰ e ◷.
- Girar a tela com agente em execução e texto em composição (a lógica não recria a Activity, mas não foi observada no aparelho).
- Orientações de fabricante em aparelhos Samsung, Motorola etc.
- Instalação por cima da 0.7.3, preservando dados, pastas e a nova ordem migrada.

Nada foi publicado e a ramificação `_dev` não foi integrada a `master`.

# Fase 11 — correções de usabilidade, anexos e investigação de cotas (v0.7.4r)

Data: 2026-12-22 · Compilado e testado **dentro do KeepOnGo** · APK: `/sdcard/Download/KeepOnGo.apk` (`dev.keepongo.app`, versionName **0.7.4r**, versionCode `179792118` > `179791746` da 0.7.4)

## Implementado
- **Interface adaptativa corrigida** (dois painéis):
  - barra lateral compacta (identidade + "＋ Nova" numa linha, Tarefas/Agentes em controle segmentado; janela baixa → uma linha só);
  - avisos (bateria/agentes) saem da barra lateral e vão para a área "Nova tarefa";
  - compositor reorganizado: [📎][campo][↑] numa linha e controles numa faixa própria. O envio não invade mais os controles;
  - agentes: todos visíveis com quebra de linha nas telas largas; com pouca altura (teclado), um seletor único com todos os agentes;
  - campo com 2, 3 ou 6 linhas conforme a altura real;
  - conversa: linha de configuração e faixa "Próxima mensagem" saem em janelas baixas (continuam no ⋯).
- **Painel Atividade removido:** `ActivityPanel`, botão ◷, sobreposição, `ActivityLog`, horário nos cartões e campos de layout dedicados. A branch Git continua no cabeçalho (`GitInfo`).
- **Anexos:**
  - Kotlin: `core/Attachments.kt` (puro) e `ui/AttachUI.kt` (seletor `ACTION_OPEN_DOCUMENT` com várias seleções, permissão persistente, cópia em streaming de 64 KB);
  - núcleo: `core/src/attach.rs` + `TaskSpec.attachments` + JNI `start(…, attachments)`;
  - log: o evento `created` registra só os nomes; a bolha do pedido mostra "📎 nomes".

## Testes
| Verificação | Resultado |
|---|---|
| `cargo test --release` | ✅ **15/15** (+3: base64 RFC 4648, formato e referências, blocos nativos só com suporte/limite, arquivo indisponível) |
| JVM `AttachmentsTest` (novo) | ✅ **21/21**: nomes especiais (`../`, `\`, controles, reservados, acentos, emoji, ocultos, longos), nomes únicos, tipos, linhas JNI, persistência, limpeza |
| JVM `AdaptiveTest` | ✅ **31/31**: dois painéis com conversa ≥ 340 dp, **janelas baixas**, **teclado aberto** (compositor condensado e linhas), fabricantes, branch Git, **estado com anexos** e rejeição do formato antigo |
| JVM `FoldersTest` / `ModelSelectionTest` / `RepliesTest` | ✅ 38/38 · 18/18 · 7/7 |
| **Claude real com anexos** (texto + PNG) | ✅ leu os dois, respondeu "KOG-7319-ANEXO; vermelho", **sem pedido de permissão** (`--add-dir`) |
| **Imagem nativa no Claude** (ferramentas de leitura bloqueadas) | ✅ "Vermelha": o bloco de imagem foi aceito e usado |
| **Anexo em sessão existente** (Claude `--resume`) | ✅ leu o novo anexo e lembrou o código do primeiro |
| **OpenCode real com anexos** (ACP `resource_link` + imagem) | ✅ "KOG-7319-ANEXO; vermelho" (modelo `big-pickle`: leu o PNG pelo caminho; bloco de imagem não causou erro) |
| Regressão sem anexos (Claude, OpenCode) | ✅ concluídos normalmente |
| Build no KeepOnGo | ✅ 6/6; biblioteca nativa com o código novo; 11 símbolos JNI; nenhuma classe da Atividade no dex |
| Assinatura | ✅ certificado `b65f4252…669971` (mesmo da 0.7.3/0.7.4) |
| Tamanho | **7.373.854 bytes** (0.7.4: 7.365.439 → +8,4 KB) |
| SHA-256 (build = Download) | `5fab55221e35b99c53662c68150c36a9afa016ceeaafc4581350c9c1998464f6` |

## Investigação de cotas
Em [QUOTAS.md](QUOTAS.md). Verificado: Claude (`rate_limit_event` nos logs reais), Antigravity (`antigravity usage --json`) e OpenCode Go (endpoint documentado, HTTP 200). Codex não verificado. Nada foi implementado.

## Aguardando homologação manual
- Celular deitado (baixa altura) com e sem teclado: barra lateral, compositor, conversa; tablet; multijanela.
- Seletor de documentos, cartões de anexos, ✕, girar a tela com anexos selecionados, envio pela interface.
- Antigravity com anexos numa tarefa real; Codex.
- Instalação por cima da 0.7.4.

Nada foi publicado; `_dev` não foi integrada a `master`.


# Fase 12 — refinamento visual e correções de layout (v0.7.4r2)
Reprovada na homologação visual da 0.7.4r; revisão corretiva, sem novas funções. Mantidos anexos, pastas, dois painéis, execução contínua, dados, credenciais e histórico. A Atividade continua removida; widget de cotas e autenticação do Codex fora do escopo.

## Causas identificadas
1. **Botão de envio invadido pelo campo (os dois compositores).** As linhas [anexo][campo][enviar] eram `LinearLayout` horizontais com `baselineAligned=true` (padrão) e `gravity=BOTTOM`. Os botões eram `TextView` com glifos (📎/↑), cuja linha de base difere da do `EditText`. Com o campo em várias linhas, o LinearLayout deslocava os botões pela diferença de descendentes: o envio saía de sua faixa e ficava parcialmente sob o campo. Margens de ajuste não resolviam isso.
2. **Lista lateral no fundo do painel (horizontal).** O `ListView` **mede e posiciona cabeçalhos mesmo com `visibility = GONE`**. O convite "O que vamos construir?" (título, texto e 4 sugestões) é ocultado em telas largas, mas continuava reservando a sua altura acima das conversas. Os cartões iam para a região inferior e parte ficava inacessível. No modo vertical o convite também era um cabeçalho, mas a lista em geral rolava sob ele sem deixar isso tão evidente.
3. **Iconografia.** Os controles usavam emojis e símbolos de fonte (📎 ↑ ⋯ ☰ ‹ › ✕ ✓ ! ＋ » ● ▾ ▸ ◆ ⚡ ◎ ⎇ $ ✎ ◧ ⌕ ◍ •). A aparência variava conforme a fonte do fabricante, e a espessura, o alinhamento e a cor eram inconsistentes.

## Correções
- **`ComposerRow`** (ViewGroup próprio) com a geometria pura `RowGeometry`:
  - botões de tamanho fixo e quadrados (`EXACTLY b×b`);
  - o campo recebe **exatamente** a largura restante;
  - os três ficam ancorados à base da linha, sem baseline.
  - Usado na nova tarefa (botões de 44 dp) e na resposta da sessão (40 dp).
  - O botão de envio mantém o círculo com o gradiente da marca, agora com seta vetorial.
- **Estado vazio fora do fluxo de GONE:**
  - O cabeçalho agora é um contêiner (`emptyHost`) do qual o convite é inserido ou removido. Vazio, ele mede 0, então o primeiro cartão começa logo abaixo da busca e de "Pasta".
  - A lista ocupa todo o espaço restante, com rolagem própria (`weight=1`).
  - Ordem, expansão, arraste, menus e animações não foram alterados.
  - A regra de exibição ficou em `Lists.showEmpty`.
- **Ícones vetoriais próprios** (`ui/Icons.kt`): Canvas numa grade de 24, traço 2 com pontas arredondadas, cores da paleta.
  - Clipe, enviar, voltar, menu, mais, fechar, mais/adicionar, chevron, pasta, busca, modelo, agente, esforço, modo (escudo), ramificação, ok/alerta, terminal, edição, arquivo/leitura, web, plano, ponto e logotipo.
  - Aplicados em: compositores, cabeçalho da sessão, lista e pastas, barra lateral, chips, linhas de ferramentas, verificações da tela Agentes, menus (`Popover`), escolhas (`Modal`) e seletor de pastas.
  - Mantidos: `FolderIcon` e `Avatar` (já vetoriais).
  - O texto das mensagens, das respostas e dos arquivos não é alterado. A lista de anexos no balão do usuário é um indicador da interface e passou a usar o clipe vetorial; o texto digitado continua intacto.

## Testes
| Teste | Resultado |
|---|---|
| JVM `LayoutTest` (novo) | ✅ **24/24**. **Compositor:** sem sobreposição nem recorte em 240–1400 dp, nas densidades 1×/2×/2,75×/3×/3,5×; campo = espaço restante; botões 1:1; larguras degeneradas. **Lista:** regra do estado vazio e topo do 1º cartão. **Auditoria do código:** os dois compositores usam `ComposerRow`, nenhum cabeçalho com GONE, nenhum glifo como ícone de controle nas telas principais, nenhum 📎 na interface. |
| JVM `FoldersTest` / `AdaptiveTest` / `AttachmentsTest` / `ModelSelectionTest` / `RepliesTest` | ✅ 38/38 · 31/31 · 21/21 · 18/18 · 7/7 |
| `cargo test --release` | ✅ 15/15 (núcleo Rust sem alterações) |
| Build no KeepOnGo | ✅ 6/6; 11 símbolos JNI |
| Assinatura | ✅ certificado `b65f4252…669971` (chave original) |
| Versão | 0.7.4r2, versionCode **179792290** (> 179792118) |
| Tamanho | **7.397.970 bytes** (0.7.4r: 7.373.854 → +24 KB, principalmente o código dos ícones) |
| SHA-256 (build = Download) | `bd8b423432f6c89ca7c82ecf46e6ad0557bb75da3e22e374a36a6697e1bf4e2f` |

**Limite desta validação.** A compilação e os testes acima comprovam a geometria calculada e o código, não os pixels. Não foi possível renderizar telas dentro do sandbox do app: `app_process64` e `dalvikvm64` abortam.

## Aguardando homologação manual (obrigatória)
- **Compositores** (nova tarefa e sessão), na vertical e na horizontal:
  - mensagem longa e várias linhas, até o limite de linhas;
  - com cartões de anexos;
  - com o teclado aberto.
  - Conferir o envio inteiro, circular e com gradiente, e o clipe inteiro.
- **Lista lateral na horizontal:**
  - o 1º cartão logo abaixo da busca, com 0, 1 e muitas conversas;
  - pastas abertas e fechadas;
  - rolagem até o último cartão;
  - alternar Tarefas ⇄ Agentes;
  - arrastar e soltar, e os menus ⋯.
- **Ícones:**
  - nitidez nas densidades do aparelho;
  - alinhamento dos ícones nos chips e menus;
  - contraste no tema claro e no escuro.
- **Modo vertical:** confirmar que nada mudou além dos ícones.
- Instalação por cima da 0.7.4r.

Nada foi publicado; `_dev` não foi integrada a `master`.

# Fase 13 — internacionalização e configurações (v0.7.6, KOG-013)

## Implementado
- Compositor: campo centralizado verticalmente com os botões em linha única (`RowGeometry.vertical`), ancorado embaixo quando cresce; chips com altura (34 dp) e espaçamento (6 dp) padronizados, grupo centralizado quando cabe e rolagem horizontal quando transborda.
- 10 idiomas: detecção do sistema, fallback inglês, escolha manual persistida, aplicação imediata sem reinstalar. 432 strings + 7 plurais × 9 catálogos (pt-BR é a fonte). Marcas, modelos, comandos, caminhos e conteúdo de usuário/agente não são traduzidos; agentes não são forçados ao idioma da interface.
- RTL (ar, ur): `supportsRtl`, margens start/end, `FlowRow`/`ComposerRow` espelhados, ícones direcionais espelhados, código sempre LTR; scripts altos com `includeFontPadding`.
- Configurações (ícone GEAR vetorial): Idioma, Execução contínua (bateria, notificações, retomada, dicas do fabricante — movidos da aba Agentes, mesmas preferências), Sobre com versão do pacote.

## Testes
I18nTest (90 verificações: detecção, fallback, persistência, migração, completude, placeholders, plurais, formatação, RTL, geometria, chips, preservação de estado) + Folders, Adaptive, Attachments, ModelSelection, Replies, Quotas, Layout e cargo — todos passando.

## Entrega
APK 7.586.676 bytes, versionCode 179794375, SHA-256 `38ffb1c26f9b6bd8f04e46b10e48a09c00aa43179a31d9e22c5dd6ff43b960c5`, assinado com a chave original (`b65f4252…`).

## Aguardando homologação manual
- Revisão das traduções por falantes nativos (geradas por IA).
- Visual de RTL, textos longos (hi, bn), chips e compositor em retrato, paisagem, tablet e multijanela; troca de idioma com agente em execução.

# Fase 13-R — restauração da interface adaptativa (v0.7.6r, KOG-013-R)

## Causa raiz
Na 0.7.6, `MainActivity.attachBaseContext` passou a usar `Lang.wrap`, que criava o contexto com `createConfigurationContext(Configuration(base.resources.configuration))` — uma cópia **integral** da configuração do momento da abertura, incluindo `screenWidthDp`, `screenHeightDp` e `orientation`. Como o manifesto declara `configChanges` para rotação e multijanela, a Activity não é recriada; em `onConfigurationChanged`, `applyLayout` lia `resources.configuration`, cuja sobreposição congelada devolvia sempre as dimensões iniciais (vertical). Resultado: layout compacto esticado, barra inferior, sem painel lateral. `applyLanguage` agravava com `resources.updateConfiguration` sobre a mesma cópia. A i18n em si (catálogos, `tr`) não estava envolvida; o problema era o mecanismo de aplicação do locale.

## Correção
- `Lang.overrides()` devolve só um delta (locale + direção); a Activity aplica com `applyOverrideConfiguration`, que o Android recombina a cada mudança de configuração.
- `applyLayout` usa o `newConfig` recebido em `onConfigurationChanged`.
- Removido `updateConfiguration` da troca de idioma (textos vêm do catálogo; direção é aplicada na raiz em `show()`).

## Testes
Novo `AdaptiveTransitionTest` (17 verificações): sequência início amplo → vertical → horizontal → vertical → multijanela → tablet, independência do idioma (RTL), ausência de cópia integral de configuração, uso de `newConfig`, e auditoria da composição montada por decisão (compacto: conteúdo + barra inferior; amplo: painel lateral + centro, sem barra). Todos os demais testes passando. **São testes de lógica e de código-fonte, não comprovação visual.**

## Validação da hierarquia real
Investigada: `uiautomator dump` existe no sistema mas não executa a partir do app (sem uid de shell/adb: `app_process` não liga). Instrumentação exigiria APK de teste e adb. Validação visual permanece indisponível no ambiente do KeepOnGo.

## Entrega
APK 7.586.764 bytes, versionCode 179794521, SHA-256 `d6e163d8f57f97f123750b630890d6205e81b2f8d3dc2e204ededdaf9b147136`, chave original (`b65f4252…`).

## Aguardando homologação manual
Abrir já na horizontal; girar ida e volta; trocar idioma (inclusive ar/ur) e girar; voltar das configurações; girar com tarefa em execução, rascunho e anexos; redimensionar em multijanela; tablet.

---

# Fase 14 — KOG-A3: preparação do repositório, portabilidade, licenças e reprodutibilidade (v0.7.6r4)

Data: 2026-12-23 · base: `f72e606` (0.7.6r3), ramificação `_dev` · APK final:
`/sdcard/Download/KeepOnGo.apk` (`dev.keepongo.app`, versionName **0.7.6r4**, versionCode `179800999`)

## Auditoria do repositório
- Varredura de todos os arquivos rastreados, ignorados e de todos os blobs dos commits/refs disponíveis na varredura:
  **nenhuma chave privada, keystore, token ou credencial real**; apenas padrões sintéticos nos testes
  de redação (`Redact.kt`, `redact.rs`, `SecurityTest.kt`). `git fsck --full` sem erros.
- Identidade histórica preservada (`felipesantos.writer`); ramificações `_dev`/`master` e tags
  mantidas. Caminhos de desenvolvimento (`/data/data/com.vscodroid`, `/sdcard`, `/storage/emulated/0`)
  aparecem em documentação histórica; procedimento de eventual reescrita documentado em
  `docs/REPOSITORY_AUDIT.md`, **não executado**.
- Artefatos acidentais `runtime/kogexec/kogexec.o.device-*` (0 byte cada) removidos do Git;
  `.gitignore` ampliado (APK/idsig/part/objetos e padrões de chaves/segredos). `core/target/` e
  `build/` permanecem ignorados.
- `runtime/kogexec/libkogexec-musl.so` mantido intencionalmente e recompilado a partir de
  `kogexec.c`: 12.968 bytes, SHA-256 `787bf7b9…862104d7`, igual em builds diretos e nos dois clones
  limpos. Receita, versões (Alpine 3.25.1, musl 1.2.6-r7, musl-dev, libstdc++/libgcc 15.2.0-r9,
  clang 21.1.8) e hashes em `docs/BUILD.md`.

## Licenças e procedência
- Inventário completo em `docs/LICENSING.md`, avisos em `THIRD_PARTY_NOTICES.md` e textos em
  `docs/licenses/`.
- Distribuídos no APK: `kotlin-stdlib` (Apache-2.0), crates Rust (MIT/Apache/Unlicense/Zlib/Unicode-3.0),
  GNU Bash 5.3.20 (`libbash.so`, GPL-3.0-or-later), musl 1.2.6-r7 (MIT), libstdc++/libgcc 15.2.0-r9
  (metadados Alpine GPL-2.0-or-later AND LGPL-2.1-or-later; revisar exceção GCC/obrigações de fonte).
- Obtidos sob demanda (não no APK): pacotes Termux, ferramentas `pkg` e agentes oficiais
  (Claude Code proprietário, Codex Apache-2.0, OpenCode sem licença declarada no pacote instalado,
  Antigravity proprietário, Gemini CLI legado Apache-2.0).
- Recomendação técnica: Apache-2.0 é compatível com o código próprio e crates permissivos, mas a
  decisão depende da Direção e da revisão das obrigações GPL/LGPL. **Nenhuma licença principal foi
  aplicada.**

## Portabilidade e build limpo
- Scripts (`tools/build-apk.sh`, `tools/kog`, `tools/kogpkg.py`, `runtime/kogexec/build.sh`) não
  dependem mais do prefixo fixo do VSCodroid; usam `KOG_PREFIX`/`PREFIX`, `KOG_SDK`,
  `KOG_HOST_PREFIX`/`KOG_HOST_HOME`, `KOG_KEYSTORE`/algoritmo de assinatura independente. O build
  dentro do app continua suportado e passou a funcionar sem `PATH` de Java pré-ajustado.
- Comandos e pré-requisitos em `docs/BUILD.md` e runner único em `tools/run-tests.sh`.
- Dois clones locais limpos (sem `build/`/`core/target/`, targets Rust separados, árvore Alpine
  oficial, mesmo `VERSION_CODE=179800999`, chave externa) geraram o mesmo APK:
  **7.595.597 bytes**, SHA-256
  `7f301c24eaf9916bf115184fc3da39d90a5a51ead778d56b46a808f051043fd5`.
  O build final dentro do KeepOnGo reproduziu exatamente o mesmo hash.
- Identidade binária reproduzida sob condições equivalentes; sem `VERSION_CODE` fixo o código de
  versão muda pelo relógio e o hash muda por identidade de versão, não por divergência funcional.

## Cadeia de confiança dos repositórios de pacotes
- Investigação em `docs/PACKAGE_TRUST.md`: `InRelease` oficial do Termux verificado com `gpgv 2.5.25`
  e chave pública oficial `termux-autobuilds.gpg` (fingerprint
  `CC72CF8BA7DBFA0182877D045A897D96E57CF20C`), e o `Packages` conferiu com o `SHA256`/tamanho
  assinados. Numa amostra, cache CDN entregou `InRelease` e `Packages` de instantes diferentes; a
  verificação deve rejeitar e repetir.
- **Ainda não implementado no app:** o APK continua com HTTPS + verificação SHA-256 do `.deb` contra
  o índice, sem autenticar criptograficamente o índice. Alternativas (gpgv embutido, gpgv pinado,
  biblioteca OpenPGP Rust) e custos estão documentados; nenhuma criptografia própria foi criada e
  nenhuma verificação foi desativada.

## Correção de protocolo: ausência de resposta final (ACP/OpenCode)
- `Acp` agora acompanha se houve texto de resposta final após a última atividade de ferramenta:
  - `stopReason=end_turn` + resposta final → `finished ok=true`;
  - `end_turn` sem resposta final (ou só texto intermediário antes de ferramenta) → `finished ok=false`
    com "sem resposta final", sem retomada automática perigosa;
  - `refusal`, `cancelled`, `max_tokens`, `max_turn_requests` ou motivo ausente/desconhecido → falha
    com resumo próprio;
  - processo que sai com código 0 sem evento de conclusão do protocolo → falha explícita (não mais
    `ok=true` silencioso); sinal continua `killed` (retomável) e código diferente de zero continua
    falha operacional.
- `ok=true` significa conclusão do turno com resposta final; **não** comprova que o objetivo do
  usuário foi atingido. Testes novos em `core/tests/protocol.rs` cobrem os casos.

## Testes
| Suíte | Resultado |
|---|---|
| `cargo test --release` (workspace) | ✅ **31/31**: 17 unidade + 6 adaptadores + 1 modelos + 7 protocolo |
| `AdaptiveTest` | ✅ 31/31 |
| `AdaptiveTransitionTest` | ✅ 17/17 |
| `AttachmentsTest` | ✅ 21/21 |
| `FoldersTest` | ✅ 38/38 |
| `I18nTest` | ✅ 90/90 (após completar 6 chaves de retomada nos 9 catálogos traduzidos; 438 textos + 7 plurais) |
| `LayoutTest` | ✅ 24/24 |
| `ModelSelectionTest` | ✅ 18/18 |
| `QuotasTest` | ✅ 13/13 |
| `RecoveryTest` | ✅ 12/12 |
| `RepliesTest` | ✅ 7/7 |
| `SecurityTest` | ✅ 4/4 |
| **Total JVM** | ✅ **275 verificações / 11 suítes** (`tools/run-tests.sh`), também no clone limpo 1 |

## Entrega
- Build final no KeepOnGo com a chave original (alias/identidade preservados; certificado
  `b65f4252…669971`, RSA-SHA256 v3): APK **7.595.597 bytes**, versionCode `179800999`,
  versionName `0.7.6r4`, SHA-256 `7f301c24…51043fd5`.
- Cópia em `/sdcard/Download/KeepOnGo.apk` conferida por hash, `aapt2 dump badging` e
  `apksigner verify`; nada foi publicado, `master` não recebeu merge e o APK não foi instalado
  automaticamente.
- Documentação atualizada: README (estado homologado sem extrapolar dispositivos), `BUILD.md`,
  `LICENSING.md`, `THIRD_PARTY_NOTICES.md`, `PACKAGE_TRUST.md`, `REPOSITORY_AUDIT.md`,
  `ARCHITECTURE.md`, `DECISIONS.md` e `LIMITATIONS.md`.

# Fase 15 — preparação da Beta pública (v0.7.6r6, KOG-A5)

Data: 2026-12-23 · Compilado e testado **dentro do KeepOnGo** · commit de build `7c64e16` (o commit
seguinte altera só documentação, que não entra no APK).

## Licenciamento
- Apache-2.0 aplicada ao código próprio: `LICENSE` (texto oficial de apache.org), `NOTICE`, SPDX em
  91 fontes, `Cargo.toml`. Terceiros não relicenciados.
- APK com `assets/licenses/` e tela Configurações → Sobre → Licenças de terceiros (3 strings novas ×
  10 idiomas). `LicensingTest` (37 verificações) incluído em `tools/run-tests.sh`.
- Fonte correspondente: `KeepOnGo-0.7.6r6-third-party-sources.tar`, 135.383.040 bytes, SHA-256
  `a788091cf0a0cf3ef8884cec25b5e45e84b952560ef18b020c7b1a7d8616e95e`, 224 entradas, fora do Git/APK.
  Assinaturas OpenPGP upstream válidas: Bash 5.3 + 20/20 patches e GCC 15.2.0 (chaveiro GNU);
  GnuPG 2.5.25, libgcrypt 1.12.5, libgpg-error 1.61, libassuan 3.0.2, nPth 1.8 (chave de distribuição
  GnuPG 2020). SHA-256/512 iguais às receitas Termux (commit `3f747a36…`) e Alpine aports
  (`21530a8b…` gcc r9, `68e3a21a…` musl r7).
- **Correspondência binário ↔ pacote oficial:** 10 de 11 `.so` de terceiros idênticos byte a byte aos
  arquivos dos `.deb` Termux / `.apk` Alpine; `libbash.so` idêntico após a relocação de prefixo.

## Segredos e autoria
357 blobs + workspace: nenhuma credencial (detector com controle positivo). `tools/npmrc`: rastreado
desde `07fada0`, só `fund`/`audit`/`update-notifier`. Público: nome e e-mail Git do autor em 19 commits
e 4 tags (ver `docs/REPOSITORY_AUDIT.md` §7).

## Artefato
| Verificação | Resultado |
|---|---|
| `tools/run-tests.sh` (workspace, base) | ✅ 38 testes Rust + 11 suítes JVM |
| `tools/run-tests.sh` (clone limpo, com LicensingTest) | ✅ 38 Rust + 12 suítes JVM |
| Build clone limpo 1 / clone limpo 2 / workspace | ✅ SHA-256 idêntico `d844adb6…dfcf24`, 9.739.840 bytes |
| SDK do clone limpo | só artefatos oficiais (Alpine minirootfs/musl-dev/libstdc++/libgcc; `.deb` Termux do gpgv e libs) |
| Versão | `0.7.6r6`, versionCode `179801006` (> 179801000), minSdk 29, targetSdk 35 |
| Assinatura | v3, 1 signatário, certificado `b65f4252…669971` (original) |
| Manifesto | sem `debuggable`; `allowBackup=false`; só `MainActivity` exportada (launcher); sem cleartext declarado |
| Bibliotecas nativas | 16 (`arm64-v8a`): 5 próprias + 11 de terceiros = inventário |
| Integridade | `unzip -t` sem erros; cópia em `Download/KeepOnGo.apk` com hash idêntico |
| Cadeia de confiança (`tools/trust-e2e.sh`) | ✅ 7/7 em prefixo isolado (ver `docs/PACKAGE_TRUST.md` §6) |

Kit da release (não publicado): `Download/KeepOnGo-0.7.6r6-release/` com APK, arquivo de fontes,
`SHA256SUMS` e notas (`docs/release/v0.7.6r6.md`).

## Aguardando homologação manual
- Tela Configurações → Sobre → Licenças de terceiros (lista e leitura dos textos) em celular e tablet.
- Instalação por cima da 0.7.6r5 preservando dados e logins.

## KOG-014 (0.7.7) — terminal e inventário

- PTY: teste Rust com PTY real valida modo senha detectado (`stty -echo`), senha sem eco, `stty size` = `33 101` após resize, Ctrl+C dispara trap (saída 7).
- Inventário no aparelho: `kogtool pkg inventory --json` → 151 itens, ~3,4 GB; `openjdk-21` usado por apksigner/d8/kotlin; base e agentes marcados essenciais.
- Novas suítes JVM: `TerminalTest`, `InventoryTest` (sem catálogo na UI, sem rede, recusa de injeção em nomes).
- Google Play: diagnóstico em `docs/GOOGLE_PLAY.md` (não pronto; nada enviado à Console).
