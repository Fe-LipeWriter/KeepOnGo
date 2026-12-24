// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Gerenciador de ferramentas sob demanda (o "pkg" do KeepOnGo).
//!
//! Mesma lógica para a interface (JNI) e para os agentes (comando `pkg` no PATH):
//! índice do repositório Termux → resolução de dependências → download (curl do prefixo)
//! → instalação relocada (pkg.rs). Nada é embutido no APK: linguagens e compiladores
//! entram só quando um projeto precisa, e podem ser removidos depois.
use crate::pkg::{install_deb, Relocation};
use anyhow::{bail, Context, Result};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

pub const REPO: &str = "https://packages.termux.dev/apt/termux-main/";
const INDEX_TTL_SECS: u64 = 24 * 3600;

/// Conjuntos prontos (id, nome, pacotes, comando de verificação).
pub const PACKS: &[(&str, &str, &[&str], &str)] = &[
    ("git", "Git e SSH", &["git", "openssh"], "git --version"),
    ("node", "Node.js e npm", &["nodejs-lts", "npm"], "node --version"),
    ("python", "Python 3 e pip", &["python", "python-pip", "python-ensurepip-wheels"], "python3 --version"),
    ("c", "C/C++ (clang, make, cmake, ninja)", &["clang", "make", "cmake", "ninja", "pkg-config"], "clang --version"),
    ("rust", "Rust (rustc e cargo)", &["rust", "clang", "make"], "cargo --version"),
    ("go", "Go", &["golang"], "go version"),
    ("java", "Java 21 (OpenJDK)", &["openjdk-21"], "java -version"),
    ("kotlin", "Kotlin", &["kotlin", "openjdk-21"], "kotlinc -version"),
    ("android", "Build de APK (d8, aapt2, apksigner)", &["openjdk-21", "kotlin", "d8", "aapt2", "apksigner", "zip", "unzip"], "aapt2 version"),
    ("ruby", "Ruby", &["ruby"], "ruby --version"),
    ("php", "PHP", &["php"], "php --version"),
    ("utils", "Utilitários (curl, jq, zip, rsync, sqlite)", &["curl", "wget", "jq", "zip", "unzip", "rsync", "sqlite", "patch", "file", "which"], "jq --version"),
];

#[derive(Clone, Debug)]
pub struct Pkg {
    pub name: String,
    pub version: String,
    pub filename: String,
    pub sha256: Option<String>,
    pub size_bytes: u64,
    pub depends: Vec<String>,
    pub size_kb: u64,
    pub description: String,
}

pub struct Toolbox {
    pub prefix: String,
    pub home: String,
    state_dir: PathBuf,
}

/// Interpreta um arquivo Packages (formato Debian). `Provides` vira apelido.
pub fn parse_index(text: &str) -> HashMap<String, Pkg> {
    let mut out = HashMap::new();
    let mut aliases = vec![];
    for block in text.split("\n\n") {
        let mut f: HashMap<&str, &str> = HashMap::new();
        for line in block.lines() {
            if line.starts_with(' ') { continue; }
            if let Some((k, v)) = line.split_once(": ") { f.insert(k, v); }
        }
        let (Some(name), Some(file)) = (f.get("Package"), f.get("Filename")) else { continue };
        let p = Pkg {
            name: name.to_string(),
            version: f.get("Version").unwrap_or(&"").to_string(),
            filename: file.to_string(),
            sha256: f.get("SHA256").map(|s| s.trim().to_string()).filter(|s| !s.is_empty()),
            size_bytes: f.get("Size").and_then(|s| s.trim().parse().ok()).unwrap_or(0),
            depends: f.get("Depends").map(|d| d.split(',').filter_map(|alt| {
                let n = alt.split('|').next()?.split('(').next()?.trim();
                (!n.is_empty()).then(|| n.to_string())
            }).collect()).unwrap_or_default(),
            size_kb: f.get("Installed-Size").and_then(|s| s.trim().parse().ok()).unwrap_or(0),
            description: f.get("Description").unwrap_or(&"").to_string(),
        };
        if let Some(pr) = f.get("Provides") {
            for a in pr.split(',') { let a = a.split('(').next().unwrap_or("").trim(); if !a.is_empty() { aliases.push((a.to_string(), p.clone())); } }
        }
        out.insert(p.name.clone(), p);
    }
    for (a, p) in aliases { out.entry(a).or_insert(p); }
    out
}

