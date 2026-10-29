# Why DroidLab exists

The author develops a Kotlin + Compose point-of-sale app and uses a cloud-hosted coding agent (Claude Code) to
work on it. The agent could build the app but could only test it on an emulator running on a laptop at home,
through an ad-hoc Python server wrapping adb and Maestro. That meant the laptop had to stay on, the emulator
had no camera or real performance, and the setup fell over whenever the network changed.

The options considered before writing DroidLab:

| Option | Why not |
|---|---|
| Phone + wireless debugging + laptop | still needs the laptop |
| Termux on the phone + `adb connect localhost` + a Python server | works, but wireless debugging drops on reboot or network change, Termux gets killed, and there's no Maestro |
| GitHub Actions emulator | no live view, costs minutes, not a real phone |
| Existing on-device MCP servers | good references, but tied to a hub or a licence the author didn't want |

So: a small app on the phone that exposes the same API the laptop server had (so the agent's existing skill kept
working), with an accessibility service as eyes and hands, a bundled Cloudflare tunnel so no laptop is needed, and
an allowlist as the privacy boundary, because it runs on a personal phone. It was built and security-tested with
the same agent it was built for.
