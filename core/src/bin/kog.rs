// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! CLI de teste: `kog <agente> <cwd> <prompt...>` — imprime eventos unificados.
//! `kog --parse <agente> < arquivo.jsonl` traduz uma gravação sem rodar o agente.
use keepongo_core::adapters::{self, TaskSpec};
use keepongo_core::supervisor::{Config, Supervisor};
use std::io::BufRead;
use std::sync::Arc;

fn main() -> anyhow::Result<()> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().map(String::as_str) == Some("--pty") {
        // kog --pty <cmd...> : roda no PTY via supervisor; stdin (linhas) é repassado ao terminal
        let (tx, rx) = std::sync::mpsc::channel::<String>();
        let sup = Arc::new(Supervisor::new(Config {
            data_dir: std::env::temp_dir().join("keepongo"),
            path_env: std::env::var("PATH").unwrap_or_default(),
            home: std::env::var("HOME").unwrap_or_default(),
            extra_env: std::env::vars().collect(),
        }, Arc::new(move |l| { let _ = tx.send(l); }))?);
        let id = sup.pty_start(&args[1..], &[], &std::env::current_dir()?.to_string_lossy())?;
        let (s2, id2) = (sup.clone(), id.clone());
        std::thread::spawn(move || {
            for l in std::io::stdin().lock().lines().map_while(Result::ok) {
                if let Some(k) = l.strip_prefix("#kill") { let _ = k; s2.pty_kill(&id2); } else { s2.pty_write(&id2, &format!("{l}\r")); }
            }
        });
        for l in rx {
            let v: serde_json::Value = serde_json::from_str(&l).unwrap_or_default();
            match v["kind"].as_str() {
                Some("pty") => { print!("{}", v["data"].as_str().unwrap_or("")); use std::io::Write; let _ = std::io::stdout().flush(); }
                Some("pty_exit") => { println!("\n[pty_exit {}]", v["code"]); break; }
                _ => {}
            }
        }
        return Ok(());
    }
    if args.first().map(String::as_str) == Some("--models") {
        let sup = Supervisor::new(Config {
            data_dir: std::env::temp_dir().join("keepongo"),
            path_env: std::env::var("PATH").unwrap_or_default(),
            home: std::env::var("HOME").unwrap_or_default(),
            extra_env: std::env::vars().collect(),
        }, Arc::new(|_| {}))?;
        println!("{}", sup.list_models(&args[1], &args[2])?);
        return Ok(());
    }
    if args.first().map(String::as_str) == Some("--parse") {
        let a = adapters::by_id(&args[1]).expect("agente");
        for l in std::io::stdin().lock().lines() {
            for ev in adapters::translate(a.as_ref(), &l?) { println!("{}", serde_json::to_string(&ev)?); }
        }
        return Ok(());
    }
    // uso: kog <agente> <cwd> <prompt...> [-- flags extras do agente]
    let (main_args, extra) = match args.iter().position(|a| a == "--") {
        Some(i) => (&args[..i], args[i + 1..].to_vec()),
        None => (&args[..], vec![]),
    };
    let [agent, cwd, rest @ ..] = main_args else { anyhow::bail!("uso: kog <agente> <cwd> <prompt> [-- flags]") };
    let (tx, rx) = std::sync::mpsc::channel::<String>();
    let sup = Supervisor::new(Config {
        data_dir: std::env::temp_dir().join("keepongo"),
        path_env: std::env::var("PATH").unwrap_or_default(),
        home: std::env::var("HOME").unwrap_or_default(),
        extra_env: std::env::vars().collect(),
    }, Arc::new(move |l| { let _ = tx.send(l); }))?;
    let resume = std::env::var("KOG_RESUME").ok();
    let permission = std::env::var("KOG_MODE").unwrap_or_else(|_| "ask".into());
    let model = std::env::var("KOG_MODEL").ok();
    let effort = std::env::var("KOG_EFFORT").ok();
    let sup = Arc::new(sup);
    let session = sup.start(agent, TaskSpec { prompt: rest.join(" "), cwd: cwd.clone(), extra_args: extra, resume, permission, model, effort,
        // Teste de anexos pela linha de comando: KOG_ATTACH="caminho\tnome\ttipo\ttamanho" (uma linha por arquivo)
        attachments: std::env::var("KOG_ATTACH").map(|s| keepongo_core::attach::parse(&s)).unwrap_or_default(), ..Default::default() })?;
    // Decisões de permissão pelo stdin: "<allow|always|deny> <id>" (ou "auto-allow"/"auto-deny" para todas)
    let auto = std::env::var("KOG_AUTO_DECISION").ok();
    let (s2, sid2) = (sup.clone(), session.clone());
    std::thread::spawn(move || {
        for l in std::io::stdin().lock().lines().map_while(Result::ok) {
            match l.split_once(' ') {
                Some(("mode", m)) => { s2.set_mode(&sid2, m.trim()); }
                Some((d, id)) => { s2.permission(&sid2, id.trim(), d.trim()); }
                None => {}
            }
        }
    });
    for l in rx {
        println!("{l}");
        if let (Some(d), true) = (auto.as_deref(), l.contains("\"kind\":\"permission_request\"")) {
            let v: serde_json::Value = serde_json::from_str(&l).unwrap_or_default();
            if let Some(id) = v["id"].as_str() {
                // Atraso opcional: simula o usuário respondendo depois (tela bloqueada etc.)
                let ms: u64 = std::env::var("KOG_DECISION_DELAY_MS").ok().and_then(|x| x.parse().ok()).unwrap_or(0);
                let (s3, sid3, id3, d3) = (sup.clone(), session.clone(), id.to_string(), d.to_string());
                std::thread::spawn(move || { std::thread::sleep(std::time::Duration::from_millis(ms)); s3.permission(&sid3, &id3, &d3); });
            }
        }
        if l.contains("\"_ended\"") { break; }
    }
    Ok(())
}
