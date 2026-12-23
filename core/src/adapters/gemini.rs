// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Gemini CLI: `gemini -p <prompt> --output-format stream-json`
use super::*;
use crate::event::{clip, AgentEvent as E};

pub struct Gemini;

impl Adapter for Gemini {
    fn id(&self) -> &'static str { "gemini" }

    fn command(&self, t: &TaskSpec) -> (String, Vec<String>) {
        // ACP: permissões interativas via session/request_permission. --skip-trust: a pasta foi escolhida
        // pelo usuário (sem isso o Gemini sai com código 55 em pastas não confiáveis).
        let mode = match t.mode() { "auto" => "yolo", "edits" => "auto_edit", _ => "default" };
        let mut a: Vec<String> = vec!["--acp".into(), "--approval-mode".into(), mode.into(), "--skip-trust".into()];
        if let Some(m) = &t.model { a.push("-m".into()); a.push(m.clone()); }
        a.extend(t.extra_args.iter().cloned());
        ("gemini".into(), a)
    }

    fn protocol(&self, t: &TaskSpec) -> Box<dyn crate::protocol::Protocol> { Box::new(crate::protocol::Acp::new(t)) }

    fn parse_line(&self, v: &Value) -> Vec<E> {
        match s(v, "type") {
            Some("init") => vec![E::SessionStarted {
                agent_session_id: s(v, "session_id").unwrap_or("").into(),
                model: s(v, "model").map(Into::into),
            }],
            Some("message") if s(v, "role") == Some("assistant") => vec![E::Message {
                text: s(v, "content").unwrap_or("").into(),
                delta: v.get("delta").and_then(Value::as_bool).unwrap_or(false),
            }],
            Some("message") => vec![], // eco do prompt do usuário
            Some("tool_use") => vec![E::ToolCall {
                id: s(v, "tool_id").map(Into::into),
                tool: s(v, "tool_name").unwrap_or("?").into(),
                summary: summarize_args(v.get("parameters").unwrap_or(&Value::Null)),
            }],
            Some("tool_result") => vec![E::ToolResult {
                id: s(v, "tool_id").map(Into::into),
                ok: s(v, "status") != Some("error"),
                output: clip(s(v, "output").unwrap_or(""), 2000),
            }],
            Some("error") => vec![E::Stderr { line: s(v, "message").unwrap_or("erro").into() }],
            Some("result") => {
                let st = v.get("stats").cloned().unwrap_or(Value::Null);
                vec![
                    E::Usage { input_tokens: u(&st, "input_tokens"), output_tokens: u(&st, "output_tokens"), cost_usd: None },
                    E::Finished { ok: s(v, "status") != Some("error"), summary: None },
                ]
            }
            _ => vec![],
        }
    }
}
