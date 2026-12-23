// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Adaptadores: cada CLI de agente em modo headless emite JSON Lines.
//! Um adaptador sabe (1) montar a linha de comando e (2) traduzir cada linha em eventos.
use crate::event::AgentEvent;
use serde_json::Value;

mod claude;
mod codex;
mod antigravity;
mod gemini;
mod opencode;

pub use claude::Claude;
pub use codex::Codex;
pub use antigravity::Antigravity;
pub use gemini::Gemini;
pub use opencode::OpenCode;

#[derive(Debug, Clone, Default)]
pub struct TaskSpec {
    pub prompt: String,
    pub cwd: String,
    /// Id de sessão do próprio agente, para retomar.
    pub resume: Option<String>,
    /// Permitir edições sem perguntar (legado; use `permission`).
    pub auto_approve_edits: bool,
    /// "ask" (perguntar antes de agir) | "edits" (aceitar edições, perguntar comandos) | "auto" (autonomia total).
    pub permission: String,
    pub model: Option<String>,
    /// Nível de esforço de raciocínio (só os valores que o CLI declarou para o modelo).
    pub effort: Option<String>,
    /// Flags extras repassadas ao CLI do agente.
    pub extra_args: Vec<String>,
    /// Arquivos anexados à mensagem (já copiados para uma pasta do app no envio).
    pub attachments: Vec<crate::attach::Attachment>,
}

pub trait Adapter: Send + Sync {
    fn id(&self) -> &'static str;
    fn command(&self, task: &TaskSpec) -> (String, Vec<String>);
    fn parse_line(&self, v: &Value) -> Vec<AgentEvent>;
    /// Protocolo da sessão (padrão: só leitura de JSON Lines).
    fn protocol(&self, _task: &TaskSpec) -> Box<dyn crate::protocol::Protocol> {
        Box::new(crate::protocol::Stateless(by_id(self.id()).expect("adaptador")))
    }
    /// Variáveis de ambiente específicas da tarefa.
    fn env(&self, _task: &TaskSpec) -> Vec<(String, String)> { vec![] }
}

impl TaskSpec {
    /// Modo de permissão efetivo (compatível com o campo antigo).
    pub fn mode(&self) -> &str {
        match self.permission.as_str() {
            "ask" | "edits" | "auto" => self.permission.as_str(),
            _ => if self.auto_approve_edits { "edits" } else { "ask" },
        }
    }
}

pub fn by_id(id: &str) -> Option<Box<dyn Adapter>> {
    match id {
        "claude" => Some(Box::new(Claude)),
        "gemini" => Some(Box::new(Gemini)),
        "antigravity" => Some(Box::new(Antigravity)),
        "codex" => Some(Box::new(Codex)),
        "opencode" => Some(Box::new(OpenCode)),
        _ => None,
    }
}

/// Converte uma linha de stdout: JSON vai ao adaptador; o resto vira `Raw`.
pub fn translate(adapter: &dyn Adapter, line: &str) -> Vec<AgentEvent> {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return vec![];
    }
    match serde_json::from_str::<Value>(trimmed) {
        Ok(v) => {
            let evs = adapter.parse_line(&v);
            if evs.is_empty() {
                vec![AgentEvent::Raw { line: trimmed.to_string() }]
            } else {
                evs
            }
        }
        Err(_) => vec![AgentEvent::Raw { line: trimmed.to_string() }],
    }
}

pub fn s<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    v.get(k).and_then(Value::as_str)
}
pub fn u(v: &Value, k: &str) -> u64 {
    v.get(k).and_then(Value::as_u64).unwrap_or(0)
}
/// Resumo legível dos argumentos de uma ferramenta.
pub fn summarize_args(input: &Value) -> String {
    for key in ["command", "file_path", "path", "pattern", "url", "query", "description"] {
        if let Some(x) = s(input, key) {
            return crate::event::clip(x, 160);
        }
    }
    crate::event::clip(&input.to_string(), 160)
}
