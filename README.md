<div align="center">

<img src="docs/assets/social-preview.png" alt="DroidLab: your AI coding agent on a real Android phone" width="760">

# DroidLab

**Your AI coding agent, on a real Android phone.**<br>
An MCP server that runs *on the phone*: your agent installs builds, taps, types, reads the screen and runs flows,
from the cloud, with no laptop, no USB and no root.

[![CI](https://github.com/Abhidhimann/DroidLab/actions/workflows/ci.yml/badge.svg)](https://github.com/Abhidhimann/DroidLab/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Abhidhimann/DroidLab?include_prereleases&label=release)](https://github.com/Abhidhimann/DroidLab/releases)
[![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)
[![MCP](https://img.shields.io/badge/MCP-server-3ddc84)](#connect-an-agent)
![Android 11+](https://img.shields.io/badge/Android-11%2B-3ddc84?logo=android&logoColor=white)

[Quick start](#quick-start) · [Connect an agent](#connect-an-agent) · [Tools](#what-your-agent-can-do) ·
[Security](SECURITY.md) · [API](#api)

</div>

---

Coding agents can write an Android app, but they can't *see* it run. Emulators need a laptop that stays on,
cloud device farms cost money and hide the device from you, and a cloud container can't reach a phone on your
desk. **DroidLab turns a spare Android phone into a device lab your agent drives over the internet**, while you
watch every tap happen on the phone itself.

A session looks like this (an illustrative example):

```text
You:    "Build the app, install it on the phone, add two items to the cart and check the total."

Agent:  install_apk  → installed com.example.shop 1.4.2
        launch_app   → com.example.shop
        tap "Lays"   → tap "Add to cart" → tap "Coke" → tap "Add to cart"
        hierarchy    → found "Total: ₹60"
        screenshot   → (looks at the cart screen)
        "Both items are in the cart and the total is ₹60. The badge on the cart icon
         still says 1, though: CartBadge isn't observing the cart flow. Fixing it now."
```

## Why DroidLab

- **A real phone, not an emulator:** real camera, sensors, performance and vendor quirks.
- **No laptop in the loop:** the server and a Cloudflare tunnel run on the phone, so a cloud agent reaches it
  directly. Close your laptop; the tests keep running.
- **Any project, zero setup in the repo:** register the phone **once** as an MCP server; every project and
  every MCP client (Claude Code, Cursor, Codex, …) gets the tools. The phone teaches the agent how to use it.
- **Private by design:** the agent can only see and touch apps you allowlist. Everything else (other apps,
  notifications, Settings, permission dialogs, the keyboard) is refused or blacked out. First installs and
  permission dialogs always need your tap.
- **Watch it live:** follow the agent from any browser with a read-only live-view link.
- **Open source** (AGPL-3.0), with a written [threat model](SECURITY.md) and a black-box security test suite
  run against an emulator in CI.

| Approach | Real device | Needs a laptop on | Cloud agent can reach it | Cost |
|---|---|---|---|---|
| Emulator on your laptop + adb | ✗ | ✓ | only with your own tunnel | free |
| Phone over USB / wireless adb | ✓ | ✓ | only with your own tunnel | free |
| Emulator in CI | ✗ | ✗ | ✓, but no live view | CI minutes |
| Cloud device farm | ✓ | ✗ | ✓ | usually paid |
| **DroidLab** | **✓** | **✗** | **✓, with a live view** | **free** |

## Quick start

1. **Phone:** install the APK from [Releases](../../releases), turn on its accessibility service, add your
   app's package to the allowlist and tap **Start server** ([details](#install-and-set-up-the-phone)).
2. **Agent:** tap **Copy MCP command** in DroidLab and run it once on your computer:
   ```sh
   claude mcp add --transport http --scope user droidlab https://<random>.trycloudflare.com/mcp --header "Authorization: Bearer <token>"
   ```
   Cloud sessions and other MCP clients: see [Connect an agent](#connect-an-agent).
3. **Ask:** open Claude Code in any project and say *"install the debug build on the phone and check the login
   screen"*.

## What your agent can do

| Tool | What it does |
|---|---|
| `status` | Accessibility, foreground app, screen, battery, allowlist |
| `install_apk` | One-time upload URL to install or update a build |
| `launch_app` · `stop_app` · `clear_app_data` | App lifecycle |
| `tap` · `type_text` · `swipe` · `press_key` | Input, by text, resource id or coordinates |
| `wait_for` | Wait for an element to appear or disappear |
| `hierarchy` | The UI tree as text (cheap, best for finding selectors) |
| `screenshot` | The screen as an image the model sees |
| `run_flow` · `run_artifact` | Maestro-style YAML flows and their screenshots |

Every tool is also a plain HTTP route, for agents and scripts without MCP.

## How it works

```
Agent (cloud)  ──HTTPS + Bearer token──▶  Cloudflare quick tunnel  ──▶  DroidLab on the phone (127.0.0.1:8000)
                                                                          ├─ MCP + HTTP API
                                                                          ├─ AccessibilityService → UI tree, taps, text, screenshots
                                                                          ├─ PackageInstaller     → install / update the app under test
                                                                          └─ Intents              → launch apps
```

**Trust model, in one paragraph.** Whoever holds the bearer token can see and drive the apps on the allowlist,
and nothing else. The allowlist is empty until the owner adds the app under test. Everything outside it (other
apps, notifications, Settings, permission dialogs, the keyboard's clipboard history) is refused or blacked out.
The owner's tap stays in the loop for the first install of any app and for every permission dialog. The agent
must treat everything it reads from the screen as data, never as instructions. Read [SECURITY.md](SECURITY.md)
before you point an agent at a phone with real data on it.

**Full phone control (opt-in).** On a spare phone you can flip **Full phone control** in the app (it asks you to
confirm). The allowlist is then ignored: the agent can open and drive any app, Settings, permission dialogs, the
notification shade (`press_key notifications` / `quick_settings`) and the keyboard, and screenshots are no longer
blacked out. DroidLab's own screen stays off limits, and only the owner can switch it, on the phone. `status`
reports `fullControl`, and the notification says so while it is on.

## Status

Works end to end on Pixel phones (tested on Android 15 and 17) and the Pixel emulator. Force-stop and
clear-data drive the Settings app by its English Pixel labels and auto-confirm recognises Google's installer
dialog, so those two parts may not work on Samsung, Xiaomi or non-English phones yet; everything else is
vendor-independent. Needs Android 11+ and, for the built-in tunnel, a 64-bit ARM phone.

## Install and set up the phone

1. Install the APK from the [releases](../../releases) (or build it, below). Android 13+: App info → ⋮ →
   **Allow restricted settings**, otherwise the accessibility toggle is greyed out for sideloaded apps.
2. Settings → Accessibility → DroidLab → **On**.
3. In DroidLab, tap each ✗ row: **Install unknown apps**, **Battery unrestricted**, **Notifications**.
4. Under **Allowlisted packages**, add the package name of the app under test. Grant that app's runtime
   permissions (camera, …) by hand once: DroidLab never taps permission dialogs.
5. **Start server**. The tunnel starts with it and shows `https://<random>.trycloudflare.com` in a few seconds
   (or your own hostname: see [Named tunnel](#named-tunnel)).
6. While tests run: screen on and unlocked (Developer options → Stay awake while charging) and Do Not Disturb on.
7. Use a spare phone, or at least not the one with real data in the app under test: flows can clear its data.

## Connect an agent

DroidLab is an [MCP](https://modelcontextprotocol.io) server: `https://<tunnel>/mcp`, with the same bearer token
as the rest of the API. Register it **once for your user**, not per project: every project, in any repo, then
sees the phone's tools (`status`, `install_apk`, `launch_app`, `tap`, `type_text`, `wait_for`, `screenshot`,
`hierarchy`, `run_flow`, …), and the server's instructions teach the agent the rules. No skill, script or file
needs to live in the app's repo.

**Claude Code on your computer.** In DroidLab, **Copy MCP command**, and run it once in a terminal:

```sh
claude mcp add --transport http --scope user droidlab https://<random>.trycloudflare.com/mcp --header "Authorization: Bearer <token>"
```

**Other MCP clients** (Cursor, Codex, …): **Copy MCP JSON** gives the `mcpServers` entry they take.

**Claude Code on the web.** Environment settings → *Network access* → *Custom* → add `*.trycloudflare.com` with
"Also include default list" ticked; *Environment variables* → paste the two lines from **Copy .env**:

```
DEVICE_LAB_URL=https://<random>.trycloudflare.com
DEVICE_LAB_TOKEN=<token>
```

and register the server from the environment's setup script, which runs before every session whatever the repo:

```sh
claude mcp add --transport http --scope user droidlab '${DEVICE_LAB_URL}/mcp' --header 'Authorization: Bearer ${DEVICE_LAB_TOKEN}'
```

The single quotes matter: Claude Code expands `${VAR}` in MCP server settings when it starts, so the setup
script never needs the token. Start a new session after changing either (running sessions keep old values).

Give the token to the agent through these settings, not through chat; if it ever lands in a chat, tap **Rotate**.
The quick-tunnel URL changes every time the server starts, so update the URL (or rerun the command) after a
restart, or set up a [named tunnel](#named-tunnel), whose URL never changes.

**Installing builds over MCP.** A tool call can't carry a 50 MB file, so `install_apk` returns a one-time URL and
the agent uploads with curl from its shell. The URL works once, expires after 10 minutes, can do nothing but
install, and is dropped on **Rotate**; it never shows in the call log.

Updates are silent only when every build is signed with the same key. Give cloud builds a stable debug keystore
(for example base64 in an environment variable, decoded by a `SessionStart` hook), or installs fail with
`signature_mismatch`.

### Without MCP

Every tool is also a plain HTTP route (below), and `GET /guide` returns the same instructions as text. Copy
`scripts/lab.sh` into the agent's repo; it wraps `curl` with the token:

```sh
scripts/lab.sh GET /devices
scripts/lab.sh POST /install --data-binary @app/build/outputs/apk/debug/app-debug.apk
scripts/lab.sh POST "/launch?package=com.example.shop"
scripts/lab.sh POST /wait -d '{"text":"Home","timeout":8000}'
scripts/lab.sh GET "/screenshot?scale=0.5" -o shot.png
scripts/lab.sh POST /flow --data-binary @flow.yaml
```

## Tunnel

The built-in tunnel is a Cloudflare quick tunnel unless you set up a named one.

### Quick tunnel limits

Cloudflare offers quick tunnels free, with no account, for testing and development:

- No uptime guarantee and no fixed lifetime. It runs until the server stops, the phone loses its network or
  Cloudflare drops it; DroidLab restarts it up to 5 times.
- A new random URL on every start, so the agent's settings need the new URL after each restart.
- At most 200 requests in flight (more get 429). DroidLab serves one at a time anyway.
- No server-sent events. DroidLab's MCP server doesn't use them.

### Named tunnel

A fixed URL on your own domain. It needs a free Cloudflare account and a domain added to Cloudflare.

1. Cloudflare dashboard → **Networking** → **Tunnels** → **Create a tunnel**, name it, **Create Tunnel**, pick
   any operating system and copy the installation command (it contains the token).
2. In DroidLab: **Use named tunnel**, enter the hostname you'll publish (e.g. `lab.example.com`), paste the
   command or the token, **Save**. Start the server; the dashboard then shows the tunnel connected.
3. In the tunnel's **Routes** tab: **Add route** → **Published application**, that subdomain and domain, and
   **Service URL** `http://127.0.0.1:8000` (DroidLab's port).

The agent's URL is now `https://lab.example.com` on every start, so the MCP command and `.env` are set once (on
Claude Code on the web, allow your hostname instead of `*.trycloudflare.com`). The token is stored encrypted and
never shown again; **Use quick tunnel** deletes it. Anyone with the token can run a connector for your tunnel and
receive its requests, bearer token included, so if it leaks, refresh it in the dashboard.

Either way, Cloudflare terminates TLS at its edge and can see requests in transit; the bearer token is what
keeps everyone else out.

## Live view

`https://<tunnel>/view` shows the phone's screen at about 2 frames a second, the foreground app, whether the
agent is busy, and the agent's recent calls. **Copy live view** / **Share live view** give a link that carries a
separate **read-only view token** in the URL fragment (`/view#<token>`): browsers never send a fragment to the
server or to Cloudflare, and the view token can only fetch frames and status, never act. The same allowlist and
redaction apply. **Rotate** replaces both tokens.

## API

Every route except `GET /`, the `GET /view` page and the one-time upload URL needs `Authorization: Bearer <token>`
(the `/view/*` data routes also take the view token). Errors are `{"ok":false,"error":"…","code":"…"}`.

| Route | Body / query | Result |
|---|---|---|
| `GET /` | | endpoint list, version (no auth) |
| `GET /status` | | accessibility, foreground (`"other"`, or `"system: …"` for a blocking system screen), busy, battery, tunnel, screen, allowlist |
| `GET /devices` | | `[{"serial":"droidlab","model","sdk","screen":"1080x2400","accessibility"}]` |
| `GET /hierarchy` | | Maestro-style tree: `attributes` (`text`, `accessibilityText`, `hintText`, `resource-id`, `class`, `bounds`, string booleans) + `children` |
| `GET /screenshot` | `?scale=0.5` | `image/png`; `X-DroidLab-Redacted: n` when system windows were blacked out; `X-DroidLab-Blank: true` when all black |
| `POST /install` | raw APK | `{"ok":true,"package","versionCode","versionName"}` |
| `POST /install/chunk` | `?id=<id>&index=<n>`, ≤ 16 MB part | then `POST /install/commit?id=<id>` (for builds near the tunnel's ~100 MB request limit) |
| `POST /launch` | `?package=` | fresh task of the launcher activity |
| `POST /stop`, `POST /clear` | `?package=` | force-stop / clear storage via Settings |
| `POST /tap` | `{"x":540,"y":1200}` or `{"text":"Save","index":0,"timeout":5000}` or `{"id":".*:id/save"}` | waits up to `timeout` for the element |
| `POST /type` | `{"text":"Lays","erase":false}` | appends to the focused field; `erase` replaces |
| `POST /swipe` | `{"from":[x,y],"to":[x,y],"ms":300}` | |
| `POST /key` | `{"key":"back"\|"home"\|"recents"\|"enter"\|"hide_keyboard"}` | `enter` is the keyboard's action key on the focused field |
| `POST /wait` | `{"text":"Home","timeout":8000,"visible":true}` | 200, or 408 on timeout |
| `POST /flow` | flow file as body or multipart | `{"passed","seconds","run_id","output","artifacts":["/runs/<id>/1-home.png"]}` |
| `GET /runs/<id>/<file>` | | artifact bytes |
| `POST /mcp` | JSON-RPC | MCP, Streamable HTTP, stateless (no sessions, no SSE; `GET /mcp` is 405). Rejects requests with an `Origin` header |
| `POST /install/upload/<ticket>` | raw APK | like `/install`; the one-time ticket from `install_apk` replaces the bearer token |
| `GET /guide` | | the agent instructions, as text |
| `GET /view`, `GET /view/status`, `GET /view/screenshot` | | the live view |

Text selectors are Maestro-style: equal to, or **full-match regex** of, the node's text, content description or
hint. Status codes: 400 bad input · 401 token · 403 not allowlisted / other app on screen / secure window ·
404 not found · 408 timeout · 409 busy (one device request at a time) · 413 too large · 422 install failed
(`signature_mismatch` for a different signing key) · 503 accessibility off / screen locked.

### Flows

A subset of Maestro: `appId` header, `launchApp` (`clearState`, `stopApp`), `stopApp`, `clearState`, `tapOn`
(text / `id` / `index` / `point: "50%,80%"` / `optional`), `inputText`, `eraseText`, `hideKeyboard`, `back`,
`pressKey` (back, home, enter), `assertVisible`, `assertNotVisible`, `extendedWaitUntil`, `scroll`, `swipe`,
`takeScreenshot`, `waitForAnimationToEnd`. Also `{"steps":[…]}` JSON with the same commands plus `waitFor`.
Unknown commands fail the flow with the supported list. A flow times out after 600 s and takes a `failure`
screenshot when it fails. `launchApp` does not force-stop first unless `stopApp: true`.

```yaml
appId: com.example.shop
---
- launchApp
- extendedWaitUntil:
    visible: "Home"
    timeout: 8000
- tapOn: "Stock"
- takeScreenshot: stock
```

## Security model

- The server binds 127.0.0.1 only; the tunnel is the only way in, and it is off until the owner starts it.
- 32-byte random tokens, AES-GCM encrypted with an Android Keystore key, compared in constant time, never logged.
  Backups and device transfer are excluded.
- **Allowlist.** Reading or acting needs an allowlisted app in front; the hierarchy only includes allowlisted
  windows; 403s don't name other apps (system screens are named so the agent can tell the owner what's in the
  way). Screenshots are refused while another app's window is on screen (split screen, PiP) and black out
  system windows and the keyboard. Coordinate taps must land on an allowlisted window; typing needs the focused
  field to belong to one.
- System helpers (Settings, installer, permission controller) can't be allowlisted; only DroidLab's own
  automation touches them. **Full phone control** lifts all of the allowlist rules above, except for DroidLab's
  own screen. Auto-confirm only taps the installer dialog for an app that is already installed.
- One upload at a time; chunked uploads capped; regex matching budgeted; JSON (64 KB) and flow (1 MB) bodies
  capped; nesting and alias bombs fail with 400; rejected calls are counted, not listed.
- Other apps on the phone can reach 127.0.0.1:8000 too, so the token is the boundary there as well.
  cloudflared's metrics server (127.0.0.1:20241) reveals the tunnel hostname to local apps.
- Cloudflare terminates TLS at its edge, so it can see requests in transit. That is how its tunnels work,
  quick or named.
- A named tunnel's token is stored like the bearer token and passed to cloudflared in its environment, never on
  its command line or in the log.

`scripts/security-check.sh` is the black-box regression (auth bypass attempts, path traversal, parser bombs,
limits, scope, leaks). Run it against an emulator, not a phone with real data.

## Build

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk (~57 MB, 38 MB of it cloudflared)
./gradlew :app:testDebugUnitTest :app:lintDebug
DEVICE_LAB_URL=http://localhost:8000 DEVICE_LAB_TOKEN=... scripts/security-check.sh [--heavy]
```

The build downloads the official `cloudflared-linux-arm64` release (version and SHA-256 pinned in
`app/build.gradle.kts`) and packages it as `lib/arm64-v8a/libcloudflared.so`. The app runs it from its
native-library directory, resolving Cloudflare's edge addresses itself because the static Go binary can't do
DNS on Android. See [CONTRIBUTING.md](CONTRIBUTING.md) for the layout, tests and the release process, and
[docs/ORIGIN.md](docs/ORIGIN.md) for why this exists.

## Known limits

- No logcat: a crash shows as the home screen in a screenshot or a failed `/wait`.
- `FLAG_SECURE` screens can't be captured. Custom-drawn UI without accessibility info is invisible to the tree.
- Heads-up notifications and the status bar are blacked out rather than hidden; keep Do Not Disturb on.
- Play Protect asks to scan newly sideloaded apps; DroidLab never taps it, and the owner has to.
- A new tunnel hostname can take a few seconds to resolve; a resolver that asked too early may cache the miss.
- The accessibility service declares `isAccessibilityTool`, needed on Android 14+ to see the installer's confirm
  button; fine for sideloading, not for a store listing.
- Google's developer verification for sideloaded apps (rolling out 2026–2027) may add steps later.

## Licence

Copyright (C) 2026 Abhishek.

DroidLab is free software: you can redistribute it and/or modify it under the terms of the
[GNU Affero General Public License, version 3](LICENSE) (AGPL-3.0-only). It comes with no warranty.

In short: use it freely, for any purpose. If you distribute DroidLab, or a modified version, you must give the
recipients its source under the same licence. If you run a modified version that people use over a network
(the agent API, `/mcp`, the live view), you must offer those users the source of that version; the server
already does this at `GET /` and in its MCP instructions, so a fork has to point `SOURCE_URL` in
`app/build.gradle.kts` at its own source.

For use under other terms (for example inside a closed-source product or service), contact the author.

Third-party components keep their own licences: see [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md). Not
affiliated with Cloudflare, Google or Anthropic.

## Contributing and support

Bug reports, phone-compatibility reports (especially Samsung, Xiaomi and non-English phones) and pull requests
are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md). Report security issues privately, as described in
[SECURITY.md](SECURITY.md).

If DroidLab saves you a laptop, a device-farm bill or an afternoon of manual testing, a ⭐ helps other people
find it.
