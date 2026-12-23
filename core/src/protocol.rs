// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Protocolos de sessão: conversa bidirecional com o agente pelo stdin/stdout.
//!
//! - `Stateless`: só lê JSON Lines (Codex `exec --json`); stdin fechado.
//! - `ClaudeStdio`: protocolo de controle do Claude Code (`--input-format stream-json`
//!   + `--permission-prompt-tool stdio`): pedidos `can_use_tool` viram cartões de permissão.
//! - `Acp`: Agent Client Protocol (JSON-RPC 2.0 por linha) — Gemini CLI (`--acp`) e OpenCode (`acp`),
//!   com `session/request_permission`.
//!
//! Formatos verificados no aparelho com os CLIs reais (ver docs/RESULTS.md, fase 4).
use crate::adapters::{s, summarize_args, Adapter, TaskSpec};
use crate::event::{clip, AgentEvent as E};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};

/// Decisão do usuário sobre um pedido de permissão.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Decision { Allow, Always, Deny }

impl Decision {
    pub fn parse(s: &str) -> Decision {
        match s { "allow" => Decision::Allow, "always" => Decision::Always, _ => Decision::Deny }
    }
}

/// Resultado de processar uma linha: eventos para a UI e linhas para o stdin do agente.
#[derive(Default)]
pub struct Out {
    pub events: Vec<E>,
    pub replies: Vec<String>,
    /// Encerrar o stdin (o turno acabou; o agente pode sair).
    pub close_stdin: bool,
}

pub trait Protocol: Send {
    /// Linhas a enviar logo após iniciar. `None` = não usa stdin (será fechado).
    fn start(&mut self) -> Option<Vec<String>>;
    fn on_line(&mut self, line: &str) -> Out;
    fn on_decision(&mut self, request_id: &str, d: Decision) -> Out;
}

// ───────────────────────── Stateless ─────────────────────────

pub struct Stateless(pub Box<dyn Adapter>);

impl Protocol for Stateless {
    fn start(&mut self) -> Option<Vec<String>> { None }
    fn on_line(&mut self, line: &str) -> Out {
        Out { events: crate::adapters::translate(self.0.as_ref(), line), ..Default::default() }
    }
    fn on_decision(&mut self, _: &str, _: Decision) -> Out { Out::default() }
}

// ───────────────────────── Claude Code ─────────────────────────

pub struct ClaudeStdio {
    prompt: String,
    attachments: Vec<crate::attach::Attachment>,
    /// request_id → (input original, sugestões de regra para "sempre permitir")
    pending: HashMap<String, (Value, Value, String)>,
    /// Ferramentas liberadas pelo usuário nesta sessão ("Sempre").
    always: HashSet<String>,
}

impl ClaudeStdio {
    pub fn new(t: &TaskSpec) -> Self { Self { prompt: t.prompt.clone(), attachments: t.attachments.clone(), pending: HashMap::new(), always: HashSet::new() } }

    fn allow(id: &str, input: &Value, perms: Option<&Value>) -> String {
        let mut resp = json!({ "behavior": "allow", "updatedInput": input });
        if let Some(p) = perms.filter(|p| p.as_array().map(|a| !a.is_empty()).unwrap_or(false)) {
            resp["updatedPermissions"] = p.clone();
        }
        json!({ "type": "control_response", "response": { "subtype": "success", "request_id": id, "response": resp } }).to_string()
    }
}

impl Protocol for ClaudeStdio {
    fn start(&mut self) -> Option<Vec<String>> {
        Some(vec![json!({ "type": "user", "message": { "role": "user",
            "content": crate::attach::claude_content(&self.prompt, &self.attachments) } }).to_string()])
    }

