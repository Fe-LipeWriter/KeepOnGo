use keepongo_core::adapters::TaskSpec;
use keepongo_core::event::AgentEvent as E;
use keepongo_core::protocol::{Acp, Protocol};
use serde_json::{json, Value};

fn line(v: Value) -> String { v.to_string() }

fn start_session(model: &str, effort: Option<&str>, config: Value) -> (Acp, keepongo_core::protocol::Out) {
    let task = TaskSpec {
        prompt: "Oi".into(), cwd: "/tmp".into(), model: Some(model.into()),
        effort: effort.map(String::from), permission: "ask".into(), ..Default::default()
    };
    let mut p = Acp::new(&task);
    assert!(p.start().is_some());
    let _ = p.on_line(&line(json!({"jsonrpc":"2.0","id":1,"result":{"agentCapabilities":{"loadSession":false}}})));
    let out = p.on_line(&line(json!({"jsonrpc":"2.0","id":2,"result":config})));
    (p, out)
}

#[test]
fn embedded_effort_model_does_not_send_redundant_param() {
    let config = json!({
        "sessionId":"s1",
        "models":{"currentModelId":"gemini-4-neon-low","availableModels":[]},
        "configOptions":[
            {"id":"model","currentValue":"gemini-4-neon-low","options":[{"value":"gemini-4-neon-low","name":"Neon Low"}]},
            {"id":"effort","currentValue":"low","options":[{"value":"low"},{"value":"high"}]}
        ]
    });
    let (mut p, out) = start_session("gemini-4-neon-low", Some("high"), config);
    assert!(out.replies.iter().any(|r| r.contains("set_config_option") && r.contains("\"model\"")));
    let out2 = p.on_line(&line(json!({"jsonrpc":"2.0","id":3,"result":{"configOptions":[
        {"id":"model","currentValue":"gemini-4-neon-low","options":[{"value":"gemini-4-neon-low"}]},
        {"id":"effort","currentValue":"low","options":[{"value":"low"},{"value":"high"}]}
    ]}})));
    assert!(!out2.replies.iter().any(|r| r.contains("\"configId\":\"effort\"")));
    assert!(out2.replies.iter().any(|r| r.contains("session/prompt")));
    assert!(out2.events.iter().any(|e| matches!(e, E::Config { effort: Some(x), confirmed: true, .. } if x == "low")));
    assert!(!out2.events.iter().any(|e| matches!(e, E::Finished { ok: false, .. })));
}

#[test]
fn configurable_effort_model_applies_selected_level() {
    let config = json!({
        "sessionId":"s2",
        "models":{"currentModelId":"gemini-pro-orchestrator","availableModels":[]},
        "configOptions":[
            {"id":"model","currentValue":"gemini-pro-orchestrator","options":[{"value":"gemini-pro-orchestrator","name":"Orchestrator"}]},
            {"id":"effort","currentValue":"default","options":[{"value":"default"},{"value":"low"},{"value":"high"}]}
        ]
    });
    let (mut p, out) = start_session("gemini-pro-orchestrator", Some("high"), config);
    assert!(out.replies.iter().any(|r| r.contains("set_config_option") && r.contains("\"model\"")));
    let out2 = p.on_line(&line(json!({"jsonrpc":"2.0","id":3,"result":{"configOptions":[
        {"id":"model","currentValue":"gemini-pro-orchestrator","options":[{"value":"gemini-pro-orchestrator"}]},
        {"id":"effort","currentValue":"default","options":[{"value":"default"},{"value":"low"},{"value":"high"}]}
    ]}})));
    assert!(out2.replies.iter().any(|r| r.contains("set_config_option") && r.contains("\"effort\"") && r.contains("\"high\"")));
    let out3 = p.on_line(&line(json!({"jsonrpc":"2.0","id":4,"result":{"configOptions":[
        {"id":"model","currentValue":"gemini-pro-orchestrator","options":[{"value":"gemini-pro-orchestrator"}]},
        {"id":"effort","currentValue":"high","options":[{"value":"default"},{"value":"low"},{"value":"high"}]}
    ]}})));
    assert!(out3.replies.iter().any(|r| r.contains("session/prompt")));
    assert!(out3.events.iter().any(|e| matches!(e, E::Config { effort: Some(x), confirmed: true, .. } if x == "high")));
}

#[test]
fn acp_refuses_silent_new_session_when_load_session_unsupported() {
    let mut p = Acp::new(&TaskSpec { prompt: "continua".into(), cwd: "/tmp".into(), resume: Some("sid-123".into()), ..Default::default() });
    let _ = p.start();
    let out = p.on_line(&line(json!({"jsonrpc":"2.0","id":1,"result":{"agentCapabilities":{"loadSession":false}}})));
    assert!(out.close_stdin);
    assert!(out.replies.is_empty());
    assert!(out.events.iter().any(|e| matches!(e, E::Finished { ok: false, summary: Some(s) } if s.contains("loadSession=false"))));
}
