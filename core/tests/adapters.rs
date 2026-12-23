// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
use keepongo_core::adapters::{by_id, translate};
use keepongo_core::event::AgentEvent as E;

fn run(agent: &str, line: &str) -> Vec<E> { translate(by_id(agent).unwrap().as_ref(), line) }

#[test]
fn claude_init_tool_and_result() {
    let ev = run("claude", r#"{"type":"system","subtype":"init","session_id":"abc","model":"claude-opus-5-5"}"#);
    assert_eq!(ev, vec![E::SessionStarted { agent_session_id: "abc".into(), model: Some("claude-opus-5-5".into()) }]);
    let ev = run("claude", r#"{"type":"assistant","message":{"content":[{"type":"tool_use","id":"t1","name":"Edit","input":{"file_path":"src/a.rs"}}]}}"#);
    assert!(matches!(&ev[0], E::FileChange { path, .. } if path == "src/a.rs"));
    assert!(matches!(&ev[1], E::ToolCall { tool, .. } if tool == "Edit"));
    let ev = run("claude", r#"{"type":"result","is_error":false,"result":"ok","total_cost_usd":0.01,"usage":{"input_tokens":5,"output_tokens":7}}"#);
    assert!(matches!(ev.last(), Some(E::Finished { ok: true, .. })));
}

#[test]
fn codex_command_lifecycle() {
    let ev = run("codex", r#"{"type":"item.completed","item":{"id":"i1","type":"command_execution","command":"ls","aggregated_output":"a","exit_code":0}}"#);
    assert!(matches!(&ev[0], E::ToolResult { ok: true, .. }));
}

#[test]
fn gemini_message_delta() {
    let ev = run("gemini", r#"{"type":"message","role":"assistant","content":"oi","delta":true}"#);
    assert_eq!(ev, vec![E::Message { text: "oi".into(), delta: true }]);
}

#[test]
fn non_json_is_raw() {
    assert!(matches!(&run("opencode", "hello")[0], E::Raw { .. }));
}

#[test]
fn claude_rate_limit_emits_quota() {
    let ev = run("claude", r#"{"type":"rate_limit_event","rate_limit_info":{"unifiedWindows":{"five_hour":{"utilization":0.25,"resetsAt":1797850800,"status":"allowed"}}}}"#);
    assert!(matches!(&ev[0], E::Quota { agent, data } if agent == "claude" && data["groups"][0]["windows"][0]["usedPercent"] == 25.0));
}

#[test]
fn codex_command_includes_image_attachment() {
    let mut spec = keepongo_core::adapters::TaskSpec { prompt: "analise".into(), cwd: "/tmp".into(), ..Default::default() };
    spec.attachments.push(keepongo_core::attach::Attachment { path: "/tmp/a.png".into(), name: "a.png".into(), mime: "image/png".into(), size: 1234 });
    let (prog, args) = by_id("codex").unwrap().command(&spec);
    assert_eq!(prog, "codex");
    assert!(args.windows(2).any(|w| w == ["-i", "/tmp/a.png"]));
}
