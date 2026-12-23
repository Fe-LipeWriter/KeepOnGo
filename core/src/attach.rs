// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Anexos de prompt (0.7.4r).
//!
//! O app copia cada arquivo escolhido para uma pasta do próprio app (só no envio) e entrega aqui
//! caminho, nome, tipo e tamanho. Todo agente recebe uma referência explícita a esses caminhos no texto
//! da mensagem. Onde o protocolo tem suporte nativo, ele também é usado:
//! - Claude Code (stream-json): bloco `image` (base64) para imagens; `--add-dir` libera a leitura da pasta.
//! - ACP (OpenCode, Antigravity): `resource_link` para todo arquivo e `image` quando o agente declara
//!   `promptCapabilities.image`.
//! - Codex `exec`: só a referência por caminho (o modo não interativo não foi verificado com imagens aqui).

use serde_json::{json, Value};

#[derive(Debug, Clone, PartialEq, Default)]
pub struct Attachment {
    pub path: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
}

/// Tipos de imagem aceitos como bloco nativo pelas APIs dos provedores.
const NATIVE_IMAGE: [&str; 4] = ["image/png", "image/jpeg", "image/gif", "image/webp"];
/// Limite do bloco de imagem (5 MB em base64 ≈ 3,75 MB do arquivo). Acima disso, só o caminho.
pub const MAX_NATIVE_IMAGE: u64 = 3_750_000;

impl Attachment {
    pub fn native_image(&self) -> bool { NATIVE_IMAGE.contains(&self.mime.as_str()) && self.size > 0 && self.size <= MAX_NATIVE_IMAGE }

    /// Conteúdo da imagem em base64 (lida só no envio; limitada a MAX_NATIVE_IMAGE).
    pub fn image_base64(&self) -> Option<String> {
        if !self.native_image() { return None; }
        let data = std::fs::read(&self.path).ok()?;
        if data.len() as u64 > MAX_NATIVE_IMAGE { return None; }
        Some(base64(&data))
    }

    pub fn file_uri(&self) -> String {
        let mut s = String::from("file://");
        for b in self.path.bytes() {
            if b.is_ascii_alphanumeric() || b"/-_.~".contains(&b) { s.push(b as char) } else { s.push_str(&format!("%{b:02X}")) }
        }
        s
    }
}

/// Formato da ponte JNI: uma linha por anexo, campos separados por TAB: caminho, nome, tipo, tamanho.
pub fn parse(lines: &str) -> Vec<Attachment> {
    lines.lines().filter_map(|l| {
        let p: Vec<&str> = l.split('\t').collect();
        if p.len() != 4 || p[0].is_empty() { return None; }
        Some(Attachment { path: p[0].into(), name: p[1].into(), mime: p[2].into(), size: p[3].parse().unwrap_or(0) })
    }).collect()
}

/// Texto do usuário + lista explícita dos arquivos (todo agente sabe onde ler, com ou sem suporte nativo).
pub fn prompt_with_refs(prompt: &str, atts: &[Attachment]) -> String {
    if atts.is_empty() { return prompt.to_string(); }
    let mut s = String::from(prompt.trim_end());
    s.push_str("\n\n[Arquivos anexados pelo usuário — leia-os destes caminhos locais]\n");
    for a in atts {
        s.push_str(&format!("- {} ({}, {})\n", a.path, if a.mime.is_empty() { "tipo desconhecido" } else { &a.mime }, human(a.size)));
    }
    s
}

/// Pastas a liberar para leitura (Claude `--add-dir`), sem repetição.
pub fn dirs(atts: &[Attachment]) -> Vec<String> {
    let mut v: Vec<String> = atts.iter().filter_map(|a| std::path::Path::new(&a.path).parent().map(|p| p.to_string_lossy().into_owned())).collect();
    v.sort(); v.dedup(); v
}

/// Blocos de conteúdo do Claude (stream-json): texto + imagens nativas.
pub fn claude_content(prompt: &str, atts: &[Attachment]) -> Vec<Value> {
    let mut v = vec![json!({ "type": "text", "text": prompt_with_refs(prompt, atts) })];
    for a in atts {
        if let Some(b) = a.image_base64() {
            v.push(json!({ "type": "image", "source": { "type": "base64", "media_type": a.mime, "data": b } }));
        }
    }
    v
}

