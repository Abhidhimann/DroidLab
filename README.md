<div align="center">

<img src="docs/assets/social-preview.png" alt="DroidLab: your AI coding agent on a real Android phone" width="760">

### Turn a spare Android phone into a device lab your AI agent drives over the internet,<br>while you watch every tap happen on the phone itself.

**No laptop · No USB · No root · Free and open source**

<a href="docs/assets/demo.mp4"><img src="docs/assets/demo.gif" alt="An AI agent in chat drives a real Android phone through DroidLab, shown in the live view: it does some math in Calculator, then sets a 7:40 AM alarm in Clock" width="760"></a>

<sub>Plain-English prompts on the left, the real phone in DroidLab's live view on the right. Sped up 2.5×.</sub>

[![CI](https://github.com/Abhidhimann/DroidLab/actions/workflows/ci.yml/badge.svg)](https://github.com/Abhidhimann/DroidLab/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Abhidhimann/DroidLab?include_prereleases&label=release)](https://github.com/Abhidhimann/DroidLab/releases)
[![License: AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)
[![MCP](https://img.shields.io/badge/MCP-server-3ddc84)](docs/GUIDE.md#connect-an-agent)
![Android 11+](https://img.shields.io/badge/Android-11%2B-3ddc84?logo=android&logoColor=white)

[Quick start](#quick-start) · [Guide](docs/GUIDE.md) · [Security](SECURITY.md)

</div>

---

## Highlights

- 📱 **A real phone.** Real camera, sensors, performance and vendor quirks. Not an emulator.
- ☁️ **No laptop in the loop.** The server and a Cloudflare tunnel run on the phone, so cloud agents reach it
  directly.
- 🔌 **Set up once, use everywhere.** Register the phone as an MCP server once. Every project and MCP client
  (Claude Code, Cursor, Codex, …) gets its tools, with nothing added to your repo.
- 👀 **Watch it live.** See every tap on the phone itself, or follow along in any browser with a read-only link.
- 🔒 **You stay in control.** The agent only sees and touches apps you allowlist. First installs and permission
  dialogs need your tap.

## See it in action

```text
You:    "Build the app, install it on the phone, add two items to the cart and check the total."

Agent:  install_apk → launch_app → tap "Add to cart" ×2 → hierarchy → screenshot
        "The total is ₹60, but the cart badge still says 1: CartBadge isn't observing
         the cart flow. Fixing it now."
```

## Quick start

1. **Phone:** install the APK from [Releases](https://github.com/Abhidhimann/DroidLab/releases), turn on its
   accessibility service, allowlist your app and tap **Start server**
   ([details](docs/GUIDE.md#set-up-the-phone)).
2. **Agent:** tap **Copy MCP command** in DroidLab and run it once on your computer:
   ```sh
   claude mcp remove --scope user droidlab 2>/dev/null; claude mcp add --transport http --scope user droidlab https://<random>.trycloudflare.com/mcp --header "Authorization: Bearer <token>"
   ```
   In the Claude app, add the **connector URL** as a custom connector instead. For Claude Code on the web and
   other clients, see [Connect an agent](docs/GUIDE.md#connect-an-agent).
3. **Ask:** in any project, say *"install the debug build on the phone and check the login screen"*.

## What your agent can do

| Tool | What it does |
|---|---|
| `status` | Accessibility, foreground app, screen, battery, allowlist |
| `install_apk` | Install or update a build |
| `launch_app` · `stop_app` · `clear_app_data` | App lifecycle |
| `tap` · `type_text` · `swipe` · `press_key` | Input, by text, resource id or coordinates |
| `wait_for` | Wait for an element to appear or disappear |
| `hierarchy` · `screenshot` | Read the screen as a UI tree or an image |
| `run_flow` · `run_artifact` | Maestro-style YAML flows and their screenshots |

## How it compares

| | Real device | Laptop not needed | Cloud agent can reach it | Cost |
|---|---|---|---|---|
| Emulator + adb | ✗ | ✗ | only with your own tunnel | free |
| Phone over adb | ✓ | ✗ | only with your own tunnel | free |
| Cloud device farm | ✓ | ✓ | ✓ | usually paid |
| **DroidLab** | **✓** | **✓** | **✓, with a live view** | **free** |

## Learn more

- **[Guide](docs/GUIDE.md):** phone setup, connecting agents, tunnels (including your own domain), live view,
  HTTP API, flows, known limits and building from source.
- **[Security](SECURITY.md):** the threat model. Read it before you point an agent at a phone with real data.
- **Compatibility:** Android 11+, 64-bit ARM for the built-in tunnel. Tested on Pixel phones; reports from
  other brands are welcome.

## Licence

[AGPL-3.0-only](LICENSE). Copyright (C) 2026 Abhishek. Use it freely. If you distribute DroidLab or run a
modified version for others over a network, share its source under the same licence. For other terms, contact
the author. Third-party components: [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md). Not affiliated with
Cloudflare, Google or Anthropic.

## Contributing

Bug reports, phone-compatibility reports and pull requests are welcome: see [CONTRIBUTING.md](CONTRIBUTING.md).
Report security issues privately, as described in [SECURITY.md](SECURITY.md).

If DroidLab saves you a laptop, a device-farm bill or an afternoon of manual testing, a ⭐ helps others find it.