/// Ordem de instalação (dependências primeiro). Ignora o que não existe no índice.
pub fn resolve(index: &HashMap<String, Pkg>, names: &[String]) -> (Vec<Pkg>, Vec<String>) {
    let mut seen = HashSet::new();
    let mut order = vec![];
    let mut missing = vec![];
    fn visit(n: &str, idx: &HashMap<String, Pkg>, seen: &mut HashSet<String>, order: &mut Vec<Pkg>, missing: &mut Vec<String>) {
        let Some(p) = idx.get(n) else { missing.push(n.to_string()); return };
        if !seen.insert(p.name.clone()) { return; }
        for d in &p.depends { visit(d, idx, seen, order, missing); }
        order.push(p.clone());
    }
    for n in names { visit(n, index, &mut seen, &mut order, &mut missing); }
    (order, missing)
}

/// Expande ids de conjuntos (ex.: "python") nos seus pacotes; outros nomes passam direto.
pub fn expand(names: &[String]) -> Vec<String> {
    let mut v = vec![];
    for n in names {
        match PACKS.iter().find(|p| p.0 == n) {
            Some(p) => v.extend(p.2.iter().map(|s| s.to_string())),
            None => v.push(n.clone()),
        }
    }
    v
}

impl Toolbox {
    pub fn new(prefix: &str, home: &str) -> Self {
        Self { prefix: prefix.into(), home: home.into(), state_dir: Path::new(prefix).join("var/lib/kogpkg") }
    }

    /// Do ambiente (PREFIX/KOG_PREFIX e HOME), como o comando `pkg` dentro do app.
    pub fn from_env() -> Result<Self> {
        let prefix = std::env::var("KOG_PREFIX").or_else(|_| std::env::var("PREFIX")).context("PREFIX não definido")?;
        let home = std::env::var("HOME").context("HOME não definido")?;
        Ok(Self::new(&prefix, &home))
    }

    fn installed_file(&self) -> PathBuf { self.state_dir.join("installed") }

    /// nome → versão instalada (mesmo arquivo que o instalador do app usa: linhas "nome=versão").
    pub fn installed(&self) -> BTreeMap<String, String> {
        fs::read_to_string(self.installed_file()).unwrap_or_default().lines()
            .filter_map(|l| l.split_once('=')).map(|(a, b)| (a.to_string(), b.to_string())).collect()
    }

    fn save_installed(&self, m: &BTreeMap<String, String>) -> Result<()> {
        fs::create_dir_all(&self.state_dir)?;
        fs::write(self.installed_file(), m.iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join("\n"))?;
        Ok(())
    }

    fn curl_fresh(&self, url: &str, out: &Path, nocache: bool) -> Result<()> {
        let tmp = out.with_extension("part");
        let mut cmd = Command::new(format!("{}/bin/curl", self.prefix));
        cmd.args(["-fsSL", "--retry", "2", "--connect-timeout", "20"]);
        if nocache { cmd.args(["-H", "Cache-Control: no-cache"]); }
        let st = cmd.arg("-o").arg(&tmp).arg(url)
            .status().context("curl indisponível (instale o pacote curl)")?;
        if !st.success() { let _ = fs::remove_file(&tmp); bail!("download falhou ({st}): {url}"); }
        fs::rename(&tmp, out)?;
        Ok(())
    }

    fn curl(&self, url: &str, out: &Path) -> Result<()> { self.curl_fresh(url, out, false) }

    /// Índice do repositório autenticado via `InRelease` + `gpgv` (cache de até 24 h se já verificado).
    pub fn index(&self, force: bool) -> Result<HashMap<String, Pkg>> {
        fs::create_dir_all(&self.state_dir)?;
        let inr = self.state_dir.join("InRelease");
        let p = self.state_dir.join("Packages");
        let fresh = inr.exists() && p.exists() && fs::metadata(&p).and_then(|m| m.modified()).ok()
            .and_then(|t| t.elapsed().ok()).map(|e| e.as_secs() < INDEX_TTL_SECS).unwrap_or(false);
        if !force && fresh {
            if crate::trust::verify_repo(&self.prefix, &inr, &p).is_ok() {
                return Ok(parse_index(&fs::read_to_string(&p)?));
            }
        }
        // Baixa InRelease + Packages (com nova tentativa sem cache se o CDN entregar versões desencontradas)
        let mut last_err = None;
        for attempt in 0..2 {
            let nocache = attempt > 0;
            let inr_tmp = self.state_dir.join("InRelease.new");
            let p_tmp = self.state_dir.join("Packages.new");
            self.curl_fresh(&format!("{REPO}dists/stable/InRelease"), &inr_tmp, nocache)?;
            self.curl_fresh(&format!("{REPO}dists/stable/main/binary-aarch64/Packages"), &p_tmp, nocache)?;
            match crate::trust::verify_repo(&self.prefix, &inr_tmp, &p_tmp) {
                Ok(()) => {
                    fs::rename(&inr_tmp, &inr)?;
                    fs::rename(&p_tmp, &p)?;
                    return Ok(parse_index(&fs::read_to_string(&p)?));
                }
                Err(e) => {
                    let _ = fs::remove_file(&inr_tmp);
                    let _ = fs::remove_file(&p_tmp);
                    last_err = Some(e);
                }
            }
        }
        Err(last_err.unwrap_or_else(|| anyhow::anyhow!("falha ao verificar repositório")))
    }

