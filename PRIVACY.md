# Privacy

KeepOnGo has **no analytics, telemetry, advertising or crash-reporting service**, and no KeepOnGo
server. The project does not receive your data.

## What stays on your device

- Conversations and session logs (JSONL), folders, preferences, attachments copies and the language
  setting, in the app's private storage.
- Agent credentials, created by each agent's official CLI in the app's private storage.
- Attachment copies are kept for 7 days in the app's private area so the agent can reread them, then
  deleted.
- If the app crashes, a technical report is written to the app's storage and **copied to your
  `Download` folder as `KeepOnGo-erro.txt`** so you can read or share it. It stays on the device;
  other apps with storage access can read files in `Download`. It contains the app version, Android
  version, device manufacturer and model, time and the error stack trace; common secret formats are
  redacted. Review it before sharing it in an issue.
- Uninstalling the app removes its private data (Android behavior). Projects you created in shared
  folders remain.

## What is sent over the network, and to whom

KeepOnGo itself only contacts the services needed for what you ask it to do:

| Destination | When | What |
|---|---|---|
| The agent's vendor (Anthropic, OpenAI, Google, or the provider you configured in OpenCode) | When you run a task or sign in | Your prompts, attached files and **the files the agent chooses to read** in the folders you allowed, plus command output, according to the agent's own behavior and the vendor's terms and privacy policy |
| `packages.termux.dev` | Installing the runtime or tools | Package downloads (standard HTTP requests) |
| `registry.npmjs.org` | Installing/updating Claude Code, Codex, OpenCode | Package downloads |
| Antigravity's official update endpoint | Installing/updating Antigravity | Manifest and package download |
| `opencode.ai` | Only if you use OpenCode Go and open quotas | Usage request with your local OpenCode key |
| Git remotes, websites, package registries | When an agent or you run such commands | Whatever the command sends |

Once an agent is running, **its network traffic is decided by the agent**, not by KeepOnGo. Review each
vendor's privacy policy. KeepOnGo does not add device identifiers to these requests.

## Files the agents can access

Agents work in the folder you select for each task. With "All files access" granted, the app — and
therefore an agent running a command — can technically reach other files in shared storage. Choose
folders and permission modes accordingly; see [SECURITY.md](SECURITY.md).

## Device information

To show battery guidance, the app reads the device manufacturer/brand locally (`Build.MANUFACTURER`).
The manufacturer and model are also written into local crash reports (see above). Neither is sent
anywhere by KeepOnGo.

## Contact

Questions about this document: open an issue in the repository (do not post personal data).
