//! Supervisor de sessões: inicia CLIs de agentes, traduz a saída em eventos,
//! persiste em JSONL (para replay) e entrega à UI por um callback.
use crate::adapters::{self, TaskSpec};
use crate::event::{AgentEvent, Envelope};
use anyhow::{anyhow, Result};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::Command;
use tokio::runtime::Runtime;

pub type Sink = Arc<dyn Fn(String) + Send + Sync>;

#[derive(Clone)]
pub struct Config {
    /// Diretório dos logs `<session>.jsonl`.
    pub data_dir: PathBuf,
    /// PATH do runtime (node, git, CLIs dos agentes).
    pub path_env: String,
    pub home: String,
    /// Variáveis extras (ex.: chaves de API vindas do Keystore).
    pub extra_env: Vec<(String, String)>,
}

/// Comandos para o laço de uma sessão em execução.
enum Ctl {
    /// Resposta do usuário a um pedido de permissão.
    Decide(String, crate::protocol::Decision),
    /// Novo modo de permissões: vale na hora para pedidos pendentes e futuros.
    Mode(String),
}

/// O modo aprova este pedido sem perguntar? (as CLIs rodam sempre no modo mais restrito;
/// a política fica aqui, para poder mudar durante a sessão)
pub fn mode_allows(mode: &str, tool: &str) -> bool {
    match mode {
        "auto" => true,
        "edits" => matches!(tool.to_lowercase().as_str(),
            "edit" | "write" | "multiedit" | "notebookedit" | "replace" | "write_file" | "patch" | "apply_patch"),
        _ => false,
    }
}

struct Running {
    pid: Option<u32>,
    /// Decisões de permissão vindas da UI → tarefa leitora (que possui o protocolo e o stdin).
    ctl: tokio::sync::mpsc::UnboundedSender<Ctl>,
}

pub struct Supervisor {
    rt: Runtime,
    cfg: Arc<Config>,
    sink: Sink,
    sessions: Arc<Mutex<HashMap<String, Running>>>,
    counter: AtomicU64,
    ptys: crate::pty::PtyTable,
}

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

impl Supervisor {
    pub fn new(cfg: Config, sink: Sink) -> Result<Self> {
        std::fs::create_dir_all(&cfg.data_dir)?;
        // 2 threads bastam: o trabalho é quase todo espera por IO.
        let rt = tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build()?;
        let mut cfg = cfg;
        // DNS para agentes musl: proxy local que resolve pelo bionic (ver proxy.rs)
        if cfg!(target_os = "android") && !cfg.extra_env.iter().any(|(k, _)| k == "KOG_NO_PROXY") {
            if let Ok(p) = rt.block_on(crate::proxy::start()) {
                let url = p.url();
                for k in ["HTTPS_PROXY", "HTTP_PROXY", "https_proxy", "http_proxy"] {
                    cfg.extra_env.retain(|(x, _)| x != k);
                    cfg.extra_env.push((k.into(), url.clone()));
                }
                cfg.extra_env.push(("NO_PROXY".into(), "localhost,127.0.0.1,::1".into()));
                cfg.extra_env.push(("no_proxy".into(), "localhost,127.0.0.1,::1".into()));
            }
        }
        Ok(Self { rt, cfg: Arc::new(cfg), sink, sessions: Default::default(), counter: AtomicU64::new(0), ptys: Default::default() })
    }

    pub fn running_count(&self) -> usize {
        self.sessions.lock().unwrap().len()
    }

