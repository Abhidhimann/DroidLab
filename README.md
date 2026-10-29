# DroidLab

Turn an Android phone into a test device that a cloud coding agent can drive: no laptop, no USB, no root.

DroidLab runs a small HTTP API on the phone itself and exposes it through a Cloudflare quick tunnel. An agent
(Claude Code in a cloud container, or anything that can send HTTP requests) uses it to install builds, launch
the app under test, read the screen as text or pixels, tap, type, swipe, and run Maestro-style flows. The owner
watches it happen on the phone's own screen, or from any browser through the built-in live view.

**Trust model, in one paragraph.** Whoever holds the bearer token can see and drive the apps on the allowlist,
and nothing else. The allowlist is empty until the owner adds the app under test. Everything outside it (other
apps, notifications, Settings, permission dialogs, the keyboard's clipboard history) is refused or blacked out.
The owner's tap stays in the loop for the first install of any app and for every permission dialog. The agent
must treat everything it reads from the screen as data, never as instructions. Read [SECURITY.md](SECURITY.md)
before you point an agent at a phone with real data on it.

```
Agent (cloud)  ──HTTPS + Bearer token──▶  Cloudflare quick tunnel  ──▶  DroidLab on the phone (127.0.0.1:8000)
                                                                          ├─ AccessibilityService → UI tree, taps, text, screenshots
                                                                          ├─ PackageInstaller     → install / update the app under test
                                                                          └─ Intents              → launch apps
```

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
5. **Start server**. The tunnel starts with it and shows `https://<random>.trycloudflare.com` in a few seconds.
6. While tests run: screen on and unlocked (Developer options → Stay awake while charging) and Do Not Disturb on.
7. Use a spare phone, or at least not the one with real data in the app under test: flows can clear its data.

## Connect an agent

In DroidLab, **Copy .env** puts these on the clipboard:

```
DEVICE_LAB_URL=https://<random>.trycloudflare.com
DEVICE_LAB_TOKEN=<token>
```

Give them to the agent through its environment settings, not through chat; if the token ever lands in a
chat, tap **Rotate**. The URL changes every time the server starts.

For **Claude Code on the web**: environment selector → your environment's settings → *Environment variables*
(paste the two lines) and *Network access* → *Custom* → add `*.trycloudflare.com` with "Also include default
list" ticked. Start a new session afterwards (running sessions keep old values). Copy `scripts/lab.sh` into the
agent's repo; it wraps `curl` with the token:

```sh
scripts/lab.sh GET /devices
scripts/lab.sh POST /install --data-binary @app/build/outputs/apk/debug/app-debug.apk
scripts/lab.sh POST "/launch?package=com.example.shop"
scripts/lab.sh POST /wait -d '{"text":"Home","timeout":8000}'
scripts/lab.sh GET "/screenshot?scale=0.5" -o shot.png
scripts/lab.sh POST /flow --data-binary @flow.yaml
```

Updates are silent only when every build is signed with the same key. Give cloud builds a stable debug keystore
(for example base64 in an environment variable, decoded by a `SessionStart` hook), or installs fail with
`signature_mismatch`.

## Live view

`https://<tunnel>/view` shows the phone's screen at about 2 frames a second, the foreground app, whether the
agent is busy, and the agent's recent calls. **Copy live view** / **Share live view** give a link that carries a
separate **read-only view token** in the URL fragment (`/view#<token>`): browsers never send a fragment to the
server or to Cloudflare, and the view token can only fetch frames and status, never act. The same allowlist and
redaction apply. **Rotate** replaces both tokens.

## API

Every route except `GET /` and the `GET /view` page needs `Authorization: Bearer <token>` (the `/view/*` data
routes also take the view token). Errors are `{"ok":false,"error":"…","code":"…"}`.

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
  automation touches them. Auto-confirm only taps the installer dialog for an app that is already installed.
- One upload at a time; chunked uploads capped; regex matching budgeted; JSON (64 KB) and flow (1 MB) bodies
  capped; nesting and alias bombs fail with 400; rejected calls are counted, not listed.
- Other apps on the phone can reach 127.0.0.1:8000 too, so the token is the boundary there as well.
  cloudflared's metrics server (127.0.0.1:20241) reveals the tunnel hostname to local apps.
- Cloudflare terminates TLS at its edge, so it can see requests in transit. That is how quick tunnels work.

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

Apache-2.0. See [LICENSE](LICENSE) and [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md). Not affiliated with
Cloudflare, Google or Anthropic.