    fn on_line(&mut self, line: &str) -> Out {
        let mut out = Out::default();
        let Ok(v) = serde_json::from_str::<Value>(line.trim()) else {
            if !line.trim().is_empty() { out.events.push(E::Raw { line: line.trim().into() }); }
            return out;
        };
        if s(&v, "type") == Some("control_request") {
            let id = s(&v, "request_id").unwrap_or("").to_string();
            let req = v.get("request").cloned().unwrap_or(Value::Null);
            if s(&req, "subtype") == Some("can_use_tool") {
                let tool = s(&req, "tool_name").unwrap_or("?").to_string();
                let input = req.get("input").cloned().unwrap_or(Value::Null);
                if self.always.contains(&tool) {
                    out.replies.push(Self::allow(&id, &input, None));
                    return out;
                }
                let desc = s(&req, "description").map(String::from);
                let summary = desc.map(|d| format!("{} — {}", summarize_args(&input), clip(&d, 120))).unwrap_or_else(|| summarize_args(&input));
                self.pending.insert(id.clone(), (input, req.get("permission_suggestions").cloned().unwrap_or(Value::Null), tool.clone()));
                out.events.push(E::PermissionRequest { id, tool, summary });
            } else {
                // Pedidos de controle que não suportamos: responde erro para o CLI não travar.
                out.replies.push(json!({ "type": "control_response", "response": {
                    "subtype": "error", "request_id": id, "error": "não suportado pelo KeepOnGo" } }).to_string());
            }
            return out;
        }
        let claude = crate::adapters::Claude;
        out.events = claude.parse_line(&v);
        if out.events.is_empty() && s(&v, "type") != Some("control_response") {
            out.events.push(E::Raw { line: clip(line.trim(), 2000) });
        }
        if out.events.iter().any(|e| matches!(e, E::Finished { .. })) { out.close_stdin = true; }
        out
    }

    fn on_decision(&mut self, id: &str, d: Decision) -> Out {
        let mut out = Out::default();
        let Some((input, suggestions, tool)) = self.pending.remove(id) else { return out };
        let reply = match d {
            Decision::Allow => Self::allow(id, &input, None),
            Decision::Always => { self.always.insert(tool); Self::allow(id, &input, Some(&suggestions)) }
            Decision::Deny => json!({ "type": "control_response", "response": { "subtype": "success", "request_id": id,
                "response": { "behavior": "deny", "message": "O usuário negou esta ação no KeepOnGo." } } }).to_string(),
        };
        out.replies.push(reply);
        out.events.push(E::PermissionResolved { id: id.into(), decision: format!("{d:?}").to_lowercase() });
        out
    }
}

// ───────────────────────── ACP (Gemini, OpenCode) ─────────────────────────

/// Extrai a mensagem mais interna de erros aninhados (`{"error":{"message":"{\"error\":...}"}}`).
pub fn friendly_error(raw: &str) -> String {
    let mut cur = raw.trim().to_string();
    for _ in 0..6 {
        let Ok(v) = serde_json::from_str::<Value>(&cur) else { break };
        let next = v.pointer("/error/message").or_else(|| v.get("message")).and_then(Value::as_str);
        match next { Some(n) if n != cur => cur = n.trim().to_string(), _ => break }
    }
    let l = cur.to_lowercase();
    if l == "authentication required" || l.contains("not logged in") || l.contains("please sign in") {
        return format!("{cur} — entre na sua conta em Agentes e tente de novo.");
    }
    cur
}

pub struct Acp {
    prompt: String,
    attachments: Vec<crate::attach::Attachment>,
    /// `promptCapabilities.image` declarado pelo agente no initialize.
    image_cap: bool,
    cwd: String,
    resume: Option<String>,
    model: Option<String>,
    next_id: u64,
    session_id: Option<String>,
    /// ids das requisições: 1 initialize, 2 session/new|load, 3 session/prompt
    loading: bool,
    /// pedidos de permissão: id (texto) → (id JSON original, opções)
    pending: HashMap<String, (Value, Vec<Value>)>,
    thought: String,
    tools_seen: HashSet<String>,
    set_model_id: Option<u64>,
    effort: Option<String>,
    set_effort_id: Option<u64>,
    /// Modelo efetivo confirmado pelo agente.
    applied_model: Option<String>,
    /// Resposta final do assistente neste turno (texto após a última atividade de ferramenta).
    final_response_seen: bool,
}

