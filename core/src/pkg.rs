//! Instalação de pacotes .deb do Termux em um prefixo próprio (sem dpkg, sem root).
//!
//! Os binários do Termux têm `/data/data/com.termux/files/usr` (31 bytes) embutido. O prefixo
//! do KeepOnGo tem o mesmo tamanho (`/data/data/dev.keepongo.app/usr`), então trocamos
//! os bytes no lugar sem alterar offsets de ELF. A execução (W^X) fica com o hook kogexec.
use anyhow::{bail, Context, Result};
use std::fs;
use std::io::{Cursor, Read};
use std::os::unix::fs::PermissionsExt;
use std::path::Path;

pub const TERMUX_PREFIX: &str = "/data/data/com.termux/files/usr";
pub const TERMUX_HOME: &str = "/data/data/com.termux/files/home";

pub struct Relocation<'a> {
    pub prefix: &'a str,
    pub home: &'a str,
}

impl Relocation<'_> {
    pub fn check(&self) -> Result<()> {
        if self.prefix.len() != TERMUX_PREFIX.len() || self.home.len() != TERMUX_HOME.len() {
            bail!("prefixo/home precisam ter {}/{} bytes", TERMUX_PREFIX.len(), TERMUX_HOME.len());
        }
        Ok(())
    }
    pub fn patch(&self, data: &mut [u8]) {
        replace_in_place(data, TERMUX_PREFIX.as_bytes(), self.prefix.as_bytes());
        replace_in_place(data, TERMUX_HOME.as_bytes(), self.home.as_bytes());
    }
}

/// Substituição de mesmo tamanho, sem realocação.
pub fn replace_in_place(data: &mut [u8], old: &[u8], new: &[u8]) {
    debug_assert_eq!(old.len(), new.len());
    if data.len() < old.len() { return; }
    let first = old[0];
    let mut i = 0;
    while i + old.len() <= data.len() {
        if data[i] == first && &data[i..i + old.len()] == old {
            data[i..i + old.len()].copy_from_slice(new);
            i += old.len();
        } else {
            i += 1;
        }
    }
}

/// Itera os membros de um arquivo `ar` (formato do .deb).
fn ar_members(blob: &[u8]) -> Result<Vec<(String, &[u8])>> {
    if !blob.starts_with(b"!<arch>\n") { bail!("não é um .deb (ar)"); }
    let mut out = vec![];
    let mut i = 8;
    while i + 60 <= blob.len() {
        let name = String::from_utf8_lossy(&blob[i..i + 16]).trim().trim_end_matches('/').to_string();
        let size: usize = String::from_utf8_lossy(&blob[i + 48..i + 58]).trim().parse().context("ar: tamanho")?;
        let start = i + 60;
        out.push((name, &blob[start..(start + size).min(blob.len())]));
        i = start + size + (size & 1);
    }
    Ok(out)
}

/// Extrai `data.tar.xz` do .deb para `rel.prefix`, relocando caminhos. Devolve os arquivos instalados.
pub fn install_deb(deb: &Path, rel: &Relocation) -> Result<Vec<String>> {
    rel.check()?;
    let blob = fs::read(deb).with_context(|| format!("lendo {}", deb.display()))?;
    let members = ar_members(&blob)?;
    let (name, data) = members.iter().find(|(n, _)| n.starts_with("data.tar")).context("sem data.tar")?;
    let tar_bytes = if name.ends_with(".xz") {
        let mut out = vec![];
        lzma_rs::xz_decompress(&mut Cursor::new(*data), &mut out).map_err(|e| anyhow::anyhow!("xz: {e:?}"))?;
        out
    } else if name == "data.tar" {
        data.to_vec()
    } else {
        bail!("compressão não suportada: {name}");
    };

    let strip = TERMUX_PREFIX.trim_start_matches('/');
    let mut installed = vec![];
    let mut hardlinks = vec![];
    let mut ar = tar::Archive::new(Cursor::new(tar_bytes));
    for entry in ar.entries()? {
        let mut e = entry?;
        let path = e.path()?.to_string_lossy().trim_start_matches("./").to_string();
        let Some(rest) = path.strip_prefix(strip) else { continue };
        let dst = format!("{}{}", rel.prefix, rest);
        let kind = e.header().entry_type();
        if kind.is_dir() {
            fs::create_dir_all(&dst)?;
            continue;
        }
        if let Some(parent) = Path::new(&dst).parent() { fs::create_dir_all(parent)?; }
        let _ = fs::remove_file(&dst);
        if kind.is_symlink() {
            let mut target = e.link_name()?.context("symlink sem alvo")?.to_string_lossy().into_owned().into_bytes();
            if target.len() >= TERMUX_PREFIX.len() { rel.patch(&mut target); }
            std::os::unix::fs::symlink(String::from_utf8_lossy(&target).as_ref(), &dst)?;
        } else if kind.is_hard_link() {
            let target = e.link_name()?.context("hardlink sem alvo")?.to_string_lossy().trim_start_matches("./").to_string();
            hardlinks.push((format!("{}{}", rel.prefix, target.strip_prefix(strip).unwrap_or(&target)), dst.clone()));
        } else if kind.is_file() {
            let mode = e.header().mode().unwrap_or(0o644);
            let mut buf = Vec::with_capacity(e.size() as usize);
            e.read_to_end(&mut buf)?;
            rel.patch(&mut buf);
            fs::write(&dst, &buf)?;
            fs::set_permissions(&dst, fs::Permissions::from_mode(mode | 0o600))?;
        }
        installed.push(dst);
    }
    for (src, dst) in hardlinks {
        let _ = fs::remove_file(&dst);
        fs::copy(&src, &dst).with_context(|| format!("hardlink {src}"))?;
    }
    Ok(installed)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn same_length_replace() {
        let mut d = b"xx/data/data/com.termux/files/usr/bin/sh\0/data/data/com.termux/files/usr".to_vec();
        replace_in_place(&mut d, TERMUX_PREFIX.as_bytes(), b"/data/data/dev.keepongo.app/usr");
        assert_eq!(&d[..], &b"xx/data/data/dev.keepongo.app/usr/bin/sh\0/data/data/dev.keepongo.app/usr"[..]);
        assert_eq!("/data/data/dev.keepongo.app/usr".len(), TERMUX_PREFIX.len());
        assert_eq!("/data/data/dev.keepongo.app/home".len(), TERMUX_HOME.len());
    }
}