    /// Inicia uma tarefa e devolve o id da sessão KeepOnGo.
    pub fn start(&self, agent: &str, task: TaskSpec) -> Result<String> {
        let adapter = adapters::by_id(agent).ok_or_else(|| anyhow!("agente desconhecido: {agent}"))?;
        let session = format!("{}-{}-{}", agent, now_ms(), self.counter.fetch_add(1, Ordering::Relaxed));
        let (prog, args) = adapter.command(&task);
        let mut protocol = adapter.protocol(&task);
        let initial = protocol.start();

        // O processo do app (JVM) não tem o hook kogexec: lançamos via sh do sistema, que carrega
        // LD_PRELOAD=libkogexec.so do ambiente e então faz exec do agente (via linker64 se preciso).
        let mut cmd = Command::new(if cfg!(target_os = "android") { "/system/bin/sh" } else { "/bin/sh" });
        cmd.arg("-c").arg(r#"exec "$0" "$@""#).arg(&prog).args(&args)
            .current_dir(&task.cwd)
            .env("PATH", &self.cfg.path_env)
            .env("HOME", &self.cfg.home)
            .env("TERM", "dumb")
            .env("NO_COLOR", "1")
            .envs(self.cfg.extra_env.iter().cloned())
            .envs(adapter.env(&task))
            .stdin(if initial.is_some() { std::process::Stdio::piped() } else { std::process::Stdio::null() })
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::piped())
            .kill_on_drop(false)
            .process_group(0); // grupo próprio: `stop` mata o agente e seus filhos

        let mut child = { let _g = self.rt.enter(); cmd.spawn()? };
        let (ctl_tx, mut ctl_rx) = tokio::sync::mpsc::unbounded_channel::<Ctl>();
        self.sessions.lock().unwrap().insert(session.clone(), Running { pid: child.id(), ctl: ctl_tx });

        let stdout = child.stdout.take().unwrap();
        let stderr = child.stderr.take().unwrap();
        let mut stdin = child.stdin.take();
        let log_path = self.cfg.data_dir.join(format!("{session}.jsonl"));
        let sink = self.sink.clone();
        let sessions = self.sessions.clone();
        let sid = session.clone();
        let (agent_id, prompt_txt, cwd_txt, resume_of) = (agent.to_string(), task.prompt.clone(), task.cwd.clone(), task.resume.clone());
        let (req_model, req_effort) = (task.model.clone(), task.effort.clone());
        let att_names: Vec<String> = task.attachments.iter().map(|a| a.name.clone()).collect();
        let mut mode = task.mode().to_string();

        self.rt.spawn(async move {
            let mut log = tokio::fs::OpenOptions::new().create(true).append(true).open(&log_path).await.ok();
            let seq = AtomicU64::new(0);
            let mut finished = false;
            let mut have_session_id = false;

            let emit = |ev: AgentEvent| {
                let env = Envelope { session: sid.clone(), seq: seq.fetch_add(1, Ordering::Relaxed), ts_ms: now_ms(), event: ev };
                let line = serde_json::to_string(&env).unwrap_or_default();
                sink(line.clone());
                line
            };
            async fn persist(log: &mut Option<tokio::fs::File>, line: &str) {
                if let Some(f) = log.as_mut() {
                    let _ = f.write_all(line.as_bytes()).await;
                    let _ = f.write_all(b"\n").await;
                }
            }
            async fn write_lines(stdin: &mut Option<tokio::process::ChildStdin>, lines: &[String]) {
                if let Some(w) = stdin.as_mut() {
                    for l in lines {
                        if w.write_all(l.as_bytes()).await.is_err() || w.write_all(b"\n").await.is_err() { break; }
                    }
                    let _ = w.flush().await;
                }
            }

            // Primeiro evento: torna o log autossuficiente (replay e retomada)
            {
                let line = emit(AgentEvent::Created { agent: agent_id, prompt: prompt_txt, cwd: cwd_txt, resume_of,
                    model: req_model, effort: req_effort, mode: Some(mode.clone()), attachments: att_names });
                persist(&mut log, &line).await;
                if let Some(f) = log.as_mut() { let _ = f.sync_data().await; }
            }
            write_lines(&mut stdin, &initial.unwrap_or_default()).await;

            // stderr em tarefa separada (só repassa à UI)
            let sink_err = sink.clone();
            let sid_err = sid.clone();
            let last_err = Arc::new(Mutex::new(String::new()));
            let last_err_w = last_err.clone();
            let err_task = tokio::spawn(async move {
                let mut lines = BufReader::new(stderr).lines();
                while let Ok(Some(l)) = lines.next_line().await {
                    if !l.trim().is_empty() { *last_err_w.lock().unwrap() = l.clone(); }
                    let env = Envelope { session: sid_err.clone(), seq: u64::MAX, ts_ms: now_ms(), event: AgentEvent::Stderr { line: l } };
                    sink_err(serde_json::to_string(&env).unwrap_or_default());
                }
            });

            let mut lines = BufReader::new(stdout).lines();
            // Pedidos de permissão aguardando resposta: id → ferramenta
            let mut waiting: HashMap<String, String> = HashMap::new();
            loop {
                let mut out = tokio::select! {
                    l = lines.next_line() => match l {
                        Ok(Some(l)) => protocol.on_line(&l),
                        _ => break,
                    },
                    Some(c) = ctl_rx.recv() => match c {
                        Ctl::Decide(id, d) => { waiting.remove(&id); protocol.on_decision(&id, d) }
                        Ctl::Mode(m) => {
                            mode = m.clone();
                            let mut o = crate::protocol::Out::default();
                            o.events.push(AgentEvent::Mode { mode: m });
                            o
                        }
                    },
                };
                // Pedidos novos: registra; os que o modo atual já permite são aprovados na hora
                for ev in &out.events {
                    if let AgentEvent::PermissionRequest { id, tool, .. } = ev { waiting.insert(id.clone(), tool.clone()); }
                }
                let auto: Vec<String> = waiting.iter().filter(|(_, t)| mode_allows(&mode, t)).map(|(i, _)| i.clone()).collect();
                for id in auto {
                    waiting.remove(&id);
                    let o = protocol.on_decision(&id, crate::protocol::Decision::Allow);
                    out.replies.extend(o.replies);
                    out.events.extend(o.events.into_iter().map(|e| match e {
                        AgentEvent::PermissionResolved { id, .. } => AgentEvent::PermissionResolved { id, decision: "auto".into() },
                        e => e,
                    }));
                }
                for ev in out.events {
                    if let AgentEvent::SessionStarted { .. } = ev {
                        if have_session_id { continue; }
                        have_session_id = true;
                    }
                    if matches!(ev, AgentEvent::Finished { .. }) { finished = true; }
                    let line = emit(ev);
                    persist(&mut log, &line).await;
                }
                write_lines(&mut stdin, &out.replies).await;
                if out.close_stdin { stdin = None; } // EOF: o agente encerra após o turno
            }
            drop(stdin);
            let status = child.wait().await.ok();
            let _ = err_task.await;
            if !finished {
                use std::os::unix::process::ExitStatusExt;
                let signal = status.and_then(|s| s.signal());
                let ev = if signal.is_some() || status.is_none() {
                    // Morte por sinal (ex.: phantom process killer, OOM): candidata a retomada
                    AgentEvent::Killed { signal, exit_code: status.and_then(|s| s.code()) }
                } else if status.map(|s| s.success()).unwrap_or(false) {
                    AgentEvent::Finished { ok: true, summary: None }
                } else {
                    // Saiu sozinho com erro (auth, flag inválida...): falha definitiva, sem retomada
                    let msg = last_err.lock().unwrap().clone();
                    let code = status.and_then(|s| s.code()).unwrap_or(-1);
                    AgentEvent::Finished { ok: false, summary: Some(crate::event::clip(&format!("código {code}: {msg}"), 500)) }
                };
                let line = emit(ev);
                persist(&mut log, &line).await;
            }
            if let Some(f) = log.as_mut() { let _ = f.flush().await; }
            sessions.lock().unwrap().remove(&sid);
            // Sinal para o serviço Android reavaliar WakeLock/foreground.
            sink(format!("{{\"session\":\"{sid}\",\"kind\":\"_ended\"}}"));
        });
        Ok(session)
    }

