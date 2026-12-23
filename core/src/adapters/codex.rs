// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! OpenAI Codex CLI: `codex exec --json <prompt>` (retomar: `codex exec --json resume <id> <prompt>`)
use super::*;
use crate::event::{clip, AgentEvent as E};

pub struct Codex;

impl Adapter for Codex {
    fn id(&self) -> &'static str { "codex" }

    fn command(&self, t: &TaskSpec) -> (String, Vec<String>) {
        let mut a: Vec<String> = vec!["exec".into(), "--json".into(), "--skip-git-repo-check".into()];
        // Sem o sandbox Landlock do Codex: ele se reexecuta via /proc/self/exe, o que exige o kogload;
        // no Android o próprio sandbox de apps (UID isolado) já é a fronteira de segurança.
        a.push("--sandbox".into());
        a.push("danger-full-access".into());
        if let Some(m) = &t.model { a.push("-m".into()); a.push(m.clone()); }
        if let Some(e) = &t.effort { a.push("-c".into()); a.push(format!("model_reasoning_effort=\"{e}\"")); }
        for att in &t.attachments {
            if att.native_image() { a.push("-i".into()); a.push(att.path.clone()); }
        }
        if let Some(r) = &t.resume { a.push("resume".into()); a.push(r.clone()); }
        a.extend(t.extra_args.iter().cloned());
        a.push(crate::attach::prompt_with_refs(&t.prompt, &t.attachments));
        ("codex".into(), a)
    }

    fn parse_line(&self, v: &Value) -> Vec<E> {
        match s(v, "type") {
            Some("thread.started") => vec![E::SessionStarted { agent_session_id: s(v, "thread_id").unwrap_or("").into(), model: None }],
            Some("item.started") | Some("item.completed") => {
                let done = s(v, "type") == Some("item.completed");
                let Some(item) = v.get("item") else { return vec![] };
                match (s(item, "type"), done) {
                    (Some("agent_message"), true) => vec![E::Message { text: s(item, "text").unwrap_or("").into(), delta: false }],
                    (Some("reasoning"), true) => vec![E::Thinking { text: s(item, "text").unwrap_or("").into() }],
                    (Some("command_execution"), false) => vec![E::ToolCall {
                        id: s(item, "id").map(Into::into), tool: "shell".into(),
                        summary: clip(s(item, "command").unwrap_or(""), 160),
                    }],
                    (Some("command_execution"), true) => vec![E::ToolResult {
                        id: s(item, "id").map(Into::into),
                        ok: item.get("exit_code").and_then(Value::as_i64) == Some(0),
                        output: clip(s(item, "aggregated_output").unwrap_or(""), 2000),
                    }],
                    (Some("file_change"), true) => item.get("changes").and_then(Value::as_array).into_iter().flatten()
                        .map(|c| E::FileChange { path: s(c, "path").unwrap_or("?").into(), change: s(c, "kind").unwrap_or("update").into() })
                        .collect(),
                    _ => vec![],
                }
            }
            Some("turn.completed") => {
                let us = v.get("usage").cloned().unwrap_or(Value::Null);
                vec![
                    E::Usage { input_tokens: u(&us, "input_tokens"), output_tokens: u(&us, "output_tokens"), cost_usd: None },
                    E::Finished { ok: true, summary: None },
                ]
            }
            Some("turn.failed") | Some("error") => vec![E::Finished {
                ok: false,
                summary: v.pointer("/error/message").or_else(|| v.get("message")).and_then(Value::as_str).map(Into::into),
            }],
            _ => vec![],
        }
    }
}
