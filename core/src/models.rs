// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Catálogo dinâmico de modelos e níveis de esforço, lido do PRÓPRIO CLI de cada agente.
//!
//! | Agente   | Fonte                                                   | Esforço                      |
//! |----------|---------------------------------------------------------|------------------------------|
//! | Claude   | control_request `initialize` (stream-json) → `models`    | `supportedEffortLevels`      |
//! | Codex    | `codex app-server` → `model/list` (paginado)             | `supportedReasoningEfforts`  |
//! | Gemini   | ACP `session/new` → `models.availableModels`             | não exposto pelo CLI         |
//! | OpenCode | ACP `session/new` → `configOptions[model]` + `models --verbose` (variants) | `variants` |
//!
//! Saída normalizada (JSON): `{"agent","effortSupported","models":[{"id","name","description",
//! "efforts":[..],"defaultEffort","isDefault"}]}` — `id` é o identificador exato aceito pelo CLI.
use anyhow::{anyhow, Result};
use serde_json::{json, Value};
use std::collections::HashMap;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin, Command};

pub struct Env<'a> {
    pub path: &'a str,
    pub home: &'a str,
    pub extra: &'a [(String, String)],
    pub cwd: &'a str,
}

fn spawn(env: &Env, prog: &str, args: &[&str], extra: &[(String, String)]) -> Result<Child> {
    Ok(Command::new(if cfg!(target_os = "android") { "/system/bin/sh" } else { "/bin/sh" })
        .arg("-c").arg(r#"exec "$0" "$@""#).arg(prog).args(args).current_dir(env.cwd)
        .env("PATH", env.path).env("HOME", env.home).envs(env.extra.iter().cloned()).envs(extra.iter().cloned())
        .stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::null())
        .process_group(0).kill_on_drop(true).spawn()?)
}

fn kill(child: &Child) {
    if let Some(pid) = child.id() { unsafe { libc::kill(-(pid as i32), libc::SIGKILL); } }
}

async fn send(w: &mut ChildStdin, v: &Value) -> Result<()> {
    w.write_all(format!("{v}\n").as_bytes()).await?;
    w.flush().await?;
    Ok(())
}

fn strs(v: Option<&Value>) -> Vec<String> {
    v.and_then(Value::as_array).map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect()).unwrap_or_default()
}

/// Níveis reconhecidos quando o modelo já traz o esforço no próprio identificador
/// (ex.: `gemini-4-neon-high`, `claude-opus-5-5-low`). Nesse caso, enviar um parâmetro
/// separado de esforço é redundante e pode ser recusado pelo agente.
pub fn embedded_effort(id: &str) -> Option<String> {
    let trimmed = id.trim();
    let sep = trimmed.rfind(|c: char| matches!(c, '-' | '_' | '/' | ':' | '@' | ' '))?;
    if sep + 1 >= trimmed.len() { return None; }
    let tail = trimmed[sep + 1..].to_ascii_lowercase();
    match tail.as_str() {
        "none" | "minimal" | "low" | "medium" | "high" | "xhigh" | "max" | "ultra" => Some(tail),
        _ => None,
    }
}

/// Claude Code: o `initialize` do protocolo de controle devolve os modelos com o ID resolvido e os esforços.
async fn claude(env: &Env<'_>) -> Result<Value> {
    let mut child = spawn(env, "claude", &["-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose"], &[])?;
    let mut w = child.stdin.take().unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    send(&mut w, &json!({"type":"control_request","request_id":"kog-models","request":{"subtype":"initialize"}})).await?;
    while let Ok(Some(l)) = lines.next_line().await {
        let Ok(v) = serde_json::from_str::<Value>(&l) else { continue };
        if v["type"] != "control_response" { continue }
        kill(&child);
        let models = v.pointer("/response/response/models").and_then(Value::as_array).cloned().unwrap_or_default();
        let default_exact = models.iter().find(|m| m["value"] == "default").and_then(|m| m["resolvedModel"].as_str()).map(String::from);
        let mut out = vec![];
        let mut seen = std::collections::HashSet::new();
        for m in &models {
            if m["value"] == "default" { continue }
            let exact = m["resolvedModel"].as_str().or(m["value"].as_str()).unwrap_or("").to_string();
            if exact.is_empty() || !seen.insert(exact.clone()) { continue }
            let efforts = if m["supportsEffort"].as_bool().unwrap_or(false) { strs(m.get("supportedEffortLevels")) } else { vec![] };
            let effort_mode = if efforts.is_empty() { "none" } else { "configurable" };
            out.push(json!({ "id": exact, "name": m["displayName"], "description": m["description"],
                "efforts": efforts, "defaultEffort": Value::Null, "effortMode": effort_mode, "embeddedEffort": Value::Null,
                "isDefault": Some(&exact) == default_exact.as_ref(),
                "legacy": m["overflow"].as_bool().unwrap_or(false) }));
        }
        return Ok(json!({ "agent": "claude", "effortSupported": true, "models": out }));
    }
    kill(&child);
    Err(anyhow!("o Claude Code encerrou sem listar modelos"))
}