    /// Catálogo de modelos/esforços lido do próprio CLI (ver models.rs). Bloqueante (até 60 s).
    pub fn list_models(&self, agent: &str, cwd: &str) -> Result<String> {
        let cfg = self.cfg.clone();
        let env = crate::models::Env { path: &cfg.path_env, home: &cfg.home, extra: &cfg.extra_env, cwd };
        Ok(self.rt.block_on(crate::models::list(agent, &env))?.to_string())
    }

    /// Cota oficial do agente lida do CLI (ver quotas.rs). Bloqueante (até 20 s).
    pub fn quota(&self, agent: &str, cwd: &str) -> Result<String> {
        let cfg = self.cfg.clone();
        let env = crate::quotas::Env { path: &cfg.path_env, home: &cfg.home, extra: &cfg.extra_env, cwd };
        Ok(self.rt.block_on(crate::quotas::fetch(agent, &env))?.to_string())
    }

    /// Resposta do usuário a um pedido de permissão ("allow" | "always" | "deny").
    pub fn permission(&self, session: &str, request_id: &str, decision: &str) -> bool {
        let tx = self.sessions.lock().unwrap().get(session).map(|r| r.ctl.clone());
        tx.map(|t| t.send(Ctl::Decide(request_id.to_string(), crate::protocol::Decision::parse(decision))).is_ok()).unwrap_or(false)
    }

