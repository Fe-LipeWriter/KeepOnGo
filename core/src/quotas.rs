// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Consulta e normalização oficial de cotas por agente (KOG-012).
//!
//! Padrão único: `usedPercent` sempre representa o percentual **CONSUMIDO** (0.0 = intacta, 100.0 = esgotada).
//! - Claude Code: passivo via `rate_limit_event` (`utilization` 0..1 → *100).
//! - Antigravity: `antigravity usage --json` (`remaining_fraction` 0..1 → `(1 - frac) * 100`), grupos independentes.
//! - Codex: `codex app-server` → `account/rateLimits/read` (`usedPercent` já é consumido 0..100).
//! - OpenCode Go: consultado diretamente em Kotlin (`Quotas.kt`) via `GET /inference/go/v1/usage`.
use anyhow::{anyhow, Result};
use serde_json::{json, Value};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::Command;

pub struct Env<'a> {
    pub path: &'a str,
    pub home: &'a str,
    pub extra: &'a [(String, String)],
    pub cwd: &'a str,
}

pub fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

/// Converte timestamp ISO-8601 UTC (`YYYY-MM-DDTHH:MM:SSZ` ou com fração) em ms desde epoch.
pub fn parse_iso_utc_ms(s: &str) -> Option<u64> {
    let s = s.trim();
    let (date, time_raw) = s.split_once('T')?;
    let time_z = time_raw.strip_suffix('Z')?;
    let time_no_frac = time_z.split('.').next()?;
    let mut dp = date.split('-');
    let y: i64 = dp.next()?.parse().ok()?;
    let m: i64 = dp.next()?.parse().ok()?;
    let d: i64 = dp.next()?.parse().ok()?;
    let mut tp = time_no_frac.split(':');
    let hh: i64 = tp.next()?.parse().ok()?;
    let mm: i64 = tp.next()?.parse().ok()?;
    let ss: i64 = tp.next()?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) || hh > 23 || mm > 59 || ss > 59 {
        return None;
    }
    // Algoritmo civil-from-days invertido (Howard Hinnant), exato para datas gregorianas UTC.
    let y_adj = y - if m <= 2 { 1 } else { 0 };
    let era = y_adj.div_euclid(400);
    let yoe = y_adj.rem_euclid(400);
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468;
    let secs = days * 86400 + hh * 3600 + mm * 60 + ss;
    if secs < 0 { None } else { Some((secs as u64) * 1000) }
}

fn clamp_pct(v: f64) -> f64 {
    if v.is_nan() { 0.0 } else { (v.clamp(0.0, 100.0) * 10.0).round() / 10.0 }
}

fn window_label(id: &str) -> &'static str {
    match id {
        "5h" | "five_hour" | "rolling" => "5 horas",
        "weekly" | "seven_day" => "Semanal",
        "monthly" => "Mensal",
        _ => "Janela",
    }
}

fn norm_window_id(raw: &str) -> String {
    match raw {
        "five_hour" | "rolling" | "5h" => "5h".into(),
        "seven_day" | "weekly" => "weekly".into(),
        "monthly" => "monthly".into(),
        other => other.into(),
    }
}

/// Claude Code: extrai `rate_limit_event` do stream-json.
pub fn parse_claude_rate_limit(v: &Value, ts_ms: u64) -> Option<Value> {
    if v.get("type").and_then(Value::as_str) != Some("rate_limit_event") {
        return None;
    }
    let info = v.get("rate_limit_info")?;
    let mut windows = Vec::new();
    if let Some(uw) = info.get("unifiedWindows").and_then(Value::as_object) {
        for (k, w) in uw {
            let Some(util) = w.get("utilization").and_then(Value::as_f64) else { continue };
            let id = norm_window_id(k);
            let resets_at = w.get("resetsAt").and_then(Value::as_u64).map(|s| s * 1000);
            let status = w.get("status").and_then(Value::as_str);
            windows.push(json!({
                "id": id,
                "label": window_label(&id),
                "usedPercent": clamp_pct(util * 100.0),
                "resetsAtMs": resets_at,
                "status": status,
            }));
        }
    } else if let Some(util) = info.get("utilization").and_then(Value::as_f64) {
        let raw_id = info.get("rateLimitType").and_then(Value::as_str).unwrap_or("5h");
        let id = norm_window_id(raw_id);
        let resets_at = info.get("resetsAt").and_then(Value::as_u64).map(|s| s * 1000);
        let status = info.get("status").and_then(Value::as_str);
        windows.push(json!({
            "id": id,
            "label": window_label(&id),
            "usedPercent": clamp_pct(util * 100.0),
            "resetsAtMs": resets_at,
            "status": status,
        }));
    }
    if windows.is_empty() {
        return None;
    }
    // Ordena 5h antes de weekly para consistência visual.
    windows.sort_by_key(|w| match w["id"].as_str() { Some("5h") => 0, Some("weekly") => 1, _ => 2 });
    Some(json!({
        "agent": "claude",
        "available": true,
        "plan": Value::Null,
        "source": "rate_limit_event",
        "fetchedMs": ts_ms,
        "error": Value::Null,
        "groups": [{ "name": Value::Null, "windows": windows }],
    }))
}

