// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Inventário REAL do ambiente instalado (aba Ferramentas e `pkg inventory --json`).
//!
//! Não é um catálogo: lista o que de fato está no prefixo, qualquer que seja a origem —
//! preparo inicial do app, agentes, comandos `pkg`/`npm`/`pip` executados pelo usuário ou pelos
//! próprios agentes. Para cada item: nome, versão, origem, espaço ocupado, papel e quem depende dele.
//! Componentes essenciais (runtime base e agentes) são protegidos contra remoção.
use crate::toolbox::{parse_index, resolve, Pkg};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};

/// Runtime base instalado pelo app (mesma lista de `Bootstrap.BASE` no Kotlin; verificado em teste).
pub const ESSENTIAL_BASE: &[&str] = &[
    "dash", "bash", "coreutils", "git", "nodejs-lts", "npm", "ripgrep", "findutils", "grep", "sed",
    "diffutils", "less", "procps", "ca-certificates", "openssh", "curl", "tar", "gzip",
];

/// Pacotes npm dos agentes suportados (gerenciados na aba Agentes, não removíveis aqui).
pub const AGENT_NPM: &[(&str, &str)] = &[
    ("@anthropic-ai/claude-code-linux-arm64-musl", "Claude Code"),
    ("@openai/codex", "Codex"),
    ("opencode-linux-arm64-musl", "OpenCode"),
];

/// Módulos npm globais que pertencem ao runtime base.
pub const NPM_BASE: &[&str] = &["npm", "corepack"];

#[derive(Serialize, Debug, Clone, PartialEq)]
pub struct Item {
    pub name: String,
    pub version: String,
    /// "termux" | "npm" | "pip" | "agent"
    pub origin: String,
    /// "base" | "agent" | "dependency" | "added"
    pub role: String,
    pub size_bytes: Option<u64>,
    /// Tamanho estimado pelo índice (pacote sem lista de arquivos registrada).
    pub size_estimated: bool,
    pub essential: bool,
    pub removable: bool,
    pub required_by: Vec<String>,
}

/// Soma o tamanho de uma árvore sem seguir links simbólicos.
pub fn dir_size(p: &Path) -> u64 {
    let Ok(m) = fs::symlink_metadata(p) else { return 0 };
    if m.file_type().is_symlink() { return 0; }
    if m.is_file() { return m.len(); }
    fs::read_dir(p).map(|rd| rd.flatten().map(|e| dir_size(&e.path())).sum()).unwrap_or(0)
}

/// Pacotes essenciais = base + todas as dependências (fecho transitivo pelo índice).
pub fn essential_set(idx: &HashMap<String, Pkg>) -> BTreeSet<String> {
    let base: Vec<String> = ESSENTIAL_BASE.iter().map(|s| s.to_string()).collect();
    let (order, _) = resolve(idx, &base);
    order.into_iter().map(|p| p.name).chain(base).collect()
}

/// Para cada pacote instalado, os pacotes instalados que dependem dele diretamente.
pub fn reverse_deps(idx: &HashMap<String, Pkg>, installed: &BTreeMap<String, String>) -> HashMap<String, Vec<String>> {
    let mut rev: HashMap<String, Vec<String>> = HashMap::new();
    for name in installed.keys() {
        if let Some(p) = idx.get(name) {
            for d in &p.depends {
                // `Provides`: o índice mapeia apelidos para o pacote real
                let real = idx.get(d).map(|x| x.name.clone()).unwrap_or_else(|| d.clone());
                if real != *name && installed.contains_key(&real) {
                    let v = rev.entry(real).or_default();
                    if !v.contains(name) { v.push(name.clone()); }
                }
            }
        }
    }
    for v in rev.values_mut() { v.sort(); }
    rev
}

/// Lê `Name`/`Version` de um `.dist-info/METADATA`.
pub fn parse_metadata(text: &str) -> Option<(String, String)> {
    let mut name = None; let mut ver = None;
    for l in text.lines() {
        if l.is_empty() { break; }
        if let Some(v) = l.strip_prefix("Name: ") { name = Some(v.trim().to_string()); }
        if let Some(v) = l.strip_prefix("Version: ") { ver = Some(v.trim().to_string()); }
    }
    Some((name?, ver.unwrap_or_default()))
}

