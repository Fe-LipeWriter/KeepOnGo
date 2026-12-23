# KeepOnGo — Arquitetura (atualizada em 2026-12-23, v0.7.6r4)

> IDE Android nativa orientada a **agentes de IA de programação** (Claude Code, Codex, Antigravity e
> OpenCode). O centro da experiência é delegar tarefas, acompanhar a conversa e aprovar ações,
> inclusive com a tela bloqueada. Documento para mantenedores externos; receita de compilação em
> [BUILD.md](BUILD.md), decisões em [DECISIONS.md](DECISIONS.md) e resultados em [RESULTS.md](RESULTS.md).

## 1. Visão geral

```
┌──────────────── Android (Kotlin/Java, sem AndroidX) ───────────────────────────────┐
│ MainActivity (Views nativas)                                                       │
│   Tarefas/lista unificada · Conversa · Agentes · Configurações · LoginSheet (PTY)   │
│   i18n 10 idiomas/RTL · interface adaptativa (1/2/3 painéis) · anexos · cotas       │
│ SessionStore (replay JSONL, pastas/ordem) · Catalog · Quotas · RecoveryPolicy       │
│ AgentService (Foreground Service specialUse, WakeLock/WifiLock, START_STICKY)       │
│ Bootstrap/pacotes (.deb Termux) · Tools/painel de ferramentas · UpdateReceiver      │
└───────────────────────────────┬───────────────────────────┬────────────────────────┘
                                │ JNI (NativeCore)          │ Processos dos agentes
┌───────────────────────────────▼──────────── Rust (tokio) ┴────────────────────────┐
│ supervisor: sessões, log JSONL, replay, permissões ao vivo, proxy CONNECT/DNS     │
│ protocolos/adaptadores: Claude stream-json · ACP (Antigravity/OpenCode) · Codex    │
│ models: catálogo dinâmico + esforço embutido/configurável · quotas oficiais         │
│ pkg/toolbox + pkg.rs: índice Termux, resolução de deps, .deb relocado, SHA-256     │
│ attach.rs (anexos) · redact.rs (segredos em logs técnicos)                        │
└───────────────────────────────┬───────────────────────────────────────────────────┘
                                │ /system/bin/sh + LD_PRELOAD/libkogexec
┌───────────────────────────────▼──────────── runtime Android ──────────────────────┐
│ Prefixo próprio /data/data/dev.keepongo.app/usr (31 bytes, relocação Termux)       │
│ libkogexec.so (bionic) · libkogexec-musl.so (musl) · libkogload.so (ELF estático)│
│ libbash.so · libldmusl.so · libmuslstdcxx.so · libmuslgcc.so                       │
│ pacotes Termux e agentes oficiais instalados sob demanda na área privada           │
└───────────────────────────────────────────────────────────────────────────────────┘
```

## 2. Decisões estruturais

| Área | Implementação | Motivo |
|---|---|---|
| UI | Kotlin + Views nativas (`ListView` reciclado, `ComposerRow`/`RowGeometry`, Canvas `Icons.kt`) | Sem AndroidX/Gradle no aparelho; APK leve (~7,6 MB) e partida rápida |
| Núcleo | Rust (`core/`) com poucas threads tokio; JNI mínimo (`NativeCore.kt`/`jni_bridge.rs`) | Supervisor de longa duração sem GC; transporte de eventos por JSONL |
| Protocolos | Claude `stream-json` + `--permission-prompt-tool stdio`; ACP JSON-RPC para Antigravity/OpenCode; Codex `exec --json` | Eventos estruturados viram cartões e permissões interativas |
| Execução contínua | Foreground Service `specialUse` + WakeLock + WifiLock + START_STICKY; retomada por `killed` (até 3 elos, 6 h) | Continuar com a tela bloqueada e recuperar sessões; regras em `RecoveryPolicy` |
| Persistência | JSONL append-only por sessão + SharedPreferences (pastas/ordem, títulos, modelo/esforço, idioma) | Replay após morte do processo; organização independente dos arquivos do projeto |
| Runtime | Pacotes Termux relocados em prefixo de 31 bytes + hooks `kogexec`/`kogload` | Contorna W^X do Android 10+ sem root; roda binários bionic, musl e estáticos |
| Rede dos agentes | HTTPS + proxy CONNECT local no supervisor para DNS via bionic | musl não lê `/etc/resolv.conf` no Android; funciona com tela bloqueada |

## 3. Fluxos principais

- **Nova tarefa:** compositor (agente, pasta do projeto, modelo/esforço, permissões, anexos) →
  `AgentService.start` → `NativeCore.start` → supervisor Rust → processo do CLI → eventos → `SessionStore` → UI/replay.
- **Permissões:** pedido do CLI vira `PermissionRequest`; o supervisor aplica o modo atual
  (`ask`/`edits`/`auto`) com escopo em `cwd` no modo `edits`; a decisão pode vir da UI ou da notificação.
- **Modelos/esforço:** `Catalog`/`models.rs` leem o catálogo do próprio CLI (cache 6 h, atualização
  sob demanda); `EffortRules` impede reutilizar esforço incompatível e trata esforço embutido no id
  (ex.: Antigravity `...-high`), sem enviar parâmetro redundante no ACP.
- **Conclusão de turno:** em ACP, `stopReason=end_turn` só é sucesso com resposta final após a
  última ferramenta; ausência de resposta, recusa, cancelamento, limite ou saída sem confirmação de
  protocolo são falhas explícitas (`finished ok=false`). `ok=true` não valida o objetivo do usuário.
- **Anexos:** cópias em `~/attachments` (limpeza após 7 dias); entrega por `--add-dir`/bloco de
  imagem no Claude, `resource_link`/imagem no ACP, caminho no Codex.
- **Cotas:** `core/src/quotas.rs` + `QuotaModel.kt` leem apenas fontes oficiais (evento do Claude,
  `antigravity usage --json`, endpoint documentado do OpenCode Go, `codex app-server`).
- **Pastas de sessões:** `FolderStore` puro (SharedPreferences) mantém apenas organização; mover ou
  excluir pasta não toca sessão, log, processo nem projeto. A lista unificada suporta arraste,
  reordenação, busca e migração dos dados da 0.7.3.

## 4. Segurança e limites conhecidos

- Fronteira real é a sandbox por UID do Android; hooks/`seccomp+ptrace` são compatibilidade W^X, não
  sandbox de segurança completa. `kogexec` e `kogload` são código próprio pequeno e auditável.
- Credenciais dos agentes ficam na área privada do app (`allowBackup=false`), nunca no repositório
  nem em logs técnicos; `redact.rs`/`Redact.kt` removem tokens de erros/logs.
- Isolamento de chaves de API por agente no supervisor; caminhos de edição no modo `edits` limitados
  ao `cwd` do projeto.
- Índice Termux: HTTPS + SHA-256 do `.deb` contra o índice, mas assinatura do índice ainda não
  verificada no app (alternativas em [PACKAGE_TRUST.md](PACKAGE_TRUST.md)).
- Build em clone limpo, licenças e inventário: [BUILD.md](BUILD.md), [LICENSING.md](LICENSING.md),
  [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) e [REPOSITORY_AUDIT.md](REPOSITORY_AUDIT.md).
