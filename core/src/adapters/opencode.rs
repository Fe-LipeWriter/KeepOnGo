//! OpenCode: `opencode run --format json <prompt>`.
//! O formato é menos estável que os demais; a análise é defensiva. A médio prazo,
//! preferir `opencode serve` (HTTP+SSE) ou ACP (`opencode acp`).
use super::*;
use crate::event::{clip, AgentEvent as E};

pub struct OpenCode;

impl Adapter for OpenCode {
    fn id(&self) -> &'static str { "opencode" }

    fn command(&self, t: &TaskSpec) -> (String, Vec<String>) {
        let mut a: Vec<String> = vec!["acp".into()];
        a.extend(t.extra_args.iter().cloned());
        ("opencode".into(), a)
    }

    fn protocol(&self, t: &TaskSpec) -> Box<dyn crate::protocol::Protocol> { Box::new(crate::protocol::Acp::new(t)) }

    /// Política de permissões do OpenCode conforme o modo ("ask" gera session/request_permission).
    fn env(&self, t: &TaskSpec) -> Vec<(String, String)> {
        let perm = match t.mode() {
            "auto" => serde_json::json!({ "edit": "allow", "bash": "allow", "webfetch": "allow" }),
            "edits" => serde_json::json!({ "edit": "allow", "bash": "ask", "webfetch": "ask" }),
            _ => serde_json::json!({ "edit": "ask", "bash": "ask", "webfetch": "ask" }),
        };
        let mut cfg = serde_json::json!({ "permission": perm });
        if let Some(m) = &t.model { cfg["model"] = serde_json::Value::String(m.clone()); }
        vec![("OPENCODE_CONFIG_CONTENT".into(), cfg.to_string())]
    }

    fn parse_line(&self, v: &Value) -> Vec<E> {
        let part = v.get("part").unwrap_or(v);
        let mut out = vec![];
        if let Some(id) = s(v, "sessionID") {
            // Emitido uma vez: o supervisor ignora SessionStarted repetidos.
            out.push(E::SessionStarted { agent_session_id: id.into(), model: None });
        }
        match s(v, "type") {
            Some("text") => out.push(E::Message { text: s(part, "text").unwrap_or("").into(), delta: false }),
            Some("reasoning") => out.push(E::Thinking { text: s(part, "text").unwrap_or("").into() }),
            Some("tool_use") => {
                let state = part.get("state").cloned().unwrap_or(Value::Null);
                let tool = s(part, "tool").unwrap_or("?").to_string();
                out.push(E::ToolCall { id: s(part, "callID").map(Into::into), summary: summarize_args(state.get("input").unwrap_or(&Value::Null)), tool });
                if let Some(st) = s(&state, "status") {
                    if st == "completed" || st == "error" {
                        out.push(E::ToolResult { id: s(part, "callID").map(Into::into), ok: st == "completed",
                            output: clip(s(&state, "output").unwrap_or(""), 2000) });
                    }
                }
            }
            Some("step_finish") => {
                let t = part.get("tokens").cloned().unwrap_or(Value::Null);
                out.push(E::Usage { input_tokens: u(&t, "input"), output_tokens: u(&t, "output"), cost_usd: part.get("cost").and_then(Value::as_f64) });
            }
            Some("error") => out.push(E::Finished { ok: false, summary: Some(clip(&v.to_string(), 300)) }),
            _ => {}
        }
        out
    }
}
