# Development

| | |
|---|---|
| **Audience** | Contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `AGENTS.md`, `android/app/build.gradle.kts`, `android/gradle/libs.versions.toml`, `linux/deckd/Cargo.toml` |

How to build, test, and change desx without breaking the phone/desktop contract.

## Toolchain

| Component | Version |
|---|---|
| Rust | edition 2024 (daemon) |
| JDK | 17 |
| Gradle / AGP | wrapper + `gradle/libs.versions.toml` |
| Android SDK | `compileSdk`/`targetSdk` 34, `minSdk` 26 |
| Kotlin | 2.0 (Compose compiler plugin) |

## Repository layout

```
android/            Kotlin + Compose app
linux/deckd/        Rust daemon
protocol/v1.md      Normative wire protocol
docs/               Documentation
packaging/          Installer + systemd unit
AGENTS.md           Agent/contributor rules
HANDOFF.md          Rolling work state
```

Build artifacts (`target/`, `build/`, `.gradle/`, `*.apk`) are gitignored.

## Build

```bash
# Daemon
cd linux/deckd
cargo build
cargo build --release

# Android
cd android
./gradlew assembleDebug
```

## Test

```bash
cd linux/deckd

# Safe, hardware-free subset
cargo test jitter_buffer
cargo test classify_frame
cargo test test_vc_

# Do NOT run the whole suite casually.
```

Several tests in `actions/discord.rs` and `actions/obs.rs` touch real hardware: they load PipeWire modules, spawn
`pacat`, change the default source, and connect to a running OBS. `cargo test` without a filter will hijack your
microphone for the duration of the run. See [`testing.md`](./testing.md).

The Android app currently has no unit or instrumentation tests.

## Conventions

- **Allowlist only.** Never add an action that executes arbitrary shell or accepts a command string from the network.
- **Protocol changes are a four-file change:** `protocol/v1.md` (normative), `docs/protocol.md` (catalogue),
  `linux/deckd/src/protocol.rs` / `actions/mod.rs`, and the Kotlin models in `model/Protocol.kt`.
- **Android lifecycle rule:** anything that must survive Activity recreation belongs in `DeckSession`, not in the
  Activity or a Composable.
- **Audio teardown rule:** every failure path that allocates a recorder, effect, or codec must release it. Prefer the
  unconditional `stopStreaming()` / `releaseResources()` helpers.
- **Concurrency rule:** do not hold two locks in different orders. The jitter buffer uses one mutex for this reason.
- **Logging:** `tracing` on the daemon, `Log` tags on Android (`DeckConnection`, `DeckService`, `PhoneMicStreamer`,
  `OggOpusStitcher`).
- **Formatting:** match the surrounding file. The Rust tree is not uniformly `rustfmt`-clean; do not reformat unrelated
  code.

## Agent workflow

`AGENTS.md` is mandatory reading for AI agents:

1. Read `HANDOFF.md` at the start of a session.
2. Keep diffs clean and verify compilation/tests before and after.
3. Update `HANDOFF.md` before finishing: current state, recent changes, next steps, decisions, known issues.
4. Protocol changes must be documented in `protocol/v1.md`.
5. Documentation changes must update the page's **Verified against** row.

`bugs.md` is intentionally gitignored and is local-only. Do not link to it from committed docs; use
[`limitations.md`](./limitations.md) for user-visible gaps.

## Release checklist

1. Bump `version` in `linux/deckd/Cargo.toml` and `versionName`/`versionCode` in `android/app/build.gradle.kts`.
2. `cargo build --release` and run the safe test subset.
3. `./gradlew assembleDebug` (or `assembleRelease` once signing is configured).
4. Re-run the manual QA matrix in [`testing.md`](./testing.md).
5. Update `docs/` pages touched by the release and `HANDOFF.md`.
6. Deploy: `./packaging/install.sh && systemctl --user restart deckd`; install the APK with `adb install -r`.

## Repository hygiene

Known gaps, not fixed here:

- No `LICENSE` file.
- No CI pipeline (no `.github/`) and no automated doc/link checks.
- `packaging/app-debug.apk` is committed; prefer attaching APKs to releases instead.
- `bugs.md` and `.commandcode/` are gitignored by design.
- `issues.md` at the repository root is a historical audit from an earlier milestone; treat it as historical and use
  [`limitations.md`](./limitations.md) for current, user-visible gaps.

## Related

- [`architecture.md`](./architecture.md)
- [`testing.md`](./testing.md)
- [`protocol.md`](./protocol.md)
- [`AGENTS.md`](../AGENTS.md)