    /// Instala pacotes/conjuntos e dependências. `log` recebe linhas legíveis de progresso.
    pub fn install(&self, names: &[String], log: &mut dyn FnMut(&str)) -> Result<usize> {
        let idx = self.index(false)?;
        let (order, missing) = resolve(&idx, &expand(names));
        if !missing.is_empty() { log(&format!("aviso: não encontrado no repositório: {}", missing.join(", "))); }
        let mut inst = self.installed();
        let todo: Vec<_> = order.into_iter().filter(|p| inst.get(&p.name) != Some(&p.version)).collect();
        if todo.is_empty() { log("Tudo já está instalado."); return Ok(0); }
        let total_mb: u64 = todo.iter().map(|p| p.size_kb).sum::<u64>() / 1024;
        log(&format!("{} pacote(s), ~{} MB instalados", todo.len(), total_mb));
        let cache = Path::new(&self.prefix).join("tmp/kogpkg");
        fs::create_dir_all(&cache)?;
        let rel = Relocation { prefix: &self.prefix, home: &self.home };
        let files_dir = self.state_dir.join("files");
        fs::create_dir_all(&files_dir)?;
        for (i, p) in todo.iter().enumerate() {
            log(&format!("[{}/{}] {} {}", i + 1, todo.len(), p.name, p.version));
            let deb = cache.join(Path::new(&p.filename).file_name().context("nome do .deb")?);
            self.curl(&format!("{REPO}{}", p.filename), &deb)?;
            if p.size_bytes > 0 {
                let got_len = fs::metadata(&deb).map(|m| m.len()).unwrap_or(0);
                if got_len != p.size_bytes {
                    let _ = fs::remove_file(&deb);
                    bail!("tamanho divergente em {}: esperado {}, obtido {}", p.name, p.size_bytes, got_len);
                }
            }
            let expected = p.sha256.as_deref().with_context(|| format!("índice sem SHA256 para {}", p.name))?;
            if let Err(e) = crate::pkg::verify_sha256(&deb, expected) {
                let _ = fs::remove_file(&deb);
                return Err(e);
            }
            let files = install_deb(&deb, &rel).with_context(|| format!("instalando {}", p.name))?;
            let _ = fs::remove_file(&deb);
            fs::write(files_dir.join(format!("{}.list", p.name)), files.join("\n"))?;
            inst.insert(p.name.clone(), p.version.clone());
            self.save_installed(&inst)?;
        }
        Ok(todo.len())
    }

    /// Inventário real do ambiente (Termux, npm, pip, agentes) em JSON.
    pub fn inventory_json(&self) -> String {
        let scan = crate::inventory::Scan { prefix: Path::new(&self.prefix), state_dir: &self.state_dir };
        serde_json::to_string(&scan.all()).unwrap_or_else(|_| "[]".into())
    }