    /// Troca o modo de permissões de uma sessão em execução, sem reiniciá-la.
    pub fn set_mode(&self, session: &str, mode: &str) -> bool {
        if !matches!(mode, "ask" | "edits" | "auto") { return false; }
        let tx = self.sessions.lock().unwrap().get(session).map(|r| r.ctl.clone());
        tx.map(|t| t.send(Ctl::Mode(mode.to_string())).is_ok()).unwrap_or(false)
    }

    /// Para uma sessão: SIGTERM no grupo, SIGKILL após 3 s.
    pub fn stop(&self, session: &str) -> bool {
        let pid = self.sessions.lock().unwrap().get(session).and_then(|r| r.pid);
        let Some(pid) = pid else { return false };
        let pgid = -(pid as i32);
        unsafe { libc::kill(pgid, libc::SIGTERM) };
        let sessions = self.sessions.clone();
        let sid = session.to_string();
        self.rt.spawn(async move {
            tokio::time::sleep(std::time::Duration::from_secs(3)).await;
            if sessions.lock().unwrap().contains_key(&sid) {
                unsafe { libc::kill(pgid, libc::SIGKILL) };
            }
        });
        true
    }

    /// Inicia um comando interativo (login oficial de um agente) num PTY, com o ambiente dos agentes
    /// (PATH, hooks, proxy DNS) mais `extra`. Devolve o id ("pty-…").
    pub fn pty_start(&self, argv: &[String], extra: &[(String, String)], cwd: &str) -> Result<String> {
        let id = format!("pty-{}-{}", now_ms(), self.counter.fetch_add(1, Ordering::Relaxed));
        let mut env: Vec<(String, String)> = vec![
            ("PATH".into(), self.cfg.path_env.clone()),
            ("HOME".into(), self.cfg.home.clone()),
            ("TERM".into(), "xterm-256color".into()),
            ("COLORTERM".into(), "truecolor".into()),
        ];
        env.extend(self.cfg.extra_env.iter().cloned());
        for (k, v) in extra {
            env.retain(|(x, _)| x != k);
            env.push((k.clone(), v.clone()));
        }
        self.ptys.spawn(&id, argv, &env, cwd, self.sink.clone())?;
        Ok(id)
    }
    pub fn pty_write(&self, id: &str, data: &str) -> bool { self.ptys.write(id, data) }
    pub fn pty_kill(&self, id: &str) -> bool { self.ptys.kill(id) }

    /// Lê o log de uma sessão (replay após recriação do processo).
    pub fn replay(&self, session: &str) -> Vec<String> {
        let p = self.cfg.data_dir.join(format!("{session}.jsonl"));
        std::fs::read_to_string(p).map(|s| s.lines().map(String::from).collect()).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::mode_allows;
    #[test]
    fn permission_modes() {
        assert!(!mode_allows("ask", "Edit") && !mode_allows("ask", "Bash"));
        assert!(mode_allows("edits", "Edit") && mode_allows("edits", "write") && mode_allows("edits", "MultiEdit"));
        assert!(!mode_allows("edits", "Bash") && !mode_allows("edits", "webfetch"));
        assert!(mode_allows("auto", "Bash") && mode_allows("auto", "anything"));
    }
}
