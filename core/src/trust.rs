// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Cadeia de confiança OpenPGP/APT para o repositório Termux (KOG-A3-R).
//!
//! Fluxo:
//! 1. Chave pública oficial `termux-autobuilds.gpg` pinada no binário (`include_bytes!`).
//! 2. `gpgv --status-fd 1` verifica `InRelease` contra a chave pinada (exige `GOODSIG` + `VALIDSIG`
//!    com fingerprint confiável; rejeita `REVKEYSIG`, `EXPSIG`, `EXPKEYSIG`, `BADSIG`, `ERRSIG`).
//! 3. Validade temporal de `Date:` e `Valid-Until:` no texto assinado.
//! 4. Extração de `SHA256` e tamanho de `main/binary-aarch64/Packages` do payload assinado.
//! 5. Verificação exata de tamanho e `SHA256` de `Packages` antes de qualquer parsing.
use anyhow::{bail, Context, Result};
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::{SystemTime, UNIX_EPOCH};

pub const PINNED_KEYRING: &[u8] = include_bytes!("termux-autobuilds.gpg");
pub const PINNED_KEYRING_SHA256: &str = "21c385d5a30107453bd60582d64e2f6e5f5ce11e340ac05e57f943f9c0235420";
pub const TRUSTED_FINGERPRINTS: &[&str] = &["CC72CF8BA7DBFA0182877D045A897D96E57CF20C"];
pub const MAX_RELEASE_AGE_SECS: u64 = 30 * 86400;
pub const MAX_CLOCK_SKEW_SECS: u64 = 86400;

pub fn now_secs() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// Garante o chaveiro oficial pinado em `<prefix>/var/lib/kogpkg/termux-autobuilds.gpg`.
pub fn ensure_pinned_keyring(prefix: &str) -> Result<PathBuf> {
    let dir = Path::new(prefix).join("var/lib/kogpkg");
    fs::create_dir_all(&dir)?;
    let p = dir.join("termux-autobuilds.gpg");
    let need_write = fs::read(&p).map(|b| crate::pkg::sha256_hex(&b) != PINNED_KEYRING_SHA256).unwrap_or(true);
    if need_write {
        if crate::pkg::sha256_hex(PINNED_KEYRING) != PINNED_KEYRING_SHA256 {
            bail!("chaveiro pinado corrompido no binário");
        }
        fs::write(&p, PINNED_KEYRING)?;
    }
    Ok(p)
}

/// Analisa a saída `--status-fd 1` do `gpgv`, exigindo assinatura válida de fingerprint confiável.
pub fn parse_gpgv_status(status: &str, trusted_fps: &[&str]) -> Result<()> {
    let mut has_goodsig = false;
    let mut has_validsig = false;
    for line in status.lines() {
        let Some(rest) = line.strip_prefix("[GNUPG:] ") else { continue };
        let parts: Vec<&str> = rest.split_whitespace().collect();
        let tag = parts.first().copied().unwrap_or("");
        match tag {
            "BADSIG" => bail!("assinatura OpenPGP inválida (BADSIG)"),
            "ERRSIG" => bail!("erro na verificação da assinatura OpenPGP (ERRSIG)"),
            "NO_PUBKEY" => bail!("chave pública ausente ou não confiável (NO_PUBKEY)"),
            "REVKEYSIG" => bail!("assinatura feita com chave revogada (REVKEYSIG)"),
            "EXPKEYSIG" => bail!("assinatura feita com chave expirada (EXPKEYSIG)"),
            "EXPSIG" => bail!("assinatura expirada (EXPSIG)"),
            "GOODSIG" => has_goodsig = true,
            "VALIDSIG" => {
                // VALIDSIG <sig_fp> <date> <ts> <exp> <sig_ver> <reserved> <pubkey_algo> <hash_algo> <sig_class> [primary_fp]
                let sig_fp = parts.get(1).copied().unwrap_or("");
                let primary_fp = parts.last().copied().unwrap_or(sig_fp);
                if trusted_fps.iter().any(|&f| f.eq_ignore_ascii_case(sig_fp) || f.eq_ignore_ascii_case(primary_fp)) {
                    has_validsig = true;
                } else {
                    bail!("assinatura de chave não confiável: {primary_fp}");
                }
            }
            _ => {}
        }
    }
    if !has_goodsig || !has_validsig {
        bail!("assinatura OpenPGP ausente ou incompleta");
    }
    Ok(())
}

