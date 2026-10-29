# Third-party licences

DroidLab's code is original; no code was copied from the reference projects in the brief (§3), so the GPLv3
reference (android-remote-control-mcp) imposes nothing. Runtime dependencies and bundled binaries:

| Library | Licence |
|---|---|
| AndroidX (core, lifecycle, activity, Compose, Material 3) | Apache-2.0 |
| Ktor server (core, CIO) | Apache-2.0 |
| kotlinx.coroutines, kotlinx.serialization, kotlinx-io | Apache-2.0 |
| Kotlin standard library | Apache-2.0 |
| SnakeYAML Engine | Apache-2.0 |
| cloudflared (official release binary, unmodified, bundled as `libcloudflared.so`) | Apache-2.0 |
| SLF4J API (transitive, via Ktor) | MIT |
| Typesafe Config (transitive, via Ktor) | Apache-2.0 |

Apache-2.0: https://www.apache.org/licenses/LICENSE-2.0 · MIT: https://opensource.org/license/mit
