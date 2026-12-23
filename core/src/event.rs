// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Modelo de eventos unificado: todo agente é traduzido para estes eventos,
//! que a UI renderiza como cartões. Serializado como JSON (uma linha por evento).
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum AgentEvent {
    /// Primeiro evento de todo log: torna o JSONL autossuficiente para replay/retomada.
    Created { agent: String, prompt: String, cwd: String, resume_of: Option<String>,
        #[serde(default)] model: Option<String>, #[serde(default)] effort: Option<String>,
        #[serde(default)] mode: Option<String>,
        /// Nomes dos arquivos anexados (o conteúdo não vai para o log).
        #[serde(default, skip_serializing_if = "Vec::is_empty")] attachments: Vec<String> },
    /// Modo de permissões em vigor (inicial ou alterado durante a sessão): ask | edits | auto.
    Mode { mode: String },
    /// Configuração efetiva da sessão. `confirmed`: o próprio agente ecoou o valor (não só o que pedimos).
    Config { model: Option<String>, effort: Option<String>, confirmed: bool },
    /// O agente informou seu id de sessão (usado para retomar após morte do processo).
    SessionStarted { agent_session_id: String, model: Option<String> },
    /// Texto do agente (pode ser parcial/delta).
    Message { text: String, delta: bool },
    Thinking { text: String },
    ToolCall { id: Option<String>, tool: String, summary: String },
    ToolResult { id: Option<String>, ok: bool, output: String },
    FileChange { path: String, change: String },
    PermissionRequest { id: String, tool: String, summary: String },
    /// Resposta (allow | always | deny; "auto" = aprovado pelo modo de permissões): a UI esconde os botões, inclusive no replay.
    PermissionResolved { id: String, decision: String },
    Usage { input_tokens: u64, output_tokens: u64, cost_usd: Option<f64> },
    /// Cota oficial normalizada (KOG-012), ex.: `rate_limit_event` do Claude Code.
    Quota { agent: String, data: serde_json::Value },
    /// Linha que o adaptador não reconheceu (exibida em modo "bruto").
    Raw { line: String },
    Stderr { line: String },
    Finished { ok: bool, summary: Option<String> },
    /// Processo morreu sem `Finished` (ex.: phantom process killer).
    Killed { signal: Option<i32>, exit_code: Option<i32> },
}

/// Envelope persistido no log e enviado à UI.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Envelope {
    pub session: String,
    pub seq: u64,
    pub ts_ms: u64,
    #[serde(flatten)]
    pub event: AgentEvent,
}

/// Corta texto longo para resumos de cartão (respeitando UTF-8).
pub fn clip(s: &str, max: usize) -> String {
    if s.chars().count() <= max {
        return s.to_string();
    }
    let mut out: String = s.chars().take(max).collect();
    out.push('…');
    out
}