impl Acp {
    pub fn new(t: &TaskSpec) -> Self {
        // Se o modelo já traz o esforço no id (ex.: antigravity ...-high), não carregar um
        // esforço separado: ele seria redundante/incompatível e poderia bloquear a execução.
        let embedded = t.model.as_deref().and_then(crate::models::embedded_effort);
        let effort = t.effort.clone().filter(|_| embedded.is_none());
        Self { prompt: t.prompt.clone(), attachments: t.attachments.clone(), image_cap: false, cwd: t.cwd.clone(), resume: t.resume.clone(), model: t.model.clone(),
            next_id: 1, session_id: None, loading: false, pending: HashMap::new(), thought: String::new(),
            tools_seen: HashSet::new(), set_model_id: None, effort, set_effort_id: None, applied_model: None,
            final_response_seen: false }
    }

    fn embedded_effort(&self) -> Option<String> {
        self.model.as_deref().or(self.applied_model.as_deref())
            .and_then(crate::models::embedded_effort)
    }

    fn req(&mut self, method: &str, params: Value) -> (u64, String) {
        let id = self.next_id;
        self.next_id += 1;
        (id, json!({ "jsonrpc": "2.0", "id": id, "method": method, "params": params }).to_string())
    }

    fn flush_thought(&mut self, out: &mut Out) {
        if !self.thought.trim().is_empty() { out.events.push(E::Thinking { text: std::mem::take(&mut self.thought) }); }
        self.thought.clear();
    }

    fn prompt_line(&mut self) -> String {
        let sid = self.session_id.clone().unwrap_or_default();
        let blocks = crate::attach::acp_prompt(&self.prompt, &self.attachments, self.image_cap);
        self.final_response_seen = false;
        self.req("session/prompt", json!({ "sessionId": sid, "prompt": blocks })).1
    }

    fn tool_name(kind: &str, title: &str) -> String {
        match kind {
            "execute" => "bash".into(), "edit" => "edit".into(), "read" => "read".into(),
            "search" => "grep".into(), "fetch" => "webfetch".into(), "delete" => "edit".into(), "move" => "edit".into(),
            _ => title.to_string(),
        }
    }

    fn content_text(u: &Value) -> String {
        if let Some(o) = u.pointer("/rawOutput/output").and_then(Value::as_str) { return o.to_string(); }
        u.get("content").and_then(Value::as_array).map(|a| a.iter()
            .filter_map(|c| c.pointer("/content/text").and_then(Value::as_str)).collect::<Vec<_>>().join("\n"))
            .unwrap_or_default()
    }

    fn on_update(&mut self, u: &Value, out: &mut Out) {
        match s(u, "sessionUpdate") {
            Some("agent_message_chunk") => {
                self.flush_thought(out);
                if let Some(t) = u.pointer("/content/text").and_then(Value::as_str) {
                    if !t.trim().is_empty() { self.final_response_seen = true; }
                    out.events.push(E::Message { text: t.into(), delta: true });
                }
            }
            Some("agent_thought_chunk") => {
                if let Some(t) = u.pointer("/content/text").and_then(Value::as_str) { self.thought.push_str(t); }
            }
            Some("tool_call") | Some("tool_call_update") => {
                self.flush_thought(out);
                let id = s(u, "toolCallId").unwrap_or("").to_string();
                let kind = s(u, "kind").unwrap_or("");
                let title = s(u, "title").unwrap_or("");
                let input = u.get("rawInput").cloned().unwrap_or(Value::Null);
                let status = s(u, "status").unwrap_or("");
                // O OpenCode manda o comando só no update; espera ter detalhe antes de criar o cartão
                let only_cwd = input.is_null() || input.as_object().map(|o| o.keys().all(|k| k == "cwd")).unwrap_or(false);
                let ready = !only_cwd || status == "completed" || status == "failed" || kind != "execute";
                // Atividade de ferramenta depois de um texto torna aquele texto intermediário, não resposta final.
                self.final_response_seen = false;
                if ready && self.tools_seen.insert(id.clone()) {
                    let summary = if only_cwd { title.to_string() } else { summarize_args(&input) };
                    if matches!(kind, "edit" | "delete" | "move") {
                        for loc in u.get("locations").and_then(Value::as_array).into_iter().flatten() {
                            if let Some(p) = s(loc, "path") { out.events.push(E::FileChange { path: p.into(), change: kind.into() }); }
                        }
                    }
                    out.events.push(E::ToolCall { id: Some(id.clone()), tool: Self::tool_name(kind, title), summary });
                }
                if status == "completed" || status == "failed" {
                    out.events.push(E::ToolResult { id: Some(id), ok: status == "completed", output: clip(&Self::content_text(u), 2000) });
                }
            }
            _ => {}
        }
    }
}