/// Antigravity: `antigravity usage --json` (informa `remaining_fraction` → converte para consumido).
pub fn parse_antigravity_usage(v: &Value, ts_ms: u64) -> Result<Value> {
    let raw_groups = v.pointer("/command/data/groups").and_then(Value::as_array)
        .ok_or_else(|| anyhow!("resposta do Antigravity sem grupos de cota"))?;
    let mut groups = Vec::new();
    for g in raw_groups {
        let name = g.get("name").and_then(Value::as_str).map(String::from);
        let mut windows = Vec::new();
        for b in g.get("buckets").and_then(Value::as_array).into_iter().flatten() {
            let Some(rem) = b.get("remaining_fraction").and_then(Value::as_f64) else { continue };
            let raw_win = b.get("window").and_then(Value::as_str).unwrap_or("5h");
            let id = norm_window_id(raw_win);
            let resets_at = b.get("reset_time").and_then(Value::as_str).and_then(parse_iso_utc_ms);
            windows.push(json!({
                "id": id,
                "label": window_label(&id),
                "usedPercent": clamp_pct((1.0 - rem) * 100.0),
                "resetsAtMs": resets_at,
                "status": Value::Null,
            }));
        }
        windows.sort_by_key(|w| match w["id"].as_str() { Some("5h") => 0, Some("weekly") => 1, Some("monthly") => 2, _ => 3 });
        if !windows.is_empty() {
            groups.push(json!({ "name": name, "windows": windows }));
        }
    }
    if groups.is_empty() {
        return Err(anyhow!("nenhuma janela de cota retornada pelo Antigravity"));
    }
    Ok(json!({
        "agent": "antigravity",
        "available": true,
        "plan": Value::Null,
        "source": "antigravity usage --json",
        "fetchedMs": ts_ms,
        "error": Value::Null,
        "groups": groups,
    }))
}

fn codex_plan_name(raw: Option<&str>) -> Option<String> {
    let p = raw?.trim();
    if p.is_empty() || p.eq_ignore_ascii_case("unknown") {
        return None;
    }
    let pretty = match p {
        "free" => "ChatGPT Free",
        "go" => "ChatGPT Go",
        "plus" => "ChatGPT Plus",
        "pro" => "ChatGPT Pro",
        "prolite" => "ChatGPT Pro Lite",
        "promax" => "ChatGPT Pro Max",
        "team" => "ChatGPT Team",
        "business" => "ChatGPT Business",
        "enterprise" => "ChatGPT Enterprise",
        "edu" => "ChatGPT Edu",
        other => return Some(format!("ChatGPT {other}")),
    };
    Some(pretty.to_string())
}

fn codex_window(w: &Value, fallback_id: &str) -> Option<Value> {
    let used = w.get("usedPercent").and_then(Value::as_f64)?;
    let mins = w.get("windowDurationMins").and_then(Value::as_i64);
    let (id, label) = match mins {
        Some(m) if m <= 360 => ("5h".to_string(), if m == 300 { "5 horas".to_string() } else { format!("{} h", (m + 59) / 60) }),
        Some(m) if m <= 10080 + 60 => ("weekly".to_string(), "Semanal".to_string()),
        Some(_) => ("monthly".to_string(), "Mensal".to_string()),
        None => (fallback_id.to_string(), window_label(fallback_id).to_string()),
    };
    let resets_at = w.get("resetsAt").and_then(Value::as_u64).map(|s| s * 1000);
    Some(json!({
        "id": id,
        "label": label,
        "usedPercent": clamp_pct(used),
        "resetsAtMs": resets_at,
        "status": Value::Null,
    }))
}

fn push_codex_snap(snap: &Value, name: Option<String>, plan: &mut Option<String>, groups: &mut Vec<Value>) {
    if plan.is_none() {
        *plan = codex_plan_name(snap.get("planType").and_then(Value::as_str));
    }
    let mut windows = Vec::new();
    if let Some(p) = snap.get("primary").and_then(|w| codex_window(w, "5h")) {
        windows.push(p);
    }
    if let Some(s) = snap.get("secondary").and_then(|w| codex_window(w, "weekly")) {
        windows.push(s);
    }
    if !windows.is_empty() {
        groups.push(json!({ "name": name, "windows": windows }));
    }
}