/// Codex: `codex app-server` (JSON-RPC por linha) → `model/list`, com paginação.
async fn codex(env: &Env<'_>) -> Result<Value> {
    let mut child = spawn(env, "codex", &["app-server"], &[])?;
    let mut w = child.stdin.take().unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    send(&mut w, &json!({"id":1,"method":"initialize","params":{"clientInfo":{"name":"keepongo","title":"KeepOnGo","version":"0.5"}}})).await?;
    let mut out = vec![];
    let mut next_id = 2;
    while let Ok(Some(l)) = lines.next_line().await {
        let Ok(v) = serde_json::from_str::<Value>(&l) else { continue };
        match v["id"].as_u64() {
            Some(1) => {
                send(&mut w, &json!({"method":"initialized"})).await?;
                send(&mut w, &json!({"id":next_id,"method":"model/list","params":{}})).await?;
            }
            Some(id) if id == next_id => {
                if let Some(e) = v.get("error") { kill(&child); return Err(anyhow!("model/list: {e}")); }
                for m in v.pointer("/result/data").and_then(Value::as_array).into_iter().flatten() {
                    if m["hidden"].as_bool().unwrap_or(false) { continue }
                    let efforts: Vec<String> = m["supportedReasoningEfforts"].as_array().into_iter().flatten()
                        .filter_map(|e| e["reasoningEffort"].as_str().map(String::from)).collect();
                    let effort_mode = if efforts.is_empty() { "none" } else { "configurable" };
                    out.push(json!({ "id": m["model"].as_str().or(m["id"].as_str()), "name": m["displayName"],
                        "description": m["description"], "efforts": efforts, "defaultEffort": m["defaultReasoningEffort"],
                        "effortMode": effort_mode, "embeddedEffort": Value::Null,
                        "isDefault": m["isDefault"].as_bool().unwrap_or(false), "legacy": !m["upgrade"].is_null() }));
                }
                match v.pointer("/result/nextCursor").and_then(Value::as_str) {
                    Some(c) if !c.is_empty() => {
                        next_id += 1;
                        send(&mut w, &json!({"id":next_id,"method":"model/list","params":{"cursor":c}})).await?;
                    }
                    _ => { kill(&child); return Ok(json!({ "agent": "codex", "effortSupported": true, "models": out })); }
                }
            }
            _ => {}
        }
    }
    kill(&child);
    Err(anyhow!("o Codex encerrou sem listar modelos"))
}

/// ACP `initialize` + `session/new`; devolve o resultado do session/new.
async fn acp_session(env: &Env<'_>, prog: &str, args: &[&str]) -> Result<Value> {
    let mut child = spawn(env, prog, args, &[])?;
    let mut w = child.stdin.take().unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    send(&mut w, &json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":1,
        "clientCapabilities":{"fs":{"readTextFile":false,"writeTextFile":false},"terminal":false}}})).await?;
    while let Ok(Some(l)) = lines.next_line().await {
        let Ok(v) = serde_json::from_str::<Value>(&l) else { continue };
        match v["id"].as_u64() {
            Some(1) => send(&mut w, &json!({"jsonrpc":"2.0","id":2,"method":"session/new","params":{"cwd":env.cwd,"mcpServers":[]}})).await?,
            Some(2) => {
                kill(&child);
                if let Some(e) = v.get("error") { return Err(anyhow!("{}", crate::protocol::friendly_error(&e["message"].to_string()))); }
                return Ok(v["result"].clone());
            }
            _ => {}
        }
    }
    kill(&child);
    Err(anyhow!("{prog} encerrou sem criar sessão"))
}