/// Extrai exclusivamente o conteúdo assinado de um arquivo `InRelease` clearsigned.
pub fn extract_signed_payload(inrelease: &str) -> Result<String> {
    let mut lines = inrelease.lines();
    let mut found_begin = false;
    for l in &mut lines {
        if l.trim_end() == "-----BEGIN PGP SIGNED MESSAGE-----" {
            found_begin = true;
            break;
        }
    }
    if !found_begin { bail!("InRelease sem cabeçalho PGP SIGNED MESSAGE"); }
    // Pula cabeçalhos Armor (ex.: Hash: SHA256) até a linha em branco.
    let mut blank = false;
    for l in &mut lines {
        if l.trim().is_empty() { blank = true; break; }
    }
    if !blank { bail!("InRelease malformado (sem separador de cabeçalho PGP)"); }

    let mut payload = String::new();
    let mut found_sig = false;
    for l in lines {
        if l.trim_end() == "-----BEGIN PGP SIGNATURE-----" {
            found_sig = true;
            break;
        }
        // RFC 4880 dash-escaping
        let clean = l.strip_prefix("- ").unwrap_or(l);
        payload.push_str(clean);
        payload.push('\n');
    }
    if !found_sig { bail!("InRelease sem bloco PGP SIGNATURE"); }
    Ok(payload)
}

/// Converte data RFC 2822 UTC (`Wed, 23 Dec 2026 04:27:05 UTC`) em segundos desde epoch.
pub fn parse_rfc2822_utc(s: &str) -> Option<u64> {
    let s = s.trim();
    let rest = s.split_once(',').map(|(_, r)| r.trim()).unwrap_or(s);
    let p: Vec<&str> = rest.split_whitespace().collect();
    if p.len() < 5 { return None; }
    let d: i64 = p[0].parse().ok()?;
    let m: i64 = match p[1] {
        "Jan" => 1, "Feb" => 2, "Mar" => 3, "Apr" => 4, "May" => 5, "Jun" => 6,
        "Jul" => 7, "Aug" => 8, "Sep" => 9, "Oct" => 10, "Nov" => 11, "Dec" => 12,
        _ => return None,
    };
    let y: i64 = p[2].parse().ok()?;
    let mut tp = p[3].split(':');
    let hh: i64 = tp.next()?.parse().ok()?;
    let mm: i64 = tp.next()?.parse().ok()?;
    let ss: i64 = tp.next()?.parse().ok()?;
    if !matches!(p[4], "UTC" | "GMT" | "+0000" | "Z") { return None; }
    if !(1..=31).contains(&d) || hh > 23 || mm > 59 || ss > 59 { return None; }
    let y_adj = y - if m <= 2 { 1 } else { 0 };
    let era = y_adj.div_euclid(400);
    let yoe = y_adj.rem_euclid(400);
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146097 + doe - 719468;
    let secs = days * 86400 + hh * 3600 + mm * 60 + ss;
    if secs < 0 { None } else { Some(secs as u64) }
}

/// Verifica validade temporal (`Date:` e `Valid-Until:`) do payload assinado.
pub fn check_temporal_validity(payload: &str, now: u64) -> Result<()> {
    for line in payload.lines() {
        if let Some(v) = line.strip_prefix("Valid-Until:") {
            let exp = parse_rfc2822_utc(v).context("Valid-Until inválido em InRelease")?;
            if now > exp { bail!("InRelease expirado (Valid-Until excedido)"); }
        } else if let Some(v) = line.strip_prefix("Date:") {
            let dt = parse_rfc2822_utc(v).context("Date inválida em InRelease")?;
            if now > dt.saturating_add(MAX_RELEASE_AGE_SECS) {
                bail!("InRelease antigo demais (> 30 dias)");
            }
            if dt > now.saturating_add(MAX_CLOCK_SKEW_SECS) {
                bail!("InRelease com data no futuro");
            }
        }
    }
    Ok(())
}

/// Extrai `(sha256, size)` de `rel_path` na seção `SHA256:` do payload assinado.
pub fn extract_packages_entry(payload: &str, rel_path: &str) -> Result<(String, u64)> {
    let mut in_sha256 = false;
    for line in payload.lines() {
        if line.starts_with("SHA256:") { in_sha256 = true; continue; }
        if in_sha256 {
            if !line.starts_with(' ') && !line.starts_with('\t') { break; }
            let parts: Vec<&str> = line.split_whitespace().collect();
            if parts.len() == 3 && parts[2] == rel_path {
                let size: u64 = parts[1].parse().context("tamanho inválido no InRelease")?;
                return Ok((parts[0].to_string(), size));
            }
        }
    }
    bail!("InRelease não contém entrada SHA256 para {rel_path}");
}

/// Verifica `InRelease` com `gpgv` oficial + checagem temporal e extrai `(sha256, size)` de `Packages`.
pub fn verify_inrelease_with_gpgv(
    gpgv_bin: &Path,
    lib_path: Option<&str>,
    keyring_path: &Path,
    inrelease_path: &Path,
    now: u64,
) -> Result<(String, u64)> {
    let mut cmd = Command::new(gpgv_bin);
    cmd.arg("--keyring").arg(keyring_path).arg("--status-fd").arg("1").arg(inrelease_path);
    if let Some(lp) = lib_path { cmd.env("LD_LIBRARY_PATH", lp); }
    let out = cmd.output().with_context(|| format!("executando gpgv em {}", gpgv_bin.display()))?;
    let status = String::from_utf8_lossy(&out.stdout);
    parse_gpgv_status(&status, TRUSTED_FINGERPRINTS)?;
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        bail!("gpgv recusou InRelease: {}", err.trim());
    }
    let raw = fs::read_to_string(inrelease_path).context("lendo InRelease")?;
    let payload = extract_signed_payload(&raw)?;
    check_temporal_validity(&payload, now)?;
    extract_packages_entry(&payload, "main/binary-aarch64/Packages")
}