/// Blocos ACP: texto + `resource_link` (base do protocolo) + `image` se o agente declarar suporte.
pub fn acp_prompt(prompt: &str, atts: &[Attachment], image_cap: bool) -> Vec<Value> {
    let mut v = vec![json!({ "type": "text", "text": prompt_with_refs(prompt, atts) })];
    for a in atts {
        let mut link = json!({ "type": "resource_link", "uri": a.file_uri(), "name": a.name, "size": a.size });
        if !a.mime.is_empty() { link["mimeType"] = json!(a.mime); }
        v.push(link);
        if image_cap {
            if let Some(b) = a.image_base64() {
                v.push(json!({ "type": "image", "mimeType": a.mime, "data": b, "uri": a.file_uri() }));
            }
        }
    }
    v
}

fn human(n: u64) -> String {
    match n {
        n if n >= 1 << 20 => format!("{:.1} MB", n as f64 / 1048576.0),
        n if n >= 1024 => format!("{:.0} KB", n as f64 / 1024.0),
        n => format!("{n} B"),
    }
}

pub fn base64(data: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((data.len() + 2) / 3 * 4);
    for c in data.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        out.push(T[(n >> 18) as usize & 63] as char);
        out.push(T[(n >> 12) as usize & 63] as char);
        out.push(if c.len() > 1 { T[(n >> 6) as usize & 63] as char } else { '=' });
        out.push(if c.len() > 2 { T[n as usize & 63] as char } else { '=' });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str, bytes: &[u8]) -> String {
        let d = std::env::temp_dir().join("kog-attach-test");
        std::fs::create_dir_all(&d).unwrap();
        let p = d.join(name);
        std::fs::write(&p, bytes).unwrap();
        p.to_string_lossy().into_owned()
    }

    #[test]
    fn base64_matches_rfc4648() {
        for (i, o) in [("", ""), ("f", "Zg=="), ("fo", "Zm8="), ("foo", "Zm9v"), ("foobar", "Zm9vYmFy")] { assert_eq!(base64(i.as_bytes()), o); }
    }

    #[test]
    fn parse_and_refs() {
        let a = parse("/h/att/1/main.rs\tmain.rs\ttext/x-rust\t2048\n\n/h/att/1/foto 1.png\tfoto 1.png\timage/png\t10\nlixo");
        assert_eq!(a.len(), 2);
        let p = prompt_with_refs("Revise", &a);
        assert!(p.starts_with("Revise\n\n[Arquivos anexados"));
        assert!(p.contains("- /h/att/1/main.rs (text/x-rust, 2 KB)") && p.contains("/h/att/1/foto 1.png (image/png, 10 B)"));
        assert_eq!(prompt_with_refs("só texto", &[]), "só texto");
        assert_eq!(dirs(&a), vec!["/h/att/1".to_string()]);
        assert_eq!(a[1].file_uri(), "file:///h/att/1/foto%201.png");
    }

    #[test]
    fn native_blocks_only_when_supported() {
        let png = tmp("x.png", &[0x89, b'P', b'N', b'G']);
        let pdf = tmp("d.pdf", b"%PDF-1.4");
        let a = vec![
            Attachment { path: png, name: "x.png".into(), mime: "image/png".into(), size: 4 },
            Attachment { path: pdf, name: "d.pdf".into(), mime: "application/pdf".into(), size: 8 },
        ];
        let c = claude_content("oi", &a);
        assert_eq!(c.len(), 2, "texto + 1 imagem (PDF só por caminho)");
        assert_eq!(c[1]["source"]["data"], "iVBORw==");
        let with = acp_prompt("oi", &a, true);
        assert_eq!(with.iter().filter(|b| b["type"] == "resource_link").count(), 2);
        assert_eq!(with.iter().filter(|b| b["type"] == "image").count(), 1);
        let without = acp_prompt("oi", &a, false);
        assert_eq!(without.iter().filter(|b| b["type"] == "image").count(), 0, "sem capacidade declarada, sem imagem");
        // Imagem grande demais ou tipo não suportado: só referência
        let big = Attachment { path: "/nao/existe.png".into(), name: "b".into(), mime: "image/png".into(), size: MAX_NATIVE_IMAGE + 1 };
        let svg = Attachment { path: "/x.svg".into(), name: "x.svg".into(), mime: "image/svg+xml".into(), size: 10 };
        assert!(!big.native_image() && !svg.native_image());
        // Arquivo indisponível: sem bloco (não falha o envio do texto)
        let gone = Attachment { path: "/nao/existe.png".into(), name: "g".into(), mime: "image/png".into(), size: 3 };
        assert_eq!(claude_content("oi", &[gone]).len(), 1);
    }
}
