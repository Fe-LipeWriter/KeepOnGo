// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Claude Code: `claude -p <prompt> --output-format stream-json --verbose`
use super::*;
use crate::event::{clip, AgentEvent as E};

pub struct Claude;

impl Adapter for Claude {
    fn id(&self) -> &'static str { "claude" }

    fn command(&self, t: &TaskSpec) -> (String, Vec<String>) {
        // Prompt e respostas de permissão vão pelo stdin (stream-json); pedidos chegam como control_request
        // Sempre "default": a política (ask/edits/auto) é aplicada pelo supervisor e pode mudar durante a sessão
        let mode = "default";
        let mut a: Vec<String> = vec!["-p".into(), "--input-format".into(), "stream-json".into(), "--output-format".into(),
            "stream-json".into(), "--verbose".into(), "--permission-prompt-tool".into(), "stdio".into(),
            "--permission-mode".into(), mode.into()];
        if let Some(r) = &t.resume { a.push("--resume".into()); a.push(r.clone()); }
        if let Some(m) = &t.model { a.push("--model".into()); a.push(m.clone()); }
        if let Some(e) = &t.effort { a.push("--effort".into()); a.push(e.clone()); }
        // Anexos: a pasta do app onde foram copiados fica legível sem pedir permissão a cada arquivo
        for d in crate::attach::dirs(&t.attachments) { a.push("--add-dir".into()); a.push(d); }
        a.extend(t.extra_args.iter().cloned());
        ("claude".into(), a)
    }

    fn protocol(&self, t: &TaskSpec) -> Box<dyn crate::protocol::Protocol> { Box::new(crate::protocol::ClaudeStdio::new(t)) }

    fn parse_line(&self, v: &Value) -> Vec<E> {
        let mut out = vec![];
        match s(v, "type") {
            Some("system") if s(v, "subtype") == Some("init") => {
                if let Some(id) = s(v, "session_id") {
                    out.push(E::SessionStarted { agent_session_id: id.into(), model: s(v, "model").map(Into::into) });
                }
            }
            Some("assistant") | Some("user") => {
                let is_assistant = s(v, "type") == Some("assistant");
                let content = v.pointer("/message/content").and_then(Value::as_array);
                for c in content.into_iter().flatten() {
                    match s(c, "type") {
                        Some("text") if is_assistant => out.push(E::Message { text: s(c, "text").unwrap_or("").into(), delta: false }),
                        Some("thinking") if is_assistant => out.push(E::Thinking { text: s(c, "thinking").unwrap_or("").into() }),
                        Some("tool_use") => {
                            let input = c.get("input").cloned().unwrap_or(Value::Null);
                            let tool = s(c, "name").unwrap_or("?").to_string();
                            if matches!(tool.as_str(), "Edit" | "Write" | "MultiEdit") {
                                if let Some(p) = s(&input, "file_path") {
                                    out.push(E::FileChange { path: p.into(), change: tool.to_lowercase() });
                                }
                            }
                            out.push(E::ToolCall { id: s(c, "id").map(Into::into), summary: summarize_args(&input), tool });
                        }
                        Some("tool_result") => {
                            let output = match c.get("content") {
                                Some(Value::String(x)) => x.clone(),
                                Some(Value::Array(parts)) => parts.iter().filter_map(|p| s(p, "text")).collect::<Vec<_>>().join("\n"),
                                _ => String::new(),
                            };
                            let ok = !c.get("is_error").and_then(Value::as_bool).unwrap_or(false);
                            out.push(E::ToolResult { id: s(c, "tool_use_id").map(Into::into), ok, output: clip(&output, 2000) });
                        }
                        _ => {}
                    }
                }
            }
            Some("rate_limit_event") => {
                if let Some(data) = crate::quotas::parse_claude_rate_limit(v, crate::quotas::now_ms()) {
                    out.push(E::Quota { agent: "claude".into(), data });
                }
            }
            Some("result") => {
                if let Some(usage) = v.get("usage") {
                    out.push(E::Usage {
                        input_tokens: u(usage, "input_tokens"),
                        output_tokens: u(usage, "output_tokens"),
                        cost_usd: v.get("total_cost_usd").and_then(Value::as_f64),
                    });
                }
                let ok = !v.get("is_error").and_then(Value::as_bool).unwrap_or(false);
                // `result` repete a resposta final: vai INTEIRO (sem corte), para a UI reconhecer a repetição.
                // Cortá-lo em 500 caracteres (até a 0.7.1) criava uma cópia truncada da resposta na conversa
                // e na cópia ("Copiar última resposta"). Erros continuam com limite, só para resumo.
                out.push(E::Finished { ok, summary: s(v, "result").map(|r| if ok { r.to_string() } else { clip(r, 2000) }) });
            }
            _ => {}
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    /// Regressão JBR-002/003: resposta longa (com acentos e emoji) não pode ser cortada.
    #[test]
    fn long_result_is_not_clipped() {
        let text: String = (0..4000).map(|i| ["á", "b", "ç", "🙂", " "][i % 5]).collect();
        let ev = Claude.parse_line(&json!({ "type": "result", "is_error": false, "result": text }));
        match ev.last() {
            Some(E::Finished { ok: true, summary: Some(s) }) => assert_eq!(s, &text),
            other => panic!("inesperado: {other:?}"),
        }
        let msg = Claude.parse_line(&json!({ "type": "assistant", "message": { "content": [{ "type": "text", "text": text }] } }));
        assert_eq!(msg, vec![E::Message { text: text.clone(), delta: false }]);
        let user_echo = Claude.parse_line(&json!({ "type": "user", "message": { "content": [{ "type": "text", "text": "prompt" }] } }));
        assert!(user_echo.is_empty());
    }
}