/// Soma a terceira coluna (tamanho) de um `RECORD` do pip.
pub fn record_size(text: &str) -> u64 {
    text.lines().filter_map(|l| l.rsplit(',').next()?.trim().parse::<u64>().ok()).sum()
}

pub struct Scan<'a> {
    pub prefix: &'a Path,
    pub state_dir: &'a Path,
}

impl Scan<'_> {
    fn owned_files(&self) -> HashSet<String> {
        let mut s = HashSet::new();
        if let Ok(rd) = fs::read_dir(self.state_dir.join("files")) {
            for e in rd.flatten() {
                if let Ok(t) = fs::read_to_string(e.path()) { s.extend(t.lines().map(String::from)); }
            }
        }
        s
    }

    fn installed(&self) -> BTreeMap<String, String> {
        fs::read_to_string(self.state_dir.join("installed")).unwrap_or_default().lines()
            .filter_map(|l| l.split_once('=')).map(|(a, b)| (a.to_string(), b.to_string())).collect()
    }

    /// Índice já autenticado e em cache (nunca baixa nada daqui).
    fn cached_index(&self) -> HashMap<String, Pkg> {
        fs::read_to_string(self.state_dir.join("Packages")).map(|t| parse_index(&t)).unwrap_or_default()
    }

    pub fn termux(&self) -> Vec<Item> {
        let installed = self.installed();
        let idx = self.cached_index();
        let essential = essential_set(&idx);
        let rev = reverse_deps(&idx, &installed);
        installed.iter().map(|(name, ver)| {
            let list = self.state_dir.join("files").join(format!("{name}.list"));
            let (size, est) = match fs::read_to_string(&list) {
                Ok(t) => (Some(t.lines().filter_map(|f| fs::symlink_metadata(f).ok()).filter(|m| m.is_file()).map(|m| m.len()).sum()), false),
                Err(_) => (idx.get(name).map(|p| p.size_kb * 1024).filter(|s| *s > 0), true),
            };
            let ess = essential.contains(name) || ESSENTIAL_BASE.contains(&name.as_str());
            let req = rev.get(name).cloned().unwrap_or_default();
            Item {
                name: name.clone(), version: ver.clone(), origin: "termux".into(),
                role: if ess { "base" } else if req.is_empty() { "added" } else { "dependency" }.into(),
                size_bytes: size, size_estimated: est, essential: ess, removable: !ess, required_by: req,
            }
        }).collect()
    }

    pub fn npm(&self, owned: &HashSet<String>) -> Vec<Item> {
        let nm = self.prefix.join("lib/node_modules");
        let mut dirs: Vec<(String, PathBuf)> = vec![];
        if let Ok(rd) = fs::read_dir(&nm) {
            for e in rd.flatten() {
                let n = e.file_name().to_string_lossy().to_string();
                if n.starts_with('.') { continue; }
                if n.starts_with('@') {
                    if let Ok(sub) = fs::read_dir(e.path()) {
                        for s in sub.flatten() { dirs.push((format!("{n}/{}", s.file_name().to_string_lossy()), s.path())); }
                    }
                } else { dirs.push((n, e.path())); }
            }
        }
        dirs.sort();
        dirs.into_iter().filter_map(|(name, path)| {
            let pj = path.join("package.json");
            // Módulos que vieram dentro de um pacote Termux (npm, corepack) pertencem a ele
            if owned.contains(&pj.to_string_lossy().to_string()) { return None; }
            let ver = fs::read_to_string(&pj).ok()
                .and_then(|t| serde_json::from_str::<serde_json::Value>(&t).ok())
                .and_then(|v| v["version"].as_str().map(String::from)).unwrap_or_default();
            let agent = AGENT_NPM.iter().any(|(p, _)| *p == name);
            // npm e corepack fazem parte do runtime base (nodejs-lts/npm), mesmo sem lista de arquivos
            let base = NPM_BASE.contains(&name.as_str());
            Some(Item {
                name, version: ver, origin: if agent { "agent" } else { "npm" }.into(),
                role: if agent { "agent" } else if base { "base" } else { "added" }.into(),
                size_bytes: Some(dir_size(&path)), size_estimated: false,
                essential: agent || base, removable: !(agent || base), required_by: vec![],
            })
        }).collect()
    }

    pub fn pip(&self, owned: &HashSet<String>) -> Vec<Item> {
        let mut out = vec![];
        let Ok(rd) = fs::read_dir(self.prefix.join("lib")) else { return out };
        for py in rd.flatten().filter(|e| e.file_name().to_string_lossy().starts_with("python3")) {
            let sp = py.path().join("site-packages");
            let Ok(sd) = fs::read_dir(&sp) else { continue };
            let mut v: Vec<_> = sd.flatten().filter(|e| e.file_name().to_string_lossy().ends_with(".dist-info")).collect();
            v.sort_by_key(|e| e.file_name());
            for d in v {
                let meta = d.path().join("METADATA");
                if owned.contains(&meta.to_string_lossy().to_string()) { continue; } // veio de um pacote Termux
                let Some((name, ver)) = fs::read_to_string(&meta).ok().and_then(|t| parse_metadata(&t)) else { continue };
                let size = fs::read_to_string(d.path().join("RECORD")).ok().map(|t| record_size(&t));
                out.push(Item {
                    name, version: ver, origin: "pip".into(), role: "added".into(),
                    size_bytes: size, size_estimated: false, essential: false, removable: true, required_by: vec![],
                });
            }
        }
        out
    }

    pub fn antigravity(&self) -> Option<Item> {
        let d = self.prefix.join("opt/antigravity");
        if !d.is_dir() { return None; }
        let ver = ["VERSION", "version", "version.txt"].iter()
            .find_map(|f| fs::read_to_string(d.join(f)).ok()).map(|s| s.trim().to_string()).unwrap_or_default();
        Some(Item {
            name: "antigravity".into(), version: ver, origin: "agent".into(), role: "agent".into(),
            size_bytes: Some(dir_size(&d)), size_estimated: false, essential: true, removable: false, required_by: vec![],
        })
    }

    pub fn all(&self) -> Vec<Item> {
        let owned = self.owned_files();
        let mut v = self.termux();
        v.extend(self.npm(&owned));
        v.extend(self.pip(&owned));
        v.extend(self.antigravity());
        v
    }
}