/// Codex: `account/rateLimits/read` do `codex app-server`.
pub fn parse_codex_rate_limits(res: &Value, ts_ms: u64) -> Result<Value> {
    let mut groups = Vec::new();
    let mut plan: Option<String> = None;

    if let Some(by_id) = res.get("rateLimitsByLimitId").and_then(Value::as_object) {
        for (k, snap) in by_id {
            let name = snap.get("limitName").and_then(Value::as_str).map(String::from)
                .or_else(|| if by_id.len() > 1 { Some(k.clone()) } else { None });
            push_codex_snap(snap, name, &mut plan, &mut groups);
        }
    }
    if groups.is_empty() {
        if let Some(snap) = res.get("rateLimits") {
            let name = snap.get("limitName").and_then(Value::as_str).map(String::from);
            push_codex_snap(snap, name, &mut plan, &mut groups);
        }
    }
    if groups.is_empty() {
        return Err(anyhow!("nenhuma janela de cota retornada pelo Codex"));
    }
    Ok(json!({
        "agent": "codex",
        "available": true,
        "plan": plan,
        "source": "codex app-server",
        "fetchedMs": ts_ms,
        "error": Value::Null,
        "groups": groups,
    }))
}

fn unavailable(agent: &str, source: &str, msg: &str, ts_ms: u64) -> Value {
    json!({
        "agent": agent,
        "available": false,
        "plan": Value::Null,
        "source": source,
        "fetchedMs": ts_ms,
        "error": msg,
        "groups": [],
    })
}