async fn gemini(env: &Env<'_>) -> Result<Value> {
    let r = acp_session(env, "gemini", &["--acp", "--skip-trust"]).await?;
    let cur = r.pointer("/models/currentModelId").and_then(Value::as_str).unwrap_or("");
    let out: Vec<Value> = r.pointer("/models/availableModels").and_then(Value::as_array).into_iter().flatten().map(|m| json!({
        "id": m["modelId"], "name": m["name"], "description": m["description"],
        "efforts": [], "defaultEffort": Value::Null, "effortMode": "none", "embeddedEffort": Value::Null,
        "isDefault": m["modelId"] == cur, "legacy": false })).collect();
    // O Gemini CLI não oferece nível de raciocínio configurável (fixa thinkingLevel internamente).
    Ok(json!({ "agent": "gemini", "effortSupported": false, "models": out }))
}

/// Ids de opção ACP que representam nível de raciocínio (cada agente nomeia do seu jeito).
pub const ACP_EFFORT_IDS: &[&str] = &["effort", "reasoning_effort", "reasoningEffort", "thinking_level", "thought_level", "thinking"];

/// Antigravity: modelos do ACP (models.availableModels ou configOptions[model]); esforço só se o agente
/// expuser uma opção de raciocínio — nada é presumido.
async fn antigravity(env: &Env<'_>) -> Result<Value> {
    let r = acp_session(env, "antigravity", &["acp", "--disable-telemetry"]).await?;
    let opts = r["configOptions"].as_array().cloned().unwrap_or_default();
    let effort_opt = opts.iter().find(|o| ACP_EFFORT_IDS.contains(&o["id"].as_str().unwrap_or("")));
    let efforts: Vec<String> = effort_opt.and_then(|o| o["options"].as_array()).into_iter().flatten()
        .filter_map(|v| v["value"].as_str().map(String::from)).filter(|v| v != "default").collect();
    let default_effort = effort_opt.and_then(|o| o["currentValue"].as_str()).filter(|v| *v != "default").map(String::from);
    let model_opt = opts.iter().find(|o| o["id"] == "model");
    let mut out = vec![];
    let mut push_model = |id: &str, name: &Value, description: &Value, is_default: bool| {
        // Modelos cujo id já termina no nível (ex.: ...-high) têm esforço embutido:
        // não expor níveis separados evita combinações conflitantes na UI e no protocolo.
        let embedded = embedded_effort(id);
        let (m_efforts, m_default, mode, embedded_val) = if let Some(e) = embedded {
            (Vec::<String>::new(), Value::Null, "embedded", Value::String(e))
        } else if !efforts.is_empty() {
            (efforts.clone(), json!(default_effort), "configurable", Value::Null)
        } else {
            (Vec::new(), Value::Null, "none", Value::Null)
        };
        out.push(json!({ "id": id, "name": name, "description": description,
            "efforts": m_efforts, "defaultEffort": m_default, "effortMode": mode, "embeddedEffort": embedded_val,
            "isDefault": is_default, "legacy": false }));
    };
    if let Some(list) = r.pointer("/models/availableModels").and_then(Value::as_array) {
        let cur = r.pointer("/models/currentModelId").and_then(Value::as_str).unwrap_or("");
        for m in list {
            let id = m["modelId"].as_str().unwrap_or("");
            push_model(id, &m["name"], &m["description"], id == cur);
        }
    } else if let Some(o) = model_opt {
        let cur = o["currentValue"].as_str().unwrap_or("");
        for m in o["options"].as_array().into_iter().flatten() {
            let id = m["value"].as_str().unwrap_or("");
            push_model(id, &m["name"], &m["description"], id == cur);
        }
    }
    Ok(json!({ "agent": "antigravity", "effortSupported": !efforts.is_empty(), "models": out }))
}

/// OpenCode: modelos utilizáveis do ACP + variantes de raciocínio de `opencode models --verbose`.
async fn opencode(env: &Env<'_>) -> Result<Value> {
    let variants = async {
        let mut map: HashMap<String, Vec<String>> = HashMap::new();
        // stdin nulo: com um pipe aberto o comando não produz a listagem
        let Ok(mut child) = spawn(env, "opencode", &["models", "--verbose"], &[]) else { return map };
        drop(child.stdin.take());
        let Ok(o) = child.wait_with_output().await else { return map };
        map.extend(parse_variants(&String::from_utf8_lossy(&o.stdout)));
        map
    };
    let (session, variants) = tokio::join!(acp_session(env, "opencode", &["acp"]), variants);
    let r = session?;
    let opt = r["configOptions"].as_array().into_iter().flatten().find(|o| o["id"] == "model").cloned().unwrap_or(Value::Null);
    let cur = opt["currentValue"].as_str().unwrap_or("");
    let out: Vec<Value> = opt["options"].as_array().into_iter().flatten().map(|m| {
        let id = m["value"].as_str().unwrap_or("");
        let efforts = variants.get(id).cloned().unwrap_or_default();
        let effort_mode = if efforts.is_empty() { "none" } else { "configurable" };
        json!({ "id": id, "name": m["name"], "description": m["description"],
            "efforts": efforts, "defaultEffort": Value::Null, "effortMode": effort_mode, "embeddedEffort": Value::Null,
            "isDefault": id == cur, "legacy": false })
    }).collect();
    Ok(json!({ "agent": "opencode", "effortSupported": true, "models": out }))
}

