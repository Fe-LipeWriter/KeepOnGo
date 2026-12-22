# KeepOnGo — Arquitetura

> IDE nativa Android orientada a agentes de IA. O centro da experiência não é um editor de texto,
> e sim **tarefas delegadas a agentes**, acompanhadas como uma linha do tempo de eventos
> (pensamento, comandos, diffs, pedidos de permissão).

## 1. Visão geral

```
┌──────────────────────────── App Android (Kotlin, Jetpack Compose) ───────────────────────────┐
│  UI "Mission Control"                                                                         │
│   • Inbox de tarefas  • Timeline por sessão  • Cartões de diff  • Aprovações (1 toque)        │
│   • Notificação persistente com ações (Aprovar / Negar / Parar)                               │
│                    ▲ eventos (Flow)                         │ comandos                        │
│                    │                                        ▼                                 │
│  AgentService  (Foreground Service, specialUse, WakeLock parcial, START_STICKY)              │
│                    ▲ JNI (callback de eventos)              │ JNI                              │
├────────────────────┼────────────────────────────────────────┼─────────────────────────────────┤
│  libkeepongo_core.so  (Rust)                                                                  │
│   • Supervisor de sessões (tokio)       • Event log append-only (JSONL, replay após morte)   │
│   • Adaptadores: Claude Code (stream-json) · Gemini CLI (stream-json) · Codex (exec --json)  │
│                  · OpenCode (run --format json) · ACP genérico (JSON-RPC stdio)               │
│   • Spawner de processos (env/PATH do runtime, kill em grupo)                                │
├──────────────────────────────────────────────────────────────────────────────────────────────┤
│  Runtime Linux (prefixo próprio: node, git, bash, ripgrep…) — binários em nativeLibraryDir   │
│  CLIs dos agentes instalados via npm/binários oficiais dentro desse prefixo                  │
└──────────────────────────────────────────────────────────────────────────────────────────────┘
```

## 2. Por que essas escolhas

| Área | Escolha | Motivo |
|---|---|---|
| Núcleo | **Rust** (`core/`) | Supervisor 24/7 precisa de baixo consumo de memória/CPU, sem GC, IO assíncrono barato (tokio). Mesmo código roda em desktop para testes. |
| UI | **Kotlin + Compose** | APIs de Foreground Service, notificações e permissões são Java/Kotlin; fazer isso em Rust puro (NativeActivity) traria só atrito. |
| Ponte | JNI mínimo (`jni` crate): 4 funções | Superfície pequena = menos bugs. Eventos trafegam como JSON — custo irrelevante perto da latência de LLM. |
| Integração com agentes | **Modo headless / JSON de cada CLI**, não emulação de terminal | Assim cada evento vira um cartão nativo. Terminal (PTY) fica como fallback opcional. |
| Protocolo futuro | **ACP (Agent Client Protocol)** | Gemini CLI e OpenCode falam ACP nativamente; Claude Code e Codex têm adaptadores. Um único adaptador ACP cobre todos a médio prazo. |
| Persistência | JSONL por sessão | Se o Android matar o processo, a UI reconstrói a timeline com replay; o agente é retomado (`claude --resume`, `codex exec resume`). |

## 3. Execução em segundo plano (prioridade máxima)

Camadas de defesa, da mais para a menos importante:

1. **Foreground Service** com `foregroundServiceType="specialUse"` (Android 14+). `dataSync` foi
   descartado: no Android 15 ele tem limite de 6 h por dia. `specialUse` não tem limite de tempo, mas exige justificativa na revisão da Play Store
   (uma "execução de agente iniciada pelo usuário" é um caso defensável). Para distribuir fora da Play, não há restrição.
2. **WakeLock parcial** mantido *somente* enquanto houver sessão em execução: a CPU segue ativa com a tela bloqueada.
   É liberado logo que a última sessão termina, e o serviço chama `stopSelf()`.
3. **Isenção de otimização de bateria** (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), solicitada no onboarding,
   além de um guia por fabricante (Xiaomi, Samsung, Huawei têm *killers* próprios).
4. **Phantom process killer** (Android 12+): processos filhos do app contam no limite global de 32 e podem ser mortos.
   Mitigações:
   - O supervisor Rust roda *dentro* do processo do app (não é filho), então ele próprio nunca é "phantom".
   - Mantemos poucos processos filhos (um por sessão de agente).
   - No Android 14+, o onboarding orienta o usuário a ativar *Opções do desenvolvedor → Desativar restrições de processos filhos*.
     Nos Android 12/13, o comando é `adb shell device_config put activity_manager max_phantom_processes 2147483647`.
   - **Recuperação**: se um filho morrer por sinal 9, o supervisor marca o estado como `Killed` e oferece "Retomar",
     usando o session-id do agente (está no event log).
5. `START_STICKY` e restauração de sessões a partir do event log quando o serviço é recriado.

## 4. Runtime Linux — o ponto tecnicamente mais difícil

