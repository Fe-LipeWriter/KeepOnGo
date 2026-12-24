# KeepOnGo

**An Android workspace for AI coding agents.** · Beta 0.7.6r6 · Android 10+ (arm64-v8a) · Apache-2.0

[Português (Brasil)](README.pt-BR.md)

> **Beta software.** KeepOnGo has been validated on a limited set of devices and accounts. It is not
> guaranteed to work on every Android device. Read [Known limitations](#known-limitations) before
> relying on it.

## What is KeepOnGo?

KeepOnGo is an Android app for **agent-driven development**: you describe a task, an AI coding agent
works on a folder on your device, and you follow, approve and reply through a conversation designed
for small screens. It is not a desktop code editor squeezed into a phone; the agent does the editing
and running, and you supervise.

Design priorities, in order:

1. **Long-running work in the background**, including with the screen locked, plus recovery of
   interrupted sessions.
2. **Your existing accounts and subscriptions** through each agent's official login. API keys are not
   required (but are supported where the agent offers them).
3. **A light app:** native Android Views, a Rust core and no heavy frameworks. Languages and tools
   are installed only when a project needs them.
4. **Self-sufficiency:** KeepOnGo itself is developed, built and signed on an Android phone, inside
   KeepOnGo.

## Supported agents

| Agent | Integration | Sign-in |
|---|---|---|
| **Claude Code** (Anthropic) | `stream-json`, permission prompts in the UI | Official `claude` login (subscription or Console account) |
| **Codex** (OpenAI) | `codex exec --json` | Official `codex login` (browser or device code) |
| **Antigravity** (Google) | Official ACP server (`antigravity acp`) | Google account via the official CLI |
| **OpenCode** | ACP (`opencode acp`) | Provider login or API key, through the official CLI |

KeepOnGo does not ship these agents. They are downloaded from their official sources when you choose
to install them and remain subject to their vendors' licenses and terms. KeepOnGo is not affiliated
with Anthropic, OpenAI, Google or the OpenCode project.

## Main features

- **Background execution:** a foreground service with wake/Wi-Fi locks keeps agents running while
  the app is closed or the screen is locked.
- **Session recovery:** every session is logged locally. If Android kills an agent, KeepOnGo can
  resume it automatically (bounded retries) with the same model and effort. This is best effort, not
  a guarantee; see limitations.
- **Permissions in the UI and in notifications:** Allow / Always / Deny cards for agents that support
  interactive approval, and live permission modes.
- **Dynamic model and effort catalogs** read from each agent; switch models inside a conversation
  without losing history.
- **Folders and sessions:** projects in the app's private area or any folder you grant access to;
  Git works there. Sessions can be organized in folders with drag and drop.
- **Attachments:** files are copied and referenced for the agent; images are sent natively where the
  agent supports them.
- **Quotas:** usage information where a vendor exposes it to the user's own session.
- **Integrated terminal:** real PTY shell with Ctrl+C, selection/copy; password input is never kept in history.
- **Tools inventory:** installed components with version, origin and size; essentials are protected.
- **On-demand toolchains (`pkg`, from the terminal or by agents):** Git, Node.js, Python, C/clang, Rust, Go, Java, Kotlin, Android
  build tools and more, from the Termux package repository, verified with OpenPGP (see Security).
- **Adaptive interface:** one or two panes chosen from the window size (phones, tablets, multi-window).
- **10 interface languages** (see below), including right-to-left layouts.

## Installation and requirements

- Android 10 (API 29) or newer, **64-bit ARM (arm64-v8a)** only. 32-bit and x86 devices are not
  supported.
- Download `KeepOnGo.apk` from the [release page](../../releases) and check its SHA-256 against the
  value published with the release. Allow installation from your browser or file manager.
- **Storage:** the APK is about **10 MB**. The Linux runtime downloaded on first use takes roughly
  **100 MB**, and each agent or toolchain adds more (for example, Claude Code ≈ 330 MB; Rust ≈ 570 MB;
  Java ≈ 240 MB). Plan for several hundred MB to a few GB depending on what you install.
- A network connection and an account for at least one agent.

First steps:

1. Open **Agents**, tap **Install** on an agent, then **Sign in** and finish the official login.
2. Open **Settings → Continuous execution** and allow unrestricted battery use and notifications.
   Some manufacturers need extra steps; the app shows vendor-specific guidance when it recognizes
   the device maker.
3. In **Tasks**, choose a folder, model, effort and permission mode, describe the task and send.

Updates install over the previous version and keep data and logins, as long as the APK is signed
with the same certificate (see [Signing](#signing)).

## Building from source

KeepOnGo is built **on Android (aarch64)**, without Gradle:
`cargo → kotlinc → d8 → aapt2 → aligned zip → apksigner`.

```sh
# inside KeepOnGo (or a compatible Android aarch64 runtime)
pkg install rust c android python
export KOG_SDK="$HOME/.kogsdk"   # android.jar (API 36) and YOUR signing key, outside the repo
sh tools/build-apk.sh            # -> build/KeepOnGo.apk
sh tools/run-tests.sh            # Rust + JVM test suites
```

The full recipe (tool versions, an isolated Alpine/musl tree, clean-clone and reproducibility
procedure) is in [docs/BUILD.md](docs/BUILD.md). The build never generates a signing key silently.
Building on desktop Linux/x86_64 is not supported at this stage.

## Architecture

```
Android app (Kotlin, native Views, no AndroidX)
  UI · AgentService (foreground service) · sessions · logins · tools
        │ JNI
Rust core (tokio)
  supervisor (processes, PTY, JSONL logs, local proxy) · protocols:
  Claude stream-json · ACP (Antigravity, OpenCode) · Codex exec --json · pkg installer
        │ exec hooks
Runtime
  libkogexec (bionic/musl) · kogload (static ELF loader) · relocated Termux packages
```

Termux packages are relocated into the app's private prefix (same-length paths), and an exec hook
works around Android's W^X restriction, so no root and no separate terminal app are needed. Details:
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/DECISIONS.md](docs/DECISIONS.md).

| Path | Contents |
|---|---|
| `core/` | Rust core: supervisor, agent adapters, protocols, model catalogs, package installer, JNI bridge |
| `runtime/kogexec/` | Exec hooks (bionic/musl) and the static ELF loader |
| `android/` | Kotlin app: service, screens, login, tools, translations (`assets/i18n`) |
| `tools/` | Build, test and maintenance scripts |
| `docs/` | Build, architecture, decisions, licensing, package trust, limitations, results |

## Languages

English, 简体中文, हिन्दी, Español, العربية, Français, বাংলা, Português (Brasil), Bahasa Indonesia and
اردو. On first launch KeepOnGo follows the system language when supported, otherwise English; you can
change it in **Settings → Language**. Translations other than Portuguese were machine-generated and
need review by native speakers — contributions are welcome. Agents answer in the language you write
in; the setting only changes the interface.

## Known limitations

- **Device coverage:** validated on a small number of devices. Aggressive battery management by some
  manufacturers, or Android's phantom-process killer, can stop agents. Automatic resume reduces the
  impact but **cannot guarantee continuity**; "Force stop" disables automatic restart.
- **Unofficial platform builds:** Claude Code and OpenCode run as `linux-musl` builds, which their
  vendors do not officially support on Android. Vendor updates can break them.
- **Codex** has no interactive approvals in `exec` mode and runs with its own sandbox disabled
  (Android's app sandbox is the boundary).
- **Antigravity** updates itself; new versions may change behavior.
- **Translations** are machine-generated; RTL and long texts were not checked on every screen size.
- **Package trust:** Termux packages are verified with OpenPGP; agents installed through npm and the
  Antigravity manifest rely on HTTPS plus the hashes published by the same source.
- Only Android user 0 (the primary user) is supported by the path relocation.

Complete list: [docs/LIMITATIONS.md](docs/LIMITATIONS.md).

## Security and permissions

KeepOnGo runs AI agents that can **read, write and execute** within the folders you give them.
Review permission modes carefully: in automatic modes, and for approved shell commands, an agent acts
with the app's full file access. KeepOnGo's exec hooks and loaders are **compatibility layers, not a
security sandbox**; the effective boundary is Android's per-app sandbox plus the storage access you
grant.

| Permission | Why |
|---|---|
| `INTERNET`, network/Wi-Fi state | Agents, logins, package downloads |
| `FOREGROUND_SERVICE` (`specialUse`), `WAKE_LOCK` | Keep agents running in the background |
| `POST_NOTIFICATIONS` | Progress, completion and permission prompts |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Optional: ask to be exempt from battery restrictions |
| `MANAGE_EXTERNAL_STORAGE` | Optional: work on folders outside the app ("All files access") |

Agent credentials are created by the official CLIs and stored in the app's private storage
(`allowBackup=false`). Secrets are redacted from KeepOnGo's own logs. Package trust and supply chain:
[docs/PACKAGE_TRUST.md](docs/PACKAGE_TRUST.md). Reporting vulnerabilities: [SECURITY.md](SECURITY.md).
Data handling: [PRIVACY.md](PRIVACY.md).

## Signing

Beta APKs are signed with the project's current certificate (SHA-256
`b65f42528ddaac0e3dfef729332f555a43b7d0b1fa607ecbd957131ac4669971`). Verify with
`apksigner verify --print-certs KeepOnGo.apk`. A future Google Play release would be signed through
Play App Signing with a different key; such builds could not update a sideloaded install in place
(see [docs/BUILD.md](docs/BUILD.md#8-signing)).

## Contributing

Issues and pull requests are welcome — especially device reports and translation reviews. Read
[CONTRIBUTING.md](CONTRIBUTING.md) first. Changes are tracked in [CHANGELOG.md](CHANGELOG.md).

## License

KeepOnGo's own code is licensed under the [Apache License 2.0](LICENSE) (see [NOTICE](NOTICE)).
The APK also contains third-party components under their own licenses — including GNU Bash and GnuPG
`gpgv` (GPL-3.0-or-later) and LGPL libraries — which are **not** relicensed. See
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [docs/LICENSING.md](docs/LICENSING.md); the
corresponding source code is published with each release. In the app: **Settings → About →
Third-party licenses**.