async fn fetch_antigravity(env: &Env<'_>) -> Result<Value> {
    let child = Command::new(if cfg!(target_os = "android") { "/system/bin/sh" } else { "/bin/sh" })
        .arg("-c").arg(r#"exec "$0" "$@""#).arg("antigravity").args(["usage", "--json"])
        .current_dir(env.cwd).env("PATH", env.path).env("HOME", env.home).envs(env.extra.iter().cloned())
        .stdin(std::process::Stdio::null()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::null())
        .process_group(0).kill_on_drop(true).spawn()?;
    let out = tokio::time::timeout(Duration::from_secs(20), child.wait_with_output()).await
        .map_err(|_| anyhow!("tempo esgotado ao consultar cota do Antigravity"))??;
    let text = String::from_utf8_lossy(&out.stdout);
    let v: Value = text.lines().rev().find_map(|l| serde_json::from_str(l.trim()).ok())
        .or_else(|| serde_json::from_str(text.trim()).ok())
        .ok_or_else(|| anyhow!("saída inválida de antigravity usage --json"))?;
    parse_antigravity_usage(&v, now_ms())
}

async fn fetch_codex(env: &Env<'_>) -> Result<Value> {
    let mut child = Command::new(if cfg!(target_os = "android") { "/system/bin/sh" } else { "/bin/sh" })
        .arg("-c").arg(r#"exec "$0" "$@""#).arg("codex").args(["app-server"])
        .current_dir(env.cwd).env("PATH", env.path).env("HOME", env.home).envs(env.extra.iter().cloned())
        .stdin(std::process::Stdio::piped()).stdout(std::process::Stdio::piped()).stderr(std::process::Stdio::null())
        .process_group(0).kill_on_drop(true).spawn()?;
    let mut w = child.stdin.take().unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    w.write_all(format!("{}\n", json!({"id":1,"method":"initialize","params":{"clientInfo":{"name":"keepongo","title":"KeepOnGo","version":"0.7.5"}}})).as_bytes()).await?;
    w.flush().await?;
    let res = tokio::time::timeout(Duration::from_secs(15), async {
        while let Ok(Some(l)) = lines.next_line().await {
            let Ok(v) = serde_json::from_str::<Value>(&l) else { continue };
            match v["id"].as_u64() {
                Some(1) => {
                    w.write_all(format!("{}\n", json!({"method":"initialized"})).as_bytes()).await?;
                    w.write_all(format!("{}\n", json!({"id":2,"method":"account/rateLimits/read","params":{}})).as_bytes()).await?;
                    w.flush().await?;
                }
                Some(2) => {
                    if let Some(err) = v.get("error") {
                        let msg = err.get("message").and_then(Value::as_str).unwrap_or("indisponível");
                        if msg.contains("authentication required") {
                            return Ok(unavailable("codex", "codex app-server", "Requer conta ChatGPT conectada", now_ms()));
                        }
                        return Err(anyhow!("{msg}"));
                    }
                    return parse_codex_rate_limits(&v["result"], now_ms());
                }
                _ => {}
            }
        }
        Err(anyhow!("Codex encerrou sem responder cotas"))
    }).await;
    let _ = w.write_all(b"{\"method\":\"exit\"}\n").await;
    if let Some(pid) = child.id() { unsafe { libc::kill(-(pid as i32), libc::SIGKILL); } }
    match res {
        Ok(r) => r,
        Err(_) => Err(anyhow!("tempo esgotado ao consultar cota do Codex")),
    }
}

pub async fn fetch(agent: &str, env: &Env<'_>) -> Result<Value> {
    match agent {
        "antigravity" => fetch_antigravity(env).await,
        "codex" => fetch_codex(env).await,
        "claude" => Ok(unavailable("claude", "rate_limit_event", "Atualizada durante o uso", now_ms())),
        _ => Ok(unavailable(agent, "", "Sem fonte de cota suportada", now_ms())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn antigravity_remaining_converts_to_consumed() {
        let v = json!({
            "command": { "data": { "groups": [
                { "name": "Gemini Models", "buckets": [
                    { "window": "weekly", "remaining_fraction": 0.93, "reset_time": "2026-12-27T03:51:31Z" },
                    { "window": "5h", "remaining_fraction": 0.97, "reset_time": "2026-12-22T12:20:32Z" }
                ]},
                { "name": "Claude and GPT models", "buckets": [
                    { "window": "weekly", "remaining_fraction": 1.0 },
                    { "window": "5h", "remaining_fraction": 0.25 }
                ]}
            ]}}
        });
        let q = parse_antigravity_usage(&v, 1000).unwrap();
        assert_eq!(q["groups"].as_array().unwrap().len(), 2);
        assert_eq!(q["groups"][0]["name"], "Gemini Models");
        assert_eq!(q["groups"][0]["windows"][0]["id"], "5h");
        assert_eq!(q["groups"][0]["windows"][0]["usedPercent"], 3.0);
        assert_eq!(q["groups"][0]["windows"][1]["id"], "weekly");
        assert_eq!(q["groups"][0]["windows"][1]["usedPercent"], 7.0);
        assert!(q["groups"][0]["windows"][0]["resetsAtMs"].as_u64().unwrap() > 1_700_000_000_000);
        assert_eq!(q["groups"][1]["windows"][0]["usedPercent"], 75.0);
        assert_eq!(q["groups"][1]["windows"][1]["usedPercent"], 0.0);
    }

    #[test]
    fn claude_rate_limit_normalizes() {
        let v = json!({
            "type": "rate_limit_event",
            "rate_limit_info": {
                "unifiedWindows": {
                    "five_hour": { "utilization": 0.15, "resetsAt": 1797850800, "status": "allowed" },
                    "seven_day": { "utilization": 0.36, "resetsAt": 1797868800, "status": "allowed" }
                }
            }
        });
        let q = parse_claude_rate_limit(&v, 2000).unwrap();
        assert_eq!(q["available"], true);
        assert!(q["plan"].is_null());
        assert_eq!(q["groups"][0]["windows"][0]["id"], "5h");
        assert_eq!(q["groups"][0]["windows"][0]["usedPercent"], 15.0);
        assert_eq!(q["groups"][0]["windows"][0]["resetsAtMs"], 1797850800000u64);
        assert_eq!(q["groups"][0]["windows"][1]["id"], "weekly");
        assert_eq!(q["groups"][0]["windows"][1]["usedPercent"], 36.0);
    }

    #[test]
    fn codex_rate_limits_normalizes_and_preserves_plan() {
        let v = json!({
            "rateLimits": {
                "planType": "plus",
                "primary": { "usedPercent": 42, "windowDurationMins": 300, "resetsAt": 1797850800 },
                "secondary": { "usedPercent": 18, "windowDurationMins": 10080, "resetsAt": 1797868800 }
            }
        });
        let q = parse_codex_rate_limits(&v, 3000).unwrap();
        assert_eq!(q["plan"], "ChatGPT Plus");
        assert_eq!(q["groups"][0]["windows"][0]["id"], "5h");
        assert_eq!(q["groups"][0]["windows"][0]["usedPercent"], 42.0);
        assert_eq!(q["groups"][0]["windows"][1]["id"], "weekly");
        assert_eq!(q["groups"][0]["windows"][1]["usedPercent"], 18.0);
    }

    #[test]
    fn iso_utc_parses_known_timestamp() {
        assert_eq!(parse_iso_utc_ms("1970-01-01T00:00:00Z"), Some(0));
        assert_eq!(parse_iso_utc_ms("2026-12-22T12:20:32.123Z"), Some(1797942032000));
    }
}
