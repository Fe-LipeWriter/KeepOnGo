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
use std::os::fd::{FromRawFd, RawFd};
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

    pub fn kill(&self, id: &str) -> bool {
        let pid = self.0.lock().unwrap().get(id).map(|p| p.pid);
        match pid {
            Some(pid) => unsafe { libc::kill(-pid, libc::SIGKILL) == 0 || libc::kill(pid, libc::SIGKILL) == 0 },
            None => false,
        }
    }
}