impl Protocol for Acp {
    fn start(&mut self) -> Option<Vec<String>> {
        let (_, l) = self.req("initialize", json!({ "protocolVersion": 1,
            "clientCapabilities": { "fs": { "readTextFile": false, "writeTextFile": false }, "terminal": false } }));
        Some(vec![l])
    }

    fn on_line(&mut self, line: &str) -> Out {
        let mut out = Out::default();
        let Ok(v) = serde_json::from_str::<Value>(line.trim()) else {
            if !line.trim().is_empty() { out.events.push(E::Raw { line: clip(line.trim(), 2000) }); }
            return out;
        };
        let method = s(&v, "method");
        let id = v.get("id").cloned();

        // Requisição do agente para nós
        if let (Some(m), Some(rid)) = (method, id.clone()) {
            if m == "session/request_permission" {
                self.flush_thought(&mut out);
                self.final_response_seen = false;
                let key = rid.to_string();
                let p = v.get("params").cloned().unwrap_or(Value::Null);
                let tc = p.get("toolCall").cloned().unwrap_or(Value::Null);
                let input = tc.get("rawInput").cloned().unwrap_or(Value::Null);
                let title = s(&tc, "title").unwrap_or("ação").to_string();
                let summary = if input.is_null() { title.clone() } else { summarize_args(&input) };
                let tool = Self::tool_name(s(&tc, "kind").unwrap_or(""), &title);
                let options = p.get("options").and_then(Value::as_array).cloned().unwrap_or_default();
                self.pending.insert(key.clone(), (rid, options));
                out.events.push(E::PermissionRequest { id: key, tool, summary });
            } else {
                out.replies.push(json!({ "jsonrpc": "2.0", "id": rid,
                    "error": { "code": -32601, "message": format!("método não suportado: {m}") } }).to_string());
            }
            return out;
        }
        // Notificação
        if method == Some("session/update") {
            if self.loading { return out; } // histórico reenviado por session/load: já está no nosso log
            if let Some(u) = v.pointer("/params/update") { let u = u.clone(); self.on_update(&u, &mut out); }
            return out;
        }
        // Resposta a uma requisição nossa
        let Some(rid) = id.and_then(|x| x.as_u64()) else { return out };
        if let Some(err) = v.get("error") {
            if Some(rid) == self.set_model_id || Some(rid) == self.set_effort_id {
                // Recusado pelo agente: NÃO troca por outro modelo/esforço sem o usuário decidir — encerra o turno
                let what = if Some(rid) == self.set_model_id { "o modelo escolhido" } else { "o esforço escolhido" };
                out.events.push(E::Config { model: self.applied_model.clone(), effort: None, confirmed: false });
                out.events.push(E::Finished { ok: false, summary: Some(clip(&format!("O agente não aceitou {what}: {}. Nada foi executado; escolha outra opção e envie de novo.", friendly_error(s(err, "message").unwrap_or(""))), 500)) });
                out.close_stdin = true;
                return out;
            }
            self.flush_thought(&mut out);
            let msg = friendly_error(s(err, "message").unwrap_or("erro"));
            out.events.push(E::Finished { ok: false, summary: Some(clip(&msg, 500)) });
            out.close_stdin = true;
            return out;
        }
        let result = v.get("result").cloned().unwrap_or(Value::Null);
        match rid {
            1 => {
                self.image_cap = result.pointer("/agentCapabilities/promptCapabilities/image").and_then(Value::as_bool).unwrap_or(false);
                let can_load = result.pointer("/agentCapabilities/loadSession").and_then(Value::as_bool).unwrap_or(false);
                let cwd = self.cwd.clone();
                match self.resume.clone() {
                    Some(sid) if can_load => {
                        self.loading = true;
                        self.session_id = Some(sid.clone());
                        out.replies.push(self.req("session/load", json!({ "sessionId": sid, "cwd": cwd, "mcpServers": [] })).1);
                    }
                    Some(_) => {
                        out.events.push(E::Finished { ok: false, summary: Some("O agente não suporta retomar esta sessão (loadSession=false).".into()) });
                        out.close_stdin = true;
                    }
                    None => {
                        out.replies.push(self.req("session/new", json!({ "cwd": cwd, "mcpServers": [] })).1);
                    }
                }
            }
            2 => {
                self.loading = false;
                if let Some(sid) = s(&result, "sessionId") { self.session_id = Some(sid.into()); }
                let sid = self.session_id.clone().unwrap_or_default();
                // Modelo efetivo: Gemini ecoa em models.currentModelId; OpenCode em configOptions[model].currentValue
                let echoed = result.pointer("/models/currentModelId").and_then(Value::as_str).map(String::from)
                    .or_else(|| result.get("configOptions").and_then(Value::as_array).and_then(|a| a.iter().find(|o| s(o, "id") == Some("model")))
                        .and_then(|o| s(o, "currentValue")).map(String::from));
                self.applied_model = echoed.clone();
                out.events.push(E::SessionStarted { agent_session_id: sid.clone(), model: echoed.clone().or(self.model.clone()) });
                // Modelo escolhido pelo usuário, se o agente expõe a opção "model"
                let has_model_opt = result.get("configOptions").and_then(Value::as_array)
                    .map(|a| a.iter().any(|o| s(o, "id") == Some("model"))).unwrap_or(false);
                let embedded_default = self.model.as_deref().or(echoed.as_deref())
                    .and_then(crate::models::embedded_effort);
                if let (Some(m), true) = (self.model.clone(), has_model_opt) {
                    let (id, l) = self.req("session/set_config_option", json!({ "sessionId": sid, "configId": "model", "value": m }));
                    self.set_model_id = Some(id);
                    out.replies.push(l);
                } else if let (Some(m), true) = (self.model.clone(), result.pointer("/models/availableModels").is_some() && echoed.as_deref() != self.model.as_deref()) {
                    // ACP "session/set_model": agentes que listam modelos sem configOptions
                    let (id, l) = self.req("session/set_model", json!({ "sessionId": sid, "modelId": m }));
                    self.set_model_id = Some(id);
                    self.applied_model = Some(m);
                    out.replies.push(l);
                } else if let Some(e) = embedded_default {
                    // Modelo já embute o esforço no identificador: não envio parâmetro extra
                    out.events.push(E::Config { model: echoed.clone().or(self.model.clone()), effort: Some(e), confirmed: true });
                    out.replies.push(self.prompt_line());
                } else if let Some(want) = self.effort.clone() {
                    // Modelo padrão + esforço escolhido: aplica o esforço direto, se o agente oferecer esse nível
                    let opts = result.get("configOptions").and_then(Value::as_array).cloned().unwrap_or_default();
                    let eo = opts.iter().find(|o| s(o, "id").map(|i| crate::models::ACP_EFFORT_IDS.contains(&i)).unwrap_or(false));
                    let ok = eo.and_then(|o| o.get("options")).and_then(Value::as_array).map(|a| a.iter().any(|v| s(v, "value") == Some(want.as_str()))).unwrap_or(false);
                    if let (true, Some(o)) = (ok, eo) {
                        let (id, l) = self.req("session/set_config_option", json!({ "sessionId": sid, "configId": s(o, "id").unwrap_or("effort"), "value": want }));
                        self.set_effort_id = Some(id);
                        out.replies.push(l);
                    } else {
                        out.events.push(E::Finished { ok: false, summary: Some(format!("O modelo atual não oferece o esforço \"{want}\". Nada foi executado; escolha um nível disponível e envie de novo.")) });
                        out.close_stdin = true;
                    }
                } else {
                    out.events.push(E::Config { model: echoed, effort: None, confirmed: true });
                    out.replies.push(self.prompt_line());
                }
            }
            x if Some(x) == self.set_model_id || Some(x) == self.set_effort_id => {
                // Resposta do set_config_option: lê os valores efetivos que o agente devolveu
                let opts = result.get("configOptions").and_then(Value::as_array).cloned().unwrap_or_default();
                let cur = |id: &str| opts.iter().find(|o| s(o, "id") == Some(id)).and_then(|o| s(o, "currentValue")).map(String::from);
                if let Some(m) = cur("model") { self.applied_model = Some(m); }
                let effort_opt = opts.iter().find(|o| s(o, "id").map(|i| crate::models::ACP_EFFORT_IDS.contains(&i)).unwrap_or(false));
                let effort_cfg = effort_opt.and_then(|o| s(o, "id")).unwrap_or("effort").to_string();
                let want = self.effort.clone();
                let supported = effort_opt.map(|o| o.get("options").and_then(Value::as_array).map(|a| a.iter()
                    .any(|v| s(v, "value") == want.as_deref())).unwrap_or(false)).unwrap_or(false);
                let embedded = self.embedded_effort();
                if Some(x) == self.set_model_id && embedded.is_some() {
                    // Esforço já definido pelo identificador do modelo: não enviar opção separada
                    out.events.push(E::Config { model: self.applied_model.clone(), effort: embedded, confirmed: true });
                    out.replies.push(self.prompt_line());
                } else if Some(x) == self.set_model_id && want.is_some() && supported {
                    let sid = self.session_id.clone().unwrap_or_default();
                    let (id, l) = self.req("session/set_config_option", json!({ "sessionId": sid, "configId": effort_cfg, "value": want }));
                    self.set_effort_id = Some(id);
                    out.replies.push(l);
                } else {
                    if Some(x) == self.set_model_id && want.is_some() && !supported {
                        // Sem substituição automática: o usuário escolhe outro nível
                        out.events.push(E::Finished { ok: false, summary: Some(format!("Este modelo não oferece o esforço \"{}\". Nada foi executado; escolha um nível disponível e envie de novo.", want.unwrap_or_default())) });
                        out.close_stdin = true;
                        return out;
                    }
                    let eff = crate::models::ACP_EFFORT_IDS.iter().find_map(|i| cur(i)).filter(|e| e != "default");
                    out.events.push(E::Config { model: self.applied_model.clone(), effort: eff, confirmed: true });
                    out.replies.push(self.prompt_line());
                }
            }
            _ => {
                if result.get("stopReason").is_some() {
                    self.flush_thought(&mut out);
                    if let Some(u) = result.get("usage") {
                        out.events.push(E::Usage {
                            input_tokens: u.get("inputTokens").and_then(Value::as_u64).unwrap_or(0),
                            output_tokens: u.get("outputTokens").and_then(Value::as_u64).unwrap_or(0),
                            cost_usd: None,
                        });
                    }
                    let reason = s(&result, "stopReason").unwrap_or("");
                    let (ok, summary) = match reason {
                        "end_turn" if self.final_response_seen => (true, None),
                        "end_turn" => (false, Some("O agente encerrou o turno sem resposta final; a tarefa não foi marcada como concluída.".to_string())),
                        "refusal" => (false, Some("O agente recusou a solicitação; nenhuma conclusão foi presumida.".to_string())),
                        "cancelled" => (false, Some("O turno foi cancelado antes de concluir.".to_string())),
                        "max_tokens" | "max_turn_requests" => (false, Some(format!("O agente atingiu o limite do turno ({reason}) sem concluir."))),
                        other => (false, Some(format!("O agente encerrou sem confirmação de conclusão (motivo: {}).", if other.is_empty() { "ausente" } else { other }))),
                    };
                    out.events.push(E::Finished { ok, summary });
                    out.close_stdin = true;
                }
            }
        }
        out
    }

    fn on_decision(&mut self, id: &str, d: Decision) -> Out {
        let mut out = Out::default();
        let Some((rid, options)) = self.pending.remove(id) else { return out };
        let want: &[&str] = match d {
            Decision::Allow => &["allow_once", "allow_always"],
            Decision::Always => &["allow_always", "allow_once"],
            Decision::Deny => &["reject_once", "reject_always"],
        };
        let opt = want.iter().find_map(|k| options.iter().find(|o| s(o, "kind") == Some(k)))
            .and_then(|o| s(o, "optionId")).map(String::from);
        let result = match opt {
            Some(o) => json!({ "outcome": { "outcome": "selected", "optionId": o } }),
            None => json!({ "outcome": { "outcome": "cancelled" } }),
        };
        out.replies.push(json!({ "jsonrpc": "2.0", "id": rid, "result": result }).to_string());
        out.events.push(E::PermissionResolved { id: id.into(), decision: format!("{d:?}").to_lowercase() });
        out
    }
}