    /// Remove um pacote (arquivos registrados na instalação). Não mexe em dependências.
    /// Recusa componentes essenciais e pacotes de que outros dependem, salvo `force`.
    pub fn remove(&self, names: &[String], force: bool, log: &mut dyn FnMut(&str)) -> Result<()> {
        let scan = crate::inventory::Scan { prefix: Path::new(&self.prefix), state_dir: &self.state_dir };
        let items = scan.termux();
        let targets = expand(names);
        if !force {
            for n in &targets {
                if let Some(it) = items.iter().find(|i| &i.name == n) {
                    // dependentes que também serão removidos agora não contam
                    let mut it = it.clone();
                    it.required_by.retain(|d| !targets.contains(d));
                    if let Some(why) = crate::inventory::removal_block(&it) {
                        bail!("{why}. Nada foi removido (use --force para remover mesmo assim).");
                    }
                }
            }
        }
        let mut inst = self.installed();
        for n in targets {
            let list = self.state_dir.join("files").join(format!("{n}.list"));
            match fs::read_to_string(&list) {
                Ok(t) => {
                    for f in t.lines() { let _ = fs::remove_file(f); }
                    let _ = fs::remove_file(&list);
                    inst.remove(&n);
                    log(&format!("removido: {n}"));
                }
                Err(_) => log(&format!("{n}: sem lista de arquivos (instalado pelo preparo inicial); mantido")),
            }
        }
        self.save_installed(&inst)
    }

    pub fn search(&self, q: &str) -> Result<Vec<Pkg>> {
        let q = q.to_lowercase();
        let mut v: Vec<_> = self.index(false)?.into_values()
            .filter(|p| p.name.to_lowercase().contains(&q) || p.description.to_lowercase().contains(&q)).collect();
        v.sort_by(|a, b| a.name.cmp(&b.name)); v.dedup_by(|a, b| a.name == b.name);
        Ok(v)
    }

    /// Estado dos conjuntos em JSON, para a interface.
    pub fn packs_json(&self) -> String {
        let inst = self.installed();
        let idx = self.index(false).ok();
        let arr: Vec<_> = PACKS.iter().map(|(id, name, pkgs, check)| {
            let installed = pkgs.iter().all(|p| inst.contains_key(*p));
            let size_mb = idx.as_ref().map(|i| {
                let (order, _) = resolve(i, &pkgs.iter().map(|s| s.to_string()).collect::<Vec<_>>());
                order.iter().filter(|p| !inst.contains_key(&p.name)).map(|p| p.size_kb).sum::<u64>() / 1024
            });
            serde_json::json!({ "id": id, "name": name, "packages": pkgs, "installed": installed, "check": check, "downloadMb": size_mb })
        }).collect();
        serde_json::Value::Array(arr).to_string()
    }
}

/// Entrada de linha de comando: `pkg <install|remove|list|search|packs|update> …`.
pub fn cli(args: &[String]) -> Result<i32> {
    let tb = Toolbox::from_env()?;
    let mut log = |s: &str| println!("{s}");
    let rest: Vec<String> = args.iter().skip(1).filter(|a| !a.starts_with('-')).cloned().collect();
    match args.first().map(String::as_str) {
        Some("install" | "i" | "add") if !rest.is_empty() => { tb.install(&rest, &mut log)?; }
        Some("remove" | "uninstall" | "rm") if !rest.is_empty() => tb.remove(&rest, args.iter().any(|a| a == "--force"), &mut log)?,
        Some("inventory") => println!("{}", tb.inventory_json()),
        Some("list" | "ls") => for (k, v) in tb.installed() { println!("{k} {v}"); },
        Some("search") if !rest.is_empty() => for p in tb.search(&rest.join(" "))?.iter().take(60) {
            println!("{} {} — {}", p.name, p.version, p.description);
        },
        Some("update") => { tb.index(true)?; println!("Índice atualizado."); }
        Some("upgrade") => {
            let names: Vec<String> = tb.installed().into_keys().collect();
            tb.index(true)?; tb.install(&names, &mut log)?;
        }
        Some("packs") if args.iter().any(|a| a == "--json") => println!("{}", tb.packs_json()),
        Some("packs") => for (id, name, pkgs, _) in PACKS {
            let ok = pkgs.iter().all(|p| tb.installed().contains_key(*p));
            println!("{} {id:8} {name}", if ok { "✓" } else { "·" });
        },
        _ => {
            println!("pkg — ferramentas sob demanda do KeepOnGo (repositório Termux)\n");
            println!("  pkg install <pacote|conjunto>…   ex.: pkg install python   ·   pkg install rust");
            println!("  pkg remove <pacote>…             pkg search <termo>   ·   pkg list   ·   pkg packs");
            println!("  pkg inventory --json            pkg remove --force <pacote> (ignora proteção)\n  pkg update | upgrade\n\nConjuntos: {}", PACKS.iter().map(|p| p.0).collect::<Vec<_>>().join(", "));
            return Ok(if args.is_empty() { 0 } else { 1 });
        }
    }
    Ok(0)
}