Os quatro agentes são programas de linha de comando: Claude Code, Gemini CLI e OpenCode dependem de Node ou de binários para Linux, e o Codex é um binário Rust.
Com `targetSdk >= 29`, o Android **proíbe executar binários gravados no diretório de dados do app** (W^X).
Alternativas avaliadas:

| Opção | Prós | Contras | Decisão |
|---|---|---|---|
| A. Usar o Termux instalado (via `RUN_COMMAND` intent) | Zero trabalho de runtime | Depende de outro app; o Termux também sofre com o phantom killer; a comunicação via intent é pobre | Suportado como **modo "externo"** |
| B. `targetSdk 28` (como o Termux faz) | Exec livre em `$PREFIX` | Sem publicação na Play Store | Para o build "sideload" |
| C. Empacotar os binários como `lib*.so` em `jniLibs` (exec a partir de `nativeLibraryDir`) | Compatível com a Play, sem W^X | Só é possível atualizar os binários atualizando o APK | **Padrão** para node/git/bash |
| D. proot + rootfs (Alpine/Debian) | Qualquer pacote | Overhead de ptrace (~10-30%), APK grande | Opcional, para power users |

Com o node vindo de C, os pacotes npm dos agentes (JavaScript puro) podem ficar no diretório de dados, porque *interpretar* JS não é exec.
O Codex (binário nativo) precisa ser embutido como `libcodex.so` ou rodar via B ou D.

## 4.1 Runtime adotado (fase 2, validado no aparelho)

```
JVM (app) ──sh do sistema + LD_PRELOAD──▶ hook kogexec (bionic)
                                             │ execve(prog) é reescrito conforme o ELF:
                                             ├─ bionic (Termux: bash, node, git…) → /system/bin/linker64 prog
                                             ├─ musl dinâmico (Claude Code, OpenCode) → libldmusl.so --preload kogexec-musl
                                             ├─ estático (Codex) → libkogload.so (carregador em espaço de usuário)
                                             └─ /system, /data/app → exec direto
Supervisor Rust ── proxy CONNECT 127.0.0.1 (DNS via bionic) ◀── HTTPS_PROXY dos agentes musl
```
Detalhes e testes: [RESULTS.md](RESULTS.md). Decisões: ADRs 9–16.

## 5. Experiência (não é uma IDE de desktop encolhida)

- **Inbox de tarefas**: cada cartão mostra o agente, o repositório, o estado (rodando, aguardando você, concluída ou falha), o custo e o tempo.
- **Pastas de sessões (0.7.3)**: `FolderStore` puro no app organiza conversas em pastas internas via `SharedPreferences` (pasta e atribuição por chave de conversa). Mover ou excluir pasta não altera sessão, log, processo, contexto nem arquivos do projeto; se a chave da conversa mudar (id local → id da sessão do agente), a atribuição é migrada. A lista fixa de pastas é alvo de `startDragAndDrop`; o cartão separa arraste (movimento após breve pressão) de submenu (pressionar e segurar).
- **Catálogo e esforço**: `Catalog` guarda `effortMode` (`configurable`, `embedded`, `none`) e `embeddedEffort`. O núcleo Rust (`models.rs`) classifica modelos Antigravity cujo id já contém o nível; o protocolo ACP não envia parâmetro de esforço nesses casos. `EffortRules` concentra a decisão pura de manter, pedir novo nível ou confirmar remoção ao trocar de modelo.
- **Timeline**: as mensagens do agente aparecem como texto; as ferramentas, como cartões compactos ("Editou 3 arquivos", "Rodou `npm test` ✓").
- **Aprovações na notificação**: "Claude quer rodar `rm -rf build`" com os botões [Permitir] e [Negar]. Não é preciso abrir o app.
- **Diff em cartões**, com navegação por swipe entre arquivos. O editor completo é secundário (visualizador com destaque de sintaxe).
- **Ditado por voz** como entrada de primeira classe para os prompts.
- **Comparar agentes**: a mesma tarefa é disparada em 2 agentes, cada um em um *git worktree* separado, e o usuário escolhe o melhor diff (funcionalidade proposta).
- **Checkpoints**: um commit automático em ref oculta (`refs/keepongo/*`) antes de cada tarefa, o que permite desfazer com um toque.

## Interface adaptativa e lista unificada (0.7.4)
- `core/Adaptive.kt` (puro): `Adaptive.select(larguraDp, alturaDp)` → `COMPACT | MEDIUM | EXPANDED`; `VendorTips`; `ActivityLog` (linha do tempo, arquivos, permissões e branch a partir dos cartões); `UiState`.
- `core/Model.kt` (puro): `Session`, `Card` (agora com `ts`), `Status`. `core/Folders.kt` (puro): pastas, atribuições e ordem.
- `ui/MainActivity`: escolhe a composição em `applyLayout()` (início e `onConfigurationChanged`) e remonta as mesmas Views: `TasksScreen` (lista, busca, compositor), `SessionScreen`, `AgentsScreen` e `ActivityPanel`.
- `ui/OrgList`: `ListView` com dois tipos de linha (pasta e conversa) e arraste próprio.