/// Motivo para recusar a remoção de um pacote Termux (sem `--force`), ou `None` se for seguro.
pub fn removal_block(item: &Item) -> Option<String> {
    if item.essential { return Some(format!("{} é essencial ao funcionamento do KeepOnGo", item.name)); }
    if !item.required_by.is_empty() {
        return Some(format!("{} é usado por: {}", item.name, item.required_by.join(", ")));
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn idx(entries: &[(&str, &[&str])]) -> HashMap<String, Pkg> {
        let text: String = entries.iter().map(|(n, d)| format!(
            "Package: {n}\nVersion: 1\nFilename: pool/{n}.deb\nSHA256: 00\nSize: 10\nInstalled-Size: 4\nDepends: {}\n\n", d.join(", "))).collect();
        parse_index(&text)
    }

    #[test]
    fn essential_closure_and_reverse_deps() {
        let i = idx(&[("bash", &["libandroid-support"]), ("libandroid-support", &[]), ("python", &["libffi"]),
                      ("libffi", &[]), ("dash", &[]), ("jq", &[])]);
        let e = essential_set(&i);
        assert!(e.contains("bash") && e.contains("libandroid-support"), "dependências da base são essenciais");
        assert!(!e.contains("python"));
        let inst: BTreeMap<String, String> = ["bash", "libandroid-support", "python", "libffi", "jq"].iter().map(|s| (s.to_string(), "1".into())).collect();
        let r = reverse_deps(&i, &inst);
        assert_eq!(r.get("libffi"), Some(&vec!["python".to_string()]));
        assert!(r.get("jq").is_none());
    }

    #[test]
    fn scan_real_tree_with_sizes_owners_and_protection() {
        let root = std::env::temp_dir().join(format!("kog-inv-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let pfx = root.join("usr"); let st = pfx.join("var/lib/kogpkg");
        fs::create_dir_all(st.join("files")).unwrap();
        fs::write(st.join("Packages"), "Package: bash\nVersion: 5\nFilename: b.deb\nDepends: \n\nPackage: python\nVersion: 3\nFilename: p.deb\nDepends: libffi\n\nPackage: libffi\nVersion: 3\nFilename: f.deb\nInstalled-Size: 7\n\n").unwrap();
        fs::write(st.join("installed"), "bash=5\npython=3\nlibffi=3").unwrap();
        let pybin = pfx.join("bin/python3"); fs::create_dir_all(pybin.parent().unwrap()).unwrap();
        fs::write(&pybin, vec![0u8; 1000]).unwrap();
        // pacote Termux python é dono do pip empacotado e de node_modules/npm
        let nm = pfx.join("lib/node_modules");
        for (p, v) in [("npm", "11.0.0"), ("@openai/codex", "0.179.0"), ("typescript", "5.9.0")] {
            fs::create_dir_all(nm.join(p)).unwrap();
            fs::write(nm.join(p).join("package.json"), format!("{{\"name\":\"{p}\",\"version\":\"{v}\"}}")).unwrap();
            fs::write(nm.join(p).join("index.js"), vec![b'x'; 300]).unwrap();
        }
        let sp = pfx.join("lib/python3.14/site-packages");
        for (n, owned) in [("pip-25.0", true), ("requests-2.32.0", false)] {
            let d = sp.join(format!("{n}.dist-info")); fs::create_dir_all(&d).unwrap();
            let (name, ver) = n.split_once('-').unwrap();
            fs::write(d.join("METADATA"), format!("Metadata-Version: 2.1\nName: {name}\nVersion: {ver}\n\nbody")).unwrap();
            fs::write(d.join("RECORD"), format!("{name}/__init__.py,sha256=x,120\n{name}/a.py,sha256=y,80\n{n}.dist-info/RECORD,,\n")).unwrap();
            if owned { fs::write(st.join("files/python.list"), format!("{}\n{}", pybin.display(), d.join("METADATA").display())).unwrap(); }
        }
        fs::write(st.join("files/npm-owner.list"), nm.join("npm/package.json").display().to_string()).unwrap();

        let all = Scan { prefix: &pfx, state_dir: &st }.all();
        let get = |n: &str| all.iter().find(|i| i.name == n).cloned();
        let bash = get("bash").unwrap();
        assert!(bash.essential && !bash.removable && bash.role == "base");
        let py = get("python").unwrap();
        let meta_len = fs::metadata(sp.join("pip-25.0.dist-info/METADATA")).unwrap().len();
        assert_eq!(py.size_bytes, Some(1000 + meta_len), "soma dos arquivos registrados do pacote"); assert!(!py.size_estimated && py.removable);
        let ffi = get("libffi").unwrap();
        assert_eq!(ffi.required_by, vec!["python"]); assert_eq!(ffi.role, "dependency");
        assert!(ffi.size_estimated && ffi.size_bytes == Some(7 * 1024));
        assert!(removal_block(&ffi).unwrap().contains("python"));
        assert!(removal_block(&bash).is_some() && removal_block(&py).is_none());
        assert!(get("npm").is_none(), "módulo de um pacote Termux não é listado em duplicidade");
        // corepack sem dono registrado (base instalada sem lista) continua protegido
        fs::create_dir_all(nm.join("corepack")).unwrap();
        fs::write(nm.join("corepack/package.json"), "{\"version\":\"0.37.0\"}").unwrap();
        let cp = Scan { prefix: &pfx, state_dir: &st }.all().into_iter().find(|i| i.name == "corepack").unwrap();
        assert!(cp.essential && !cp.removable && cp.role == "base");
        let codex = get("@openai/codex").unwrap();
        assert!(codex.essential && codex.origin == "agent" && !codex.removable);
        let ts = get("typescript").unwrap();
        assert_eq!((ts.origin.as_str(), ts.version.as_str(), ts.removable), ("npm", "5.9.0", true));
        assert!(ts.size_bytes.unwrap() >= 300);
        assert!(get("pip").is_none());
        let rq = get("requests").unwrap();
        assert_eq!((rq.origin.as_str(), rq.version.as_str(), rq.size_bytes), ("pip", "2.32.0", Some(200)));
        let _ = fs::remove_dir_all(&root);
    }
}
