// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
use keepongo_core::pkg::{install_deb, sha256_hex, Relocation};
use keepongo_core::trust::{extract_packages_entry, extract_signed_payload, verify_packages_file};
use std::fs;

#[test]
fn rejects_packages_with_wrong_size_or_hash() {
    let dir = std::env::temp_dir().join("kog_trust_test");
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    let pkg = dir.join("Packages");
    fs::write(&pkg, b"Package: foo\n").unwrap();
    let real_sha = sha256_hex(b"Package: foo\n");
    assert!(verify_packages_file(&pkg, &real_sha, 13).is_ok());
    assert!(verify_packages_file(&pkg, &real_sha, 999).is_err());
    assert!(verify_packages_file(&pkg, "0000000000000000000000000000000000000000000000000000000000000000", 13).is_err());
    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn rejects_unsigned_or_tampered_inrelease_structure() {
    assert!(extract_signed_payload("Package: fake\n").is_err());
    let no_sig = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\nSHA256:\n aa 1 main/binary-aarch64/Packages\n";
    assert!(extract_signed_payload(no_sig).is_err());
    let ok = "-----BEGIN PGP SIGNED MESSAGE-----\nHash: SHA256\n\nSHA256:\n aa 1 main/binary-aarch64/Packages\n-----BEGIN PGP SIGNATURE-----\nx\n-----END PGP SIGNATURE-----\n";
    let p = extract_signed_payload(ok).unwrap();
    assert_eq!(extract_packages_entry(&p, "main/binary-aarch64/Packages").unwrap(), ("aa".into(), 1));
}

#[test]
fn rejects_unsafe_deb_ar_format() {
    let dir = std::env::temp_dir().join("kog_deb_test");
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    let bad = dir.join("bad.deb");
    fs::write(&bad, b"not an ar archive").unwrap();
    let rel = Relocation { prefix: "/data/data/dev.keepongo.app/usr", home: "/data/data/dev.keepongo.app/home" };
    assert!(install_deb(&bad, &rel).is_err());
    let _ = fs::remove_dir_all(&dir);
}
