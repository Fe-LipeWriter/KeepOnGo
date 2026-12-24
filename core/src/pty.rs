// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Pseudo-terminais para os fluxos de login OFICIAIS dos agentes (`claude auth login`,
//! `codex login`, `gemini`, `opencode auth login`). Gemini e OpenCode só fazem login com um TTY;
//! os demais leem o código colado pelo stdin. A saída vai para a UI pelo mesmo sink dos agentes.
use anyhow::{bail, Result};
use std::collections::HashMap;
use std::ffi::CString;
use std::fs::File;
use std::io::{Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, RawFd};
use std::sync::{Arc, Mutex};

pub struct Pty {
    pub pid: i32,
    master: File,
}

#[derive(Default, Clone)]
pub struct PtyTable(Arc<Mutex<HashMap<String, Pty>>>);

fn json_str(s: &str) -> String {
    serde_json::to_string(s).unwrap_or_else(|_| "\"\"".into())
}

impl PtyTable {
    /// Inicia `argv` num PTY novo (sessão própria, TTY controlador) via `/system/bin/sh`,
    /// para herdar o hook kogexec. Saída: eventos `{"session":id,"kind":"pty","data":...}`.
    pub fn spawn(&self, id: &str, argv: &[String], env: &[(String, String)], cwd: &str,
                 sink: Arc<dyn Fn(String) + Send + Sync>) -> Result<i32> {
        if argv.is_empty() { bail!("comando vazio"); }
        let (mut master, mut slave): (RawFd, RawFd) = (-1, -1);
        let ws = libc::winsize { ws_row: 40, ws_col: 80, ws_xpixel: 0, ws_ypixel: 0 };
        if unsafe { libc::openpty(&mut master, &mut slave, std::ptr::null_mut(), std::ptr::null(), &ws) } != 0 {
            bail!("openpty falhou");
        }
        // Prepara tudo antes do fork (no filho só chamadas async-signal-safe)
        let sh = if cfg!(target_os = "android") { "/system/bin/sh" } else { "/bin/sh" };
        let mut args: Vec<CString> = vec![CString::new(sh)?, CString::new("-c")?, CString::new(r#"exec "$0" "$@""#)?];
        for a in argv { args.push(CString::new(a.as_str())?); }
        let mut argp: Vec<*const libc::c_char> = args.iter().map(|c| c.as_ptr()).collect();
        argp.push(std::ptr::null());
        let envs: Vec<CString> = env.iter().filter_map(|(k, v)| CString::new(format!("{k}={v}")).ok()).collect();
        let mut envp: Vec<*const libc::c_char> = envs.iter().map(|c| c.as_ptr()).collect();
        envp.push(std::ptr::null());
        let cwd_c = CString::new(cwd)?;
        let sh_c = CString::new(sh)?;

        let pid = unsafe { libc::fork() };
        if pid < 0 { bail!("fork falhou"); }
        if pid == 0 {
            unsafe {
                libc::setsid();
                libc::ioctl(slave, libc::TIOCSCTTY as _, 0);
                libc::dup2(slave, 0); libc::dup2(slave, 1); libc::dup2(slave, 2);
                if slave > 2 { libc::close(slave); }
                libc::close(master);
                libc::chdir(cwd_c.as_ptr());
                libc::execve(sh_c.as_ptr(), argp.as_ptr(), envp.as_ptr());
                libc::_exit(127);
            }
        }
        unsafe { libc::close(slave) };
        let master_file = unsafe { File::from_raw_fd(master) };
        let mut reader = master_file.try_clone()?;
        self.0.lock().unwrap().insert(id.to_string(), Pty { pid, master: master_file });

        let table = self.clone();
        let sid = id.to_string();
        std::thread::Builder::new().name(format!("pty-{id}")).spawn(move || {
            let mut buf = [0u8; 8192];
            let mut pending: Vec<u8> = vec![];
            loop {
                match reader.read(&mut buf) {
                    Ok(0) | Err(_) => break, // EIO quando o filho fecha o terminal
                    Ok(n) => {
                        pending.extend_from_slice(&buf[..n]);
                        // Não corta caracteres UTF-8 ao meio
                        let valid = match std::str::from_utf8(&pending) {
                            Ok(_) => pending.len(),
                            Err(e) => e.valid_up_to(),
                        };
                        if valid > 0 {
                            let text = String::from_utf8_lossy(&pending[..valid]).into_owned();
                            pending.drain(..valid);
                            sink(format!("{{\"session\":{},\"kind\":\"pty\",\"data\":{}}}", json_str(&sid), json_str(&text)));
                        }
                    }
                }
            }
            let mut status = 0;
            unsafe { libc::waitpid(pid, &mut status, 0) };
            let code = if libc::WIFEXITED(status) { libc::WEXITSTATUS(status) } else { -1 };
            table.0.lock().unwrap().remove(&sid);
            sink(format!("{{\"session\":{},\"kind\":\"pty_exit\",\"code\":{code}}}", json_str(&sid)));
        })?;
        Ok(pid)
    }

    pub fn write(&self, id: &str, data: &str) -> bool {
        let mut t = self.0.lock().unwrap();
        match t.get_mut(id) {
            Some(p) => p.master.write_all(data.as_bytes()).and_then(|_| p.master.flush()).is_ok(),
            None => false,
        }
    }

    /// Ajusta o tamanho da janela do terminal (o kernel envia SIGWINCH ao grupo em primeiro plano).
    pub fn resize(&self, id: &str, rows: u16, cols: u16) -> bool {
        let t = self.0.lock().unwrap();
        let Some(p) = t.get(id) else { return false };
        let ws = libc::winsize { ws_row: rows.max(2), ws_col: cols.max(10), ws_xpixel: 0, ws_ypixel: 0 };
        unsafe { libc::ioctl(p.master.as_raw_fd(), libc::TIOCSWINSZ as _, &ws) == 0 }
    }

    /// Modo de entrada do terminal, lido dos termios do lado escravo (no Linux, TCGETS no mestre
    /// consulta o escravo): `MODE_SECRET` = eco desligado em modo canônico (prompt de senha),
    /// `MODE_RAW` = não canônico (programas de tela cheia), `MODE_ECHO` = normal, `-1` = desconhecido.
    pub fn input_mode(&self, id: &str) -> i32 {
        let t = self.0.lock().unwrap();
        let Some(p) = t.get(id) else { return -1 };
        let mut tio: libc::termios = unsafe { std::mem::zeroed() };
        if unsafe { libc::tcgetattr(p.master.as_raw_fd(), &mut tio) } != 0 { return -1; }
        classify(tio.c_lflag)
    }

    pub fn kill(&self, id: &str) -> bool {
        let pid = self.0.lock().unwrap().get(id).map(|p| p.pid);
        match pid {
            Some(pid) => unsafe { libc::kill(-pid, libc::SIGKILL) == 0 || libc::kill(pid, libc::SIGKILL) == 0 },
            None => false,
        }
    }
}

pub const MODE_ECHO: i32 = 1;
pub const MODE_SECRET: i32 = 0;
pub const MODE_RAW: i32 = 2;

/// Classifica `c_lflag`: sem ICANON = tela cheia/raw; ICANON sem ECHO = entrada secreta (senha).
pub fn classify(lflag: libc::tcflag_t) -> i32 {
    if lflag & libc::ICANON == 0 { MODE_RAW } else if lflag & libc::ECHO == 0 { MODE_SECRET } else { MODE_ECHO }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::time::{Duration, Instant};

    #[test]
    fn classify_modes() {
        assert_eq!(classify(libc::ICANON | libc::ECHO), MODE_ECHO);
        assert_eq!(classify(libc::ICANON), MODE_SECRET);
        assert_eq!(classify(libc::ECHO), MODE_RAW);
        assert_eq!(classify(0), MODE_RAW);
    }

    /// PTY real: entrada interativa, eco desligado detectado (senha), resize e Ctrl+C.
    #[test]
    fn real_pty_interactive_secret_resize_and_interrupt() {
        let (tx, rx) = mpsc::channel::<String>();
        let tx = Mutex::new(tx);
        let sink: Arc<dyn Fn(String) + Send + Sync> = Arc::new(move |e| { let _ = tx.lock().unwrap().send(e); });
        let t = PtyTable::default();
        let script = "stty -echo; printf 'pass:'; read s; stty echo; echo; echo got-${#s}; stty size; \
                      printf 'ready\\n'; trap 'echo INT; exit 7' INT; while :; do sleep 0.05; done";
        let env = vec![("PATH".to_string(), std::env::var("PATH").unwrap_or_default())];
        t.spawn("t1", &["sh".into(), "-c".into(), script.into()], &env, "/", sink).unwrap();
        let mut out = String::new();
        let wait = |out: &mut String, pat: &str| {
            let end = Instant::now() + Duration::from_secs(10);
            while !out.contains(pat) && Instant::now() < end {
                if let Ok(e) = rx.recv_timeout(Duration::from_millis(100)) {
                    let v: serde_json::Value = serde_json::from_str(&e).unwrap();
                    if let Some(d) = v["data"].as_str() { out.push_str(d); }
                    if v["kind"] == "pty_exit" { out.push_str(&format!("<exit {}>", v["code"])); }
                }
            }
            out.contains(pat)
        };
        assert!(wait(&mut out, "pass:"), "prompt: {out}");
        assert_eq!(t.input_mode("t1"), MODE_SECRET, "eco desligado deve ser detectado");
        assert!(t.resize("t1", 33, 101));
        assert!(t.write("t1", "hunter2\n"));
        assert!(wait(&mut out, "got-7"), "leitura: {out}");
        assert!(!out.contains("hunter2"), "a senha não pode ecoar");
        assert!(wait(&mut out, "33 101"), "resize: {out}");
        assert!(wait(&mut out, "ready"));
        assert_eq!(t.input_mode("t1"), MODE_ECHO);
        assert!(t.write("t1", "\u{3}"), "Ctrl+C");
        assert!(wait(&mut out, "<exit 7>"), "SIGINT via PTY: {out}");
    }
}
