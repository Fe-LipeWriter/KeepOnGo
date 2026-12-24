// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Ponte JNI mínima com `dev.keepongo.core.NativeCore`.
use crate::adapters::TaskSpec;
use crate::supervisor::{Config, Supervisor};
use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::{jboolean, jint, jstring};
use jni::{JNIEnv, JavaVM};
use once_cell::sync::OnceCell;
use std::sync::Arc;

static SUP: OnceCell<Supervisor> = OnceCell::new();

fn js(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(Into::into).unwrap_or_default()
}

/// init(dataDir, path, home, extraEnv "K=V\nK=V", listener) — listener.onEvent(String) é chamado de threads do Rust.
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_init(
    mut env: JNIEnv, _c: JClass, data_dir: JString, path: JString, home: JString, extra: JString, listener: JObject,
) {
    let extra_env = js(&mut env, &extra).lines()
        .filter_map(|l| l.split_once('=').map(|(k, v)| (k.to_string(), v.to_string())))
        .collect();
    let vm: JavaVM = env.get_java_vm().expect("vm");
    let cb: GlobalRef = env.new_global_ref(listener).expect("ref");
    let cfg = Config {
        data_dir: js(&mut env, &data_dir).into(),
        path_env: js(&mut env, &path),
        home: js(&mut env, &home),
        extra_env,
    };
    let vm = Arc::new(vm);
    let sink = Arc::new(move |line: String| {
        if let Ok(mut e) = vm.attach_current_thread_as_daemon() {
            if let Ok(s) = e.new_string(line) {
                let _ = e.call_method(cb.as_obj(), "onEvent", "(Ljava/lang/String;)V", &[JValue::Object(&s)]);
            }
        }
    });
    let _ = SUP.set(Supervisor::new(cfg, sink).expect("supervisor"));
}

/// start(agent, prompt, cwd, resume?, mode "ask|edits|auto", model?, effort?, attachments?) -> sessionId ou "error:<msg>"
/// attachments: linhas "caminho\tnome\ttipo\ttamanho".
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_start(
    mut env: JNIEnv, _c: JClass, agent: JString, prompt: JString, cwd: JString, resume: JString, mode: JString, model: JString, effort: JString,
    attachments: JString,
) -> jstring {
    let opt = |env: &mut JNIEnv, s: &JString| if s.is_null() { None } else { Some(js(env, s)).filter(|x| !x.is_empty()) };
    let resume = opt(&mut env, &resume);
    let model = opt(&mut env, &model);
    let effort = opt(&mut env, &effort);
    let mode = js(&mut env, &mode);
    let task = TaskSpec { prompt: js(&mut env, &prompt), cwd: js(&mut env, &cwd), resume,
        auto_approve_edits: mode != "ask", permission: mode, model, effort, extra_args: vec![],
        attachments: opt(&mut env, &attachments).map(|s| crate::attach::parse(&s)).unwrap_or_default() };
    let agent = js(&mut env, &agent);
    let res = match SUP.get() {
        Some(s) => s.start(&agent, task).unwrap_or_else(|e| format!("error:{e}")),
        None => "error:not initialized".into(),
    };
    env.new_string(res).unwrap().into_raw()
}

/// permission(session, requestId, decision "allow|always|deny")
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_permission(
    mut env: JNIEnv, _c: JClass, session: JString, request: JString, decision: JString,
) -> jboolean {
    let (s, r, d) = (js(&mut env, &session), js(&mut env, &request), js(&mut env, &decision));
    SUP.get().map(|sup| sup.permission(&s, &r, &d)).unwrap_or(false) as jboolean
}