/// Verifica tamanho exato e SHA-256 do arquivo `Packages` contra os metadados assinados.
pub fn verify_packages_file(packages_path: &Path, expected_sha256: &str, expected_size: u64) -> Result<()> {
    let meta = fs::metadata(packages_path).with_context(|| format!("lendo {}", packages_path.display()))?;
    if meta.len() != expected_size {
        bail!("tamanho divergente em Packages: esperado {expected_size}, obtido {}", meta.len());
    }
    crate::pkg::verify_sha256(packages_path, expected_sha256)
}

/// Verificação completa `InRelease` + `Packages` usando o `gpgv` e a chave pinada do ambiente.
pub fn verify_repo(prefix: &str, inrelease_path: &Path, packages_path: &Path) -> Result<()> {
    let keyring = ensure_pinned_keyring(prefix)?;
    let bundled = Path::new(prefix).join("bin/gpgv");
    let gpgv_bin = if bundled.exists() { bundled } else { PathBuf::from("gpgv") };
    let lib_path = format!("{prefix}/lib/kog-gpg:{prefix}/lib");
    let (sha, size) = verify_inrelease_with_gpgv(&gpgv_bin, Some(&lib_path), &keyring, inrelease_path, now_secs())?;
    verify_packages_file(packages_path, &sha, size)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pinned_keyring_matches_official_sha256() {
        assert_eq!(crate::pkg::sha256_hex(PINNED_KEYRING), PINNED_KEYRING_SHA256);
    }

    #[test]
    fn gpgv_status_accepts_goodsig_and_trusted_validsig() {
        let ok = "[GNUPG:] GOODSIG 5A897D96E57CF20C Termux\n[GNUPG:] VALIDSIG CC72CF8BA7DBFA0182877D045A897D96E57CF20C 2026-12-23 1798000025 0 4 0 1 8 01 CC72CF8BA7DBFA0182877D045A897D96E57CF20C\n";
        assert!(parse_gpgv_status(ok, TRUSTED_FINGERPRINTS).is_ok());
    }

    #[test]
    fn gpgv_status_rejects_bad_revoked_expired_and_untrusted() {
        assert!(parse_gpgv_status("[GNUPG:] BADSIG 123\n", TRUSTED_FINGERPRINTS).is_err());
        assert!(parse_gpgv_status("[GNUPG:] REVKEYSIG 123\n", TRUSTED_FINGERPRINTS).is_err());
        assert!(parse_gpgv_status("[GNUPG:] EXPKEYSIG 123\n", TRUSTED_FINGERPRINTS).is_err());
        assert!(parse_gpgv_status("[GNUPG:] NO_PUBKEY 123\n", TRUSTED_FINGERPRINTS).is_err());
        let untrusted = "[GNUPG:] GOODSIG DEADBEEF\n[GNUPG:] VALIDSIG 0000000000000000000000000000000000000000 2026-12-23 1798000025 0 4 0 1 8 01 0000000000000000000000000000000000000000\n";
        assert!(parse_gpgv_status(untrusted, TRUSTED_FINGERPRINTS).is_err());
    }

    #[test]
    fn signed_payload_ignores_unsigned_trailing_data_and_checks_dates() {
        let sample = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\nDate: Wed, 23 Dec 2026 04:27:05 UTC\nValid-Until: Wed, 30 Dec 2026 04:27:05 UTC\nSHA256:\n aabbcc 123 main/binary-aarch64/Packages\n-----BEGIN PGP SIGNATURE-----\nfake\n-----END PGP SIGNATURE-----\nSHA256:\n deadbeef 999 main/binary-aarch64/Packages\n";
        let payload = extract_signed_payload(sample).unwrap();
        let (sha, sz) = extract_packages_entry(&payload, "main/binary-aarch64/Packages").unwrap();
        assert_eq!(sha, "aabbcc");
        assert_eq!(sz, 123);
        let date_ts = parse_rfc2822_utc("Wed, 23 Dec 2026 04:27:05 UTC").unwrap();
        assert!(check_temporal_validity(&payload, date_ts + 60).is_ok());
        assert!(check_temporal_validity(&payload, date_ts + 10 * 86400).is_err()); // passou Valid-Until
        assert!(check_temporal_validity(&payload, date_ts + 40 * 86400).is_err());
    }
}
