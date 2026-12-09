# Contributing

## Layout

```
app/src/main/java/dev/droidlab/app/
  AppGraph.kt                 hand-wired singletons (no DI framework)
  core/                       prefs, call log, LabException (API errors)
  security/                   TokenStore (bearer + view token), PackageAllowlist, UploadTickets
  service/                    LabForegroundService (server lifetime), LabAccessibilityService (screen access)
  server/                     LabServer (Ktor CIO, auth), routes/ (one file per route group), ApiSupport
  mcp/                        McpHandler (JSON-RPC, no Android types), DeviceTools (the tools), AgentGuide
  device/                     DeviceController (allowlist checks, taps, waits), UiTreeBuilder, Screenshotter,
                              TextInput, Gestures, ApkInstaller, SettingsAutomation
  flow/                       FlowParser (Maestro subset), FlowRunner, RunStore
  tunnel/                     TunnelManager (bundled cloudflared), QuickTunnelRelay, NamedTunnel
  presentation/               Compose settings screen (MVI: LabContract, LabViewModel, LabScreen)
app/src/main/assets/view.html the live view page
scripts/                      lab.sh (agent side), security-check.sh (black-box regression)
```

`DeviceController` is the only place that decides what the agent may see or touch; keep every new route behind
it. A new action gets a REST route and an MCP tool calling the same code, and a line in `AgentGuide` if the
agent needs to know when to use it. Anything that reads the screen must go through the allowlist checks there.

## Build and test

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The build downloads the pinned cloudflared release once into `~/.gradle/caches/droidlab/`. To bump it, change
`version` and `sha256` together in `app/build.gradle.kts` (the digest is on the GitHub release page).

For the black-box security regression, run the app on an emulator with the accessibility service enabled, start
the server, and run `scripts/security-check.sh` with `DEVICE_LAB_URL` and `DEVICE_LAB_TOKEN`. Debug builds accept
two launch extras that make this scriptable:

```sh
adb shell am start -n dev.droidlab.app/.MainActivity --ez droidlab.debug.start_server true --ez droidlab.debug.export_token true
# set the accessibility service after the app has run once (toggle off/on if it doesn't bind)
adb shell settings put secure enabled_accessibility_services dev.droidlab.app/dev.droidlab.app.service.LabAccessibilityService
adb shell run-as dev.droidlab.app cat files/debug-token.txt | head -1   # bearer token (line 2 is the view token)
adb forward tcp:8000 tcp:8000
DEVICE_LAB_URL=http://localhost:8000 DEVICE_LAB_TOKEN=... scripts/security-check.sh --heavy
```

These extras do nothing in release builds. Never run attack tests against a phone with real data.

## Style

Kotlin, Compose, coroutines; match the surrounding code. Comments explain why, not what. Errors the API returns
are `LabException(status, code, message)`; messages must never contain the token or name a non-allowlisted app.
Add a unit test for parser or selector changes (`app/src/test`), and a case to `scripts/security-check.sh` for
anything that touches auth or the allowlist.

## Licence of contributions

DroidLab is AGPL-3.0-only. By sending a pull request you agree that your contribution is licensed under the
same terms. The author may later ask contributors of substantial changes to sign a contributor licence
agreement, so that the project can also be offered under other terms (see the README's Licence section).

## Releasing

Releases are signed APKs on GitHub Releases, built by `.github/workflows/release.yml` on a `v*` tag.

One-time setup, on a machine you control:

```sh
keytool -genkeypair -v -keystore droidlab-release.jks -alias droidlab -keyalg RSA -keysize 4096 -validity 10000
base64 -i droidlab-release.jks | pbcopy        # macOS; `base64 -w0` on Linux
```

Add repository secrets `DROIDLAB_KEYSTORE_BASE64`, `DROIDLAB_KEYSTORE_PASSWORD`, `DROIDLAB_KEY_ALIAS`,
`DROIDLAB_KEY_PASSWORD`. Keep the keystore file out of the repo (it's gitignored) and back it up: users can only
update over an APK signed with the same key.

Then:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts` (the tag must match `versionName`).
2. Add a `## vX.Y.Z` section to `CHANGELOG.md`: it becomes the release notes.
3. Merge to `master`. Optionally run **Actions → Release → Run workflow** on `master` first: a dry run that checks
   the secrets, builds and signs the APK and keeps it as a workflow artifact, without publishing anything.
4. Tag the merge commit and push the tag:
   `git tag -a vX.Y.Z -m "DroidLab vX.Y.Z" && git push origin vX.Y.Z`

The workflow checks the secrets, the tag and the changelog first, then attaches `droidlab-vX.Y.Z.apk` and its
SHA-256 to the release, and adds the APK's checksum and the signing certificate's SHA-256 to the notes. GitHub adds the source archives, which together with the licence satisfy AGPL's
source requirement for the APK.