/// setMode(session, "ask|edits|auto"): vale na hora para pedidos pendentes e futuros, sem reiniciar.
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_setMode(mut env: JNIEnv, _c: JClass, session: JString, mode: JString) -> jboolean {
    let (s, m) = (js(&mut env, &session), js(&mut env, &mode));
    SUP.get().map(|sup| sup.set_mode(&s, &m)).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_stop(mut env: JNIEnv, _c: JClass, session: JString) -> jboolean {
    let s = js(&mut env, &session);
    SUP.get().map(|sup| sup.stop(&s)).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_runningCount(_env: JNIEnv, _c: JClass) -> jint {
    SUP.get().map(|s| s.running_count() as jint).unwrap_or(0)
}

/// installDeb(debPath, prefix, home) -> "ok:<arquivos>" ou "error:<msg>"
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_installDeb(
    mut env: JNIEnv, _c: JClass, deb: JString, prefix: JString, home: JString,
) -> jstring {
    let (deb, prefix, home) = (js(&mut env, &deb), js(&mut env, &prefix), js(&mut env, &home));
    let rel = crate::pkg::Relocation { prefix: &prefix, home: &home };
    let res = match crate::pkg::install_deb(std::path::Path::new(&deb), &rel) {
        Ok(files) => format!("ok:{}", files.len()),
        Err(e) => format!("error:{e:#}"),
    };
    env.new_string(res).unwrap().into_raw()
}

/// ptyStart(argv separado por '\u0000', extraEnv "K=V\n…", cwd) -> id ou "error:<msg>"
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_ptyStart(
    mut env: JNIEnv, _c: JClass, argv: JString, extra: JString, cwd: JString,
) -> jstring {
    let argv: Vec<String> = js(&mut env, &argv).split('\0').filter(|s| !s.is_empty()).map(String::from).collect();
    let extra: Vec<(String, String)> = js(&mut env, &extra).lines()
        .filter_map(|l| l.split_once('=').map(|(k, v)| (k.to_string(), v.to_string()))).collect();
    let cwd = js(&mut env, &cwd);
    let res = match SUP.get() {
        Some(s) => s.pty_start(&argv, &extra, &cwd).unwrap_or_else(|e| format!("error:{e}")),
        None => "error:not initialized".into(),
    };
    env.new_string(res).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_ptyWrite(mut env: JNIEnv, _c: JClass, id: JString, data: JString) -> jboolean {
    let (id, data) = (js(&mut env, &id), js(&mut env, &data));
    SUP.get().map(|s| s.pty_write(&id, &data)).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_ptyKill(mut env: JNIEnv, _c: JClass, id: JString) -> jboolean {
    let id = js(&mut env, &id);
    SUP.get().map(|s| s.pty_kill(&id)).unwrap_or(false) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_ptyResize(mut env: JNIEnv, _c: JClass, id: JString, rows: jni::sys::jint, cols: jni::sys::jint) -> jboolean {
    let id = js(&mut env, &id);
    SUP.get().map(|s| s.pty_resize(&id, rows.clamp(2, 1000) as u16, cols.clamp(10, 1000) as u16)).unwrap_or(false) as jboolean
}

/// Modo de entrada: 1 eco normal, 0 secreto (senha: eco desligado), 2 tela cheia, -1 desconhecido.
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_ptyMode(mut env: JNIEnv, _c: JClass, id: JString) -> jni::sys::jint {
    let id = js(&mut env, &id);
    SUP.get().map(|s| s.pty_mode(&id)).unwrap_or(-1)
}

/// models(agent, cwd) -> JSON [{"id","name"}] ou "error:<msg>" (bloqueante; chamar em thread de fundo)
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_models(mut env: JNIEnv, _c: JClass, agent: JString, cwd: JString) -> jstring {
    let (a, c) = (js(&mut env, &agent), js(&mut env, &cwd));
    let res = match SUP.get() {
        Some(s) => s.list_models(&a, &c).unwrap_or_else(|e| format!("error:{e}")),
        None => "error:not initialized".into(),
    };
    env.new_string(res).unwrap().into_raw()
}

/// quota(agent, cwd) -> JSON normalizado de cota ou "error:<msg>" (bloqueante; chamar em thread de fundo)
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_quota(mut env: JNIEnv, _c: JClass, agent: JString, cwd: JString) -> jstring {
    let (a, c) = (js(&mut env, &agent), js(&mut env, &cwd));
    let res = match SUP.get() {
        Some(s) => s.quota(&a, &c).unwrap_or_else(|e| format!("error:{e}")),
        None => "error:not initialized".into(),
    };
    env.new_string(res).unwrap().into_raw()
}

/// verifyRepo(prefix, inReleasePath, packagesPath) -> "ok" ou "error:<msg>"
#[no_mangle]
pub extern "system" fn Java_dev_keepongo_core_NativeCore_verifyRepo(
    mut env: JNIEnv, _c: JClass, prefix: JString, inrelease: JString, packages: JString,
) -> jstring {
    let (p, i, k) = (js(&mut env, &prefix), js(&mut env, &inrelease), js(&mut env, &packages));
    let res = match crate::trust::verify_repo(&p, std::path::Path::new(&i), std::path::Path::new(&k)) {
        Ok(()) => "ok".into(),
        Err(e) => format!("error:{e:#}"),
    };
    env.new_string(res).unwrap().into_raw()
}
