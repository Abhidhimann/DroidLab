# Security

DroidLab gives a remote party the ability to read and drive parts of a personal phone. This file says exactly
which parts, what it does not protect against, and how to report a problem.

## Threat model

| Who | What they can do | What stops them |
|---|---|---|
| Anyone who learns the tunnel URL | `GET /` (endpoint list, version), the OAuth metadata, and registering an OAuth client and opening its sign-in page, which grant nothing. Everything else, `/mcp` included, is 401. | A 256-bit random bearer token, compared in constant time. Rejected calls are counted on the owner's screen. Bodies are never read before the token check. |
| A token holder (the agent, or a leaked token) | See and drive **allowlisted apps only**: install and launch them, read their UI tree and screenshots, tap, type, swipe, run flows, force-stop and clear their data. | The allowlist (empty by default). Anything else in front returns 403 without naming the app; screenshots refuse other apps' windows and black out system windows and the keyboard; typing checks the focused field's owner; taps must land on an allowlisted window. Settings, the installer and permission dialogs can never be allowlisted, so the agent can't grant permissions, enable services or change device settings. First installs need the owner's tap. One request at a time; upload sizes, body sizes, regex time and parser depth are capped. |
| A token holder while the owner has **Full phone control** on | Everything above, for every app and system screen: Settings, permission dialogs, the notification shade, the keyboard, other apps' content. | Only DroidLab's own screen (it shows the token) stays refused. The switch is owner-only (on the phone, behind a confirmation; no route or tool changes it), off by default, reported by `status`, and shown in the server notification. Use it only on a phone without personal data. |
| A holder of a one-time upload URL (`install_apk`) | One `POST` of an APK, within 10 minutes, installed under exactly the same rules as `/install`. | The ticket in the URL is 256 random bits, single use (spent before the body is read, whatever the outcome), in memory only, at most 8 open, and dropped on **Rotate** or a restart. It is redacted from the call log. |
| A signed-in OAuth client (a Claude custom connector) | The same as a token holder, but on `/mcp` only. | Signing in needs the DroidLab token on the sign-in page, five wrong tries per 10 minutes. PKCE S256, exact https or loopback redirect URIs, single-use one-minute codes. Access tokens last an hour, refresh tokens 30 days and rotate on every use; all are stored as SHA-256 hashes and bound to the MCP URL they were issued for. Unused registrations are capped and evicted first. **Rotate** signs every client out. |
| A holder of the live-view token | Watch frames and read status, with the same allowlist and redaction. | The view token is only accepted on `/view/*`. |
| Another app on the same phone | Reach 127.0.0.1:8000 (needs the token), read the tunnel hostname from cloudflared's metrics port (127.0.0.1:20241), and reach the quick-tunnel relay port for the few seconds it exists at start. | The token. The relay accepts one bounded request and closes once the tunnel is registered. |
| A malicious APK offered as "the app under test" | Install only if its package name is on the allowlist, and only with the owner's tap if that package isn't installed yet; Android enforces the signing key on updates. | Allowlist, first-install gate, platform signature check. |
| Anyone with the named-tunnel token (if one is set) | Run a connector for the owner's tunnel and receive some of its requests, bearer tokens included. | The token is stored AES-GCM encrypted like the bearer token, never shown again, and passed to cloudflared in its environment, not its command line or log. If it leaks, refresh it in the Cloudflare dashboard. |
| Cloudflare | Sees requests in transit: its tunnels, quick or named, terminate TLS at its edge. | Nothing. Don't use the tunnel if that matters to you. |

## What DroidLab does not protect against

- **Screen content is untrusted input for the agent.** Text on screen can try to instruct the agent. DroidLab
  can't fix that; the agent must treat everything it reads as data.
- **A debuggable (debug) build plus USB debugging.** `adb run-as` can read the app's files, and debug builds
  accept the `droidlab.debug.*` launch extras that start the server and write the token to the app's private
  files for emulator-based tests. Use release builds on a phone that others can plug into.
- **A compromised phone or a rogue accessibility service.** Out of scope.
- **Mistakes in the allowlist.** If the owner allowlists a chat or banking app, the agent can read it.
- **Full phone control.** With it on, the allowlist protections are off by the owner's choice; a leaked token
  is then a leaked phone.
- **Secure flag screens** are black, which is a limit, not a protection you should rely on.

## Supported versions

Only the latest release. There is no backporting.

## Reporting a vulnerability

Please report privately through GitHub's "Report a vulnerability" (Security → Advisories) on this repository
rather than a public issue. Include the build (version name or commit), the Android version, and steps to
reproduce. You'll get an acknowledgement within a week.

## Design notes

- Tokens: 32 random bytes, base64url, AES-GCM encrypted with a key in the Android Keystore. Backups and device
  transfer are excluded. Rotation replaces both tokens.
- The server binds 127.0.0.1 only (Ktor CIO). No CORS plugin, so browsers can't send the Authorization header
  cross-origin.
- MCP (`POST /mcp`) is a second front door to the same code: tools call the same `DeviceController` methods as
  the REST routes, so the allowlist, the device lock and the limits are shared. It refuses any request with an
  `Origin` header (DNS-rebinding guard; agents' MCP clients don't send one), and tool errors never include
  exception text.
- Accessibility windows, not just the active window, decide what is visible and touchable.
- `scripts/security-check.sh` exercises the boundaries black-box; keep it green.