/// `opencode models --verbose`: blocos "provider/modelo" seguidos do JSON do modelo → variantes por id.
pub fn parse_variants(text: &str) -> HashMap<String, Vec<String>> {
    let mut map = HashMap::new();
    let mut rest = text;
    while let Some(i) = rest.find('{') {
        let mut it = serde_json::Deserializer::from_str(&rest[i..]).into_iter::<Value>();
        match it.next() {
            Some(Ok(v)) => {
                let id = format!("{}/{}", v["providerID"].as_str().unwrap_or(""), v["id"].as_str().unwrap_or(""));
                let keys: Vec<String> = v["variants"].as_object().map(|m| m.keys().cloned().collect()).unwrap_or_default();
                map.insert(id, keys);
                let used = it.byte_offset();
                rest = &rest[i + used.max(1)..];
            }
            _ => rest = &rest[i + 1..],
        }
    }
    map
}

pub async fn list(agent: &str, env: &Env<'_>) -> Result<Value> {
    let work = async {
        match agent {
            "claude" => claude(env).await,
            "codex" => codex(env).await,
            "gemini" => gemini(env).await,
            "antigravity" => antigravity(env).await,
            "opencode" => opencode(env).await,
            _ => Err(anyhow!("agente desconhecido: {agent}")),
        }
    };
    tokio::time::timeout(std::time::Duration::from_secs(60), work).await.unwrap_or_else(|_| Err(anyhow!("tempo esgotado ao consultar o agente")))
}

/// Provedores do OpenCode (catálogo models.dev que o próprio OpenCode mantém em cache),
/// com os já conectados primeiro. JSON: [{"id","name","env":[..],"connected":bool}].
pub fn opencode_providers(home: &str) -> anyhow::Result<String> {
    let cache = std::fs::read_to_string(format!("{home}/.cache/opencode/models.json"))
        .map_err(|_| anyhow::anyhow!("catálogo do OpenCode ainda não baixado"))?;
    let v: Value = serde_json::from_str(&cache)?;
    let auth: Value = std::fs::read_to_string(format!("{home}/.local/share/opencode/auth.json")).ok()
        .and_then(|t| serde_json::from_str(&t).ok()).unwrap_or(Value::Null);
    const TOP: &[&str] = &["openai", "anthropic", "github-copilot", "google", "openrouter", "deepseek", "opencode", "xai", "groq", "mistral"];
    let mut out: Vec<Value> = v.as_object().map(|o| o.iter().map(|(id, p)| json!({
        "id": id, "name": p.get("name").and_then(Value::as_str).unwrap_or(id),
        "env": p.get("env").cloned().unwrap_or(json!([])),
        "connected": auth.get(id).is_some(),
    })).collect()).unwrap_or_default();
    let rank = |x: &Value| {
        let id = x["id"].as_str().unwrap_or("");
        (!x["connected"].as_bool().unwrap_or(false), TOP.iter().position(|t| *t == id).unwrap_or(99), x["name"].as_str().unwrap_or("").to_lowercase())
    };
    out.sort_by(|a, b| rank(a).cmp(&rank(b)));
    Ok(Value::Array(out).to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn embedded_effort_from_model_id() {
        assert_eq!(embedded_effort("gemini-4-neon-high").as_deref(), Some("high"));
        assert_eq!(embedded_effort("gemini-4-neon-xhigh").as_deref(), Some("xhigh"));
        assert_eq!(embedded_effort("claude-opus-5-5-low").as_deref(), Some("low"));
        assert_eq!(embedded_effort("gemini-pro-orchestrator").as_deref(), None);
        assert_eq!(embedded_effort("gemini-pro-orchestrator-neon").as_deref(), None);
        assert_eq!(embedded_effort("opencode/deepseek-v4.1-flash-free").as_deref(), None);
    }
}
