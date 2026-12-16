# Changelog

Each `## vX.Y.Z` section becomes the notes of the GitHub release with that tag.

## Unreleased

- **Claude custom connectors**: `/mcp` now supports OAuth sign-in as the MCP authorization spec describes, so the
  phone can be added in the Claude app as a custom connector and Claude calls it directly. **Copy connector URL**
  gives the address; the sign-in page asks for your DroidLab token. The bearer token keeps working for Claude
  Code, scripts and other clients, and **Rotate** signs every connector out.

## v0.1.1

### Fixed

- **Copy MCP command** can be rerun: it removes any older `droidlab` entry before adding the new one, so
  re-registering after a server restart or a **Rotate** no longer fails with *"MCP server droidlab already
  exists in user config"*.

## v0.1.0

First public release. DroidLab turns a spare Android phone (Android 11+, 64-bit ARM for the built-in tunnel)
into a test device a cloud coding agent can drive: no laptop, no USB, no root.

### Highlights

- **MCP server on the phone** (`POST /mcp`). Register it once for your user with **Copy MCP command** and every
  project can install, launch, read and drive the app under test, with no skill or script in its repo. 14 tools:
  `status`, `screenshot`, `hierarchy`, `tap`, `type_text`, `swipe`, `press_key`, `wait_for`, `launch_app`,
  `stop_app`, `clear_app_data`, `install_apk`, `run_flow`, `run_artifact`. The server's instructions teach the
  agent the rules; `GET /guide` serves them as text.
- **One-time install URLs.** `install_apk` returns a single-use, 10-minute upload URL, since a tool call can't carry
  an APK.
- **HTTP API** for agents without MCP: install (whole or chunked), launch, stop, clear, tap, type, swipe, key,
  wait, UI hierarchy, screenshots, and Maestro-style flows with screenshot artifacts.
- **Built-in Cloudflare tunnel**, so the phone is reachable from a cloud container without a laptop: a quick
  tunnel with no account, or a **named tunnel** on your own hostname, whose URL (and the agent's MCP settings)
  stays the same across restarts. Its connector token is stored encrypted; `status` reports the tunnel `mode`.
- **Live view** in any browser with a separate read-only token.
- **Adaptive app icon**, with a themed-icon layer for Android 13+ and a matching notification icon.

### Safety model

- An allowlist decides which apps the agent can see or touch; it is empty until you add the app under test.
- System screens, other apps, notifications and the keyboard are refused or blacked out.
- The owner's tap stays in the loop for the first install of an app and every permission dialog.
- **Full phone control** (opt-in, for spare phones): an owner-only switch on the phone, behind a confirmation,
  that lifts the allowlist so the agent can drive every app, Settings, permission dialogs, the notification shade
  (`press_key` `notifications` / `quick_settings`) and the keyboard. DroidLab's own screen stays off limits;
  `status` and the server notification show when it is on.
- 256-bit bearer token, encrypted with an Android Keystore key, rotatable from the app.
- See [SECURITY.md](https://github.com/Abhidhimann/DroidLab/blob/master/SECURITY.md) for the full threat model.

### Licence

AGPL-3.0-only. The server offers its source at `GET /`, in its MCP instructions and in the app.

### Known limits

No logcat; `FLAG_SECURE` screens can't be captured; force-stop, clear-data and install auto-confirm are tuned
for English Pixel phones. See [Compatibility and known limits](https://github.com/Abhidhimann/DroidLab/blob/master/docs/GUIDE.md#compatibility-and-known-limits).
