# Third-party notices — KeepOnGo 0.7.6r6

KeepOnGo's own code is licensed under the Apache License 2.0 ([LICENSE](LICENSE), [NOTICE](NOTICE)).
The components below are **not** relicensed and remain under their own licenses. The same notices and
full license texts ship inside the APK (`assets/licenses/`, shown in **Settings → About →
Third-party licenses**). Detailed inventory: [docs/LICENSING.md](docs/LICENSING.md).

## Components inside the APK

| APK file | Component | License | Origin |
|---|---|---|---|
| `classes.dex` (part) | Kotlin standard library 2.5.0 — © JetBrains s.r.o. and contributors | Apache-2.0 | Kotlin compiler distribution |
| `libkeepongo_core.so`, `libkogtool.so` (part) | Rust standard library and the crates listed in `docs/LICENSING.md` §4 | MIT / Apache-2.0 / Unlicense / Zlib / Unicode-3.0 (per crate; notices in `assets/licenses/rust-crates.txt`) | crates.io, `Cargo.lock` |
| `libbash.so` | GNU Bash 5.3, patch level 20 — © Free Software Foundation | **GPL-3.0-or-later** | Termux `bash_5.3.20_aarch64.deb`, prefix strings relocated |
| `libgpgv.so` | GnuPG `gpgv` 2.5.25 — © The GnuPG Project / g10 Code GmbH | **GPL-3.0-or-later** | Termux `gpgv_2.5.25_aarch64.deb` |
| `libgcrypt.so`, `libgpg-error.so`, `libassuan.so`, `libnpth.so` | libgcrypt 1.12.5, libgpg-error 1.61, libassuan 3.0.2, nPth 1.8 | **LGPL-2.1-or-later** (dynamically linked) | Termux packages |
| `libgpgbz2.so` | bzip2 1.0.8 — © Julian R Seward | bzip2-1.0.6 | Termux `libbz2_1.0.8-8` |
| `libgpgz.so` | zlib 1.4 — © Jean-loup Gailly and Mark Adler | Zlib | Termux `zlib_1.4` |
| `libmuslstdcxx.so`, `libmuslgcc.so` | GCC 15.2.0 runtime (`libstdc++`, `libgcc_s`) — © Free Software Foundation | GPL-3.0-or-later WITH GCC-exception-3.1 (Alpine metadata: GPL-2.0-or-later AND LGPL-2.1-or-later) | Alpine 3.25 `15.2.0-r9` |
| `libldmusl.so` | musl 1.2.6 — © Rich Felker et al. | MIT | Alpine 3.25 `musl-1.2.6-r7` |
| `libkogexec.so`, `libkogexec-musl.so`, `libkogload.so` | KeepOnGo's own C code (`runtime/kogexec/`) | Apache-2.0 | This repository |

All 11 third-party binaries were verified to be byte-identical to the files in the official Termux and
Alpine packages named above (`libbash.so` after the documented same-length prefix relocation).

## Corresponding source (GPL/LGPL)

Each release publishes `KeepOnGo-<version>-third-party-sources.tar` next to the APK. For 0.7.6r6 it
contains, verified against upstream OpenPGP signatures and recipe hashes:

- `bash-5.3.tar.gz` + official patches `bash53-001` … `bash53-020`;
- `gnupg-2.5.25`, `libgcrypt-1.12.5`, `libgpg-error-1.61`, `libassuan-3.0.2`, `npth-1.8` tarballs;
- `gcc-15.2.0.tar.xz`; `musl-1.2.6.tar.gz`; `zlib-1.4`; `bzip2-1.0.8`;
- the Termux build recipes and patches (`termux/termux-packages` at a pinned commit, including the
  generic build scripts) and the Alpine `aports` recipes and patches for `gcc` and `musl`;
- the upstream signing keys, `SHA256SUMS` and a `SOURCES.md` mapping each APK file to its package and
  source.

The archive is kept out of the Git repository and the APK to keep both small. **Written offer:** if
you received the APK without that archive, you may obtain it from the project's release page or by
opening an issue, for at least three years after the last distribution of that APK version.

## Components downloaded at the user's request (not in the APK)

The Termux runtime and toolchains (`pkg`), Node.js/npm and the agents (Claude Code, Codex, OpenCode,
Antigravity) are downloaded from their official sources into the app's private storage when the user
installs them. KeepOnGo does not redistribute them; their licenses and terms apply (Claude Code and
Antigravity are proprietary; see `docs/LICENSING.md` §3).
