# Privacy

KeepOnGo has **no analytics, telemetry, advertising or crash-reporting service**, and no KeepOnGo
server or KeepOnGo user account. The project does not receive your data. Accounts used to sign in to
Claude Code, Codex, Antigravity or OpenCode belong to those providers, not to KeepOnGo.

## What stays on your device

- Conversations and session logs (JSONL), folders, preferences, attachments copies and the language
  setting, in the app's private storage.
- Agent credentials, created by each agent's official CLI in the app's private storage.
- Optional API keys entered in Settings are stored in the app's private `keys` preferences and passed
  only to the selected agent CLI as authentication credentials. KeepOnGo does not send them to a
  KeepOnGo server.
- Session transcripts and logs remain in app-private storage unless the user exports/shares them.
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
| Google Play / Play Feature Delivery | When you choose to install Claude Code, Codex or OpenCode in the Play build | Google Play receives the module-install request and delivers that agent module; KeepOnGo does not fetch the agent from npm or a vendor endpoint in the Play build |
| `packages.termux.dev` | Installing the GitHub APK runtime or user-requested terminal tools | Authenticated package/index requests; the Play build supplies its essential base offline, while terminal commands may contact package sources when you request them |
| `registry.npmjs.org` | Installing/updating agents in the GitHub build, or commands you run in the terminal | Package downloads; the Play build does not use this registry to install/update its agent modules |
| Antigravity's official update endpoint | Installing/updating Antigravity in the GitHub build | Manifest and package download; the Play build does not install or update Antigravity |
| `opencode.ai` | Only if you use OpenCode Go and open quotas | Usage request with your local OpenCode key |
| Git remotes, websites, package registries | When an agent or you run such commands | Whatever the command sends |

When you submit a task, the chosen agent CLI sends your prompt to the account/provider you selected.
It may also send files it reads from the working folder, attachment contents, tool results and
authentication material. This traffic goes to the agent/provider, not to KeepOnGo. Provider retention,
training and deletion practices vary; consult that provider's terms and privacy policy. A task may
also run commands that contact other services. KeepOnGo cannot inspect or control all network traffic
created by an agent or a command you run in the terminal.

For Claude Code, sign-in is performed by the unmodified official CLI through its native Anthropic flow.
KeepOnGo does not accept or store `CLAUDE_CODE_OAUTH_TOKEN`, read the CLI credential file contents, or
proxy Claude requests. The CLI writes its own authentication state in its normal private home directory;
KeepOnGo checks only file metadata to show whether the CLI is connected. A user-owned `ANTHROPIC_API_KEY`
is an optional separate API credential and is not required for subscription login. Any legacy
`CLAUDE_CODE_OAUTH_TOKEN` value saved by an earlier KeepOnGo version is deleted at app startup.

Once an agent is running, **its network traffic is decided by the agent**, not by KeepOnGo. Review each
vendor's privacy policy. KeepOnGo does not add device identifiers to these requests.

Agent login is performed by each vendor's official CLI and browser flow. KeepOnGo does not create a
KeepOnGo account. Provider tokens/API keys are retained locally until the user signs out, clears app
data or uninstalls the app; revoking or deleting a provider account/token must be done with that
provider. Removing a local session does not request deletion of data already sent to a provider.

## Files the agents can access

Agents work in the folder you select for each task. With "All files access" granted, the app — and
therefore an agent running a command — can technically reach other files in shared storage. Choose
folders and permission modes accordingly; see [SECURITY.md](SECURITY.md).

The **Privacy policy** link is available in Settings → About and opens this document. The public URL
must be updated on the canonical repository branch before a Play Console submission.

## Device information

To show battery guidance, the app reads the device manufacturer/brand locally (`Build.MANUFACTURER`).
The manufacturer and model are also written into local crash reports (see above). Neither is sent
anywhere by KeepOnGo.

## Contact

Questions about this document: open an issue in the repository (do not post personal data).
