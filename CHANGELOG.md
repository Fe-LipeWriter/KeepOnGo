# Changelog

All notable changes to KeepOnGo. Versions before the first public Beta were internal builds; dates are
build dates. Format based on [Keep a Changelog](https://keepachangelog.com/).

## [0.7.7] — 2026-12-23 — internal build (KOG-014)

### Added
- Integrated terminal (Tools → Terminal): real PTY running `bash -l`, interactive input, Ctrl+C/Ctrl+D/Tab/Esc/arrow
  keys, resize (TIOCSWINSZ), scrollback, text selection and copy. Detects when echo is off (password prompts):
  the field becomes a password field and the line is never stored in the (memory-only) history.
- Tools inventory: every installed component (Termux packages, global npm, pip, Antigravity) with version, origin,
  disk size and reverse dependencies; removal with protection for essentials and a dependency warning.
  CLI: `pkg inventory --json`, `pkg remove --force`.
- `docs/GOOGLE_PLAY.md`: Google Play readiness diagnosis (not ready; impediments and alternatives).

### Removed
- The one-tap catalog of optional tools in the UI (agents can still use `pkg`).

## [0.7.6r6] — 2026-12-23 — first public Beta candidate

### Added
- Apache-2.0 license for KeepOnGo's own code (`LICENSE`, `NOTICE`, SPDX headers in every source file).
- Settings → About: project license and **Third-party licenses** (notices and full license texts
  bundled in the APK).
- Corresponding-source archive for the GPL/LGPL components shipped in the APK (published with the release).
- `tools/trust-e2e.sh`: isolated end-to-end check of the package trust chain (tampered `InRelease`,
  `Packages` and `.deb` are rejected; legitimate install succeeds).
- Public documentation: English README (+ pt-BR), CONTRIBUTING, SECURITY, PRIVACY, issue templates.

## [0.7.6r5] — 2026-12-23
- Termux packages authenticated with OpenPGP: bundled GnuPG `gpgv` 2.5.25, pinned Termux key,
  `InRelease` → `Packages` → `.deb` hash chain, fail-closed. Monotonic, reproducible `versionCode`.

## [0.7.6r4] — 2026-12-23
- Portable build (no fixed developer paths), musl provenance, clean-clone and reproducible builds;
  ACP turns without a final answer are no longer reported as completed; translation fixes.

## [0.7.6r3] — 2026-12-23
- Runtime hardening: SHA-256 check of `.deb` files, key isolation, `edits` scope enforcement and
  secret redaction in logs.

## [0.7.6r2] — 2026-12-22
- Fixed automatic/manual resume, protection during app updates, no silent new session on resume failure.

## [0.7.6r] — 2026-12-22
- Restored the two-pane adaptive layout after rotation and language changes.

## [0.7.6] — 2026-12-22
- Interface in 10 languages with RTL support; Settings screen (language, continuous execution, about);
  composer and chip alignment.

## [0.7.5r] / [0.7.5] — 2026-12-22
- Codex: correct platform package and support for its helper processes; quota monitoring.

## [0.7.4r2] / [0.7.4r] / [0.7.4] — 2026-12-22
- Unified folders/sessions list with drag and drop, adaptive layouts, attachments, vector icons.

## [0.7.3] and earlier — 2026-12-21
- Session folders, per-model effort, live permission modes, rename/delete conversations, full final
  answers and copy conversation, shell fix after updates, initial baseline (0.6.0).
