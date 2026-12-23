# Security policy

## Supported versions

Only the latest Beta release receives security fixes.

## Reporting a vulnerability

Please **do not open a public issue** for vulnerabilities. Use GitHub's private vulnerability
reporting ("Security" tab → "Report a vulnerability") on the KeepOnGo repository. Include the
affected version, device/Android version, steps to reproduce and impact. Do not include real
credentials or personal data; use test accounts.

We aim to acknowledge reports within 7 days. This is a volunteer Beta project and no bug bounty is
offered.

## Security model (what KeepOnGo does and does not protect)

- **Agents are powerful.** Claude Code, Codex, Antigravity and OpenCode can read, modify and execute
  files in the folders you give them, and can run commands with the app's permissions. Permission
  modes let you review actions for agents that support interactive approval; automatic modes,
  approved shell commands and Codex `exec` act without further prompts.
- **No additional sandbox.** The exec hooks (`libkogexec`), the static loader (`kogload`, with a minimal
  seccomp/ptrace filter) and the musl runtime exist for compatibility with Android's W^X policy.
  They are **not** a security boundary. The boundary is Android's per-app sandbox (UID) plus any
  storage access you grant (for example "All files access").
- **Credentials** are created by the official CLIs and stored in the app's private directory, which
  other apps cannot read on a non-rooted device. They are not additionally encrypted, because the
  CLIs must read them directly. Backups are disabled (`allowBackup=false`). KeepOnGo redacts common
  secret formats from its own logs and crash reports.
- **Local proxy:** the supervisor runs a loopback proxy for DNS resolution in musl programs, protected
  by a random token; other local apps can reach the port but receive `407`.
- **Supply chain:**
  - Termux packages: `InRelease` verified with the bundled GnuPG `gpgv` against a pinned key
    (fingerprint `CC72CF8BA7DBFA0182877D045A897D96E57CF20C`), then `Packages` and each `.deb` are
    checked against the signed hashes. Failures are fatal (no fallback).
  - npm agents (Claude Code, Codex, OpenCode): HTTPS from `registry.npmjs.org` plus npm `integrity`.
  - Antigravity: HTTPS plus the SHA-512 published by its own manifest.
  Details and an isolated end-to-end check (`tools/trust-e2e.sh`): [docs/PACKAGE_TRUST.md](docs/PACKAGE_TRUST.md).
- **APK signing:** verify the certificate before installing (see README → Signing).
