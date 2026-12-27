# MConnect — Weird Bugs & Edge-Case Audit Report

| | |
|---|---|
| **Repository** | `/home/afnan/Projects/MConnect` |
| **Revision audited** | `ed7c373` (`fix(audio,dms): address external review findings`), working tree clean |
| **Audit date** | 2026-12-27 |
| **Method** | Seven parallel module agents: full source audit → full-flow documentation → weird-bug/edge-case hunting → safe POC per finding → per-module reports aggregated here |
| **Total findings** | **157** — Critical: 0, High: 12, Medium: 51, Low: 79, Info: 15 |
| **Modules** | 7 (full reports appended below) |
| **Read-only** | No tracked source file was modified by the audit; POCs live in the session scratchpad |

## 1. Executive summary

All of MConnect (Rust daemon, Kotlin Android app, QML DMS plugin, packaging, and protocol docs) was split into seven modules and audited independently. Each agent documented the full flow of its module, hunted for non-obvious ("weird") bugs and edge cases — calibrated against the earlier real-world find where starting a recording silently unmuted the user's default sink/source — and attempted a proof-of-concept for every finding using hermetic shims, isolated network namespaces, temp directories, or deterministic simulations.

The strongest theme is **hidden system-state mutation and incomplete restoration**: actions that look read-only or local (recording start, phone-mic stop, screen-share start/stop, audio bridge start/stop, daemon shutdown) silently change global PipeWire, ALSA, ADB, or Android developer settings and do not always put them back. The second theme is **failure-path state corruption and lifecycle gaps** (daemon accept loop, runtime-state flags, recording session races, Android activity/service recreation, auto-reconnect overriding an explicit user disconnect). The third is **stale UI vs. daemon truth**, especially in the DMS plugin and Android Compose screens.

### 1.1 High-severity findings (all 12)

| ID | Module | Finding | POC |
|---|---|---|---|
| CORE-01 | Linux core | One `accept()` error permanently kills the WebSocket server; any LAN peer can trigger it with ~1000 unauthenticated half-open connections | Reproduced live (`ulimit -n 48`, isolated netns) |
| AUDIO-01 | Linux audio | `stop_phone_mic()` is not gated on `is_mic_active`; a stray/retried `discord_mic_stop` rewrites the default source and moves Discord capture | Reproduced (real module code + fake `pactl`) |
| AUDIO-02 | Linux audio | Daemon exit stops the bridge but never Discord capture; default source stays on `desx_mic` and an orphaned `ffmpeg` keeps recording | Simulated + live state evidence |
| AUDIO-03 | Linux audio | One 50 ms `pacat` stdin write timeout kills the phone-mic feeder permanently while `is_mic_active` stays `true` | Reproduced (real module code) |
| AUDIO-04 | Linux audio | Recording chunks are marked "sent" before delivery; undelivered chunks are never retried or acked and the files leak | Reproduced (real module code) |
| AUDIO-05 | Linux audio | `stop_vc_record()` racing a new `start_vc_record()` steals and finalizes the new session and aborts its dispatcher | Reproduced (real module code) |
| FEAT-01 | Linux features | `screen_share_stop` silently disables Wireless Debugging and disconnects all ADB transports, even when no screen share was active | Reproduced (live, fake `adb`) |
| ACONN-04 | Android connect | Starting "Screen Share" silently enables Developer Options and Wireless Debugging on the phone and leaves them on | Static-only (no device; exact write paths cited) |
| AFEAT-01 | Android features | Screen Share / Wireless-ADB paths permanently enable Developer Options + Wireless Debugging, bypassing the temp-dev-mode controller | Static deterministic script |
| AUI-01 | Android UI | Activity recreation (rotation/theme) after an explicit Disconnect silently reconnects | Simulated |
| AUI-02 | Android UI | Back/Cancel from the Pairing screen disconnects an already-active connection and stops the foreground service | Simulated |
| AUI-03 | Android UI | Starting Screen Share silently enables Developer Options and Wireless Debugging | Simulated |

### 1.2 High-severity fix status (post-fix verification, 2026-12-27)

All 12 High findings were fixed. Final verification at fix time:

- Rust: `cargo test --manifest-path linux/mconnect/Cargo.toml --locked --offline` → **183 passed, 0 failed, 1 ignored** (baseline 171 + 12 new regression tests); `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked --offline` → **0 warnings**.
- Android: `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon --offline` → **21 suites / 99 tests, 0 failures** (baseline 17 suites / 69 tests + 30 new JVM tests). Real `Settings.Global`/Compose-device behavior remains a hardware follow-up.
- Hermetic POCs were run pre-fix (bug present) and post-fix (bug absent) in the session scratchpad, using the same isolated netns / PATH-shim / deterministic-simulation approach as the audit.

| ID | Status | Fix implemented | Post-fix verification (POC + regression tests) |
|---|---|---|---|
| CORE-01 | Fixed | Recoverable `accept()` errors back off (25–500 ms) and keep serving; TLS + WebSocket handshakes bounded at 10 s; 64-permit pre-auth semaphore releases on authentication or connection close. | `ulimit -n 48` netns fd-flood POC: pre-fix listener permanently refused after `EMFILE`; post-fix mTLS+WS handshake succeeds, idle TLS/WS clients dropped at 10.00 s, cap admits 64 / rejects excess. Tests: `server::tests::{test_accept_error_classification_and_bounded_backoff, test_tls_handshake_timeout_drops_idle_client, test_ws_handshake_timeout_drops_idle_client, test_preauth_cap_rejects_excess_and_releases_permit_on_disconnect, test_preauth_permit_is_released_once_authenticated}`. |
| AUDIO-01 | Fixed | `stop_phone_mic()` early-returns when inactive with no saved source; restores only a captured source (no physical-mic guess) and preserves a user-changed default. | POC `s1`: pre-fix default source `bluez_input…` → `alsa_input…`; post-fix `Phone microphone is not active`, default unchanged and repeat stop idempotent. Tests: `discord::tests::{test_decide_default_source_restore, test_stop_phone_mic_inactive_is_noop}`. |
| AUDIO-02 | Fixed | `DiscordService::shutdown()` runs on SIGINT/SIGTERM before task aborts (recording finalized sync=false, phone mic stopped, source restored, PID removed); `ffmpeg`/`pacat` use `kill_on_drop`. | Daemon POC: pre-fix orphan `ffmpeg` survived daemon exit and default stayed `desx_mic`; post-fix `Discord capture state finalized for daemon shutdown`, children reaped, default restored. |
| AUDIO-03 | Fixed | Feeder timeout (>50 ms) drops one frame and keeps stdin/active state; hard write errors clear state, kill/reap `pacat`, remove PID, restore source, and notify. | POC `s4`: pre-fix `EOF after 61440 bytes` while `is_mic_active=true`; post-fix stall keeps capture active and resumes writing, hard error clears state/reaps child. |
| AUDIO-04 | Fixed | Chunk marked sent only after a broadcast is accepted by a receiver; failed delivery rolls the claim back for retry. | POC `s6`: pre-fix late receiver saw `[1]` (chunk 0 lost); post-fix `[0, 1]` delivered. Test: `discord::tests::test_broadcast_chunk_marks_sent_only_when_delivered`. |
| AUDIO-05 | Fixed | `recording_lifecycle` mutex serializes start/stop/switch; stop captures the session id before awaits and finalizes only that session. | POC `s12`: pre-fix stop emitted session B chunks (`is_last=true`) while B kept recording; post-fix stop only finalizes A and B stays active. Tests: `discord::tests::{test_recording_lifecycle_mutex_blocks_stop_and_switch, test_stop_finalizes_only_captured_session_not_newer_session}`. |
| FEAT-01 | Fixed | `stop_and_disable_adb()` returns `Screen sharing is not active` before any ADB/event work when no share is active; active stop keeps existing teardown. | Fake-`adb` POC: pre-fix idle stop ran `adb disconnect` and sent `adb_wireless_set_enabled=false` to clients; post-fix zero ADB calls/events on idle, active stop still stops scrcpy and disables ADB. Tests: `screen_share::tests::{test_plan_screen_share_stop_gates_adb_disable_on_active_session, test_stop_and_disable_adb_inactive_stop_leaves_adb_and_clients_untouched}`. |
| ACONN-04 | Fixed | Screen-share start no longer silently writes settings: ControlScreen shows an explicit confirmation dialog; tile/widget refuse without writes; enablement is feature-scoped through `TempDevModeController` and restored on stop/disconnect/remote stop/cold start. | Static check script `43 PASS / 0 FAIL`; no `setDeveloperOptionsEnabled`/`setWirelessDebuggingEnabled` call sites outside `dev.desx.adb`; state sims confirm no mutation before confirm, restore after stop/disconnect. JVM: `TempDevModeFeatureTest` (13), `ScreenShareAdbPolicyTest` (5). |
| AFEAT-01 | Fixed | Both screen-share and wireless-ADB paths route prerequisite enablement through `TempDevModeController` with persisted per-feature prior state and restore bookkeeping; wireless-ADB shows disclosure toast. | Same static/simulation evidence as ACONN-04 + `TempDevModeFeatureTest` (confirmation-gated enable, prior-state restore, user-owned settings preserved, shared-ownership handoff, persistence). |
| AUI-01 | Fixed | `LaunchedEffect(Unit)` delegates to `LaunchPolicy.resolveLaunchDecision(...)`, suppressing auto-connect and HOME→CONTROL flip while `isUserDisconnected` is set. | State sim: pre-fix rotation reconnects (`connectCalls=1`); post-fix stays `DISCONNECTED` on `HOME` (`connectCalls=0`). JVM: `LaunchPolicyTest` (7). |
| AUI-02 | Fixed | SCAN visit tracks whether pairing actually started; Back/Cancel only disconnect then, via `session.disconnect()`, preserving a live connection otherwise. | State sim: pre-fix Back from SCAN disconnected active session; post-fix keeps `CONNECTED` and returns to `CONTROL`; pairing-started case disconnects via `session.disconnect()`. JVM: `PairingExitPolicyTest` (5). |
| AUI-03 | Fixed | Covered by the ACONN-04 confirm-and-restore fix: starting Screen Share requires explicit user confirmation before Developer Options + Wireless Debugging are enabled and restores them when the share ends. | Same evidence as ACONN-04 (state sim AUI-03 + static checks + JVM tests). |

### 1.3 Cross-module root-cause clusters

Several findings are the same underlying behavior observed at different layers. Fixing the root cause once will close all IDs in a row.

| Theme | Related IDs | Note |
|---|---|---|
| Screen Share silently enables phone Developer Options + Wireless Debugging; Stop always disables Wireless Debugging/ADB | ACONN-04, AFEAT-01, AUI-03, FEAT-01, DMS-02 | Seen from Android connection, Android features, Android UI, Rust daemon, and DMS plugin layers. The most serious hidden side-effect cluster. |
| Explicit Disconnect is not durable | ACONN-01, ACONN-03, AUI-01 | Reconnect after reboot/process death (WorkManager/BootReceiver) or Activity recreation. |
| Back/Cancel from Pairing screen tears down a live session | ACONN-02, AUI-02 | `navigateBack()` from `SCAN` calls `connectionManager.disconnect()`. |
| Recording / mic start silently reconfigures audio devices | DMS-01, AUDIO-09 | The unmute side effect itself was fixed in `ed7c373`; `ensure_audio_devices()` still switches the ALSA card to an input-only profile, removing speakers. |
| Phone-mic teardown clobbers or mis-restores the default source | AUDIO-01, AUDIO-02, AUDIO-07, AUDIO-03 | Stray stop, daemon exit, failed start rollback, and feeder death all leave wrong/persistent state. |
| Stale daemon/runtime state survives failures or shutdown | CORE-02, CORE-03, CORE-20, DMS-04, DMS-05 | Phantom connected client, `running: true` after failed startup, leftover subsystem flags, plugin never expires state. |
| MediaProjection / foreground-service lifetime outlives intent | AFEAT-07, AUI-05, AFEAT-13 | Bridge turn-off leaves MediaProjection active; tiles land on a dead-end screen. |
| Clipboard optimistic state on failure | FEAT-05, AUI-04, FEAT-06 | Daemon mutates state before apply; UI claims success; stale cache fallback. |
| Temp developer mode races/bypasses | AFEAT-02, AUI-14 | Settings writes outside the lock; toggling while disconnected immediately re-disables settings. |
| Camera lifecycle / UI divergence | AFEAT-08, AUI-08 | Streamer bound to Activity lifecycle; torch/zoom active after stream stops. |
| Notification privacy/access gaps | AFEAT-10, AUI-13 | Sensitive notification content forwarded; listener access not checked/surfaced in v2 UI. |
| Pairing token/timeout/QR UI races | CORE-07, CORE-16, DMS-03, DMS-07, DMS-09 | Approval timeout vs QR TTL, overwrite of active pairing, cancel/start race, QR write failure reported as success, local-only countdown. |
| Default sink persistence and restoration | AUDIO-10, AUDIO-11 | Bridge can leave default sink on deleted null-sink; WirePlumber persistent default written for temporary sinks. |
| Discovery endpoint poisoning / validation | ACONN-05, ACONN-08 | Unauthenticated discovery can poison stored endpoint; endpoint validator disagrees with OkHttp. |
| Protocol/docs drift | CORE-20, DMS-18, DMS-19, DMS-20 | v1 handshake documentation is dead, field omissions, stale behaviors. |

## 2. Module division, scope, and baselines

| # | Module | Scope | Findings |
|---|---|---|---|
| 1 | Linux daemon core | `linux/mconnect/src/{main,config,protocol,tls,pairing,identity,discovery,runtime_state,channels,app_state}.rs`, `server/{mod,auth,control,session,tests}.rs`, `Cargo.toml` | 23 (1 High, 7 Med, 11 Low, 4 Info) |
| 2 | Linux audio pipeline | `actions/{discord,audio,audio_bridge,audio_router,pipewire_monitor,jitter_buffer,metrics}.rs`, `packaging/50-mconnect-mic.conf` | 23 (5 High, 6 Med, 10 Low, 2 Info) |
| 3 | Linux non-audio features | `actions/{apps,camera,clipboard,clipboard_image,context,notifications,obs,processes,screen_share,wireless_adb,mod}.rs` | 21 (1 High, 5 Med, 13 Low, 2 Info) |
| 4 | Android connection/security/session | `connection/`, `pairing/`, `discovery/`, `session/`, `model/`, `service/`, `DesxApp.kt`, `MainActivity.kt`, manifest, Gradle, ProGuard | 16 (1 High, 7 Med, 8 Low) |
| 5 | Android feature implementations | `adb/`, `audio/`, `camera/`, `clipboard/`, `screen/`, `notifications/`, `widget/` | 22 (1 High, 8 Med, 12 Low, 1 Info) |
| 6 | Android Compose UI | `ui/**` | 30 (3 High, 13 Med, 13 Low, 1 Info) |
| 7 | DMS plugin, packaging, protocol docs | `dux-plugin/**`, `packaging/**`, `protocol/v1.md`, `protocol/v2.md`, registry metadata | 22 (0 High, 5 Med, 14 Low, 3 Info) |

**Baseline checks at audit time (before any audit POCs):**
- Rust: `cargo test --offline` → **171 passed, 0 failed, 1 ignored**.
- Android: `./android/gradlew -p android testDebugUnitTest --no-daemon --offline` → **17 suites, 69 tests, 0 failures**.
- DMS: `qmllint` baseline available; warnings are pre-existing and non-fatal.

## 3. POC methodology, artifacts, and safety

All POCs were built outside the repository under the session scratchpad:

```
/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/
├── reports/                  # the seven full module reports merged below
├── index.md                  # consolidated findings index
└── modules/
    ├── linux-core/           # live daemon POCs in an isolated netns + ulimit tests
    ├── linux-audio/          # verbatim crate copy + stateful fake pactl/pacat/ffmpeg/parec on private PATH
    ├── linux-features/       # verbatim crate copy + fake adb/ffmpeg/notifications shims
    ├── android-connect/      # off-device Kotlin compilation (real source + OkHttp) and state-machine sims
    ├── android-features/     # Kotlin/Python POCs for temp-dev-mode, Ogg stitcher, capture race
    ├── android-ui/           # kotlinc-compiled V2Formatters, ZXing QR harness, Python state sims
    └── dms-packaging/        # real QML service with Quickshell stand-ins, fake-HOME install tests
```

- **Isolation:** Linux daemon POCs ran inside `unshare -rn` network namespaces with loopback only; audio/feature POCs used a PATH containing only shim binaries; install/uninstall script POCs used a fake `HOME` and stub `systemctl`; no real system audio, desktop apps, network peers, or `~/.config` were touched.
- **POC status labels:** Every finding states one of **reproduced** (executed against real code/shims or real binary), **simulated** (verbatim logic or deterministic state machine model), or **static-only** (exact code path cited, reason given why execution was unsafe/impossible). Static-only findings are still backed by cited source and exact call paths, not speculation.
- **One disclosed incident:** the linux-audio agent's first two POC iterations, before PATH isolation was in place, briefly spawned the host's real `pacat`/`ffmpeg` for under 1 second; no persistent state changed. The agent disclosed this in its report limitations section.

## 4. Audit limitations

- No physical Android device or emulator was used, so Android runtime paths (Keystore/Tink, MediaStore, AudioRecord, MediaCodec, CameraX, Settings.Global, foreground services) are reproduced only where pure-logic/off-device compilation was possible; the remainder are simulated or static-only.
- DMS/Quickshell QML modules are not loadable headlessly on this host; plugin POCs execute the real `MConnectService.qml` and `CliProcess.qml` with minimal stand-ins for Quickshell primitives.
- Some systemd/PipeWire/desktop-environment interactions (notification daemons, Niri, OBS Studio, scrcpy devices) were verified by static analysis and fixtures rather than live hardware.
- The audit covers the clean tree at `ed7c373`; the earlier uncommitted fixes were committed into `ed7c373` before the audit started, so the unmute bug itself is already fixed and is referenced only as the calibration example.
- Individual module reports list their own specific POC and evidence limitations in section (d).

---

# 5. Combined findings index

### Linux daemon core

**Findings:** 23 — High: 1, Medium: 7, Low: 11, Info: 4

| ID | Severity | Title |
|---|---|---|
| CORE-01 | High | One `accept()` error permanently kills the WebSocket server, and any LAN peer can cause it with ~1000 unauthenticated half-open connections |
| CORE-02 | Medium | A failed `welcome` write leaves a phantom "connected" client in `mconnect-state.json` and in the daemon's runtime state |
| CORE-03 | Medium | Daemon exits before `runtime.cleanup()` on startup failure, leaving `"running": true` in `mconnect-state.json` forever |
| CORE-04 | Medium | A syntax error in `trusted_devices.toml` is silently swallowed: the daemon boots with an empty trust list and the next save destroys every other pairing |
| CORE-05 | Medium | The documented 500 ms `trusted_devices.toml` watcher does not exist: externally revoked devices keep full access, and the daemon resurrects them |
| CORE-06 | Medium | `server.tls_enabled = false` is a dead configuration: every `hello`/`pair_request` is rejected with `CLIENT_CERT_REQUIRED`, after the single-use pairing token has already been consumed |
| CORE-07 | Medium | `mconnect pair --timeout` does not control the approval window; a denied/timed-out approval burns the single-use token while the QR is still advertised as valid |
| CORE-08 | Medium | `/tmp`-fallback runtime directory + symlink-following state-file write allows truncating/overwriting arbitrary user files |
| CORE-09 | Low | Config validation gap: `mconnect check` accepts semantically broken configs, `port = 0` is advertised everywhere, unknown/typo keys are silently ignored |
| CORE-10 | Low | "Read-only" CLI commands create config, identity and trust files as a side effect |
| CORE-11 | Low | IPv6 `bind_address` produces a malformed pairing endpoint (`::1:18772` instead of `[::1]:18772`) |
| CORE-12 | Low | `Config::save_to` widens a 0600 `config.toml` to 0644, and the configured OBS password is never protected on load |
| CORE-13 | Low | The CLI's control-socket client has no timeouts: `mconnect <cmd>` hangs forever if the daemon accepts but does not answer |
| CORE-14 | Low | Per-IP auth failure counter never decays: after 10 failures an IP gets exactly one attempt per minute, forever |
| CORE-15 | Low | Corrupt `identity.json` or `cert.pem` bricks the daemon/CLI with no recovery path (and the TLS variant also leaves `running: true`) |
| CORE-16 | Low | `pair_start` silently overwrites an active pairing session, invalidating a QR that is already displayed |
| CORE-17 | Low | Interactive `mconnect pair` exits 0 when the pairing was denied or timed out |
| CORE-18 | Low | Config persistence lost-update race: `audio_router` bypasses the `Config::update_file` lock that was written for it |
| CORE-19 | Info | If the SIGTERM handler cannot be installed, the daemon performs an immediate "graceful shutdown" right after startup |
| CORE-20 | Info | Stale state / documentation drift (cleanup leaves subsystem flags, `welcome.hostname` is not the hostname, docs describe artifacts that do not exist) |
| CORE-21 | Info | Runtime-state mutations do blocking file I/O while holding async locks |
| CORE-22 | Info | `hello` / `pair_request` are accepted from already-authenticated sessions |
| CORE-23 | Low | The control socket path is global and is unconditionally unlinked on startup: a second daemon instance silently hijacks the first one's CLI IPC |

### Linux audio pipeline

**Findings:** 23 — High: 5, Medium: 7, Low: 8, Info: 3

| ID | Severity | Title |
|---|---|---|
| AUDIO-01 | High | `stop_phone_mic()` is not gated on `is_mic_active`; a stray `discord_mic_stop` rewrites the system default source |
| AUDIO-02 | High | Daemon exit stops the bridge but never Discord capture: default source stays on `desx_mic`, orphaned ffmpeg keeps recording |
| AUDIO-03 | High | One 50 ms stdin write timeout kills the phone-mic feeder forever while `is_mic_active` stays `true` |
| AUDIO-04 | High | Recording chunks are marked "sent" before delivery; undelivered chunks are never retried and never cleaned up |
| AUDIO-05 | High | `stop_vc_record()` racing a new `start_vc_record()` steals and finalizes the *new* session |
| AUDIO-06 | Medium | `switch_recording_stream()` failure (or a stop interleaved with it) sticks `is_recording = true` with no ffmpeg |
| AUDIO-07 | Medium | Failed `start_phone_mic()` leaves the default source and Discord capture hijacked |
| AUDIO-08 | Medium | Legacy un-prefixed PCM with a leading `0x00` loses one byte → permanent 16-bit sample misalignment (full-scale noise) |
| AUDIO-09 | Medium | `ensure_audio_devices()` switches the ALSA card to an input-only profile, permanently removing the speakers |
| AUDIO-10 | Medium | Audio bridge leaves the default sink on a deleted null-sink when the saved sink was unknown |
| AUDIO-11 | Medium | `set_default_sink()` writes WirePlumber's *persistent* default, making temporary sinks permanent fallbacks |
| AUDIO-12 | Medium | `redirect_discord_capture()` also hijacks non-Discord WebRTC/Electron microphone captures |
| AUDIO-13 | Low | `audio_router` config persistence rewrites the whole file, is unserialised, and fails silently |
| AUDIO-14 | Low | Opus frames longer than 20 ms are silently dropped and replaced by silence |
| AUDIO-15 | Low | `next_chunk` is computed before the old ffmpeg is stopped, and `-y` is passed, so a segment can be overwritten |
| AUDIO-16 | Low | PipeWire VC detection latches `Some(false)`, disabling VC-leave reconciliation entirely |
| AUDIO-17 | Low | PID-file cleanup has a `/proc` TOCTOU and kills any `pacat --device=desx_mic_sink` |
| AUDIO-18 | Low | `start_vc_record()` holds `record_child` across several subprocess round trips |
| AUDIO-19 | Low | `handle_chunk_ack` is not idempotent |
| AUDIO-20 | Low | Metrics tick: default Burst behaviour, blocking `/proc` scan, one `niri` subprocess per tick |
| AUDIO-21 | Info | `audio.rs`: exit-status-only checks, mixed wpctl/amixer backends, `5%+` semantics |
| AUDIO-22 | Info | `get_auto_route_state()` (a query) mutates shared routing state |
| AUDIO-23 | Info | Bridge sets `manual_override` before starting; a failed start re-arms itself |

### Linux non-audio features

**Findings:** 21 — High: 1, Medium: 4, Low: 13, Info: 3

| ID | Severity | Title |
|---|---|---|
| FEAT-01 | High | `screen_share_stop` silently disables Wireless Debugging and disconnects every ADB transport, even when no screen share was active |
| FEAT-02 | Medium | An active scrcpy screen-share session survives the last client disconnect (no teardown) |
| FEAT-03 | Medium | Camera ingest accept loop can be starved by any LAN host (no auth required, no attempt limit, single global deadline) |
| FEAT-04 | Medium | `clipboard_get` text path has no size cap (documented `max_size_bytes` ignored, unbounded buffering) |
| FEAT-05 | Medium | `clipboard_set` mutates echo-suppression and runtime clipboard state *before* applying; a failed set still poisons desktop state and persists the text |
| FEAT-06 | Low | `clipboard_get` silently falls back to stale cached text |
| FEAT-07 | Low | `[clipboard].filter_sensitive` is a dead configuration knob |
| FEAT-08 | Low | `wl-paste --watch` clipboard watcher is never monitored or restarted; its death silently disables desktop→phone clipboard sync |
| FEAT-09 | Low | `wss://` OBS URLs pass validation and are recommended, but the build has no TLS support for WebSocket |
| FEAT-10 | Low | OBS window toggle misidentifies non-OBS windows by substring matching |
| FEAT-11 | Low | `screen_share` `stop()` is a silent no-op while a start is in flight ("connecting") |
| FEAT-12 | Low | Notifications: D-Bus calls have no timeout and the bus mutex is held across `await`, so a wedged notification daemon stalls the whole WebSocket session |
| FEAT-13 | Low | `apps::lock_session` (and launcher actions) report success based only on spawn |
| FEAT-14 | Low | `validate_adb_serial` is not applied on the disconnect paths |
| FEAT-15 | Low | Wireless ADB: report latch and state are global and not bound to the reporting peer |
| FEAT-16 | Low | Notification routing tables grow without bound and context matching runs a `/proc` scan per notification |
| FEAT-17 | Low | Pairing notification body interpolates an unvalidated, unbounded peer-controlled device name |
| FEAT-18 | Info | Dead duplicate `clipboard_get`/`clipboard_set` dispatch arms in `actions/mod.rs` bypass config |
| FEAT-19 | Info | Clipboard UDS hook socket: no read timeout, unbounded concurrent tasks, directory-wide cleanup |
| FEAT-20 | Low | `process_kill`: TOCTOU between the `/proc/<pid>/comm` protection check and `kill(2)` |
| FEAT-21 | Info | Camera device auto-detection is order-dependent and can hard-fail `camera_start` |

### Android connection / security / session

**Findings:** 16 — High: 1, Medium: 6, Low: 9

| ID | Severity | Title |
|---|---|---|
| ACONN-01 | Medium | Explicit "Disconnect" is in-memory only; WorkManager / boot silently reconnects the desktop |
| ACONN-02 | Medium | Opening "Pair new device" while connected and pressing Back disconnects the live session and stops the service |
| ACONN-03 | Medium | Activity recreation (rotation / theme change) silently re-connects after an explicit disconnect |
| ACONN-04 | High | Starting "Screen Share" silently enables Developer Options *and* Wireless Debugging on the phone (and leaves them on) |
| ACONN-05 | Medium | Unauthenticated LAN discovery can poison a paired deck's stored endpoint and wedge the client in `AUTH_FAILED` |
| ACONN-06 | Medium | `connect()` on a live connection skips teardown: microphone/camera capture keeps running and audio is rerouted to the new host |
| ACONN-07 | Low | `routeToAudioDeviceNow()` sends the Bluetooth routing command (copy-paste bug) |
| ACONN-08 | Low | `isValidEndpoint` is not a URL validator; disagreement with OkHttp feeds an endless reconnect loop |
| ACONN-09 | Low | Trust manager is pin-only: expired/not-yet-valid certs accepted, hostname unverified, fingerprint whitespace handling differs from the daemon |
| ACONN-10 | Medium | Silent, permanent loss of all pairings on any Tink/Keystore error (and on JSON corruption) |
| ACONN-11 | Low | `handleDisconnect()` leaves stale session state (host, capabilities, feature states) |
| ACONN-12 | Low | DeckService keeps a non-timed partial wake lock for its whole lifetime; the reconnect loop can keep it alive indefinitely |
| ACONN-13 | Low | Foreground-service type stays `mediaProjection` after the projection ends on its own |
| ACONN-14 | Low | `RecordingChunkSync` processes chunks on a non-ordered coroutine pool; the completion marker can overtake data chunks |
| ACONN-15 | Low | Pairing with a blank token silently becomes `hello`; `welcome` fields are never validated |
| ACONN-16 | Low | Camera stream silently falls back to plaintext when no pin is configured |

### Android feature implementations

**Findings:** 22 — High: 1, Medium: 9, Low: 10, Info: 2

| ID | Severity | Title |
|---|---|---|
| AFEAT-01 | High | Screen Share and Wireless-ADB paths permanently enable Developer Options + Wireless Debugging, bypassing the temp-dev-mode controller |
| AFEAT-02 | Medium | `TempDevModeController` performs Settings writes outside its lock → lost-update race leaves Developer Options stuck ON (or ADB dead while connected) |
| AFEAT-03 | Medium | `stopStreaming()` cancels the job of a newer capture session (mic and camera) |
| AFEAT-04 | Medium | `OggOpusStitcher` reports success on empty/header-less output and then deletes the only copy of the recording |
| AFEAT-05 | Medium | Recording chunk cache is never cleaned up on disconnect/failure (call audio left in app cache) |
| AFEAT-06 | Medium | Stitched recordings can never be saved on Android 8/9 (API 26-28), which is inside `minSdk` |
| AFEAT-07 | Medium | MediaProjection consent and the `mediaProjection` foreground-service type survive an unexpected disconnect |
| AFEAT-08 | Medium | Virtual camera is bound to the Activity's lifecycle, so it freezes on rotation/recreation while the app still reports "Live" |
| AFEAT-09 | Medium | Headset-unplug (`ACTION_AUDIO_BECOMING_NOISY`) does not stop local PC-audio playback |
| AFEAT-10 | Medium | Notification listener forwards sensitive notification content (unlike the clipboard path) |
| AFEAT-11 | Low | Widget renders stale "active" tiles as bright green/red while the header says "Offline" |
| AFEAT-12 | Low | MediaStore entry left `IS_PENDING=1` forever if the copy into the output stream fails |
| AFEAT-13 | Low | Audio Bridge tile's "Allow Phone Audio" is a dead end: it opens MainActivity without the action that asks for MediaProjection |
| AFEAT-14 | Low | Clipboard tile shows its result Toast from the WebSocket callback thread and from a destroyed TileService scope |
| AFEAT-15 | Low | Camera encoder: keyframes larger than 256 KiB lose their SPS/PPS on API < 29 (and oversized config buffers are never cached) |
| AFEAT-16 | Low | `Settings.Global` I/O on the main thread (app startup and the temp-dev-mode toggle) |
| AFEAT-17 | Low | Clipboard cache wipe invalidates the system clipboard URI (paste fails after disconnect) and leaves `_lastSyncedImage` dangling |
| AFEAT-18 | Low | `CameraStreamClient` leaks sockets: TLS-upgrade failure leaves the plain socket open and a reconnect overwrites an existing connection |
| AFEAT-19 | Low | Debounce token is consumed even when nothing is forwarded → a notification is dropped right after reconnecting |
| AFEAT-20 | Low | A failed mic source-mode restart leaves the phone mic silently dead while the daemon believes it is live |
| AFEAT-21 | Info | `PcAudioPlayer` plays PC audio without requesting audio focus (hidden audio behaviour) |
| AFEAT-22 | Info | `PhonePlaybackStreamer.start()` leaks a live `AudioRecord` if `startRecording()` throws |

### Android Compose UI

**Findings:** 30 — High: 3, Medium: 13, Low: 13, Info: 1

| ID | Severity | Title |
|---|---|---|
| AUI-01 | High | Activity recreation after explicit Disconnect silently reconnects |
| AUI-02 | High | Back/Cancel from PairingScreen disconnects an already-active connection |
| AUI-03 | High | Starting Screen Share silently enables Android Developer Options and Wireless Debugging |
| AUI-04 | Medium | Settings Push/Pull clipboard always claims success; Push mutates local card state before a failed send |
| AUI-05 | Medium | Turning audio bridge Off leaves MediaProjection active; only full disconnect releases it |
| AUI-06 | Medium | ControlScreen has no connection status; optimistic navigation leaves interactive stale UI during reconnects |
| AUI-07 | Medium | High RAM kill callback updates Compose state from OkHttp callback thread; PID-reuse/rotation filter gaps |
| AUI-08 | Medium | Camera Torch/Zoom controls active while not streaming; UI and daemon states diverge |
| AUI-09 | Medium | QR scanner ignores Y-plane rowStride/pixelStride and rotation; bind errors are silent |
| AUI-10 | Medium | Blackout overlay: Back finishes Activity; stale flag re-engages blackout on next camera start |
| AUI-11 | Medium | ClipboardSummaryCard renders/semantics unbounded clipboard text (1 MiB) — ANR/accessibility regression |
| AUI-12 | Medium | Tapping Copy on a synced clipboard item re-pushes it to the desktop after the 3 s echo TTL |
| AUI-13 | Medium | Notification listener access is neither checked nor surfaced in active v2 UI |
| AUI-14 | Medium | Enabling Temporary developer mode while disconnected immediately disables Developer Options and USB debugging |
| AUI-15 | Medium | Settings audio toggles silently no-op while disconnected |
| AUI-16 | Medium | Pre-Android-10 Phone→PC audio: daemon start sent before SDK guard; banner stuck in toast loop |
| AUI-17 | Low | Mic tile active state combines daemon discord mic while toggle uses local mic only |
| AUI-18 | Low | `V2Formatters.formatMemoryMb` uses a 1000 MB threshold with 1024 conversion; 1000–1023 MB reported as “1.0 GB”; total formatter rounds ≥10 GB |
| AUI-19 | Low | `V2Formatters.extractHostDisplay` mangles bracketed IPv6 endpoints |
| AUI-20 | Low | `cameraError` LaunchedEffect never clears the error; toast repeats on every Activity recreation |
| AUI-21 | Low | Widget action dropped when not connected; MIC_ON fallback can loop Activity↔Service |
| AUI-22 | Low | Pairing camera permission flow fails silently / doesn't refresh; black viewfinder on bind failure |
| AUI-23 | Low | Slider drag amplification: camera zoom sends a `camera_set_control` per drag tick; mic gain writes SharedPreferences per tick |
| AUI-24 | Low | “Background auto-connect” switch ignores requested target and is actually battery-exemption state |
| AUI-25 | Low | Placeholder controls in Settings/Theme/Updates/RequestFeature appear functional but do nothing |
| AUI-26 | Low | AppNotificationsScreen composes all installed apps in one non-lazy Column; load failure looks like empty search |
| AUI-27 | Low | Accessibility regressions in settings choices, blackout torch, and disabled switches |
| AUI-28 | Low | Rotation/process death drops in-progress input and dialog/UI state |
| AUI-29 | Low | Navigation has no stack beyond `previousRoot`; drawer destinations from sub-screens lose parent |
| AUI-30 | Info | Legacy v1 UI remains compiled/reachable-by-import with latent bugs |

### DMS plugin, packaging & protocol docs

**Findings:** 22 — Medium: 5, Low: 15, Info: 2

| ID | Severity | Title |
|---|---|---|
| DMS-01 | Medium | Recording “Start” silently reconfigures the user's microphone and ALSA card profile |
| DMS-02 | Medium | “Stop Screen Share” always disables Wireless Debugging on the phone; “Start” silently enables it |
| DMS-03 | Medium | Pairing cancel/start race re-arms the QR modal for a dead session |
| DMS-04 | Medium | Peripheral flags are not gated on `daemonRunning`, and the daemon leaves them set on clean shutdown |
| DMS-05 | Medium | State sync has no liveness/expiry handling; disappeared or unparseable state keeps the last good snapshot forever |
| DMS-06 | Low | Error banner displays raw Rust `Debug` output for pairing approve/deny failures |
| DMS-07 | Low | QR PNG write failures are reported as success |
| DMS-08 | Low | Missing/hung CLI binary produces no error and a stuck loading flag (crash exits treated as success) |
| DMS-09 | Low | Pairing countdown is a local 60 s guess; `expires_at` is recorded but never used, and any client connect cancels pairing |
| DMS-10 | Low | Vertical bar pill lacks the audio-bridge toggle present in the horizontal pill |
| DMS-11 | Low | Plugin README documents features that do not exist in the plugin |
| DMS-12 | Low | install.sh overwrites existing systemd unit and PipeWire config without backup or notice |
| DMS-13 | Low | install/uninstall scripts have no root guard |
| DMS-14 | Low | uninstall.sh `--purge-config` runs `rm -rf` on an unvalidated, env-derived relative path and destroys the mTLS identity without confirmation |
| DMS-15 | Low | Shipped systemd unit hard-codes `RUST_LOG=info`, making the documented `[logging] level` config knob ineffective |
| DMS-16 | Low | systemd unit: unbounded restart loop, incomplete PipeWire ordering, target may never be reached |
| DMS-17 | Low | Dependency metadata gaps across plugin.json / registry / PKGBUILD / install.sh |
| DMS-18 | Low | `protocol/v1.md` handshake sections are dead but not marked as superseded |
| DMS-19 | Low | `discord_record_toggle` behaviour and `discord_chunk_ack` schema contradict §9 and the implementation |
| DMS-20 | Info | `welcome` capability examples omit `clipboard_images` |
| DMS-21 | Low | `plugin.json` version (1.0.0) diverges from the release/tag/packaging version (0.1.0) |
| DMS-22 | Info | No CI coverage for the packaging shell scripts or PKGBUILD; qmllint warnings are non-fatal |

---

# Part 1 — Linux daemon core (full module report)

# Audit Report — MConnect Linux Daemon Core (`linux/mconnect/src`)

Repository: `/home/afnan/Projects/MConnect` (branch `main`, HEAD `ed7c373`, working tree clean at audit time)
Scope (module "linux-core"): `main.rs`, `config.rs`, `protocol.rs`, `tls.rs`, `pairing.rs`, `identity.rs`, `discovery.rs`,
`runtime_state.rs`, `channels.rs`, `app_state.rs`, `server/{mod,auth,control,session,tests}.rs`, `Cargo.toml`.
Audit type: read-only static review + live/simulated POCs. No tracked file was modified (`git status --porcelain` empty
after the audit; only `target/` build output and the scratchpad were written).

Scratchpad root for all POCs: `S=/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/linux-core`

Build/test baseline at audit time:

```
cd linux/mconnect && cargo build --offline          # ok, 27 s (debug binary target/debug/mconnect)
cd linux/mconnect && cargo test  --offline          # 171 passed; 0 failed; 1 ignored (7.5 s)
```

Live POCs run the real `target/debug/mconnect` binary inside `unshare -rn sh -c 'ip link set lo up; ...'`, i.e. a
throw-away network namespace that contains **only loopback**. That guarantees mDNS, UDP broadcast and TCP listeners in
the POCs never touch the real LAN, and the host's real PipeWire/D-Bus/desktop state is not driven (`audio_router.enabled=false`,
`audio_bridge.enabled=false`, `obs.enabled=false`, `notifications.enabled=false`, `clipboard.enabled=false` in every POC
config; `screen_share` never asked to start scrcpy).

---

## (a) Module Overview & Full Flow

### a.1 Files and responsibilities

| File | Lines | Role |
|---|---|---|
| `main.rs` | 1221 | `clap` CLI, daemon bootstrap, background task wiring, signal handling, shutdown, pairing-artifact cleanup helper |
| `config.rs` | 793 | TOML `Config` (10 sections), defaults, `load_or_create`, atomic `save_to`, locked `update_file`, OBS URL validator |
| `protocol.rs` | 149 | Wire JSON envelope `WireMessage` + typed payloads (`Hello`, `Welcome`, `PairRequest/Response`, `CommandResult`) |
| `tls.rs` | 492 | Self-signed ECDSA P-256 cert/key generation + persistence, SHA-256 fingerprint, mandatory client-cert verifier (accept-any-cert + proof of possession), hand-rolled date math |
| `pairing.rs` | 441 | `write_secure_file` (0600 temp+rename), constant-time compare, `TrustedDevices` (TOML), `PairingSession`/QR payload, QR ASCII/PNG rendering |
| `identity.rs` | 108 | Persistent `daemon_id` UUID + hostname in `identity.json` (0600) |
| `discovery.rs` | 451 | `mdns-sd` advertiser (`_deck._tcp.local.`), `/proc/net/route` broadcast parsing, async UDP probe responder + 30 s beacon |
| `runtime_state.rs` | 614 | `$XDG_RUNTIME_DIR/mconnect-state.json` publisher (0600 atomic), connected-client map, background workers keep it fresh |
| `channels.rs` | 388 | `StateWatchers` (`watch` channels, coalescing snapshots) + `DaemonChannels` (`broadcast` event ring 64, disconnect ring 16) |
| `app_state.rs` | 307 | `Arc<AppState>`: identity/config/subsystems/trust store/pending pairings/auth-failure map/TLS acceptor |
| `server/mod.rs` | 248 | `DeckServer::bind` (TLS + TCP), `is_trusted_peer_ip`, `MaybeTlsStream`, control-socket spawn, accept loop |
| `server/auth.rs` | 394 | `handle_hello`, `handle_pair_request`, `reject_auth_and_close`, capability list |
| `server/control.rs` | 452 | Control-socket JSON-lines request handler and the 28 `action` values |
| `server/session.rs` | 494 | Per-connection WebSocket lifecycle: frame limits, auth/idle timers, select loop over watch/broadcast/audio/clipboard/WS, command dispatch |
| `server/tests.rs` | 1063 | 25 integration-style tests (all passing) |
| `Cargo.toml` | 40 | Rust 2024, tokio full, rustls-ring (tls12), mdns-sd 0.13, rcgen 0.14, tokio-tungstenite 0.26, release: `panic="abort"`, thin LTO, strip |

### a.2 Entry points

Single binary, `Cli` (`main.rs:33-124`):

* `mconnect [--config FILE]` → **daemon** (default when no subcommand).
* `mconnect status [--json]`, `check`, `pair …`, `devices [--json] [--revoke ID]`, `adb {connect|disconnect|pair [CODE] [--stdin]|status [--json]}`,
  `screen {start …|stop|off|status [--json]}`, `toggle {mic|record|camera|audio}`, `audio {toggle|pc-to-phone|phone-to-pc|stop|auto}`,
  hidden `clip-hook [--max-bytes …]` (fast path, no config/identity load, `main.rs:267-292`).

`--config <FILE>` only changes the *config file path*; **all sibling state derives from its parent directory**
(`Config::resolve_config_dir`, `config.rs:446-454`): `identity.json`, `trusted_devices.toml`, `cert.pem`, `key.pem`,
`active_pairing.json`. If the parent is empty (e.g. `--config config.toml`) the config dir becomes `"."`.

### a.3 Startup sequence (daemon mode)

```
main()  main.rs:263
 ├─ Cli::parse
 ├─ clip-hook fast path (main.rs:268-292)         [no config, no identity]
 ├─ config_dir  = Config::resolve_config_dir(..)   config.rs:446
 ├─ (cfg, config_path) = Config::load_or_create    config.rs:456 → creates config.toml if absent (fs::write, umask perms)
 ├─ (ident, identity_path) = DeviceIdentity::load_or_create  identity.rs:49 → creates identity.json 0600 (create+truncate)
 ├─ [subcommand dispatch main.rs:322-940 → send_control_command() to $XDG_RUNTIME_DIR/mconnect-control.sock]
 ├─ init_logging(cfg.logging.level)                main.rs:943   (everything logged before this point is dropped)
 ├─ TrustedDevices::load_or_create(&config_dir).unwrap_or_default()   main.rs:960  <-- silent on parse error
 ├─ RuntimeState::init(...)                        runtime_state.rs:211 → writes mconnect-state.json (running=true)
 ├─ DeckServer::bind(...)                          server/mod.rs:106
 │    ├─ tls::load_or_generate_tls_identity (if server.tls_enabled)   tls.rs:76 (cert.pem/key.pem 0600; may delete+regen)
 │    ├─ TcpListener::bind("{bind_address}:{port}")                   server/mod.rs:128
 │    ├─ TrustedDevices::load_or_create(...).unwrap_or_default()      server/mod.rs:131  (2nd load, again silent)
 │    └─ AppState::new, camera tls acceptor + server config           server/mod.rs:136-152
 ├─ background wiring                              main.rs:985-1048
 │    ├─ PipeWireMonitor::start(); discord.set_pipewire_monitor
 │    ├─ wireless_adb.init, screen_share.init
 │    ├─ notifications.init (D-Bus supervisor)  [if notifications.enabled]
 │    ├─ obs.spawn_supervisor                   [always spawned; validates ws url]
 │    ├─ tokio::spawn(metrics::run_metrics_broadcaster)   [3 s cadence, only when subscribers exist]
 │    ├─ audio_router.set_config_persistence(path, enabled)
 │    ├─ audio_bridge.init + spawn(run_worker)
 │    ├─ audio_router.run_worker
 │    ├─ clipboard.run_supervisor (wl-paste --watch + unix socket)   [if clipboard.enabled]
 │    └─ tokio::spawn(server.run())   → spawns control-socket task, then accept loop
 ├─ DiscoveryAdvertiser::start (mDNS _deck._tcp.local.)   main.rs:1051
 ├─ tokio::spawn(discovery::run_udp_discovery_responder)  main.rs:1066
 └─ select(ctrl_c, SIGTERM)                        main.rs:1075
```

### a.4 Teardown / cleanup

On SIGINT/SIGTERM (`main.rs:1075-1132`):

1. `audio_bridge.shutdown()` (unloads virtual sinks / restores default), `screen_share.shutdown()` (kill scrcpy).
2. `abort()`: udp responder, server task, metrics, obs, notifications, audio_router, audio_bridge, clipboard.
3. `pw_monitor.shutdown()`, `mdns_advertiser.stop()` (unregister + daemon shutdown; `Drop` unregisters again).
4. `runtime.cleanup()` → `running=false, connected=false, connected_count=0, client=None, last_clipboard_snippet=None`, rewrite state file.
5. Exit 0.

Gaps: no cleanup on any *early* return (bind/TLS failure, `main.rs:979-982`); the control socket file is left on disk after
shutdown (only unlinked by the next `DeckServer::run`); no shutdown of `notifications` D-Bus connection; `panic="abort"`
means a panic skips all of the above (state file stays `running: true`).

### a.5 Side-effect inventory

| Kind | Detail | Permissions / notes |
|---|---|---|
| Files (config dir) | `config.toml` (created on first run or by any CLI subcommand), `identity.json`, `trusted_devices.toml`, `cert.pem`, `key.pem` | config.toml lands with umask perms (0644) via `fs::write`; 0600 only when rewritten through `save_to` **with** an OBS password; identity/trust/cert/key are created 0600 (`write_secure_file` / `OpenOptionsExt::mode`) |
| Files (runtime dir) | `mconnect-state.json` + `mconnect-state.json.tmp` (rewritten on *every* state change), `mconnect-control.sock` | 0600; fallback dir `$TMPDIR/mconnect-user-<uid>` when `XDG_RUNTIME_DIR` unset |
| Files (user-chosen) | `mconnect pair --qr-file <path>` PNG (0600) | not cleaned by `--cancel` unless it is `$XDG_RUNTIME_DIR/mconnect-qr.png` |
| Ports | TCP `bind_address:port` (default `0.0.0.0:8765`) TLS/WSS; **UDP same address:port** for discovery responder; UDP 5353 multicast (mDNS); camera ingest TCP 8766 (out of scope, started only on demand) | TCP/UDP are separate namespaces so 8765/tcp + 8765/udp coexist |
| Broadcasts | UDP `announce` JSON (`daemon_id`, `device_name`, `port`) to `255.255.255.255:port` and every non-docker/br-/virbr/veth subnet broadcast parsed from `/proc/net/route`; sent immediately at startup (only if bind addr is IPv4 and non-loopback) and every 30 s; replies unicast to any `{"type":"discover"}` probe from a private IP (when `allow_only_private_network`) | leaks device name + daemon UUID + port to the whole L2 segment |
| Persistence | `trusted_devices.toml` on pair/revoke; `config.toml` on audio_router toggle, audio_bridge mode change, notification-package mute; `mconnect-state.json` on every state change; pairing token **only in memory** (`active_pairing`), pending approvals only in memory + state file | docs claim `active_pairing.json` is written — it is not (see CORE-20) |
| Subprocesses (out of scope, triggered by daemon) | `wl-paste --watch` (clipboard), `pactl`, `scrcpy`, `adb`, `ffmpeg`, `pacat`/`parec`, `wpctl` | POC configs disabled the ones reachable without a phone |

### a.6 Control-socket IPC

`$XDG_RUNTIME_DIR/mconnect-control.sock`, mode 0600 (`server/mod.rs:174-205`; the file is unlinked before bind, bound with
default perms and chmodded afterwards). One task per connection; newline-delimited JSON request → single-line JSON
response; 5 s read timeout per line (`CONTROL_SOCKET_READ_TIMEOUT`, `control.rs:13`); invalid JSON → `{"status":"error","message":"Invalid JSON request"}` and the connection stays open; unknown action → `{"status":"unknown_action"}`.

Actions (`control.rs:71-451`): `approve`, `deny`, `list_pending`, `pair_start`, `pair_status`, `pair_cancel`,
`devices_list`, `devices_revoke`, `devices_reload`, `get_state`, `get_fingerprint`, `adb_connect`, `adb_disconnect`,
`adb_status`, `adb_pair`, `screen_start`, `screen_stop`, `screen_off`, `screen_status`, `mic_toggle`, `camera_toggle`,
`record_toggle`, `audio_bridge_toggle`, `audio_bridge_start`, `audio_bridge_stop`, `audio_bridge_auto_toggle`.

CLI mapping (`main.rs:322-940`): `pair` → `pair_start` / `pair_status` / `pair_cancel` / `approve` / `deny` / `list_pending`;
`devices` → `devices_list` / `devices_revoke`; `adb *`, `screen *`, `toggle *`, `audio *` → the obvious actions.
`devices_reload` and `get_state`/`get_fingerprint` are **not reachable from any CLI subcommand or from the DMS plugin**
(grep: only `control.rs` and tests reference them).

Client side (`send_control_command`, `main.rs:240-261`): checks `sock_path.exists()`, connects, writes one JSON line, reads
one line, parses. **No timeouts.** On `Err` the CLI silently falls back to editing files directly for `pair --cancel`
(`main.rs:380-400`) and `devices --revoke` (`main.rs:665-681`).

### a.7 WebSocket session / auth lifecycle

```
TCP accept (is_trusted_peer_ip gate when allow_only_private_network)
  └─ spawn: if tls_acceptor { acceptor.accept(stream).await  [NO TIMEOUT]
                → extract_peer_cert_fingerprint(tls)          tls.rs:166
              } else { Plain(stream), None }
     session::handle_connection(stream, peer, state, peer_fp)  session.rs:41
       session_id = uuid
       run_ws_session(...):
         ws_limits_for_clipboard(clipboard.enabled, clipboard.max_size_bytes)   session.rs:28
              = clamp(max+256 KiB, 64 KiB, 4 MiB) for BOTH max_frame_size and max_message_size
         accept_async_with_config(stream, cfg)                                  [NO TIMEOUT]
         subscriptions NOT created yet (idle unauthenticated sockets must not trigger polling)
         select! { biased; idle, disconnect_revoked, audio_rx, watch_rx, event_rx, ws.next(), clipboard_rx }
           idle: 10 s pre-auth / 50 s post-auth; reset only on inbound WS message while authenticated
           text frames:
             >64 KiB pre-auth → auth_error PAYLOAD_TOO_LARGE, close
             malformed JSON → pre-auth: INVALID_PAYLOAD + failure++ + close; post-auth: warn + continue
             "hello"        → handle_hello        (auth.rs:275)
             "pair_request" → handle_pair_request (auth.rs:48)
             "ping"         → pre-auth rejected UNAUTHORIZED; post-auth → pong
             "command"      → pre-auth rejected UNAUTHORIZED; post-auth → handle_command
             anything else  → warn only
           binary frames (post-auth only):
             first byte 0x04 → clipboard image chunk (≤32 KiB + 21 B header), seq/transfer handling
             len ≤ 4096 and first byte = audio-bridge prefix → audio_bridge.handle_incoming_frame
             len ≤ 4096 otherwise → discord.write_phone_mic_chunk (raw PCM into the Discord mic feeder)
             >4096 otherwise → warn "Oversized binary audio chunk rejected"
         on hello/pair_request success:
             authenticated_device_id = Some(dev_id); event_rx/watch_rx/audio_rx/clipboard_rx created;
             flush_snapshots (all 8 watch channels) ; idle timer reset to 50 s
       after run_ws_session returns:
         if authenticated_device_id.is_some() {          session.rs:60
             unregister_outbound_client(audio), unregister_outbound_client(clipboard)
             was_last = runtime.set_client_disconnected(session_id)
             if was_last { audio_bridge/clipboard/discord/camera/notifications/wireless_adb reconcile }
         }
```

`handle_hello` (`auth.rs:275-394`): lockout gate → parse `HelloPayload` (errors → failure++ + close) → protocol_version must
equal 2 (`protocol.rs:4`) → **peer cert fingerprint must be non-empty** (else `CLIENT_CERT_REQUIRED`, failure++) →
`is_trusted(device_id, fp)` (constant-time, normalized, `pairing.rs:189`) → `CERT_MISMATCH` if device_id exists with another
fp, else `UNAUTHORIZED` → `record_auth_success` → `runtime.set_client_connected` → send `welcome`.

`handle_pair_request` (`auth.rs:48-271`): lockout gate → parse `PairRequestPayload` → token check under `active_pairing`
lock: `!is_expired() && constant_time_eq(token)` and, **on success, the session is cleared immediately** (`auth.rs:109-111`)
→ failure → `TOKEN_EXPIRED` → `record_auth_success` → if `security.require_approval`: `register_pending_pairing` +
D-Bus notification, wait `security.pairing_timeout_secs` for approve/deny → denied/timeout → `PAIRING_DENIED` →
**then** require client cert (`CLIENT_CERT_REQUIRED`, failure++) → pin fingerprint (`add_or_update`, save TOML, update
mtime) → `pair_response{approved, fp}` → `runtime.set_client_connected` → `welcome`.

Rate limiting (`app_state.rs:113-147`): per-IP map `ip → (count, Option<lockout_until>)`. `count<5` → 0 delay; 5-9 →
`(count-4)*1000 ms`; ≥10 → 60 s lockout and 5 s (clamped) sleep before replying. `record_auth_success` removes the entry.

### a.8 Trust / pairing flow

```
CLI  mconnect pair [--timeout N] [--endpoint H:P] [--json] [--qr-file PATH]
  └─ control "pair_start" {timeout_secs, endpoint?}            control.rs:92
        endpoint = --endpoint  OR  (bind_address != 0.0.0.0 ? bind_address : get_local_ip() or 127.0.0.1) + ":" + port
        token    = "<uuid4simple>-<uuid4simple>"               pairing.rs:240
        session stored in state.active_pairing (replaces any previous)   control.rs:132
        response includes token, qr_payload (JSON), cert_fingerprint_sha256, expires_at
  └─ CLI renders ASCII QR / QR PNG (0600) / JSON, then polls "pair_status" every 500 ms
Phone  scans QR → wss://endpoint with pinned cert_fingerprint_sha256 → pair_request{token, device_id, device_name}
  └─ daemon: token single-use, approval (notification / `mconnect pair --approve|--deny` / Dux), pin client cert fp,
             reply pair_response + welcome; device is now in trusted_devices.toml
Later  hello{protocol_version, device_id, client_name} with mTLS cert matching the pinned fingerprint → welcome
Revoke `mconnect devices --revoke ID` → control "devices_revoke" → remove + save + disconnect_tx[ID] → live session
       receives auth_error("REVOKED") and is closed (session.rs:150-158)
```

### a.9 mTLS / TLS certificate handling

* Generated on first start when `server.tls_enabled`: ECDSA P-256 self-signed, CN `mconnect-<friendly_name>`, SANs
  `localhost`, `<friendly_name>.local`, `mconnect.local`, `127.0.0.1`, `::1`; validity "yesterday .. +3650 days" computed by
  hand (`tls.rs:30-54`); written with `write_secure_file` (0600, atomic).
* Loaded on subsequent starts; `enforce_0600` on both files; **regenerates** if the certificate contains the Ed25519 OID
  (byte-scan, `tls.rs:69-72`) or if `build_server_config` fails; **does not regenerate** if PEM parsing returns an error
  (CORE-15).
* Server ACL: ALPN `mconnect/2.0, mconnect/1.0, http/1.1`.
* Client auth: `PinningClientCertVerifier` (`tls.rs:179-251`) — mandatory client cert, accepts **any** certificate
  (no CA/validity/name checks), only proves key possession (`verify_tls12/13_signature`); authorization is the fingerprint
  pin in `trusted_devices.toml`. Fingerprints are SHA-256 of the DER leaf, uppercase colon-hex, compared normalized.

### a.10 Discovery

* mDNS: `DiscoveryAdvertiser::start(friendly_name, port, daemon_id)` registers `_deck._tcp.local.` with TXT `version="1"`,
  `daemon_id`, host `<hostname>.local.`, `enable_addr_auto()`, 5 s IP-check interval, monitor thread re-registers on `IpAdd`.
* UDP: `run_udp_discovery_responder(bind_address, port, allow_only_private_network, daemon_id, device_name)` binds
  `bind_address:port` (same number as TCP), sets SO_BROADCAST when IPv4 non-loopback, sends the initial announce to
  `255.255.255.255` + subnet broadcasts, then loops: 30 s beacon + probe responder (recv buffer 1024 B; probes from
  non-private IPs ignored when `allow_only_private_network`).

### a.11 Runtime state publishing

`RuntimeState` (`runtime_state.rs:201-407`) owns a `std::sync::Mutex<RuntimeStateStore>` with
`snapshot: DaemonRuntimeState`, `clients: HashMap<session_id, ConnectedClientInfo>`, `client_order: Vec<session_id>`.
Every mutator updates `last_updated` and calls `write_state_file_atomic` (tmp + rename, 0600) **while holding the mutex**.
`client` = first session in `client_order`; `connected` = any; `set_client_disconnected` clears camera/mic/recording/snippet
only when the last session leaves. State is written to `$XDG_RUNTIME_DIR/mconnect-state.json`
(fallback `$TMPDIR/mconnect-user-<uid>/`, dir mode 0700).

### a.12 Channel / watch / broadcast architecture

* `StateWatchers` (`channels.rs:31-200`): 8 `watch::Sender<Option<T>>` — `metrics`, `obs`, `discord`, `audio_routing`,
  `audio_bridge`, `camera`, `screen_share`, `wireless_adb`. `publish_*` uses `send_if_modified` (equality-deduped) except
  metrics (`send_replace`). Subscribers get coalesced latest values; `snapshot_and_mark_seen()` produces the initial
  catch-up frames; `next_event()` selects across all 8 `changed()` futures. `has_subscribers()` gates host polling in
  `metrics.rs`.
* `DaemonChannels` (`channels.rs:328-351`): `event_tx` = `broadcast::Sender<WireMessage>` capacity 64 for discrete events
  (`notification_*`, `clipboard_update`, `discord_recording_chunk`, `mic_set_enabled`, `camera_set_enabled`,
  `adb_wireless_set_enabled`); `disconnect_tx` capacity 16 for `device_id` revocations. Lagged broadcast receiver →
  re-flush watch snapshots (`session.rs:199-204`).
* Per-session audio/clipboard outbound streams use `mpsc` receivers registered in the services.

### a.13 Config loading / persistence

`Config` (`config.rs:19-41`) with per-section `#[serde(default)]` and per-field `default_*` functions. `load_or_create`
reads, or writes a pretty TOML of `Config::default()` and returns it. `save_to` writes a uuid-named sibling temp file,
`sync_all`, rename; mode 0600 **only if `obs.websocket_password.is_some()`**. `update_file` serializes load-modify-write
behind a process-global `LazyLock<Mutex<()>>` (used by `notifications` and `audio_bridge`; **not** by `audio_router`, see CORE-18).
No semantic validation at load; `ObsConfig::validate_url` only runs when the OBS supervisor starts (`actions/obs.rs:111`).
Docs: `[server]` defaults `0.0.0.0:8765`, `allow_only_private_network=true`, `tls_enabled=true`; `[security]`
`require_approval=true`, `pairing_timeout_secs=60`; `[clipboard]` enabled, 1 MiB text, 10 MiB image, 50 MiB raw.

---

## (b) Findings

Severity legend: Critical / High / Medium / Low / Info.
POC status legend: **reproduced** = observed on the real binary; **simulated** = deterministic simulation of the same logic;
**static-only** = code inspection with no runtime reproduction (reason given).

---

### CORE-01 — One `accept()` error permanently kills the WebSocket server, and any LAN peer can cause it with ~1000 unauthenticated half-open connections

* **Severity:** High
* **Type:** bug / edge case / security (LAN DoS)
* **Location:** `linux/mconnect/src/server/mod.rs:207-246` (break at `:243`), `server/mod.rs:219-232` (no TLS handshake timeout), `server/session.rs:104` (no WS handshake timeout)
* **Flow context:** §a.3 step "spawn(server.run())", §a.7 first two steps

**Description.** `DeckServer::run()` is a bare `loop { match self.listener.accept().await { Ok(..) => spawn(..), Err(e) => { error!(..); break; } } }`.
Any error from `accept()` — `EMFILE`, `ENFILE`, `ECONNABORTED`, `EINTR`, a transient `EBADF` — terminates the loop and
returns from `run()`. `main.rs` treats the spawned server task as fire-and-forget (`main.rs:1044`, never awaited), so the
daemon keeps running: control socket, mDNS, UDP beacon, metrics all continue, `running: true` stays in the state file, but
the TCP listener is dropped and the daemon never accepts a WebSocket again until `systemctl --user restart`.
By contrast the control-socket loop right above it (`server/mod.rs:191`) ignores accept errors and keeps serving.

Aggravating factor in the same path: `acceptor.accept(stream).await` (`server/mod.rs:220`) and
`accept_async_with_config(...)` (`session.rs:104`) have **no timeouts** and there is **no connection cap**, and the
private-IP filter only requires a private source address (any LAN device). Each connection that never sends a TLS
ClientHello parks one task and one file descriptor indefinitely. Reaching the fd limit is therefore trivial: it needs
`RLIMIT_NOFILE − ~18` connections, and **no credentials, no TLS, no WebSocket, no application data**.

**POC (reproduced).** `S/live/poc10/poc10.sh` starts the real daemon with `ulimit -n 48` inside an isolated netns, then
`poc10_client.py` opens 31 raw TCP connections and never sends anything (18 fds are used at idle).

```
$ cd $S/live && unshare -rn sh poc10/poc10.sh
daemon pid=480722 fds=18 (ulimit -n = 48)
fds before flood: 18
connect #31 failed: [Errno 111] Connection refused
held 31 half-open sockets, daemon fds now: 48
all client sockets closed; daemon fds now: 17
attempt 1: TLS connect failed (server not accepting): ConnectionRefusedError(111, 'Connection refused')
attempt 2: TLS connect failed (server not accepting): ConnectionRefusedError(111, 'Connection refused')
--- daemon alive? ---
daemon process still running
--- control socket still answers? ---
{"state":{"audio":{"headphone_active":false,"mic_active":false,"recording_active":false},"
--- daemon log ---
INFO  WebSocket server listening address=127.0.0.1:18774
INFO  Control socket listening path=rt/mconnect-control.sock
ERROR TCP accept error error=Too many open files (os error 24)
WARN  TLS handshake failed on WebSocket connection peer=127.0.0.1:43532 error=tls handshake eof
...
```

After the single `ERROR TCP accept error`, the listener is gone: even after the attacker's sockets are closed and the fd
count is back to 17, a clean TLS connection is refused permanently. The control socket (and therefore the CLI) still
works, so the failure is easy to miss.

**Root cause.** Error handling that treats a recoverable accept error as fatal, combined with unbounded unauthenticated
connection admission.

**Impact.** A LAN peer (including a compromised/other device on the same Wi-Fi, or a phone before pairing) can remotely
and permanently disable all phone↔desktop control until a manual service restart. The state file still reports
`running: true`, so the DMS widget shows the daemon as healthy.

**Suggested fix.**
1. In `DeckServer::run`, do not `break` on `accept()` errors: match the error kind (`WouldBlock`/`Interrupted`/`ConnectionAborted`/`EMFILE`/`ENFILE`) and `sleep` briefly + `continue`; only bail out on unrecoverable errors, and if you must exit, signal `main` so `runtime.cleanup()` runs and systemd sees an exit.
2. Wrap `acceptor.accept(stream)` and `accept_async_with_config` in `tokio::time::timeout` (e.g. 10 s) — matching the existing `WS_AUTH_TIMEOUT`.
3. Add a semaphore / counter capping concurrent pre-auth connections (e.g. 32–64) and drop excess connections immediately.

**Confidence:** High (reproduced deterministically with the shipped binary).

---

### CORE-02 — A failed `welcome` write leaves a phantom "connected" client in `mconnect-state.json` and in the daemon's runtime state

* **Severity:** Medium
* **Type:** bug / edge case (state not restored, silent side effect)
* **Location:** `linux/mconnect/src/server/auth.rs:372-391` (hello), `auth.rs:255-268` (pair), guard at `server/session.rs:60-72`, assignment at `session.rs:278` / `:293`
* **Flow context:** §a.7 "on hello/pair_request success" and "after run_ws_session returns"

**Description.** `handle_hello` calls `state.runtime.set_client_connected(session_id, …)` (`auth.rs:372`) *before* sending
the `welcome` frame (`auth.rs:390`). If that `send` fails (e.g. TCP RST already received because the phone's Wi-Fi dropped
in the exact window, or peer closed), `?` propagates the error out of `handle_hello` → out of `run_ws_session` →
`handle_connection`. But `authenticated_device_id` is only set *after* `handle_hello` returns `Ok(Some(..))`
(`session.rs:293`), so the teardown block `if authenticated_device_id.is_some() { … set_client_disconnected(..) … }`
(`session.rs:60`) is skipped. The client registration is never removed: `connected=true`, `connected_count=1`,
`client=<ghost>` persist in `mconnect-state.json` until the daemon exits. The same ordering exists in `handle_pair_request`
(`set_client_connected` at `auth.rs:255`, welcome send at `auth.rs:267`).

**POC (reproduced).** `S/live/poc1/poc1.sh` + `poc1_client.py`: daemon with `tls_enabled=true`, a pre-pinned client
certificate (`trusted_devices.toml`), client completes mTLS + WS handshake, sends `hello`, then immediately resets the
connection (`SO_LINGER {1,0}`) without reading the reply.

```
$ cd $S/live && unshare -rn sh poc1/poc1.sh
state before: connected=False count=0 client=None
attempt 1: STALE CLIENT REGISTERED (connected=True count=1 client={'device_id': 'poc-phone', 'device_name': 'POC Phone', 'ip': '127.0.0.1', 'connected_at': 1798342649})
state 1.5s after RST (no session exists): connected=True count=1 client={'device_id': 'poc-phone', ...}
control get_state connected=True client={'connected_at': 1798342649, 'device_id': 'poc-phone', 'device_name': 'POC Phone', 'ip': '127.0.0.1'}
control pair_status paired_devices_count=1 pending=[]

daemon log:
INFO  WebSocket handshake completed peer=127.0.0.1:39220 ...
INFO  Client authenticated successfully client=POC Phone device_id=poc-phone
INFO  Client disconnected peer=127.0.0.1:39220 session_id=9373e671-... device_id=None      <-- guard saw None
WARN  Connection closed with error peer=127.0.0.1:39220 error=IO error: Broken pipe (os error 32)
```

Reproduced on the first attempt. Note the log line `Client disconnected … device_id=None` while
`Client authenticated successfully` was logged one line earlier — the two sides disagree.

**Root cause.** Side effect (`runtime.set_client_connected`) performed before the fallible I/O, with a teardown guard
(`authenticated_device_id`) that is only set by the caller after the fallible function succeeds.

**Impact.**
* The DMS widget / anything reading `mconnect-state.json` shows the phone connected forever; `connected_count` never returns to 0.
* `get_connected_client_ip()` still returns the ghost IP, so control-IPC actions that check "is a device connected"
  (`adb_connect`, `adb_pair`, `screen_start`, `mic_toggle`, `camera_toggle`, `audio_bridge_*`, `control.rs:254-433`) proceed
  with a target that does not exist, or fail with confusing downstream errors.
* `was_last_client` teardown (audio bridge stop, clipboard reconcile, discord/camera reconcile, `runtime` flag reset) is
  never triggered for that phantom session, and when a *real* client later connects and disconnects, `is_last` is still
  false, so subsystem reconciliation is skipped that time too.

**Suggested fix.**
* Either set `authenticated_device_id`/a `registered: bool` flag *inside* `handle_hello`/`handle_pair_request` before
  returning (e.g. take `&mut Option<String>` and write it immediately after `set_client_connected`), so the existing
  teardown block always runs; or
* move `runtime.set_client_connected(...)` to after the successful `ws.send(welcome)` and make the response a two-phase
  handshake (send welcome, then register); and
* make `handle_connection` always call `runtime.set_client_disconnected(&session_id)` when `runtime` knows that session id
  (idempotent), independent of `authenticated_device_id`.

**Confidence:** High (reproduced).

---

### CORE-03 — Daemon exits before `runtime.cleanup()` on startup failure, leaving `"running": true` in `mconnect-state.json` forever

* **Severity:** Medium
* **Type:** bug (teardown gap / persistent stale state)
* **Location:** `linux/mconnect/src/main.rs:961-983` (`runtime.init` before `DeckServer::bind`, early `return ExitCode::FAILURE` at `:981`), cleanup only at `main.rs:1129`, `runtime_state.rs:211-231`
* **Flow context:** §a.3 startup, §a.4 teardown

**Description.** `RuntimeState::init` writes `mconnect-state.json` with `running: true` (`main.rs:962`) **before**
`DeckServer::bind` (which can fail for: port in use, invalid bind address/hostname, corrupt `cert.pem`/`key.pem`, TLS
identity failure). Every failure path returns `ExitCode::FAILURE` without calling `runtime.cleanup()`. The state file is
never restored to `running: false`. systemd `Restart=always`+`RestartSec=2` would retry, but any persistent failure (bad
config, port taken by another service, corrupt cert) leaves a permanently wrong "running: true" snapshot. The same happens
with a panic (release profile is `panic = "abort"`, `Cargo.toml:40`) and with `SIGKILL`.

**POC (reproduced).** `S/live/poc2/poc2.sh`: a Python listener occupies `127.0.0.1:18767` inside the netns, then the real
daemon is started with that port in its config.

```
$ cd $S/live && unshare -rn sh poc2/poc2.sh
daemon exit code: 1
--- daemon log ---
INFO  Starting MConnect daemon (mconnect) ...
INFO  Initialized daemon runtime state file path=rt/mconnect-state.json
INFO  Generating new self-signed X.509 certificate (ECDSA P-256) ...
ERROR Failed to start WebSocket server error=I/O binding TCP server: Address already in use (os error 98)
--- state file after failed startup ---
running=True connected=False friendly_name=poc-daemon-2
```

The corrupt-cert variant is CORE-15's POC (`S/live/poc16/poc16.sh` part A), which also shows `state file left with running=True`.

**Root cause.** State-file side effect is committed before all fallible startup steps, and there is no RAII/`Drop` guard
or `?`-style cleanup for the early-return paths.

**Impact.** The DMS plugin (`dux-plugin/services/MConnectService.qml:11` reads `$XDG_RUNTIME_DIR/mconnect-state.json`)
and any monitor shows a dead daemon as running; stale `daemon_id`/`port`/`friendly_name` may not match the next successful
start if the config changed.

**Suggested fix.** Write the state file only after `DeckServer::bind` succeeds (e.g. call `runtime.init` immediately after
bind, or keep a `RuntimeStateGuard` whose `Drop` sets `running=false` and flushes), and/or call `runtime.cleanup()` on every
`return ExitCode::FAILURE` path after `runtime.init`.

**Confidence:** High (reproduced).

---

### CORE-04 — A syntax error in `trusted_devices.toml` is silently swallowed: the daemon boots with an empty trust list and the next save destroys every other pairing

* **Severity:** Medium
* **Type:** bug / security (silent error swallow, data loss)
* **Location:** `linux/mconnect/src/main.rs:960`, `linux/mconnect/src/server/mod.rs:131` (`.unwrap_or_default()`), `pairing.rs:155-179` (parse error → `Err`), overwrite sites `server/auth.rs:230-233`, `server/control.rs:199-216`
* **Flow context:** §a.3 startup (two independent loads), §a.8 pairing

**Description.** `TrustedDevices::load_or_create` returns `Err(PairingError::Parse)` on malformed TOML. Both call sites use
`.unwrap_or_default()`, which for `Result<(TrustedDevices, PathBuf)>` silently substitutes `(TrustedDevices::default(), PathBuf::new())`
— an **empty** trust list, and an **empty** `trusted_path` (so `std::fs::metadata("")` fails and `last_trusted_mtime`
stays `None`, see `server/mod.rs:132-134`). No warning is logged at all (the only logging for this file is inside
`load_or_create` for the legacy-drop case). Consequences:
* every previously paired phone is refused with `UNAUTHORIZED` (looks like a mass un-pairing);
* the daemon continues normally and any daemon-side save (`handle_pair_request` → `trusted_lock.save(...)`,
  `devices_revoke` → `save`) rewrites the file from the **empty in-memory list**, permanently destroying all pairings
  that the corrupt file still contained in text form.

**POC (reproduced).** `S/live/poc12/poc12.sh` writes a `trusted_devices.toml` with two valid devices plus one bad line
(simulating a truncated write or a hand edit), starts the daemon, authenticates with the pinned client cert, then pairs a
new device.

```
$ cd $S/live && unshare -rn sh poc12/poc12.sh
--- daemon log: any mention of trusted devices / parse error? ---
(no trusted/parse log line at all)
--- daemon's in-memory trust list (control IPC) ---
[]
--- previously paired phone tries to authenticate ---
hello      -> {"type": "auth_error", "payload": {"code": "UNAUTHORIZED", "message": "Device not paired or certificate revoked"}}
--- pair a new phone (require_approval=false) ---
pair_request -> {"type": "pair_response", "id": "p-1", "payload": {"cert_fingerprint_sha256": "98:6C:...:55", "status": "approved"}}
--- trusted_devices.toml after the daemon saved the new pairing ---
device_id = "brand-new-phone"
```

The two original `device_id`s (`poc-phone`, `work-phone`) are gone from disk after the daemon's save.

**Root cause.** `unwrap_or_default()` on a fallible load whose failure mode must not be "empty set", plus an unconditional
full-file overwrite on save.

**Impact.** Silent loss of trust state and a self-inflicted "all devices unauthorized" incident; any future edit made by a
human or a partial write destroys the remaining pairings on the next save. Contrast with `reload_trusted_if_modified`
(`app_state.rs:175-181`) which explicitly keeps the previous list on parse failure — that protective behaviour exists in
the codebase but is not used at startup.

**Suggested fix.** Handle the error explicitly: log `warn!/error!` with the path and the parse error, and either refuse to
start (fail closed with a clear message) or start with an empty list **without** overwriting the file (e.g. move/rename
the corrupt file to `trusted_devices.toml.corrupt-<ts>` before continuing, and keep `last_trusted_mtime`). Also stop using
`unwrap_or_default()` when the `PathBuf` half is needed.

**Confidence:** High (reproduced).

---

### CORE-05 — The documented 500 ms `trusted_devices.toml` watcher does not exist: externally revoked devices keep full access, and the daemon resurrects them

* **Severity:** Medium
* **Type:** security / bug (missing control, stale in-memory state, cross-process corruption)
* **Location:** `linux/mconnect/src/app_state.rs:151-210` (`reload_trusted_if_modified`), `server/control.rs:238-246` (`devices_reload`, no caller anywhere), `main.rs:665-681` (CLI offline revoke fallback); docs claim `docs/connectivity.md:110-113`, `docs/daemon.md:67,139`, `docs/security.md:80-81`
* **Flow context:** §a.6 control IPC, §a.8 revocation

**Description.** The docs state that the running daemon "checks file modification time every 500 ms (and again before every
`hello` handshake), updates its in-memory trust list, and broadcasts the revoked device ID". In the code:
`reload_trusted_if_modified()` is only reachable from the `devices_reload` control action, and **nothing calls
`devices_reload`** (no CLI subcommand, no DMS plugin call, no background task — `grep -rn "devices_reload"` hits only
`control.rs` and `app_state.rs`). `handle_hello` reads the in-memory `state.trusted` only (`auth.rs:348-354`). So:
1. A device removed from `trusted_devices.toml` by anything other than the live `devices_revoke` IPC keeps authenticating.
2. The CLI's own fallback path (`main.rs:665-681`) takes exactly that file-only route whenever the control socket is
   missing/unreachable — e.g. the daemon is running but its control socket failed to bind (see the harness log below),
   or `XDG_RUNTIME_DIR` differs — and prints "Successfully revoked device: X" (exit 0) while the daemon still trusts X
   and active sessions are not disconnected.
3. The next daemon-side save (a new pairing, or any `devices_revoke` for another id) rewrites the file from memory and
   **re-adds the revoked entry**.

**POC (reproduced).** `S/live/poc4/poc4.sh`: pre-seed two devices, start daemon, authenticate, then externally replace
`trusted_devices.toml` with `devices = []` and wait 2 s (> documented 500 ms).

```
=== 1. trusted device authenticates (baseline) ===
hello -> {"type": "welcome", ...}
=== 2. external edit: revoke everything in trusted_devices.toml (file only) ===
file contents now: devices = []
=== 3. wait 2s (> documented 500ms watcher); revoked device still authenticates ===
hello -> {"type": "welcome", ...}                      <-- still authorized
=== 4. control IPC still lists the revoked devices (daemon memory, not file) ===
[ {"device_id": "poc-phone", ...}, {"device_id": "other-phone", ...} ]
=== 5. daemon-side save for another device resurrects the revoked entry ===
Successfully revoked device: other-phone
--- trusted_devices.toml after daemon save ---
[[devices]]
device_id = "poc-phone"                 <-- resurrected
device_name = "POC Phone"
client_cert_fingerprint_sha256 = "98:6C:...:55"
```

Independent observation from the harness: with a long `XDG_RUNTIME_DIR` the daemon logs
`WARN Failed to bind mconnect-control.sock; CLI IPC disabled error=path must be shorter than SUN_LEN` and keeps running —
that is precisely the state in which `mconnect devices --revoke` silently degrades to the file-only fallback.

**Root cause.** The reload function was written (and unit-tested) but never wired to a watcher or to the `hello` path; the
documentation was written for the intended design and not updated.

**Impact.** A revocation issued through any file-level tool (`mconnect devices --revoke` fallback, an external editor,
a config-management tool) is not enforced against an already-running daemon, and can be silently undone later. The
documented security property "Live Revocation … detected within 500 ms" is not implemented.

**Suggested fix.** Either implement what the docs describe (spawn a 500 ms `stat` watcher task in `main.rs` that calls
`reload_trusted_if_modified()`, and call it at the top of `handle_hello`/`handle_pair_request` before the trust lookup),
or make the file-only fallback in the CLI fail loudly when a daemon is reachable but the IPC is not, and update the docs.
Also make `devices_revoke`/pairing save merge rather than blindly overwrite.

**Confidence:** High (reproduced + grep).

---

### CORE-06 — `server.tls_enabled = false` is a dead configuration: every `hello`/`pair_request` is rejected with `CLIENT_CERT_REQUIRED`, after the single-use pairing token has already been consumed

* **Severity:** Medium
* **Type:** bug / security (config option that silently fails closed; inconsistent auth boundary)
* **Location:** `config.rs:185-186` (`tls_enabled` accepted), `server/mod.rs:112-126` and `:219-232` (plaintext path yields `peer_cert_fingerprint = None`), `server/auth.rs:334-346` (hello), `auth.rs:204-216` (pair), token consumption at `auth.rs:100-114`
* **Flow context:** §a.7, §a.8, §a.9

**Description.** `[server] tls_enabled` is a first-class setting with default `true`. When set to `false` the listener
accepts plaintext WebSockets and `peer_cert_fingerprint` is always `None` (`server/mod.rs:231`). Both auth paths
unconditionally require a non-empty fingerprint (`auth.rs:334`, `auth.rs:204`), so:
* no client can ever complete `hello` → the daemon is unusable in this mode;
* for `pair_request` the order is worse: the pairing token is validated and **cleared** (`auth.rs:109-111`) before the
  approval wait and before the cert check, so the first attempt yields `CLIENT_CERT_REQUIRED` and every retry yields
  `TOKEN_EXPIRED` — the operator has to generate a new QR each time.
* Meanwhile the plaintext listener is live on the LAN (with `allow_only_private_network` it accepts any 10/8, 172.16/12,
  192.168/16, 169.254/16 or loopback peer). Nothing warns that TLS is off and the daemon can never authenticate anyone.

**POC (reproduced).** `S/live/poc3/poc3.sh` + `poc3_client.py`: config with `tls_enabled = false`, `require_approval = false`,
one trusted device, token obtained via `mconnect pair --json`.

```
$ cd $S/live && unshare -rn sh poc3/poc3.sh
pairing token issued: 92503823082a...(len 65)
hello         -> {"type": "auth_error", "payload": {"code": "CLIENT_CERT_REQUIRED", "message": "Mutual TLS client certificate is required"}}
pair_request  -> {"type": "auth_error", "payload": {"code": "CLIENT_CERT_REQUIRED", "message": "Mutual TLS client certificate is required for pairing"}}
pair_request#2-> {"type": "auth_error", "payload": {"code": "TOKEN_EXPIRED", "message": "Pairing token is invalid or has expired"}}
--- daemon log ---
WARN Hello rejected: missing mTLS client certificate peer=127.0.0.1:47332 device_id=poc-phone
WARN Pair request rejected: missing mTLS client certificate peer=127.0.0.1:47338
WARN Pairing token rejected or expired peer=127.0.0.1:47346
```

**Root cause.** The mTLS migration made the client-cert fingerprint mandatory without removing/gating the plaintext
option, and the token is consumed before the identity/cert checks.

**Impact.** A user who deliberately disables TLS (e.g. to debug on a trusted LAN) gets a daemon that accepts
unauthenticated TCP/WS connections on the LAN but can never authenticate; pairing burns one QR per attempt. Also a
security-visible footgun: disabling TLS silently removes transport encryption while still advertising the service via
mDNS/UDP.

**Suggested fix.** Either drop `tls_enabled` and always require TLS, or implement a coherent plaintext mode (e.g. pairing
pins a token/identity instead of a cert fingerprint) and reject `tls_enabled=false` at config validation (`mconnect check`,
startup) with a clear error. Independently, move token consumption to *after* all identity checks succeed (see CORE-07).

**Confidence:** High (reproduced).

---

### CORE-07 — `mconnect pair --timeout` does not control the approval window; a denied/timed-out approval burns the single-use token while the QR is still advertised as valid

* **Severity:** Medium
* **Type:** edge case / UX-security mismatch
* **Location:** `server/control.rs:92-97` (`timeout_secs` only fed into `PairingSession::new`), `server/auth.rs:139` (`pairing_timeout_secs`), `auth.rs:165` (timeout), `auth.rs:100-114` (token cleared on first use); CLI advertising `main.rs:545`, polling loop `main.rs:565-606`
* **Flow context:** §a.8 pairing

**Description.** `pair_start` accepts `timeout_secs` (the CLI `--timeout`, default 60) and uses it only for
`expires_at` of the QR payload and for the CLI's own polling loop. The interactive approval wait uses a *different*
number: `state.config.security.pairing_timeout_secs` (default 60, same by coincidence). Two mismatches result:
* `--timeout 300` (user expects 5 minutes): the approval still times out after `pairing_timeout_secs` (60 s) and the
  pending request is denied; the token has already been consumed, so the CLI's polling sees `active=false`,
  `pending=[]`, prints "Pairing was denied or cancelled", and any retry with the same QR gets `TOKEN_EXPIRED`.
* `--timeout 5` with `pairing_timeout_secs = 60`: a request that arrives at t=4.9 s is approved at t=40 s and pairs a device
  for a QR that expired 35 s earlier.
Additionally, *any* rejected request burns the token (missing client cert → CORE-06; operator deny; timeout), so a single
accidental tap on "Reject" in the notification invalidates the QR on screen.

**POC (reproduced).** `S/live/poc5/poc5.sh` (`pairing_timeout_secs = 3`, `--timeout 60`), part A is the happy path
(token approved via `mconnect pair --approve` → `pair_response` + `welcome`), part B never approves:

```
=== A. happy path: pair_start -> pair_request -> approve via IPC ===
Pairing request approved successfully.
{"type": "pair_response", "id": "pr-1", "payload": {"cert_fingerprint_sha256": "98:6C:...:55", "status": "approved"}}
{"type": "welcome", ...}
{"type": "event", "payload": {"data": {...audio_bridge...}, "event_type": "audio_bridge_state"}}
{"type": "event", "payload": {"data": {...system_metrics...}, "event_type": "system_metrics"}}
=== B. approval window vs --timeout mismatch (pairing_timeout_secs=3, --timeout 60) ===
pair_request outcome after 3s:
{"type": "auth_error", "payload": {"code": "PAIRING_DENIED", "message": "Pairing request was not approved by the desktop operator"}}
--- pair_status right after denial (token TTL was 60s) ---
{"active":false,"active_pairing":null,"paired_devices_count":1,"pending":[],"require_approval":true,"status":"ok"}
--- retry with the same (still nominally valid) token ---
{"type": "auth_error", "payload": {"code": "TOKEN_EXPIRED", ...}}
--- daemon log ---
WARN Pair request timed out awaiting desktop approval request_id=899b7259-...   (at t=3s)
WARN Pairing was rejected or timed out by desktop operator device=New Phone B
WARN Pairing token rejected or expired peer=127.0.0.1:34574
```

**Root cause.** Two independent timeout sources; token consumed before the outcome is known.

**Impact.** Confusing pairing failures (QR accepted, then "expired" within seconds), mismatched expectations for the DMS
pairing modal ("60-second countdown" in the docs/plugin), and a trivially repeatable QR invalidation (any reject/timeout).

**Suggested fix.** Derive the approval timeout from the pairing session's remaining TTL
(`min(session.expires_at - now, pairing_timeout_secs)`) so the two always agree; only clear `active_pairing` after a
successful pairing (or on expiry/cancel), not on the first request; return the remaining TTL in `pair_status` so the CLI
and DMS can display the truth.

**Confidence:** High (reproduced).

---

### CORE-08 — `/tmp`-fallback runtime directory + symlink-following state-file write allows truncating/overwriting arbitrary user files

* **Severity:** Medium
* **Type:** security (TOCTOU / predictable temp path, `create`+`truncate` without `O_NOFOLLOW`/`O_EXCL`)
* **Location:** `linux/mconnect/src/runtime_state.rs:427-456` (`resolve_secure_runtime_dir`, fallback `:441-447`), `runtime_state.rs:462-503` (`write_state_file_atomic`: `create(true).truncate(true)` at `:467-474`, `set_permissions` following symlinks at `:490`,`:499`, `rename` at `:493`)
* **Flow context:** §a.11, §a.5 files

**Description.** When `XDG_RUNTIME_DIR`/`dirs::runtime_dir()` is unset, the state directory becomes the predictable
`$TMPDIR/mconnect-user-<uid>/`. The code does `DirBuilder::create` (which succeeds if the directory already exists, no
ownership or mode check) and then `let _ = set_permissions(0700)` (ignored if the directory belongs to someone else).
The state file is written to `<dir>/mconnect-state.json.tmp` using `OpenOptions::write(true).create(true).truncate(true)`
— no `create_new`, no `O_NOFOLLOW` — so if that temp path is a symlink planted by another local user in a
pre-created directory, the daemon **truncates and writes its JSON through the link**, then `set_permissions(0600)` on the
link target, then renames the symlink over `mconnect-state.json`. The same pattern (`create`/`truncate`, following
symlinks) is used by `identity.rs:70-77`, `Config::load_or_create`'s `fs::write` (`config.rs:474`) and
`PairingSession::render_png_file` (`pairing.rs:295-302`) for user-supplied paths (those live in the user's own config dir,
so same-user only).

**POC (reproduced).** `S/live/poc6/poc6.sh`: `env -u XDG_RUNTIME_DIR TMPDIR=$PWD/tmp` with a pre-existing
`tmp/mconnect-user-<uid>` (0777) and a symlink `mconnect-state.json.tmp -> $PWD/victim.txt`:

```
$ cd $S/live && unshare -rn sh poc6/poc6.sh
fallback dir mode before: 777
victim.txt before       : IMPORTANT USER DATA - must not be overwritten
fallback dir mode after : 700
mconnect-state.json.tmp is still a symlink: no
victim.txt after        : {
  "running": true,
  "daemon_id": "8725621d-893e-4069-86d1-4a205e88f06b",
  "friendly_name": "poc-daemon-6",
  "hostna
victim.txt size         : 1063 bytes
--- daemon log ---
INFO Initialized daemon runtime state file path=.../live/poc6/tmp/mconnect-user-0/mconnect-state.json
```

`victim.txt` (a file outside the fallback directory) was replaced by the daemon's state JSON and its mode was changed to
`0600` (visible in `ls -la`: `-rw------- victim.txt`). Note the daemon writes this file many times per minute, so a
single planted symlink is overwritten repeatedly.

**Root cause.** Predictable path in a shared directory without ownership verification, plus non-`O_NOFOLLOW` temp writes.

**Impact.** Local privilege-boundary crossing on multi-user hosts: any user who can create `/tmp/mconnect-user-<uid>` before
the daemon's first run (only relevant when `XDG_RUNTIME_DIR` is missing, e.g. non-systemd or cron-style launch) can cause
arbitrary truncation/overwrite of files writable by the victim user (dotfiles, `~/.bashrc`, SSH config…) and gets the JSON
content written into that file (which includes `friendly_name`, device id, clipboard snippet). Not exploitable when
`XDG_RUNTIME_DIR` is set, which is the normal systemd-user case.

**Suggested fix.** Prefer failing closed when `XDG_RUNTIME_DIR` is missing; if a fallback is kept, use a per-run random
directory created with `0700` + ownership check (`stat` st_uid == geteuid), or `tempfile::Builder`, and open the temp
file with `O_CREAT|O_EXCL|O_NOFOLLOW` (`create_new(true)`, `.custom_flags(libc::O_NOFOLLOW)`), and never `set_permissions`
on a path that `symlink_metadata` says is a link. Also abort the write if the final `rename` target is a symlink
(`renameat2`/check with `symlink_metadata`).

**Confidence:** High (reproduced).

---

### CORE-09 — Config validation gap: `mconnect check` accepts semantically broken configs, `port = 0` is advertised everywhere, unknown/typo keys are silently ignored

* **Severity:** Low–Medium
* **Type:** bug / edge case (validation gap, silent misconfiguration)
* **Location:** `main.rs:355-359` (`check` only prints paths), `config.rs:456-477` (no validation on load), `config.rs:90-110` (`validate_url` only called by `actions/obs.rs:111`), `main.rs:966`/`control.rs:106-111` (port used verbatim), `Cargo.toml`/serde (`deny_unknown_fields` absent)
* **Flow context:** §a.3, §a.13, §a.10

**Description.** `mconnect check` ("Verify configuration syntax and identity validity") only performs a TOML parse.
It passes for `port = 0`, `bind_address = "::1"` (see CORE-11), `obs.websocket_url = "http://…"` (rejected later only as a
`WARN` from the OBS supervisor), and for keys that do not exist — `tls_enabeld = false`, `requier_approval = false` — because
serde ignores unknown fields. With `port = 0` the daemon binds an ephemeral TCP port, but:
* `mconnect-state.json` reports `port = 0`,
* the mDNS advertisement is registered with port 0 (`port=0` in the log),
* the UDP announce carries `port: 0`,
* `pair_start` builds endpoint `127.0.0.1:0`.
The phone gets a valid-looking QR pointing at port 0 and can never connect; nothing logs a warning.

**POC (reproduced).** `S/live/poc8/poc8.sh` and a CLI-only run for the typo case:

```
$ cd $S/live && timeout 60 unshare -rn sh poc8/poc8.sh
--- mconnect check on semantically broken config ---
Configuration check passed: config.toml
Device identity check passed: a99108a5-4082-4f54-8945-23b3efff4906
check exit=0
--- daemon start ---
INFO  WebSocket server listening address=127.0.0.1:0
WARN  OBS WebSocket supervisor not started error=Invalid OBS WebSocket URL 'http://127.0.0.1:4455' (must start with ws:// or wss://)
INFO  Broadcasting mDNS service advertisement ... port=0 ...
--- pair_start endpoint / state file port ---
endpoint = '127.0.0.1:0'
state.port = 0

$ BIN --config config.toml check          # config has tls_enabeld = false, requier_approval = false
Configuration check passed: config.toml
Device identity check passed: 11111111-1111-1111-1111-111111111111
tls/require_approval effective: True (the typo was silently ignored)
```

**Root cause.** No validation layer; `check` is little more than `toml::from_str` plus identity load; serde defaults make
typos invisible.

**Impact.** Silent misconfiguration that is hard to diagnose (port 0, TLS effectively on, approval still required); the
documented "validate configuration" command gives false confidence.

**Suggested fix.** Add `#[serde(deny_unknown_fields)]` to the config structs (or a `toml::Value`-level unknown-key check),
validate in `Config::load` / `check`: port != 0 (or document ephemeral), bind_address parses as `IpAddr`/hostname,
`bind_address` may not be multicast/broadcast, `obs.validate_url()` when enabled, `clipboard.max_raw >= max_image`,
`pairing_timeout_secs >= 1`, etc. Log a startup `warn!` for each recovered default.

**Confidence:** High (reproduced).

---

### CORE-10 — "Read-only" CLI commands create config, identity and trust files as a side effect

* **Severity:** Low
* **Type:** bug / edge case (hidden side effect)
* **Location:** `main.rs:304` (`Config::load_or_create`), `main.rs:313` (`DeviceIdentity::load_or_create`), `config.rs:467-476`, `identity.rs:62-77`, `main.rs:325` (`TrustedDevices::load_or_create`), `pairing.rs:172-177`
* **Flow context:** §a.2, §a.3 pre-dispatch

**Description.** Before dispatching any subcommand, `main` loads-or-creates the config and the device identity. So
`mconnect status`, `mconnect check`, `mconnect devices`, `mconnect pair --list-pending` all write:
`config.toml` (defaults), `identity.json` (**with a brand-new random `daemon_id`**), and `trusted_devices.toml` (empty).
Consequences: a typo'd `--config /path/typo/config.toml` silently creates a directory tree and a fresh device identity
instead of reporting "not found"; running `mconnect status` as another user (or via `sudo`) mints a *different* identity
for that user's config dir; read-only/immutable config dirs make `status` fail with "Failed to initialize configuration"
instead of reporting.

**POC (reproduced).** `S/live/poc7` (CLI only, no daemon):

```
$ rm -rf $S/live/poc7 && mkdir -p $S/live/poc7
$ BIN --config $S/live/poc7/config.toml status --json
{ "daemon_id": "54c9959a-23e1-4b6a-9ddb-f1c435ad6531", ..., "paired_devices_count": 0 }
$ ls -la $S/live/poc7
-rw-r--r-- 1 afnan afnan 803 config.toml
-rw------- 1 afnan afnan 122 identity.json
-rw------- 1 afnan afnan  13 trusted_devices.toml
```

**Root cause.** Eager initialization in `main` before command dispatch.

**Impact.** Unexpected filesystem mutations and surprising identity creation for commands that users (and scripts) treat
as read-only introspection; identity drift if the daemon is later started with a different config dir.

**Suggested fix.** For read-only subcommands (`status`, `check`, `devices` without `--revoke`, `pair --list-pending`) load
with a `try_load` that returns a clear error if the files are absent, and only create files for mutating commands/daemon.

**Confidence:** High (reproduced).

---

### CORE-11 — IPv6 `bind_address` produces a malformed pairing endpoint (`::1:18772` instead of `[::1]:18772`)

* **Severity:** Low
* **Type:** edge case (formatting/validation gap)
* **Location:** `server/control.rs:103-112` (`format!("{}:{}", host, port)`), compare with `discovery.rs:229-232` (`SocketAddr::from((ip, port))` which formats IPv6 correctly), `server/mod.rs:128` (`TcpListener::bind(&format!("{}:{}", ..))` happens to work because `std::ToSocketAddrs` splits on the last colon)
* **Flow context:** §a.8 `pair_start`, §a.10

**Description.** Every consumer of `bind_address` except `pair_start` handles IPv6: `discovery::resolve_udp_bind_addr`
produces `[::1]:18772` (verified in `discovery.tests::test_resolve_udp_bind_addr`), `is_trusted_peer_ip` handles v6-mapped
addresses, and `TcpListener::bind` resolves `"::1:18772"` by splitting on the last `:`. But the QR endpoint is built with
plain string interpolation, yielding `::1:18772`, which is not a valid `HOST:PORT` authority and cannot be turned into
`wss://::1:18772/` by the phone.

**POC (reproduced).** `S/live/poc7/poc7.sh` (isolated netns, `bind_address = "::1"`):

```
INFO  WebSocket server listening address=::1:18772
--- pair_start endpoint offered in the QR payload ---
endpoint = '::1:18772'
payload  = {"endpoint":"::1:18772","daemon_id":"018c1700-...","device_name":"poc-daemon-7",...
--- UDP discovery bind for the same address (discovery.rs handles IPv6) ---
INFO  UDP discovery responder active (LAN broadcast disabled for bind address) bind=[::1]:18772
```

**Root cause.** String concatenation instead of `SocketAddr`/`IpAddr` formatting (or bracket-aware join).

**Impact.** IPv6-configured daemons advertise an unusable endpoint; the phone can only connect by typing the address
manually. Also `--endpoint` values are passed through unvalidated, so a malformed value goes straight into the QR.

**Suggested fix.** Parse `bind_address` into `IpAddr` (validate in CORE-09) and format the endpoint via
`SocketAddr::from((ip, port)).to_string()`; validate a user-supplied `--endpoint` in `pair_start`.

**Confidence:** High (reproduced).

---

### CORE-12 — `Config::save_to` widens a 0600 `config.toml` to 0644, and the configured OBS password is never protected on load

* **Severity:** Low
* **Type:** security (permission mistake / inconsistency)
* **Location:** `config.rs:480-514` (`opts.mode(0o600)` only when `obs.websocket_password.is_some()`, `:496-500`), `config.rs:456-477` (no `set_permissions` on load), contrast `identity.rs:53-57`, `pairing.rs:158-159`
* **Flow context:** §a.5, §a.13

**Description.** `identity.json`, `trusted_devices.toml`, `cert.pem`, `key.pem` are all force-chmodded to 0600 when loaded.
`config.toml` is not: it is created by `fs::write` with umask perms (0644) and `save_to` only requests 0600 when the OBS
password happens to be set. Since the documented way to configure the OBS password is to edit `config.toml` (there is no
CLI for it), the typical state is a 0644 file containing `websocket_password = "…"`. Conversely, a config that was
hardened to 0600 is silently widened to 0644 by the first programmatic persist (any `mconnect audio auto`, any
`audio_bridge_set_mode`, any notification-package mute).

**POC (reproduced).** `S/live/poc13/poc13.sh`: fresh config `chmod 600` (no OBS password), start daemon, one
`mconnect audio auto` (which persists `audio_bridge` through `Config::update_file` → `save_to`):

```
config.toml mode before: 600
Auto audio bridge disabled
config.toml mode after a single audio_bridge config persist: 644
```

**Root cause.** Mode logic tied to one optional field instead of "always 0600 (or preserve the existing mode)"; no
enforcement on load.

**Impact.** A secret that the code explicitly redacts in `Debug` (`config.rs:57-68`) can end up world-readable, and a
user's permission hardening is silently reverted by unrelated toggles.

**Suggested fix.** Create the temp file 0600 unconditionally (config.toml has no reason to be world-readable), and
`set_permissions(0600)` in `load_or_create` when the file contains `websocket_password` (or always, to match the other
state files). Update `docs/daemon.md:122` (which documents 0644) accordingly.

**Confidence:** High (reproduced).

---

### CORE-13 — The CLI's control-socket client has no timeouts: `mconnect <cmd>` hangs forever if the daemon accepts but does not answer

* **Severity:** Low
* **Type:** bug (robustness / timeout gap)
* **Location:** `main.rs:240-261` (`send_control_command`: `UnixStream::connect(...).await`, `write_all`, `read_line` with no `tokio::time::timeout`)
* **Flow context:** §a.6

**Description.** The server side has a 5 s *read* timeout for requests (`control.rs:24`) but no timeout on handling or
writing a response. The client side has no timeout at all. Several control actions await long-running work
(`screen_start` → `start_for_peer` spawns adb/scrcpy, `adb_pair`, `record_toggle`), and a stuck `spawn_blocking`
or a wedged subsurface leaves the CLI blocked indefinitely with no output — including every DMS Control Center button,
which runs `mconnect` and waits.

**POC (reproduced).** `S/live/poc14/poc14.sh`: a Python listener accepts on `rt/mconnect-control.sock` and never replies;
`mconnect pair --list-pending` is killed by an external `timeout 5`:

```
--- running 'mconnect pair --list-pending' against a silent control socket ---
exit code after 5s: 124  (124 = killed by external timeout, CLI itself never returns)
```

**Root cause.** No client-side timeout budget in `send_control_command`; the server has no write/handler timeout either.

**Impact.** Hanging CLI/plugin invocations, no error surfaced, UI buttons appear stuck.

**Suggested fix.** Wrap connect/read in `tokio::time::timeout` (e.g. 5 s connect, 30 s overall with a clear "daemon did
not respond" error and a per-action longer timeout for `screen_start`); add a response timeout in `handle_control_client`.

**Confidence:** High (reproduced).

---

### CORE-14 — Per-IP auth failure counter never decays: after 10 failures an IP gets exactly one attempt per minute, forever

* **Severity:** Low
* **Type:** bug / edge case (rate-limit design)
* **Location:** `linux/mconnect/src/app_state.rs:113-147` (`check_auth_allowed`, `record_auth_failure`, `record_auth_success`)
* **Flow context:** §a.7 rate limiting

**Description.** `record_auth_failure` increments `entry.0` and only ever *adds* to it; on lockout expiry
`check_auth_allowed` resets `entry.1` to `None` but keeps `entry.0` (≥10). Therefore any single failure after a lockout
expiry immediately re-arms another 60 s lockout. The counter is only cleared by a fully successful authentication
(`record_auth_success`). Additionally the whole map entry is keyed by IP, so while locked out a *correctly pinned*
phone from the same IP is refused with `TOO_MANY_REQUESTS`, and the map is never garbage-collected (unbounded growth from
many source IPs).

**POC (reproduced).** `S/live/poc15/poc15.sh` + `poc15_client.py` (real daemon, mTLS hello loop):

```
failure # 1: auth_error UNAUTHORIZED   server slept 0.0s (t=0.0s)
failure # 2..4: same, 0.0s
failure # 5: auth_error UNAUTHORIZED   server slept 1.0s (t=1.0s)
failure # 6: auth_error UNAUTHORIZED   server slept 2.0s (t=3.0s)
failure # 7: auth_error UNAUTHORIZED   server slept 3.0s (t=6.1s)
failure # 8: auth_error UNAUTHORIZED   server slept 4.0s (t=10.1s)
failure # 9: auth_error UNAUTHORIZED   server slept 5.0s (t=15.1s)
failure #10: auth_error UNAUTHORIZED   server slept 5.0s (t=20.1s)
attempt 11 (paired phone, correct pin): ('auth_error', 'TOO_MANY_REQUESTS') after 0.01s
... waiting 61s for the lockout timestamp to expire ...
attempt 12 (wrong device, one single failure after expiry): ('auth_error', 'UNAUTHORIZED') elapsed 5.0s
attempt 13 (paired phone, immediately after that single failure): ('auth_error', 'TOO_MANY_REQUESTS') elapsed 0.00s
```

**Root cause.** No time-window (decay) on the failure count; lockout only clears the deadline.

**Impact.** A phone that retries while its pairing is stale (e.g. after `devices --revoke` with the app still
auto-reconnecting) locks its own IP out in ~1 minute and is then throttled to one attempt per minute for as long as the
app keeps retrying — the user cannot re-pair without waiting for a lockout window to line up. Also `auth_failures` is
unbounded memory.

**Suggested fix.** Use a sliding window (e.g. failures expire after 5–10 min or halve on a successful `check_auth_allowed`
after the lockout elapses), reset the count when the lockout expires, and prune entries older than the window.

**Confidence:** High (reproduced).

---

### CORE-15 — Corrupt `identity.json` or `cert.pem` bricks the daemon/CLI with no recovery path (and the TLS variant also leaves `running: true`)

* **Severity:** Low
* **Type:** bug / edge case (no recovery from corrupt state file)
* **Location:** `identity.rs:49-61` (parse error → `Err`), `main.rs:313-319` (exit failure), `tls.rs:87-92` (`rustls_pemfile::certs(...)?` / `private_key(...)?` → `Err`), `tls.rs:123-124`, `server/mod.rs:112-117`
* **Flow context:** §a.3, §a.9

**Description.** `load_or_generate_tls_identity` regenerates the certificate when it is Ed25519 or when
`build_server_config` fails, but a *PEM/base64* parse error returns early via `?` and aborts startup
(`ServerError::Tls`). `identity.json` has no regeneration path at all: any parse error makes every subcommand and the
daemon fail with `Failed to initialize device identity: Failed to parse identity JSON: …`, with no hint to delete the file.
There is no fsync/`write_secure_file` atomicity for `identity.json` either (`OpenOptions::create(true).truncate(true)` in
place, `identity.rs:70-77`), so a crash mid-write leaves a truncated JSON file → permanent startup failure.

**POC (reproduced).** CLI-only:

```
$ printf 'not json at all' > identity.json
$ BIN --config config.toml status
Failed to initialize device identity: Failed to parse identity JSON: expected ident at line 1 column 2
```

and `S/live/poc16/poc16.sh` part A (daemon, PEM block with invalid base64):

```
--- daemon exit code with corrupt cert.pem: 1
INFO  Device identity loaded identity=./identity.json
INFO  Initialized daemon runtime state file path=rt/mconnect-state.json
ERROR Failed to start WebSocket server error=TLS initialization failed: InvalidCharacter(33)
state file left with running=True
```

**Root cause.** Missing error-recovery branch and non-atomic in-place writes for `identity.json`.

**Impact.** A single interrupted write or manual edit makes the daemon unstartable until the user manually deletes a file;
the error message does not say which file to remove.

**Suggested fix.** Treat PEM parse errors like the other TLS failures (rename the corrupt files aside and regenerate);
write `identity.json` via `pairing::write_secure_file`; make the identity-load error message include the path and a
"delete the file to regenerate" hint; run the startup-failure cleanup (CORE-03).

**Confidence:** High (reproduced).

---

### CORE-16 — `pair_start` silently overwrites an active pairing session, invalidating a QR that is already displayed

* **Severity:** Low
* **Type:** edge case (unexpected side effect)
* **Location:** `server/control.rs:132-134` (`*pairing_lock = Some(session)` unconditional); `main.rs:476-496` (CLI always issues `pair_start`), `control.rs:159-182` (`pair_cancel` is the only explicit teardown)
* **Flow context:** §a.8

**Description.** Any `pair_start` (every `mconnect pair` invocation, including the DMS modal re-opening, or two
operators/terminals) replaces `active_pairing` without checking for an existing session and without warning. The token shown
in the previous QR becomes `TOKEN_EXPIRED`, and the previous CLI's polling loop sees `active=false, pending=[]` and exits
with "Pairing was denied or cancelled".

**POC (reproduced).** `S/live/poc16/poc16.sh` part B:

```
=== B. second pair_start overwrites the active session ===
token A issued (60s TTL)
token B issued (second pair_start, no warning/confirmation)
Phone From QR A -> {"type": "auth_error", "payload": {"code": "TOKEN_EXPIRED", "message": "Pairing token is invalid or has expired"}}
Phone From QR B -> {"type": "pair_response", ..., "status": "approved"}
```

**Root cause.** No check for an existing unexpired session.

**Impact.** Scanning a previously displayed QR fails with "token expired" (looks identical to a real expiry), and the
operator's open pairing modal silently dies. A concurrent `mconnect pair` (e.g. the DMS plugin refreshing its QR) can also
invalidate the QR the user is currently scanning.

**Suggested fix.** Either refuse to start a new session while an unexpired one exists (return the existing token/payload,
or require an explicit `pair_cancel`/`force` flag), or keep the old token valid until expiry (store a small set of active
sessions) and log the replacement.

**Confidence:** High (reproduced).

---

### CORE-17 — Interactive `mconnect pair` exits 0 when the pairing was denied or timed out

* **Severity:** Low
* **Type:** bug (exit-code correctness)
* **Location:** `main.rs:596-602` (`"Pairing was denied or cancelled"` → `ExitCode::SUCCESS`), `main.rs:638-640` (`"Pairing timed out after N seconds"` → `ExitCode::SUCCESS`)
* **Flow context:** §a.2, §a.8

**Description.** In the interactive pairing loop every terminal outcome prints a message and returns `ExitCode::SUCCESS`:
approved, denied, expired session, and timeout. Only QR rendering and daemon-rejection paths fail. Any wrapper script
(or the interactive flow driven through a PTY) cannot distinguish success from failure by exit status.

**POC (static-only).** Reason: the interactive path requires a TTY (clap reads no stdin, but the flow prints an ASCII QR
and waits on `stdin_lines.next_line()`; exercising it in this audit would need a PTY harness for no additional evidence).
Code evidence: `main.rs:591-602`:
```rust
if !active && !has_pending {
    ...
    } else if prompted_info.is_some() {
        println!("\nPairing was denied or cancelled.\n");
        return ExitCode::SUCCESS;      // <- denied
    } else {
        println!("\nPairing session ended.\n");
        return ExitCode::SUCCESS;
    }
}
...
println!("\nPairing timed out after {} seconds.", timeout);
let _ = send_control_command(... pair_cancel ...).await;
return ExitCode::SUCCESS;              // <- timeout
```

**Root cause.** All exits use `ExitCode::SUCCESS`; no failure code for denied/timeout.

**Impact.** Scripts/automation see success on a failed pairing; the documented "Pairing expired / PAIRING_DENIED" failure
modes (`docs/connectivity.md:160-161`) cannot be detected by exit code.

**Suggested fix.** Return `ExitCode::FAILURE` for denied and timed-out outcomes (and print the machine-readable reason).

**Confidence:** High (code-level; trivial to see).

---

### CORE-18 — Config persistence lost-update race: `audio_router` bypasses the `Config::update_file` lock that was written for it

* **Severity:** Low
* **Type:** bug / edge case (race, cross-subsystem state corruption)
* **Location:** `config.rs:516-529` (`update_file` doc explicitly names `audio_router`), `actions/audio_router.rs:149-168` (own read-modify-write, no lock), locked users `actions/audio_bridge.rs:389-405`, `actions/notifications.rs:105-113`
* **Flow context:** §a.13

**Description.** `Config::update_file`'s doc comment says it exists "so concurrent subsystems (e.g., `audio_router` and
`notifications`) never overwrite each other's changes". `notifications` and `audio_bridge` use it; `audio_router::persist_enabled_state`
does its own `read_file → toml::from_str → cfg.save_to` under `spawn_blocking` without taking `CONFIG_SAVE_LOCK`. Two
concurrent persists (e.g. phone toggles audio-bridge mode while the user flips auto-routing, or a notification package is
muted at the same moment) can interleave read-modify-write and one update is lost. Both writers rewrite the whole file
through temp+rename, so there is no corruption, only silent loss.

**POC (simulated).** `S/live/poc18_sim.py` replicates the two algorithms (locked vs unlocked full-file read-modify-write)
with deterministic thread interleaving:

```
$ python3 $S/live/poc18_sim.py
unlocked audio_router writer + locked notifications writer -> {'audio_router_enabled': 'true', 'audio_bridge_mode': 'manual'} LOST UPDATE
both locked                                            -> {'audio_router_enabled': 'false', 'audio_bridge_mode': 'manual'} ok
```

**Root cause.** One of the three writers does not use the shared mutex.

**Impact.** A user's persisted `audio_bridge` or `audio_router` choice (and the OBS password/comment edits in the same file
if a human edited concurrently) can silently revert.

**Suggested fix.** Route all writes through `Config::update_file` (or a `ConfigStore` with an async/blocking mutex).

**Confidence:** Medium-High (logic verified; live interleaving not forced).

---

### CORE-19 — If the SIGTERM handler cannot be installed, the daemon performs an immediate "graceful shutdown" right after startup

* **Severity:** Info
* **Type:** edge case (error handling)
* **Location:** `main.rs:1136-1141` (`if let Ok(mut stream) = signal(SignalKind::terminate()) { stream.recv().await }` — no `else`)
* **Flow context:** §a.3 last step

**Description.** `wait_for_sigterm()` returns immediately when `signal(SignalKind::terminate())` returns `Err`. The
`tokio::select!` at `main.rs:1075-1085` then resolves that branch and logs "Received SIGTERM, initiating graceful
shutdown…" even though no signal arrived. With `Restart=always` + `RestartSec=2` (documented unit) this becomes a
silent 2 s crash/restart loop with exit code 0.

**POC (static-only).** Reason: forcing `signal()` registration failure inside the runtime is not reachable from outside the
process without instrumentation; the control flow is 5 lines and unambiguous.

**Root cause.** Missing `else { std::future::pending().await }`.

**Impact.** Rare (only if the signal runtime fails), but the failure mode (exit 0, restart loop) is hard to diagnose.

**Suggested fix.** `match signal(SignalKind::terminate()) { Ok(mut s) => { s.recv().await; } Err(_) => std::future::pending().await }`
and log an error if registration fails.

**Confidence:** High (code-level).

---

### CORE-20 — Stale state / documentation drift (cleanup leaves subsystem flags, `welcome.hostname` is not the hostname, docs describe artifacts that do not exist)

* **Severity:** Info
* **Type:** bug (stale state) + docs
* **Location:** `runtime_state.rs:395-406` (`cleanup()`), `server/auth.rs:262-266` and `:385-389` (`welcome(…, resolved_name(), …)`), docs vs code: `docs/connectivity.md:152` (45 s vs `session.rs:19` = 50 s), `docs/connectivity.md:65,93`/`docs/daemon.md:127`/`docs/security.md:70` (`active_pairing.json` never written), `docs/connectivity.md:121-124` (`hello.auth_token`, capability list)
* **Flow context:** §a.4, §a.7, §a.8

**Description.**
* `RuntimeState::cleanup()` resets `running`, `connected`, `connected_count`, `client`, `last_clipboard_snippet` but leaves
  `camera.active`, `camera.device/resolution/fps`, `audio.mic_active`, `audio.recording_active`, `audio.headphone_active`,
  `screen_share.*`, `audio_bridge.*`, `wireless_adb.*` as they were. A daemon stopped while recording/camera active leaves
  `"running": false, "audio": {"recording_active": true}` in `mconnect-state.json`.
* `WireMessage::welcome` is given `cfg.device.resolved_name()` in the `hostname` field (`protocol.rs:24-29`), i.e. the
  friendly name ("Afnan-LOQ"), not `identity.hostname`. Cosmetic protocol mismatch (observed in every POC: `"hostname": "poc-daemon-5"`).
* Docs claim a `~/.config/deck/active_pairing.json` (0600) written by the daemon and deleted on consume/expiry, a 45 s idle
  timeout, and a `hello.auth_token` field. Code: `PairingSession::FILE_NAME` is only *removed* (in `main.rs:1170`,
  `cleanup_pairing_artifacts`) and never written; `WS_IDLE_TIMEOUT` is 50 s; `HelloPayload` has no `auth_token`
  (`protocol.rs:17-21`). The capability list in the docs also omits `clipboard_images`.

**POC (static-only).** Reason: documentation claims and a field name; the `welcome` wording was observed live in the POC-5
output (`"hostname": "poc-daemon-5"` while `identity.hostname` is `archlinux`).

**Impact.** Confusing docs (operators search for a file that never exists; tools built against the docs break); stale
flags after shutdown can keep a DMS widget showing "recording" after the daemon stopped.

**Suggested fix.** Reset all derived flags in `cleanup()`; pass `identity.hostname` to `welcome` (or rename the field);
update the docs (or implement `active_pairing.json` if anything external needs it).

**Confidence:** High (code-level; live welcome frame observed).

---

### CORE-21 — Runtime-state mutations do blocking file I/O while holding async locks

* **Severity:** Info
* **Type:** perf / lock hygiene
* **Location:** `app_state.rs:236-247` and `:253-269` (`pending_pairings` tokio `Mutex` guard held while calling
  `self.runtime.set_pending_pairing(..)`), `app_state.rs:186-195` (`trusted` guard held across `update_paired_count`),
  `runtime_state.rs:220-231/240-253/…` (`std::sync::Mutex` held across `std::fs` write+rename), `auth.rs:230-241`
  (`trusted` guard held while awaiting `last_trusted_mtime.lock()`)
* **Flow context:** §a.11

**Description.** Several hot paths perform synchronous filesystem I/O (write temp file, `set_permissions`, `rename`) while
holding a `tokio::sync::Mutex` or a `std::sync::Mutex` inside a task. On a slow/blocked filesystem (network home, full
disk) this blocks the executor thread and any task waiting on the same lock. `handle_pair_request` also takes
`trusted` → `last_trusted_mtime` nested (order is consistent with `control.rs:199-216` and `app_state.rs:197-202`, so no
deadlock was found — but it is a nested-lock pattern across `.await`).

**POC (static-only).** Reason: latency/contention property, not a functional failure; no reliable reproduction without
injecting filesystem delays.

**Impact.** Occasional head-of-line blocking of unrelated connections sharing the runtime worker; no correctness bug found.

**Suggested fix.** Move the state-file write to a dedicated writer task (channel of snapshots) or `spawn_blocking`; keep
lock scopes limited to the in-memory mutation; release `pending_pairings` before calling into `RuntimeState`.

**Confidence:** Medium (code-level).

---

### CORE-22 — `hello` / `pair_request` are accepted from already-authenticated sessions

* **Severity:** Info
* **Type:** edge case (unexpected re-entry)
* **Location:** `server/session.rs:275-304` (the `pair_request` and `hello` arms do not check `authenticated_device_id.is_none()`)
* **Flow context:** §a.7

**Description.** Only `ping` and `command` check `authenticated_device_id.is_none()`. An authenticated client that sends
another `hello` runs `handle_hello` again: it re-validates (same cert ⇒ same device only), calls
`set_client_connected` again (updates `connected_at`, may overwrite `device_name` with a new `client_name`),
re-subscribes `event_rx`/`watch_rx`, replaces its audio/clipboard outbound registrations and sends a second `welcome`.
`pair_request` from an authenticated session also runs the pairing handler (registering a pending approval / consuming a
valid token for the same device, which can lock the IP on token mismatch). No privilege escalation was found (the
fingerprint pin still applies), but the re-entry is not intended and can create inconsistent state (e.g. `device_name`
spoof in `mconnect-state.json` by the *same* device is harmless, but a duplicate `welcome`/`pair_response` could confuse
the Android client's state machine).

**POC (static-only).** Reason: code-only gap; a live POC would require a second WebSocket frame after `welcome`, which the
Android client never sends. Not worth a runtime harness for an Info-level item.

**Suggested fix.** `if authenticated_device_id.is_some() { warn!(...); continue; }` for both `hello` and `pair_request`.

**Confidence:** Medium-High (code-level).

---

### CORE-23 — The control socket path is global and is unconditionally unlinked on startup: a second daemon instance silently hijacks the first one's CLI IPC

* **Severity:** Low
* **Type:** bug / edge case (cross-instance state corruption)
* **Location:** `server/mod.rs:174-205` (`let _ = std::fs::remove_file(&sock_path);` then bind; path is
  `$XDG_RUNTIME_DIR/mconnect-control.sock`, independent of `--config`)
* **Flow context:** §a.6

**Description.** `DeckServer::run` unlinks whatever is at `$XDG_RUNTIME_DIR/mconnect-control.sock` and binds a new listener.
Starting a second instance with a different `--config` (alternate port, test config, a stale unit file) therefore removes
the first instance's socket and takes over the CLI endpoint; every subsequent `mconnect` subcommand (`pair`, `devices`,
`screen`, `toggle`, `audio`) drives the second daemon while the user believes they are talking to the main one. The first
daemon's own control channel is unreachable until it restarts (and then it steals the socket back).

**POC (reproduced).** `S/live/poc19/poc19.sh`: instance A (port 18780) then instance B (port 18781) sharing
`XDG_RUNTIME_DIR=rt`:

```
socket after instance A: inode=34467
instance A identity: bc655942-0ec5-4604-9c5b-43a1c07959ef
socket after instance B: inode=34475
control socket now served by friendly_name=instance-B port=18781 (instance A is on port 18780)
```

**Root cause.** Control socket path not namespaced per config/port, plus blind `remove_file`.

**Impact.** Commands hit the wrong daemon (`devices --revoke` revoking in the wrong trust file, `screen start` against a
daemon without the connected phone, pairing against a daemon that advertises a different endpoint). Typical trigger: a
user runs `mconnect --config ~/test/config.toml` while the service is running, or two user services with different
configs/ports.

**Suggested fix.** Derive the socket name from the config dir or port (e.g. `mconnect-control-<port>.sock`), or refuse to
bind when a live socket already answers (`connect()` probe), or use an abstract/flock-protected lock file.

**Confidence:** High (reproduced).

---

*(end of findings — see sections (c) and (d) below)*

---

## (c) Bugs considered and rejected / judged intentional

| Item | Location | Why not a finding |
|---|---|---|
| TLS accepts **any** client certificate (no CA, no validity window, no name check) | `tls.rs:179-251` | Intentional "KDE Connect model": `verify_client_cert` returns an assertion and proof-of-possession is enforced by `verify_tls12/13_signature`; authorization is the constant-time fingerprint pin in `trusted_devices.toml`. A client without a cert is rejected at handshake (tested in `tls::tests::test_mtls_requires_client_cert_and_extracts_fingerprint`). Expiry of a self-signed pinned cert is not a meaningful control. |
| WS frame cap (1.25 MiB default) is much smaller than `clipboard.max_image_size_bytes` (10 MiB) | `session.rs:28-39`, `config.rs:347-349` | Rejected: binary clipboard images are chunked into ≤32 KiB frames (`actions/clipboard_image.rs:14-16`, `MAX_IMAGE_BINARY_FRAME_BYTES`), so the frame limit only has to cover the text clipboard + headroom. Verified by reading the chunk encoder and the receive path (`session.rs:318-337`). |
| `resolve_first_pending_pairing` / `list_pending_pairings` pick a **HashMap-order** entry when `--approve`/`--deny` are called without a request id | `app_state.rs:272-290`, `293-306` | Not reachable in production today: the pairing token is single-use and cleared under the `active_pairing` mutex before any pending registration (`auth.rs:100-114`), so at most one pending pairing can exist at a time. **Caveat:** if CORE-07 is fixed by keeping the token valid across denials, this immediately becomes an "approve the wrong phone" hazard — fix that together with the ordering (use a `VecDeque`/`BTreeMap`). |
| `constant_time_eq` returns early on length mismatch | `pairing.rs:53-64` | Tokens are fixed-length (65 chars, `pairing.rs:240`); no exploitable length oracle. |
| `hello` does not consult `security.require_approval` (only pairing does) | `auth.rs:275-394` | Intentional: approval is the one-time pairing gate; later connections authenticate a pinned certificate. |
| 50 s idle timeout only resets on **inbound** frames, so an authenticated client that only receives events is dropped | `session.rs:210-213` | Android OkHttp sends WS pings every 10 s (`docs/connectivity.md:151`), which reach `ws.next()` and reset the timer; JSON `ping` also handled (`session.rs:258-274`). Doc says 45 s (drift noted in CORE-20). |
| `set_clipboard_snippet` silently drops the value when no client is connected | `runtime_state.rs:367-371` | Intentional privacy measure, pinned by test `runtime_state::tests::test_runtime_state_transitions` (line 595-597). |
| `idle_sleep` reset only inside the `ws.next()` arm; `biased` select could starve later branches | `session.rs:143-146` | No starvation observed: the `ws.next()` branch only completes when a frame arrives; event/audio branches remain polled. Not a bug. |
| `is_trusted_peer_ip` treats link-local `169.254/16` and RFC1918 as trusted | `server/mod.rs:36-47` | Documented intent ("private LAN, link-local, or loopback"); tests pin the expected truth table (`tests.rs:82-103`). |
| UDP discovery binds the same port number as the TCP server | `discovery.rs:246-259` | Different protocol namespace, so coexistence is fine on Linux. If the UDP bind fails (another process on 8765/udp) discovery is disabled with a `WARN` only — noted as a minor observability gap, not a separate finding. |
| `write_state_file_atomic` swallows write errors at `debug!` level | `runtime_state.rs:482-501` | Best-effort hint file; the state is re-written on every change so a transient failure self-heals. The *unrecoverable* case (missing runtime dir with `XDG_RUNTIME_DIR` set to a non-existent path) also makes `mconnect-control.sock` bind fail with a `WARN`; the daemon still runs — low observability, folded into the CORE-08 discussion. |
| `is_ed25519_cert` scans the DER for the Ed25519 OID bytes instead of parsing ASN.1 | `tls.rs:69-72` | Could in theory false-positive if the 5-byte pattern appears in a CN/SAN of an otherwise valid ECDSA cert, causing a needless cert regeneration (phone pin mismatch → re-pair). Extremely unlikely; left as accepted residual risk (unit tests cover the real cases). |
| Ed25519 → ECDSA auto-migration changes the server certificate, breaking the phone's pinned server fingerprint | `tls.rs:95-101` | Intentional migration; the re-pair requirement is inherent. |
| `mconnect pair --qr-file <custom path>` is not removed by `--cancel` / approval (only `$XDG_RUNTIME_DIR/mconnect-qr.png` is) | `main.rs:1174-1179`, `control.rs:176-180` | The PNG holds the pairing payload incl. the token, but the token expires (`expires_at`) and the user chose the path; PNG is 0600. Noted, not filed. |
| `pairing token` / `daemon_id` broadcast over UDP and published in mDNS TXT | `discovery.rs:55-74`, `268-282` | By design (discovery needs the daemon id); the token is *not* in the announce. |
| `device_name` / `device_id` from `pair_request` are unbounded (up to the 64 KiB pre-auth text cap) and get persisted + rendered in notifications | `auth.rs:68-98`, `223-233` | Only reachable with a valid single-use pairing token, so the actor is the pairing operator. Left as a Low note (a controller-character/name-length cap would be nice), not filed. |
| `set_client_disconnected` clears camera/mic/recording only when the **last** client disconnects | `runtime_state.rs:258-274` | Intentional multi-client behaviour, pinned by tests (`runtime_state.rs:571-593`). |
| `screen_share` is not reconciled on client disconnect | `session.rs:64-71` | Deliberate: the scrcpy window should survive a phone reconnect (only `audio_bridge`/`clipboard`/`discord`/`camera`/`notifications`/`wireless_adb` reconcile). |
| `pair_status` omits the token; `devices_list` returns fingerprints | `control.rs:136-158`, `183-190` | Correct: the socket is 0600 same-user, and the token is only returned by `pair_start`. Tests assert no token leakage (`tests.rs:744-745`, `1044-1056`). |
| Discovery TXT `version="1"` vs wire protocol version `2` | `discovery.rs:13`, `protocol.rs:4` | Different version spaces (mDNS TXT format version vs `hello.protocol_version`), documented as `"1"` in `docs/connectivity.md:24`. Not a bug. |
| `handle_pair_request` nests `trusted` → `last_trusted_mtime` locks; `control.rs:199-216` nests the same order; `app_state.rs:186-202` takes them in reverse *sequentially* (not nested) | `auth.rs:230-241`, `control.rs:199-216`, `app_state.rs:158-202` | Checked for ABBA deadlock: `reload_trusted_if_modified` releases `last_trusted_mtime` before taking `trusted`, and retakes `last_trusted_mtime` only after dropping `trusted`. All nested acquisitions use `trusted` → `last_trusted_mtime`. No deadlock path found (lock hygiene noted in CORE-21). |
| `check_auth_allowed` lock held only for a map lookup; `record_auth_failure` slept **after** releasing the lock | `app_state.rs:113-141`, `auth.rs:33-38` | Correct — the sleep in `reject_auth_and_close` happens after `record_auth_failure` returns, so no lock is held across the delay. |
| `--approve` and `--deny` given together | `main.rs:432-474` | `approve` is evaluated first and returns; degenerate CLI usage, no security impact. |
| Watch-channel coalescing drops intermediate values | `channels.rs:24-29`, `78-152` | Explicit design (docstring explains why discrete events stay on the broadcast ring). |

---

## (d) Audit limitations

1. **Scope.** Only the 16 listed files were audited line-by-line. `actions/*` was read only where the core module calls
   into it and the call affects a core-module invariant (`actions/mod.rs` action allowlist, `audio_router.rs` config
   persistence, `obs.rs` URL validation, `clipboard_image.rs` frame constants, `notifications.rs` persistence,
   `audio_bridge.rs` init/reconcile, `metrics.rs` subscriber gating, `discord.rs` runtime-state setters). Their own bugs
   (e.g. the recording→`ensure_audio_devices` unmute mentioned in the brief) are out of scope for this report.
2. **Build flavour.** All live POCs used the debug binary built with `cargo build --offline`
   (`target/debug/mconnect`, 230 MB with debug info). Behaviour is expected to be identical in release except
   `panic = "abort"` (`Cargo.toml:40`), which would make the teardown gaps (CORE-02/CORE-03/CORE-15) worse, never better.
   `cargo test --offline` baseline: **171 passed, 0 failed, 1 ignored** (the ignored test was not inspected).
3. **Isolation.** Every live daemon ran inside `unshare -rn` (user + network namespace with loopback only), with
   `audio_router.enabled=false`, `audio_bridge.enabled=false`, `obs.enabled=false`, `notifications.enabled=false`,
   `clipboard.enabled=false`, and a config dir under the scratchpad. mDNS/UDP broadcasts therefore never left the
   namespace; the real PipeWire/D-Bus/desktop audio state was not driven; no real audio/network state was changed.
4. **Relative runtime dir.** To keep the Unix socket path under `SUN_LEN` the POCs used `XDG_RUNTIME_DIR=rt` (relative)
   with the daemon's cwd set to the POC directory. `dirs::runtime_dir()` ignores relative values and
   `runtime_state::resolve_secure_runtime_dir` falls back to the raw env var, which both daemon and CLI did identically.
   This is a POC convenience and does not change any code path under test except the path itself (a real host always has an
   absolute `XDG_RUNTIME_DIR`). Consequence: the control-socket path length limit was *observed* in the harness log
   (`path must be shorter than SUN_LEN`) but not filed as a finding — a real systemd user has a short `/run/user/<uid>`.
5. **User-namespace uid.** Inside `unshare -rn`, `getuid()` reports 0, so the CORE-08 POC's fallback directory was
   `$TMPDIR/mconnect-user-0`. The directory was owned by the same user, so the daemon's `set_permissions(0700)` succeeded;
   in the real cross-user attack the directory belongs to the attacker, the chmod fails silently (`let _`), and the
   symlink write is identical (the symlink is planted before the daemon runs). The symlink overwrite itself was reproduced.
6. **CORE-01 scale.** `EMFILE` was forced at `ulimit -n 48` (18 fds used at idle) rather than the systemd default
   (typically 1024). The relation is linear and the failure mode is binary; it was not re-run at 1024.
7. **CORE-14 wall clock.** Reproducing the re-arm needed ~90 s (20 s of backoff sleeps + 61 s lockout). Run once fully.
8. **Static-only findings** (CORE-17, CORE-19, CORE-20, CORE-21, CORE-22) have inline reasons; they are all small,
   self-contained code-reading results with file:line evidence. CORE-18 is a Python simulation of the two write
   algorithms, not a forced live interleaving.
9. **CORE-02 timing.** The phantom-client leak was reproduced by resetting the connection right after `hello` (first
   attempt succeeded). Whether a real Android Wi-Fi drop lands inside the same window depends on timing, but once the
   `welcome` send fails the code path is deterministic.
10. **Not audited / not verified:** `HANDOFF.md` (224 KB) was only grepped for headings, so pre-existing known issues were
    not cross-checked against this list; `protocol/v1.md` was not compared message-by-message with `protocol.rs`; the
    DMS QML plugin and `packaging/` were read only to confirm which CLI/IPC paths are actually exercised.
11. **Repository state side effects:** `git status --porcelain` was empty before and after the audit. Build artifacts went
    into the gitignored `linux/mconnect/target/`; a scratch copy of the crate exists at `$S/poc-crate` (copied for a
    unit-test POC that turned out to be unnecessary; never built) and all POC scripts/outputs are under
    `$S/live/poc*/` and `$S/live/ws.py`.
12. **Snapshot.** Findings are against `ed7c373` with a clean working tree (no uncommitted changes at audit time).

---

### Appendix — POC index (all under `$S/live/`)

| POC | Finding | Command |
|---|---|---|
| `poc1/poc1.sh` + `poc1_client.py` (+ `client.pem/key.pem`) | CORE-02 | `cd $S/live && unshare -rn sh poc1/poc1.sh` |
| `poc2/poc2.sh` | CORE-03 | `cd $S/live && unshare -rn sh poc2/poc2.sh` |
| `poc3/poc3.sh` + `poc3_client.py` | CORE-06 | `cd $S/live && unshare -rn sh poc3/poc3.sh` |
| `poc4/poc4.sh` + `poc4_client.py` | CORE-05 | `cd $S/live && unshare -rn sh poc4/poc4.sh` |
| `poc5/poc5.sh` + `poc5_client.py` | CORE-07 (+ pairing happy-path baseline) | `cd $S/live && unshare -rn sh poc5/poc5.sh` |
| `poc6/poc6.sh` | CORE-08 | `cd $S/live && unshare -rn sh poc6/poc6.sh` |
| `poc7/poc7.sh` | CORE-11 | `cd $S/live && timeout 60 unshare -rn sh poc7/poc7.sh` |
| `poc8/poc8.sh` | CORE-09 | `cd $S/live && timeout 60 unshare -rn sh poc8/poc8.sh` |
| `poc10/poc10.sh` + `poc10_client.py` | CORE-01 | `cd $S/live && unshare -rn sh poc10/poc10.sh` |
| `poc12/poc12.sh` + `poc12_client.py` | CORE-04 | `cd $S/live && unshare -rn sh poc12/poc12.sh` |
| `poc13/poc13.sh` | CORE-12 | `cd $S/live && unshare -rn sh poc13/poc13.sh` |
| `poc14/poc14.sh` | CORE-13 | `cd $S/live && unshare -rn sh poc14/poc14.sh` |
| `poc15/poc15.sh` + `poc15_client.py` | CORE-14 | `cd $S/live && unshare -rn sh poc15/poc15.sh` (≈90 s) |
| `poc16/poc16.sh` + `poc16_client.py` | CORE-15 (A), CORE-16 (B) | `cd $S/live && unshare -rn sh poc16/poc16.sh` |
| `poc18_sim.py` | CORE-18 | `python3 $S/live/poc18_sim.py` |
| `poc19/poc19.sh` | CORE-23 | `cd $S/live && unshare -rn sh poc19/poc19.sh` |
| `$S/live/cli` shell run | CORE-09 (typos), CORE-15 (identity) | inline commands in the finding text |
| `$S/live/poc7` (CLI part) | CORE-10 | inline commands in the finding text |

POC configs are throw-away: each POC re-creates its own `rt/`, `identity.json`, `trusted_devices.toml`, `cert.pem`,
`key.pem` in its own directory under `$S/live/`; nothing outside the scratchpad and the gitignored `target/` was written.



---

# Part 2 — Linux audio pipeline (full module report)

# MConnect — Linux Audio Pipeline Audit

**Repository:** `/home/afnan/Projects/MConnect` (branch `main`, HEAD `ed7c373`, working tree clean)
**Audited scope:**

| File | Lines |
|---|---|
| `linux/mconnect/src/actions/discord.rs` | 2127 |
| `linux/mconnect/src/actions/audio.rs` | 68 |
| `linux/mconnect/src/actions/audio_bridge.rs` | 1065 |
| `linux/mconnect/src/actions/audio_router.rs` | 1087 |
| `linux/mconnect/src/actions/pipewire_monitor.rs` | 747 |
| `linux/mconnect/src/actions/jitter_buffer.rs` | 237 |
| `linux/mconnect/src/actions/metrics.rs` | 98 |
| `packaging/50-mconnect-mic.conf` | 27 |

**Method:** full read of the module, call-site tracing into `actions/mod.rs`, `server/session.rs`, `server/control.rs`, `main.rs`, `config.rs`, `runtime_state.rs`, `channels.rs`. Every finding was exercised either against the **real module code** (a byte-identical copy of the crate built in the scratchpad, driven with hermetic `pactl`/`pacat`/`ffmpeg`/`parec` shims injected through a PATH that contains only the shim directory) or by deterministic static/fixture analysis. Nothing in the repository was modified; no real audio state was changed.

**POC artifacts (all outside the repo):**

```
/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/linux-audio/
├── fakes/pactl              # stateful fake pactl (records every invocation to $FAKE_DIR/log)
├── fakes/pacat_dump.py      # fake pacat: dumps stdin -> pacat_dump.bin
├── fakes/pacat_deaf.py      # fake pacat: refuses to read stdin for 2 s
├── fakes/ffmpeg_quick.py    # fake ffmpeg: exits on 'q'
├── fakes/ffmpeg_hang.py     # fake ffmpeg: ignores 'q' (forces the 5 s timeout path)
├── fakes/parec.py           # fake parec: streams 20 ms stereo silence
├── poc-crate/               # copy of linux/mconnect (+ src/lib.rs) — unmodified module code
│   └── tests/poc.rs         # 12 POCs, all passing
├── poc-final.log            # 12 passed; 0 failed
└── unit-tests.log           # module's own tests: 120 passed; 0 failed; 1 ignored
```

Reproduce:

```bash
cd /tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/linux-audio/poc-crate
cargo test --offline --test poc -- --test-threads=1 --nocapture   # 12 POCs
cargo test --offline --lib actions:: -- --test-threads=1          # upstream module tests
```

---

# (a) Module Overview & Full Flow

## A.1 Process / task topology

```
main() ──┬─ PipeWireMonitor::start()            dedicated OS thread "mconnect-pw" (pipewire-rs MainLoopRc)
         ├─ run_metrics_broadcaster()           3 s tokio task (metrics.rs:67)
         ├─ AudioRouterService::run_worker()    tokio task, driven by watch::Receiver<AudioGraphSnapshot>
         ├─ AudioBridgeService::run_worker()    tokio task, same watch channel
         ├─ DeckServer::run()                   WS sessions; one tokio task per client
         └─ control socket                       desktop CLI/UI commands
```

`DiscordService`, `AudioRouterService` and `AudioBridgeService` are owned by `AppState`; there are no process-wide mutable statics.

## A.2 Discord VC detection (`discord.rs:874 detect_discord_state`)

1. **Primary path (no subprocess):** `PipeWireMonitor::discord_in_vc()` (`pipewire_monitor.rs:172`). The monitor thread binds a `Node` proxy for every global with `media.class == "Stream/Input/Audio" && application.process.binary == "Discord" && media.name == "recStream"` (`:535-558`) and records `NodeState::Running` in `GraphBuilder::discord_streams`. `discord_in_vc = any(running)`.
2. **Fallback path:** only when the monitor is absent/`!connected` → `pactl list source-outputs`, looking for `application.process.binary = "Discord"` + `media.name = "recStream"` + `Corked: no` (`:885-896`).
3. **Channel title:** only when `in_vc` → spawns `niri msg windows` and scrapes `Title: "<title> - Discord"` (`:122-135`).
4. Returns `DiscordState { in_vc, channel_title, is_recording, is_mic_active }`, published on the `discord` watch channel by the metrics loop.

**VC-leave reconciliation:** `reconcile_state(in_vc, runtime)` (`:1230`). `note_vc_seen()` is called on every poll that sees a VC (`last_vc_seen_at = now`, in-memory only). When `in_vc == false` for ≥ `VC_LEAVE_GRACE` (10 s, `:101`) **and** `last_vc_seen_at` is set, it stops the recording (syncing to phone) and then the phone mic. `reconcile_client_disconnect()` (`:1271`) tears both down immediately with `sync_to_phone = false` when the last client leaves.

## A.3 VC recording flow

```
discord_record_start / discord_record_toggle   (actions/mod.rs:79-81)
  └─ start_vc_record()                          discord.rs:1030
       ├─ record_child.lock()  (held for the whole function)
       ├─ note_activity_started()  → pactl + niri subprocesses
       ├─ session_id = "vc_<epoch>_<uuid32>"      (:260)
       ├─ dir = $XDG_STATE_HOME/mconnect/recordings/<session>   0700, symlink-refusing (:180-235)
       ├─ registers the session in `recording_sessions` (in-memory ownership map)
       ├─ ensure_audio_devices()                  (:485)  ← may set-card-profile + set-default-source
       ├─ spawn_vc_ffmpeg()                       (:532)
       │     dual (phone mic active):  ffmpeg -f pulse -i @DEFAULT_SINK@.monitor
       │                                    -f pulse -i desx_mic
       │                                    -filter_complex amix=…:normalize=0
       │     single:                   ffmpeg -f pulse -i @DEFAULT_SINK@.monitor
       │     -c:a libopus -b:a 64k -f segment -segment_time 10
       │     -segment_start_number N -reset_timestamps 1 chunk_%04d.opus   (-y)
       ├─ is_recording = true; runtime.set_recording_active(true)
       ├─ notify-send notification
       └─ spawn dispatcher task: every 1 s, when chunk_{N+1} exists → broadcast chunk_N
```

**Chunk dispatch / ack:**
`broadcast_chunk_if_unsent()` (`:950`) reads the file, computes SHA-256, atomically claims it via `record_sent_chunk_if_unsent()` (inserts into `sent_chunks`), base64-encodes, and `emit_recording_chunk_event()` (`:918`) sends a `WireMessage{msg_type:"event", payload:{event_type:"discord_recording_chunk", data:{session_id, chunk_index, is_last, data_b64, sha256}}}` into the `tokio::sync::broadcast` channel.
The phone answers `discord_chunk_ack{session_id, chunk_index, sha256}` → `handle_chunk_ack()` (`:1285`): validates the session-id allowlist, requires the exact SHA-256 recorded for that chunk, verifies non-symlink containment, deletes `chunk_NNNN.opus`, moves the chunk from `sent_chunks` to `acked_chunks`, and removes an empty session dir when the session is no longer active.

**Stop:** `stop_vc_record_internal(sync_to_phone)` (`:1130`) takes the child, clears flags, `stop_ffmpeg_child()` (writes `q`, waits 5 s, else SIGKILL), waits ≤2 s for the dispatcher (then aborts it), takes `active_session_id`, flushes unsent chunks numerically with `is_last` on the last one (or a zero-payload finalization marker if everything was already sent), notifies, returns.

## A.4 Phone microphone flow (`discord_mic_start/stop/toggle`)

```
start_phone_mic()                            discord.rs:1405
  ├─ mic_stdin.lock()  (held ~for the whole function)
  ├─ cleanup_stale_owned_pacat()             (:633)  read $XDG_RUNTIME_DIR/mconnect-pacat.pid,
  │                                                    verify /proc/<pid>/cmdline, kill -9, rm pid
  ├─ ensure_virtual_mic()                    (:751)
  │     if `desx_mic` (source) and `desx_mic_sink` (sink) already exist → no-op  (static conf)
  │     else pactl load-module module-null-sink sink_name=desx_mic_sink
  │        + pactl load-module module-remap-source master=desx_mic_sink.monitor source_name=desx_mic
  │        (module ids remembered in `mic_module_ids`, unloaded again on stop)
  ├─ save the current default source into `previous_default_source` (memory only)
  ├─ pactl set-default-source desx_mic
  ├─ pactl set-{sink,source}-{volume 100%,mute 0} on desx_mic_sink / desx_mic
  ├─ redirect_discord_capture("desx_mic")    (:693)  pactl list source-outputs → move-source-output
  ├─ spawn pacat --playback --device=desx_mic_sink --format=s16le --rate=48000 --channels=1
  │             --latency-msec=100 --process-time-msec=40     (stdin piped, no kill_on_drop)
  ├─ write_owned_pacat_pid(pid)
  ├─ is_mic_active = true, runtime.set_mic_active(true)
  ├─ jitter_buffer.reset(); opus_decoder = new(48k, mono)
  ├─ spawn feeder task: every 20 ms → jitter_buffer.pop_frame() → write to pacat stdin
  │                     (50 ms timeout per write; see AUDIO-03)
  ├─ notify-send
  └─ switch_recording_stream(true)           (:975)  restart ffmpeg as dual-stream if recording
```

**Inbound audio path** (`server/session.rs:338-346`): binary WS frames ≤ 4096 B whose first byte is not `0x02`/`0x03` → `write_phone_mic_chunk()` (`:1584`) → `is_mic_active` gate → `classify_frame()` (`:814`):
`0x01` → Opus payload → `decode_opus_frame()` (`:1539`, 960-sample mono decode; on error pushes a 20 ms silence frame) → PCM bytes;
`0x00` → prefixed PCM (prefix stripped); anything else → legacy un-prefixed PCM → `push_pcm_frame()`.
Both paths push into `JitterBuffer` (1920 B frames, prebuffer 3, max 8; `jitter_buffer.rs`).

**stop_phone_mic()** (`:1597`): `switch_recording_stream(false)` → flags false → abort feeder → drop decoder → reset jitter buffer → `mic_stdin = None` → kill+wait pacat → remove pid file → unload dynamic modules → restore `previous_default_source`, else fall back to `get_physical_microphone()` → `redirect_discord_capture(restored)` → notify.
**No guard**: it does none of this conditionally on `is_mic_active` (see AUDIO-01).

## A.5 Auto audio routing (`audio_router.rs`)

`run_worker()` (`:355`) sets `check_interval_secs = 0` (the once-documented 5 s poll is gone — it is now event-driven on the PipeWire snapshot), then for every changed snapshot where `connected`:
`evaluate_snapshot(snap.target_devices(), snap.default_sink, force=false, allow_auto_route=true, runtime)`.
- Target list = Bluetooth sinks > USB sinks > ALSA sinks with an available `*headphone*` route/port (`pipewire_monitor.rs:64`; pactl fallback `audio_router.rs:461`).
- `should_auto_route_target(enabled, force, target_key, last_seen)` (`:641`): auto-switches **only when the target key is new**; a manual override in pavucontrol/DMS is therefore preserved while the same device stays connected.
- The switch is `PipeWireMonitor::set_default_sink()` (metadata write) with a `pactl set-default-sink` fallback; wired targets additionally get `pactl set-sink-port`.
- `AudioRouterState` holds `enabled`, `stored_sink/device/device_type`, `last_status`; `runtime.set_headphone_active()` + `publish_audio_routing()` are called from `evaluate_snapshot` even for read-only queries.
- Manual override: `toggle_auto_route({"enabled":bool})`; turning it ON force-routes, turning it OFF never switches.

## A.6 Bidirectional bridge (`audio_bridge.rs`)

Direction policy (`decide_auto_direction`, `:104`):
`(pc_headset, phone_headset)` coming from the PipeWire snapshot (`SinkEntry`/routes) and the phone's `phone_audio_device_state` report.
`(false,true) → PcToPhone`; `(true,false) → PhoneToPc` (or `AwaitingProjection` until the phone reports `projection_ready`); both/neither → `Off`. `manual_override` (set by `audio_bridge_start`, cleared when the headset topology changes or on disconnect) wins over auto, and `!has_clients → Off`.

- **PC→Phone** (`start_pc_to_phone`, `:588`): with `mute_pc_speakers=true` it loads `module-null-sink sink_name=mconnect_phone_speaker`, makes it the **default sink** (so local audio is silenced), and taps `mconnect_phone_speaker.monitor`; otherwise it taps `<default_sink>.monitor`. `parec --rate=48000 --channels=2 --format=s16le --latency-msec=20` → 20 ms stereo frames → libopus 96 kbps (`Application::Audio`) → `[0x02, seq, opus…]` fanned out to every registered client's bounded `mpsc(8)` with `try_send` (drop on backpressure).
- **Phone→PC** (`start_phone_to_pc`, `:734`): `pacat --playback --rate 48000 --channels 2 …` fed at 20 ms from a `JitterBuffer`; inbound `[0x03, seq, opus…]` frames are opus-decoded and pushed (corrupt frames → `SILENCE_STEREO_FRAME`).
- Stop (`:877`) restores the saved default sink (metadata or pactl) and unloads the null sink.

## A.7 Metrics (`metrics.rs`)

`run_metrics_broadcaster` (`:62`) wires the event broadcaster into `DiscordService`, waits on a **3 s** interval, and only when a client is subscribed (`state_watch.has_subscribers() || event_tx.receiver_count() > 0`) reads `/proc/meminfo` + top-RAM processes (`read_ram_metrics`, blocking), publishes metrics, then runs `detect_discord_state()` → `reconcile_state()` → (re-detect if something was torn down) → `publish_discord()`.

## A.8 Explicit side-effect inventory

**PipeWire / WirePlumber / PulseAudio state changed**
| Action | Where |
|---|---|
| default **source** → `desx_mic` (and restore) | `discord.rs:1428`, `:1652-1666` |
| default **source** → detected `alsa_input*` on *every* stop, even when inactive | `discord.rs:1663-1668` |
| default **sink** → `mconnect_phone_speaker` while bridging, then restore | `audio_bridge.rs:608` / `:976` |
| default **sink** → BT/USB/wired target on auto-route | `audio_router.rs:249-259` → `pipewire_monitor.rs:380-386` |
| WirePlumber **persistent** `default.configured.audio.sink` written for all of the above | `pipewire_monitor.rs:380-386` |
| ALSA **card profile** switched (never restored) | `discord.rs:498-501` |
| sink **port** switched (`set-sink-port`) | `audio_router.rs:806` |
| volume/mute of `desx_mic` / `desx_mic_sink` forced to 100 % / unmuted | `discord.rs:1435-1438` |
| default-sink mute/volume toggled from the phone | `audio.rs:6-68` |
| `module-null-sink` / `module-remap-source` loaded and unloaded | `discord.rs:758-793`, `audio_bridge.rs:929` |
| existing source-outputs moved between sources (`move-source-output`) | `discord.rs:693-727` |

**Processes:** `pactl` (≈8 spawns per phone-mic start, 3-4 per stop, 2-4 per recording start, one per 3 s metrics tick for `niri`, `niri msg windows`), `pacat` (phone mic feeder + bridge playback), `ffmpeg` (recording), `parec` (bridge capture), `notify-send`, `kill -9`, `wpctl`/`amixer`.

**Files:** `$XDG_STATE_HOME/mconnect/recordings/<session>/chunk_NNNN.opus` (0700 dirs), `$XDG_RUNTIME_DIR/mconnect-pacat.pid` (0600 on create), `~/.config/mconnect/config.toml` rewritten wholesale by `audio_router` and `audio_bridge` persistence.

**Tasks/sockets:** dispatcher task, feeder task (×2), `watch`/`broadcast` fan-out, one `mpsc(8)` per WS client.

---

# (b) Findings

Severity key: **Critical** = data loss/security with no user action; **High** = silent loss of core function or persistent system-state corruption; **Medium** = wrong behaviour with a plausible trigger; **Low** = correctness/robustness under narrower conditions; **Info** = code smell / hardening.

Summary table:

| ID | Sev | Title |
|---|---|---|
| AUDIO-01 | High | `stop_phone_mic()` is not gated on `is_mic_active` → stray `discord_mic_stop` rewrites the default source |
| AUDIO-02 | High | Daemon exit stops the bridge but never Discord capture → default source left on `desx_mic`, orphaned ffmpeg keeps recording |
| AUDIO-03 | High | One 50 ms stdin write timeout kills the phone-mic feeder forever while `is_mic_active` stays `true` |
| AUDIO-04 | High | Recording chunks are marked "sent" before delivery; never delivered → never retried, never acked, file leaks |
| AUDIO-05 | High | `stop_vc_record()` racing a new `start_vc_record()` steals and finalizes the *new* session |
| AUDIO-06 | Medium | `switch_recording_stream()` failure / interleaving sticks `is_recording = true` with no ffmpeg |
| AUDIO-07 | Medium | Failed `start_phone_mic()` leaves the default source and Discord capture hijacked (no rollback) |
| AUDIO-08 | Medium | Legacy un-prefixed PCM with leading `0x00` loses a byte → permanent 16-bit misalignment (full-scale noise) |
| AUDIO-09 | Medium | `ensure_audio_devices()` switches the ALSA card to an input-only profile, permanently removing the speakers |
| AUDIO-10 | Medium | Audio bridge leaves the default sink on a deleted null-sink when the saved sink was unknown |
| AUDIO-11 | Medium | `set_default_sink()` writes WirePlumber's **persistent** default, so temporary sinks become permanent fallbacks |
| AUDIO-12 | Medium | `redirect_discord_capture()` also hijacks non-Discord WebRTC/Electron microphone captures |
| AUDIO-13 | Low | `audio_router` config persistence rewrites the whole config (comments/keys lost), unserialised, silently fails |
| AUDIO-14 | Low | Opus frames longer than 20 ms are silently dropped and replaced by silence |
| AUDIO-15 | Low | `next_chunk` is computed before the old ffmpeg is stopped and `-y` is passed → a segment can be overwritten |
| AUDIO-16 | Low | PipeWire VC detection latches `Some(false)`, disabling VC-leave reconciliation entirely |
| AUDIO-17 | Low | PID-file cleanup has a `/proc` TOCTOU and kills any `pacat --device=desx_mic_sink` |
| AUDIO-18 | Low | `start_vc_record()` holds `record_child` across several subprocess round trips |
| AUDIO-19 | Low | `handle_chunk_ack` is not idempotent — a retried ack returns an error |
| AUDIO-20 | Low | Metrics tick: default Burst behaviour + blocking `/proc` scan + subprocess per tick |
| AUDIO-21 | Info | `audio.rs`: exit-status-only checks, mixed wpctl/amixer backends, `5%+` semantics |
| AUDIO-22 | Info | `get_auto_route_state()` (a query) mutates shared routing state |
| AUDIO-23 | Info | Bridge sets `manual_override` before starting; a failed start re-arms itself forever |

---

## AUDIO-01 — `stop_phone_mic()` is not gated on `is_mic_active`; a stray `discord_mic_stop` rewrites the system default source

- **Severity:** High
- **Type:** bug (unwanted system-state mutation)
- **Location:** `linux/mconnect/src/actions/discord.rs:1597-1681` (restore block `:1645-1671`), `:1663-1668`; reachable from `actions/mod.rs:84` (`"discord_mic_stop"`)
- **Flow context:** Phone microphone stop path (`discord_mic_stop`). `docs/audio.md` explicitly documents that the client *"always sends `discord_mic_stop`, even if local capture is already stopped, so a desynced daemon is corrected"*, and the start-failure sequence diagram also sends a best-effort `discord_mic_stop`. So this is reached in normal operation, not just by a bad client.
- **Description:** `stop_phone_mic()` performs the full teardown unconditionally — it never checks `is_mic_active` nor whether `previous_default_source` was ever captured. With nothing active, `saved_source` is `None`, so the code falls through to
  ```rust
  if restored_source.is_none() {
      if let Some(phys_mic) = get_physical_microphone().await {
          let _ = Command::new("pactl").args(["set-default-source", &phys_mic]).status().await;
          restored_source = Some(phys_mic);
      }
  }
  ```
  `get_physical_microphone()` returns the **first** `alsa_input*` source, ignoring the user's actual choice (a Bluetooth headset mic `bluez_input.*`, a USB mic, etc. — Bluetooth is explicitly filtered out at `:678`). It then calls `redirect_discord_capture(&source)`, so Discord's live capture is moved as well.
  Additionally, when the phone mic *was* active and the user changed the default source in the meantime, this stop restores the *stale* saved value, clobbering the user's newer choice (no re-read/compare before writing).
- **POC (reproduced, real module code):** `poc-crate/tests/poc.rs::s1_stop_when_inactive_clobbers_default_source` — fake `pactl` state: default source `bluez_input.3C:B2:62:B8:80:79`, sources include `alsa_input.pci-0000_00_1f.3.analog-stereo`, a Discord source-output exists. `stop_phone_mic()` is called without any prior `start_phone_mic()`.

  ```
  $ cargo test --offline --test poc s1 -- --test-threads=1 --nocapture
  S1 stop_phone_mic() result: Ok("Phone microphone stopped")
  S1 default_source before: bluez_input.3C:B2:62:B8:80:79
  S1 default_source after : alsa_input.pci-0000_00_1f.3.analog-stereo
  S1 pactl log:
  pactl list source-outputs
  pactl list short sources
  pactl set-default-source alsa_input.pci-0000_00_1f.3.analog-stereo
  pactl list source-outputs
  pactl move-source-output 42 alsa_input.pci-0000_00_1f.3.analog-stereo
  test s1_stop_when_inactive_clobbers_default_source ... ok
  ```
- **Root cause:** the restore branch is written as "if we have no saved source, use the physical mic" instead of "if this session actually saved a source, restore it"; and the entry point has no idempotency guard.
- **Impact:** a `discord_mic_stop` (double tap, UI retry, start-failure cleanup, reconnect race) silently changes the user's microphone to the laptop's internal mic — including for apps that are not Discord — and re-points Discord's stream. On machines with only Bluetooth/USB mics, the default source stays `desx_mic` (silence) instead.
- **Suggested fix:** return early when `!is_mic_active && previous_default_source.is_none()`; restore only a value that was actually captured; if the restore target is missing, leave the default alone (or use `pactl set-default-source @DEFAULT_SOURCE@` semantics) instead of guessing `alsa_input*`. Log which device was restored and why.
- **Confidence:** High (reproduced end-to-end).

---

## AUDIO-02 — Daemon exit stops the bridge but never Discord capture: default source stays on `desx_mic`, orphaned ffmpeg keeps recording

- **Severity:** High
- **Type:** bug (restore-on-exit gap, orphan process, resource leak)
- **Location:** `linux/mconnect/src/main.rs:1074-1133` (shutdown path, no `discord.*` call), `discord.rs:532-588` (`ffmpeg` spawned **without** `kill_on_drop`), `discord.rs:1444-1456` (`pacat` without `kill_on_drop`), `pipewire_monitor.rs:212` / `audio_bridge.rs:660,753` (contrast: those use `kill_on_drop`)
- **Flow context:** `SIGINT`/`SIGTERM` graceful shutdown.
- **Description:** `main()` carefully tears down the audio bridge (`ab.shutdown().await`, restoring the default sink and unloading the null sink) and screen-share, but there is **no** `discord.stop_phone_mic()` / `discord.stop_vc_record()` and **no** `impl Drop` for `DiscordService`. Consequently, on a clean `Ctrl-C`/`systemctl --user stop mconnect` while the phone mic is active:
  1. `previous_default_source` (in memory only, `discord.rs:62`) is lost and never restored → the system keeps `desx_mic` as the default **source** forever. Because `packaging/50-mconnect-mic.conf` installs `desx_mic` as a **permanent** loopback source, the silent virtual mic is always selectable and WirePlumber will keep it in its persisted fallback list (see AUDIO-11 evidence), so apps capture silence until the user intervenes manually.
  2. `pacat` is killed only implicitly (its stdin pipe closes) — `$XDG_RUNTIME_DIR/mconnect-pacat.pid` is left behind (cleaned up only on the next `start_phone_mic`).
  3. An active **recording** leaves `ffmpeg` orphaned with no parent and no `kill_on_drop`. ffmpeg does **not** terminate when its stdin hits EOF.
  4. The recording session directory is never finalized/synced, and the in-memory `recording_sessions` registry is lost, so later `discord_chunk_ack` calls for those chunks are rejected ("Unknown session") and the files can never be removed through the protocol.
- **POC (simulated + live state evidence):**
  - *ffmpeg orphan* — same flags as `spawn_vc_ffmpeg` but a hermetic `lavfi` input and the parent's stdin pipe closed after 3 s (`(sleep 3) | ffmpeg -y -f lavfi -i anullsrc=r=48000:cl=mono -c:a libopus -b:a 64k -f segment -segment_time 1 -segment_start_number 0 -reset_timestamps 1 chunk_%04d.opus &`). Observed:
    ```
    4 s after stdin EOF: ffmpeg still alive
    9 s after stdin EOF: ffmpeg still alive
    after cleanup: 2483 chunk_*.opus files written (9.7 MB), process never exited on its own
    ```
    (the real recording uses `-i @DEFAULT_SINK@.monitor`, i.e. an orphan keeps recording the desktop's audio and fills the state dir with 10 s segments; nothing in the code ever reaps it — `docs/audio.md` even documents `pgrep -af 'pacat|ffmpeg.*mconnect/recordings'` as an operational workaround).
  - *persistent default-source evidence* — reading the audited machine's WirePlumber state file (read-only):
    ```
    $ grep -n "mconnect\|desx" ~/.local/state/wireplumber/default-nodes
    3:default.configured.audio.sink.0=mconnect_phone_speaker
    17:default.configured.audio.source.0=desx_mic
    ```
    i.e. `desx_mic` really did become WirePlumber's persisted fallback default source on this machine.
  - Command sequence verified statically: `main.rs:1075-1129` contains `ab.shutdown()`, `ss.shutdown()`, task aborts, `pw.shutdown()`, `runtime.cleanup()` — and no call into `actions::discord`.
- **Root cause:** teardown responsibility was implemented for the bridge/screen-share but omitted for `DiscordService`, whose saved state lives only in memory; the recording children have no `kill_on_drop` and no PID file.
- **Impact:** silent microphone after every daemon restart/stop (a "no one can hear me" bug that survives reboot until the user opens pavucontrol); an orphan ffmpeg that keeps capturing desktop audio and writing chunks without bound; unsyncable recordings that the phone can never acknowledge.
- **Suggested fix:** add `app.discord.reconcile_client_disconnect(&app.runtime).await` (or an explicit `shutdown()`) to the shutdown path *before* aborting tasks; persist `previous_default_source` next to the pacat pid file (with an ownership check) so a crash can be recovered on next start; write an ffmpeg pid file and/or set `.kill_on_drop(true)`; and on startup, restore the default source / reap the pid files if found.
- **Confidence:** High (mechanism reproduced, state evidence live).

---

## AUDIO-03 — One 50 ms stdin write timeout kills the phone-mic feeder forever while `is_mic_active` stays `true`

- **Severity:** High
- **Type:** bug (silent failure, zombie child, no recovery)
- **Location:** `linux/mconnect/src/actions/discord.rs:1483-1515` (feeder task; the fatal exit is `:1502-1504`)
- **Flow context:** Phone mic playback cadence, the task that converts jitter-buffer frames into `pacat` stdin writes every 20 ms.
- **Description:**
  ```rust
  let mut stdin = { let mut lock = svc.mic_stdin.lock().await; match lock.take() { Some(s) => s, None => break } };
  let write_res = tokio::time::timeout(Duration::from_millis(50), async {
      stdin.write_all(&frame).await?; stdin.flush().await }).await;
  let Ok(Ok(())) = write_res else { break; };
  ```
  Any single write that takes > 50 ms (pipe full because `pacat`/PipeWire stalled, a CPU hiccup, a stop-the-world GC-like pause in a debug build, a suspended laptop) breaks the loop and **drops the taken `ChildStdin`**, closing the pipe. `pacat` then sees EOF and exits, but:
  * `is_mic_active` stays `true` and `runtime.mic_active` stays `true` (so the UI, `DiscordState`, and `stop_phone_mic`'s preconditions all believe the mic is live);
  * `mic_stdin` is now `None`, so nothing can ever re-arm the feeder — the only way back is a full stop/start;
  * no warning/notification is emitted at all (`break` is silent);
  * the `pacat` child in `pacat_child` is never reaped until `stop_phone_mic` (zombie).
- **POC (reproduced, real module code):** `tests/poc.rs::s4_feeder_dies_on_write_timeout_but_state_says_active` — fake `pacat` that refuses to read for 2 s (a 64 KiB pipe fills in ~0.7 s at 96 kB/s).
  ```
  S4 is_mic_active after stalled write: true
  S4 pacat_eof.log: "EOF after 61440 bytes\n"
  S4 pacat_args.log: "…/bin/pacat --playback --device=desx_mic_sink --format=s16le --rate=48000 --channels=1 --latency-msec=100 --process-time-msec=40"
  test s4_feeder_dies_on_write_timeout_but_state_says_active ... ok
  ```
  `EOF after 61440 bytes` proves the pipe was closed from the writer side (feeder exited) while `is_mic_active` is still `true`.
- **Root cause:** a transient backpressure event is treated as a fatal condition; the state bit is never cleared and no error is propagated.
- **Impact:** "phone mic is on but nobody hears me" with a green UI indicator until the user toggles twice. Under CPU pressure (e.g. while ffmpeg is encoding) this can happen in normal use.
- **Suggested fix:** distinguish *timeout* from *EPIPE*: on timeout, drop the frame (or skip to the next tick) and keep the `ChildStdin`; only break on a hard I/O error, and in that case clear `is_mic_active`, reap the child, emit a notification/log, and set `status = "error"`.
- **Confidence:** High (reproduced).

---

## AUDIO-04 — Recording chunks are marked "sent" before delivery; undelivered chunks are never retried and never cleaned up

- **Severity:** High
- **Type:** bug (silent data loss + leaked files)
- **Location:** `linux/mconnect/src/actions/discord.rs:918-973` (`emit_recording_chunk_event` `:944 let _ = tx.send(msg);`, `broadcast_chunk_if_unsent` `:960`), dispatcher `:1086-1111
- **Flow context:** Recording chunk dispatch (`broadcast_chunk_if_unsent`), used by both the 1 s dispatcher and the stop-time flush.
- **Description:** `broadcast_chunk_if_unsent()` calls `record_sent_chunk_if_unsent()` (inserting the chunk into `sent_chunks`) **before** emitting the event, and `emit_recording_chunk_event()` treats `broadcast::Sender::send` failure as irrelevant:
  ```rust
  let _ = tx.send(msg);
  ```
  `broadcast::Sender::send` returns `Err` when there are no receivers, and for an existing but slow receiver the message is only queued into a **64-slot** ring (`channels.rs:343`); on overflow the WS task gets `RecvError::Lagged` and only re-syncs the `watch` snapshots (`server/session.rs:199-204`) — the skipped `discord_recording_chunk` events are gone and nothing re-requests them. Both cases leave the chunk permanently marked as sent:
  * it is excluded from `collect_unsent_chunks()` (which filters on `sent_chunks`), so the stop-time flush and any reconnect will never re-send it;
  * it can never be acked, so `handle_chunk_ack` never deletes `chunk_NNNN.opus` — the file stays in `~/.local/state/mconnect/recordings/<session>/` forever;
  * the phone stitches a recording with a 10 s hole; per `docs/audio.md` the client stitcher simply concatenates the chunks it received and there is no gap-detection/`re-request` message in the described protocol, while the `is_last` marker still arrives and makes the file look complete.
  The same hazard exists when the broadcast ring is smaller than the number of in-flight chunks: each event carries ~80 kB of Opus as ~107 kB of base64 JSON.
- **POC (reproduced, real module code):** `tests/poc.rs::s6_chunk_marked_sent_without_any_receiver` — start a recording, write `chunk_0000.opus`+`chunk_0001.opus` while no broadcaster is registered (phone not connected), wait for the 1 s dispatcher, *then* register a broadcaster, add `chunk_0002.opus`, and drain the receiver:
  ```
  S6 delivered chunk_index=1
  S6 delivered chunks after connect: [1]
  S6 chunk_0000.opus still on desktop: true
  test s6_chunk_marked_sent_without_any_receiver ... ok
  ```
  Chunk 0 was consumed and marked sent while nobody was listening; it was never re-offered after the client connected, and its file is still on disk (un-ackable).
- **Root cause:** "claimed" is treated as "delivered", and delivery failure is swallowed.
- **Impact:** silently incomplete call recordings (the primary purpose of the feature) plus permanent file leakage. Triggerable by any transient disconnect during a call, by a slow WS client, and by the `discord_record_start` case where the recording starts before the phone finishes (re)subscribing.
- **Suggested fix:** only mark a chunk sent when at least one receiver accepted it (`if tx.receiver_count() == 0 { return false; }` and propagate `send` errors back out of `emit_recording_chunk_event`); record the `sent_chunks` entry after a successful send; on `unregister_outbound_client`/reconnect, clear `sent_chunks` so unacked chunks are re-offered; consider a bounded-ack window with retry.
- **Confidence:** High (reproduced).

---

## AUDIO-05 — `stop_vc_record()` racing a new `start_vc_record()` steals and finalizes the *new* session

- **Severity:** High
- **Type:** bug (race / order-of-operations)
- **Location:** `linux/mconnect/src/actions/discord.rs:1130-1200` (`stop_vc_record_internal`, notably `:1140` flag clear, `:1144` 5 s ffmpeg wait, `:1154-1156` dispatcher abort, `:1159-1162` `active_session_id.take()`) versus `:1030-1068` (`start_vc_record`)
- **Flow context:** Two rapid `discord_record_toggle` / `discord_record_start` commands (or a desktop control-socket toggle overlapping a phone command — `server/control.rs:403` and `actions/mod.rs:79` both reach `toggle_vc_record`).
- **Description:** `stop_vc_record_internal` clears `is_recording` **early** (`:1140`) but only takes `active_session_id` **after** up to 5 s of ffmpeg shutdown (`:1144`) plus up to 2 s of dispatcher join (`:1154`). `start_vc_record` is guarded only by `record_child` — which stop already released at `:1131-1134` — so a second start during that window creates session **B**, sets `active_session_id = B`, starts ffmpeg B, and replaces `dispatcher_task` with B's handle. When the original stop resumes it:
  1. `tokio::time::timeout(2 s, handle)` on **B's** dispatcher (which loops while `is_recording` is true) → times out → `abort_handle.abort()` → **B's chunk dispatcher is killed**;
  2. `active_session_id.take()` → takes **B's** id → `collect_unsent_chunks(B)` → broadcasts B's chunks with `is_last = true` → sends the phone a "last chunk" for a recording that is still running, and marks those chunks sent (see AUDIO-04);
  3. `active_session_id` is now `None` while `is_recording == true`, so the next `handle_chunk_ack` treats B as an inactive session and can `remove_dir` it while ffmpeg B is still writing; `switch_recording_stream()` will early-return `None => return` and never re-configure B for the phone mic.
- **POC (reproduced, real module code):** `tests/poc.rs::s12_concurrent_stop_start_steals_the_new_session` — ffmpeg shim that ignores `q` (forces the 5 s wait), a stop task is spawned and a new `start_vc_record` runs 400 ms later:
  ```
  S12 start A: Started segmented VC recording (session vc_1798342940_bd64ffed0e0e4cc78e54c6e0342845e0)
  S12 start B (racing) : Ok("Started segmented VC recording (session vc_1798342940_69ab6e20224f48ba926abec6b77ed7b2)")
  S12 stop_task result: Ok("Recording stopped and synced to phone")
  S12 events emitted by the STOP task: [("vc_…69ab6e…", 0, false), ("vc_…69ab6e…", 1, true)]
  S12 is_recording after the stop completed: true
  test s12_concurrent_stop_start_steals_the_new_session ... ok
  ```
  The stop task emitted B's chunks (with `is_last=true`) while B kept recording.
- **Root cause:** the stop path assumes exclusive ownership of `active_session_id`/`dispatcher_task`/`is_recording` but performs its work in three unsynchronised steps without a lifecycle lock, and it clears `is_recording` before it has actually finished stopping.
- **Impact:** the losing recording is silently truncated on the phone (final marker sent early, later chunks never dispatched), an unnecessary `is_last` makes the phone finalize/stitch a partial file, and the desktop session directory can be removed under a live ffmpeg.
- **Suggested fix:** introduce a `recording_lifecycle: Mutex<()>` (like `AudioBridgeService::lifecycle_lock`) held for the whole start/stop; or capture the session id at the *start* of `stop_vc_record_internal` and only finalize chunks belonging to that captured id (and clear `is_recording` at the end).
- **Confidence:** High (reproduced).

---

## AUDIO-06 — `switch_recording_stream()` failure (or a stop interleaved with it) sticks `is_recording = true` with no ffmpeg

- **Severity:** Medium
- **Type:** bug (state machine / order-of-operations)
- **Location:** `linux/mconnect/src/actions/discord.rs:975-1027` (`switch_recording_stream`), `:1131-1138` (`stop_vc_record_internal` early return), `:1598` (`stop_phone_mic` calls it unconditionally)
- **Flow context:** Toggling the phone mic while a recording is active (`stop_phone_mic` → `switch_recording_stream(false)`), and any `ffmpeg` spawn failure.
- **Description:** `switch_recording_stream` takes the old child, drops it, `await`s `stop_ffmpeg_child` (up to 6 s) and then tries to spawn a replacement. If the spawn fails, the error is only logged (`:1024`) — `is_recording` remains `true` and `record_child` stays `None`. From that point `stop_vc_record_internal` hits
  ```rust
  let child = match child { Some(c) => c, None => return Ok("No active recording to stop".to_string()) };
  ```
  **before** clearing `is_recording`, so the UI/state can never be returned to "not recording" without a restart, and no chunk is ever dispatched again (the dispatcher keeps polling a session that produces no files).
  The same early-return causes a second, deterministic interleaving: while `switch_recording_stream` is between `lock.take()` (`:1011`) and the re-`spawn`, a concurrent `stop_vc_record` sees `None`, reports "No active recording to stop" and leaves `is_recording` true; `switch_recording_stream` then happily finishes and restarts ffmpeg → **the user's stop is ignored and the recording continues**.
- **POC (reproduced, real module code):** `tests/poc.rs::s5_recording_state_stuck_after_switch_failure` — start a recording, remove the ffmpeg shim (simulating a transient spawn failure), call `stop_phone_mic()` (which unconditionally calls `switch_recording_stream(false)`), then `stop_vc_record()`:
  ```
  S5 start_vc_record: Ok("Started segmented VC recording (session vc_1798342911_457f4f5b852a45dba609cb2dcf015fec)")
  S5 stop_phone_mic (inactive): Ok("Phone microphone stopped")
  S5 stop_vc_record: Ok("No active recording to stop")
  S5 is_recording after stop: true
  test s5_recording_state_stuck_after_switch_failure ... ok
  ```
- **Root cause:** the flag that drives the UI is cleared only in one branch of the stop path, and `switch_recording_stream` swallows its own failure.
- **Impact:** recording state permanently wrong (red "recording" badge, no audio saved, `discord_record_toggle` now goes the *stop* branch and returns "No active recording to stop" forever); a stop request can be silently dropped.
- **Suggested fix:** always clear `is_recording` (and `runtime.set_recording_active(false)`, `active_session_id`) in `stop_vc_record_internal` even when there is no child; make `switch_recording_stream` return `Result` and set `is_recording = false` + surface an error when the respawn fails; take a lifecycle mutex across switch/stop.
- **Confidence:** High (reproduced).

---

## AUDIO-07 — Failed `start_phone_mic()` leaves the default source and Discord capture hijacked

- **Severity:** Medium
- **Type:** bug (missing rollback)
- **Location:** `linux/mconnect/src/actions/discord.rs:1428-1456` (no rollback on `:1456` spawn error) and `:1417` (`ensure_virtual_mic` error)
- **Flow context:** Phone mic start.
- **Description:** `start_phone_mic` mutates system state in five steps (save+set default source, normalize volumes/mute, redirect Discord capture, spawn pacat, start feeder). Only the *last* step's failure path does anything (`kill` + remove pid file, `:1532-1535`). A spawn failure (`pacat` missing/non-executable, `EMFILE`, `ENOMEM`) returns `Err` while the default source is already `desx_mic` and Discord's capture has already been moved to it. The saved `previous_default_source` stays in memory, so the failure is only undone if the client happens to send `discord_mic_stop` (which the docs say it does on start failure — but a desktop/CLI `discord_mic_start`, or a killed session, does not).
- **POC (reproduced, real module code):** `tests/poc.rs::s2_failed_pacat_spawn_leaves_default_source_hijacked` (PATH contains only the shim dir, so `pacat` is `ENOENT`):
  ```
  S2 start_phone_mic() result: Err("Failed to spawn pacat: No such file or directory (os error 2)")
  S2 default_source after failure: desx_mic
  S2 pactl log:
  pactl list source-outputs
  pactl list short sources
  pactl list short sinks
  pactl get-default-source
  pactl set-default-source desx_mic
  pactl set-sink-volume desx_mic_sink 100%
  pactl set-source-volume desx_mic 100%
  pactl set-sink-mute desx_mic_sink 0
  pactl set-source-mute desx_mic 0
  pactl list source-outputs
  pactl move-source-output 42 desx_mic
  test s2_failed_pacat_spawn_leaves_default_source_hijacked ... ok
  ```
- **Root cause:** imperative mutation without a compensating transaction (the code comment in `docs/audio.md` calls start "transactional", but only the phone side is command-first).
- **Impact:** after a failed start the user's microphone is a silent virtual source until something calls `discord_mic_stop`.
- **Suggested fix:** perform side effects in reverse order on any error after the first mutation (restore default source, move the Discord stream back), or do all fallible work (dup `pacat` stdin, spawn) *before* touching the default source.
- **Confidence:** High (reproduced).

---

## AUDIO-08 — Legacy un-prefixed PCM with a leading `0x00` loses one byte → permanent 16-bit sample misalignment (full-scale noise)

- **Severity:** Medium
- **Type:** bug / edge case (documented behaviour contradicts implementation)
- **Location:** `linux/mconnect/src/actions/discord.rs:812-821` (`classify_frame`), consumer `:1584-1594`, plus `jitter.rs` byte accumulation
- **Flow context:** Inbound phone-mic binary frames from a legacy (un-prefixed) client, or any client that sends raw PCM without the `0x00` marker.
- **Description:**
  ```rust
  match *chunk.first()? {
      0x01 if chunk.len() > 1 => Some(WireFrame::Opus(&chunk[1..])),
      0x00 if chunk.len() > 1 => Some(WireFrame::Pcm(&chunk[1..])),
      0x01 | 0x00 => None,
      _ => Some(WireFrame::Pcm(chunk)),
  }
  ```
  The legacy branch (`_ =>`) is only reachable when the first byte is neither `0x00` nor `0x01`. But little-endian 16-bit audio *constantly* starts with a `0x00` byte: digital silence is `00 00`, and any sample whose low byte is 0 is a candidate. So for a legacy client:
  * leading `0x00` → the frame is treated as *prefixed* PCM and **one byte is stripped**, producing an odd-length payload; the jitter buffer then concatenates it with the next frame, so every subsequent 16-bit sample straddles two real samples — a 1-byte desync that lasts for the rest of the stream;
  * leading `0x01` → treated as an Opus packet (as `docs/audio.md` warns) → decode error → the whole frame is replaced by concealment silence.
  `docs/audio.md` states *"Legacy un-prefixed PCM is still accepted for compatibility, except when its first byte is `0x01`"* — the `0x00` case is undocumented and silently corrupts.
- **POC (reproduced, real module code, observed through the real feeder into fake `pacat`):** `tests/poc.rs::s3_legacy_pcm_starting_with_zero_byte_is_misaligned` — the documented "legacy" frame is 960 samples of `256+i` (so sample 0 = `0x0100` → LE `00 01`, first byte `0x00`):
  ```
  S3 dumped 36864 bytes to pacat stdin
  S3 first non-silent sample index: 3840
  S3 first 8 samples actually written to pacat: [257, 513, 769, 1025, 1281, 1537, 1793, 2049]
  S3 first 8 samples that should have been written: [256, 257, 258, 259, 260, 261, 262, 263]
  test s3_legacy_pcm_starting_with_zero_byte_is_misaligned ... ok
  ```
  The outbound samples are the *bytes* of the original re-paired (`257, 513, 769 …`) — the exact class of failure the project's own "Historical fixes" list calls "16-bit sample misalignment produced full-scale noise".
- **Root cause:** the wire prefix is inferred from the payload's first byte, with no length/parity validation and no per-connection mode flag.
- **Impact:** a legacy phone (or any replayed/odd-length frame) produces loud noise instead of audio; the desync persists until `stop_phone_mic` because the leftover byte stays in `byte_accumulator`.
- **Suggested fix:** require an even payload length after prefix detection, and add a per-session "framing decided" latch (first frame decides: prefixed vs legacy) so a legacy stream is never re-classified; alternatively reject odd-length PCM frames and log once.
- **Confidence:** High (reproduced).

---

## AUDIO-09 — `ensure_audio_devices()` switches the ALSA card to an input-only profile, permanently removing the speakers

- **Severity:** Medium
- **Type:** bug (hidden side effect, no restore)
- **Location:** `linux/mconnect/src/actions/discord.rs:430-516` (`find_duplex_alsa_card`, `set-card-profile` at `:498-501`), invoked unconditionally from `start_vc_record` (`:1050`)
- **Flow context:** Every `discord_record_start`/`discord_record_toggle` (recording start).
- **Description:** When the current default source **contains the literal `"audiorelay"`** or is empty (`:489`), `ensure_audio_devices` tries to find a physical mic and, if none is exposed, parses `pactl list cards` to pick a profile:
  ```rust
  if profile_name == "output:analog-stereo+input:analog-stereo" { return Some(...) }
  if fallback_input.is_none() && profile_name.contains("input:analog-stereo") { fallback_input = Some(...) }
  ```
  The fallback matches **`input:analog-stereo`** — a profile with `sinks: 0`. Cards whose duplex profile is named differently (many Realtek/Intel SOF cards expose `analog-stereo` or have duplex marked `available: no`, as in the project's own fixture at `discord.rs:1766`) therefore get switched to an **input-only** profile. `pactl set-card-profile` removes the card's sink → the user's speakers/headphones disappear from the graph mid-session (any playing stream is moved or dies), and the profile change is **persisted by WirePlumber** in `~/.local/state/wireplumber/default-profile` (verified on the audited machine: `alsa_card.pci-0000_00_1f.3=output:analog-stereo+input:analog-stereo` is stored there), so it survives restarts and is never restored by MConnect.
  Two further side effects: the trigger is a hardcoded legacy vendor string (`"audiorelay"`), so a stale `desx_mic` default source (AUDIO-02) is *not* repaired; and the whole card-profile manipulation happens on a path the user cannot disable.
- **POC (reproduced, real module code):** `tests/poc.rs::s7_alsa_card_switched_to_input_only_profile` — default source `audiorelay-virtual-mic-sink`, sources list without any `alsa_input*`, `pactl list cards` fixture with `input:analog-stereo` available and duplex (`available: no`):
  ```
  S7 pactl log:
  pactl list source-outputs
  pactl get-default-source
  pactl list short sources
  pactl list cards
  pactl set-card-profile alsa_card.pci-0000_00_1f.3 input:analog-stereo
  pactl list short sources
  S7 card profile applied: alsa_card.pci-0000_00_1f.3=input:analog-stereo
  test s7_alsa_card_switched_to_input_only_profile ... ok
  ```
- **Root cause:** a "restore a physical mic" cleanup heuristic with a string-matching parser and a fallback that prefers a sink-less profile, executed automatically with no user consent and no restore.
- **Impact:** desktop audio output can vanish when a recording starts on machines that still have a leftover `audiorelay*` source in their config (the very machines this code targets); the change is sticky.
- **Suggested fix:** only accept duplex profiles (never a profile with `sinks: 0`); remember the previous `Active Profile` per card and restore it on the same stop path; drop the `audiorelay` string heuristic and instead check whether the default source is a virtual/monitor node that produces no data.
- **Confidence:** High (reproduced).

---

## AUDIO-10 — Audio bridge leaves the default sink on a deleted null-sink when the saved sink was unknown

- **Severity:** Medium
- **Type:** bug (restore-on-stop gap)
- **Location:** `linux/mconnect/src/actions/audio_bridge.rs:598-629` (`saved_default_sink`), `:968-987` (`restore_sink_and_unload`), `:891-904` (`stop_capture_locked`)
- **Flow context:** `audio_bridge_start` / auto bridge PC→Phone with `mute_pc_speakers = true` (the default, `config.rs:159`).
- **Description:** `saved_default_sink` comes from `pw_monitor.snapshot().default_sink` (or `get_default_sink()`). If that value is `None` (metadata not yet bound at startup, PipeWire restart, or `pactl get-default-sink` failing), the bridge still loads `module-null-sink sink_name=mconnect_phone_speaker` and makes it the default sink, but records `saved_default_sink = None`. On stop, `restore_sink_and_unload(None, mod_id)` skips the restore entirely:
  ```rust
  if let Some(sink) = saved_sink { … set_default_sink(sink) … }
  unload_module(mod_id).await
  ```
  and then unloads the null sink. The system default sink is left pointing at a node that no longer exists — every application's audio goes nowhere (or WirePlumber falls back to an arbitrary sink) until the user manually picks one.
- **POC (reproduced, real module code):** `tests/poc.rs::s9_bridge_leaves_default_on_deleted_virtual_sink` (fake `pactl get-default-sink` returns an empty line):
  ```
  S9 default_sink while active: mconnect_phone_speaker
  S9 default_sink after stop: mconnect_phone_speaker
  S9 pactl log:
  pactl get-default-sink
  pactl load-module module-null-sink sink_name=mconnect_phone_speaker sink_properties=device.description=MConnect_Phone_Speaker rate=48000 channels=2 channel_map=front-left,front-right
  pactl set-default-sink mconnect_phone_speaker
  pactl unload-module 101
  test s9_bridge_leaves_default_on_deleted_virtual_sink ... ok
  ```
- **Root cause:** "unknown previous value" is treated the same as "nothing to restore".
- **Impact:** total loss of desktop audio output after using the phone as a speaker, with no error surfaced (`status` is `"idle"`).
- **Suggested fix:** if the saved sink is unknown, re-query it immediately before switching to the virtual sink and fail the start if it still cannot be determined; and when stopping, if there is nothing to restore, select a real `Audio/Sink` from the live snapshot instead of leaving the dangling name.
- **Confidence:** High (reproduced).

---

## AUDIO-11 — `set_default_sink()` writes WirePlumber's *persistent* default, making temporary sinks permanent fallbacks

- **Severity:** Medium
- **Type:** bug (unexpected persistent system state)
- **Location:** `linux/mconnect/src/actions/pipewire_monitor.rs:375-393` (esp. `:380-386` writing `default.configured.audio.sink` **and** `default.audio.sink`), callers `audio_router.rs:249-259` and `audio_bridge.rs:607-610`
- **Flow context:** Auto audio routing to a newly connected Bluetooth/USB/headphone sink, and the bridge's "mute PC speakers" null sink.
- **Description:** the monitor sets two metadata keys:
  ```rust
  meta.set_property(0, "default.configured.audio.sink", Some("Spa:String:JSON"), Some(&json));
  meta.set_property(0, "default.audio.sink",          Some("Spa:String:JSON"), Some(&json));
  ```
  `default.audio.sink` is the volatile runtime default; `default.configured.audio.sink` is WirePlumber's **configured/persisted** default, which WirePlumber writes into `~/.local/state/wireplumber/default-nodes` and keeps as a numbered fallback history. So every automatic route decision and every temporary `mconnect_phone_speaker` becomes part of the user's saved configuration. `pactl set-default-source/sink` (used by the phone-mic path) is persisted the same way by WirePlumber, which is why the same file on this machine contains
  ```
  default.configured.audio.sink.0=mconnect_phone_speaker
  default.configured.audio.source.0=desx_mic
  ```
  The same reasoning applies to `pactl set-card-profile` (`default-profile`) and `pactl set-sink-port` (`default-routes`).
- **POC (static + live state evidence, read-only):**
  ```
  $ sed -n '1,25p' ~/.local/state/wireplumber/default-nodes
  [default-nodes]
  default.configured.audio.sink=bluez_output.3C_B2_62_B8_80_79.1
  default.configured.audio.sink.0=mconnect_phone_speaker
  default.configured.audio.sink.1=alsa_output.pci-0000_00_1f.3.analog-stereo
  …
  default.configured.audio.source=alsa_input.platform-snd_aloop.0.analog-stereo
  default.configured.audio.source.0=desx_mic
  …
  $ grep -n "mconnect\|desx" ~/.local/state/wireplumber/default-nodes
  3:default.configured.audio.sink.0=mconnect_phone_speaker
  17:default.configured.audio.source.0=desx_mic
  ```
  A live POC was deliberately not attempted: it would require mutating the machine's real default sink.
- **Root cause:** the runtime default and the persisted user preference are written together, with no distinction between "temporary override" and "user's choice".
- **Impact:** after mconnect exits, the user's saved default-node state references virtual nodes that no longer exist (`mconnect_phone_speaker` is unloaded; `desx_mic` is silent); WirePlumber can therefore fall back to a non-existent or silent device after a reboot or after the primary device disappears — and the user's own configured preference is permanently overwritten by an automatic route.
- **Suggested fix:** only set `default.audio.sink` (runtime) for auto-routing and the bridge's mute sink; leave `default.configured.*` to user-initiated changes. If `pactl set-default-*` is used anywhere for a temporary switch, save and restore the configured value explicitly.
- **Confidence:** High (state-file evidence + direct read of the property names).

---

## AUDIO-12 — `redirect_discord_capture()` also hijacks non-Discord WebRTC/Electron microphone captures

- **Severity:** Medium
- **Type:** bug / security (scope of side effect)
- **Location:** `linux/mconnect/src/actions/discord.rs:692-727`, matcher at `:712-716`
- **Flow context:** `start_phone_mic()` (and the restore in `stop_phone_mic()`).
- **Description:** the matcher is
  ```rust
  } else if trimmed.contains("application.process.binary = \"Discord\"")
          || trimmed.contains("application.name = \"WEBRTC VoiceEngine\"")
  ```
  `WEBRTC VoiceEngine` is the generic PulseAudio/PipeWire stream name used by *any* Chromium/Electron-based app doing WebRTC capture (Slack, Signal Desktop, Element, VS Code, OBS-browser, Discord's own web client, …). Because the condition is an OR and is applied to every source-output block, enabling the phone mic moves every such app's microphone stream to `desx_mic`, not just Discord's.
- **POC (reproduced, real module code):** `tests/poc.rs::s13_redirect_hijacks_non_discord_webrtc_streams` — a fixture with an `electron` source-output (#77) that exposes `application.name = "WEBRTC VoiceEngine"` next to the real Discord one (#78):
  ```
  S13 pactl log:
  pactl move-source-output 77 desx_mic
  pactl move-source-output 78 desx_mic
  test s13_redirect_hijacks_non_discord_webrtc_streams ... ok
  ```
- **Root cause:** an overly broad, name-based heuristic with no verification of the owning process.
- **Impact:** a call in another app silently starts transmitting the phone's mic (or silence after the phone mic stops) instead of the user's real mic; likewise it is never moved back for apps that were not Discord but ended up matched, because the restore pass re-runs the same heuristic against the *current* stream list (usually OK) — but any app that starts capturing after the start is not redirected at all.
- **Suggested fix:** require `application.process.binary = "Discord"` (or resolve `Client:` → pid → `/proc/<pid>/exe` basename) and require `media.name == "recStream"`; make the "move back" symmetric by remembering the exact source-output ids that were moved.
- **Confidence:** High (reproduced).

---

## AUDIO-13 — `audio_router` config persistence rewrites the whole file, is unserialised, and fails silently

- **Severity:** Low
- **Type:** bug (lost updates / silent failure)
- **Location:** `linux/mconnect/src/actions/audio_router.rs:149-169` (compare `config.rs:518-529` `Config::update_file`, which *does* take `CONFIG_SAVE_LOCK`), called from `toggle_auto_route` `:407`
- **Flow context:** `audio_auto_route_toggle` (phone) and the desktop control socket.
- **Description:** `persist_enabled_state` re-reads the file with `std::fs::read_to_string` + `toml::from_str::<Config>` and rewrites it via `cfg.save_to(&path)`, i.e. a full serialization of the defaulted struct:
  * user comments, formatting and **unknown/future keys are dropped** (no `deny_unknown_fields`, so unknown keys are silently swallowed and then lost);
  * it does not take `CONFIG_SAVE_LOCK`, so it races with `audio_bridge`'s `Config::update_file` (audio-bridge bitrate/mute settings can be lost, or vice versa) and with any other writer;
  * if the existing file cannot be deserialized (one wrong value type), the error is only `warn!`-ed and the caller still returns `Ok(...)` with the new in-memory state — the change is silently not persisted (the UI shows "off", the next restart re-enables it).
- **POC (reproduced, real module code):** `tests/poc.rs::s10_router_toggle_rewrites_config_and_fails_silently`
  ```
  S10 config.toml after toggle:
  … [server] port = 8765   (the "# my careful comments" line and the
                             "[experimental_future_section] foo = 1" block are gone)
  S11 toggle_auto_route on malformed config -> Ok("{\"enabled\":true,…}")
  S11 config.toml after toggle:
  [server]
  port = "not-a-number"        <-- unchanged: persistence silently did nothing
  S11 in-memory state now: {"enabled":true,…}
  test s10_router_toggle_rewrites_config_and_fails_silently ... ok
  ```
- **Root cause:** duplicated persistence logic written before `Config::update_file` existed.
- **Impact:** user config drift, occasional loss of unrelated audio-bridge settings, and toggles that appear to work but are forgotten.
- **Suggested fix:** use `Config::update_file(&path, |c| c.audio_router.enabled = enabled)` and return the persistence error to the caller (or mark the status as "not persisted").
- **Confidence:** High (reproduced).

---

## AUDIO-14 — Opus frames longer than 20 ms are silently dropped and replaced by silence

- **Severity:** Low
- **Type:** edge case (interop)
- **Location:** `linux/mconnect/src/actions/discord.rs:1539-1562` (fixed `vec![0i16; MIC_FRAME_SAMPLES]` decode buffer, `:89` 960 samples)
- **Flow context:** `decode_opus_frame`, phone→desktop Opus path.
- **Description:** `opus::Decoder::decode` is called with a 960-sample buffer. A peer that configures 40/60 ms Opus frames (a legitimate libopus setting, `OPUS_FRAMESIZE_40/60`) makes `opus_decode` return `OPUS_BUFFER_TOO_SMALL`; the code treats that exactly like a corrupt packet: counts it as an error (logged only on the 1st and every 100th) and pushes a 20 ms silence frame. The phone's `OpusEncoderWrapper` currently uses MediaCodec defaults, but the protocol never pins the frame duration, and a 40 ms packet would produce *zero* audio with almost no diagnostics.
- **POC (reproduced, real module code):** `tests/poc.rs::s14_opus_frames_longer_than_20ms_become_silence` — encode identical 20 ms and 40 ms frames with `opus::Encoder`, push each through `write_phone_mic_chunk`, and count non-zero bytes that reached `pacat`:
  ```
  S14 20 ms control: 36864 dumped bytes, 10000 non-zero
  S14 40 ms frame  : 36864 dumped bytes, 0 non-zero
  test s14_opus_frames_longer_than_20ms_become_silence ... ok
  ```
- **Root cause:** buffer sized for one fixed 20 ms frame, with no `opus_packet_get_nb_samples` pre-check and no distinct error class.
- **Impact:** complete silence (or, worse, mid-call drop-outs) against a phone build that switches Opus frame size, with only a rate-limited warning.
- **Suggested fix:** compute the packet duration via `opus_packet_parse`/`nb_samples` and size the buffer accordingly (or resample/chunk), and log the actual Opus error code.
- **Confidence:** High (reproduced).

---

## AUDIO-15 — `next_chunk` is computed before the old ffmpeg is stopped, and `-y` is passed, so a segment can be overwritten

- **Severity:** Low
- **Type:** bug (race / data loss)
- **Location:** `linux/mconnect/src/actions/discord.rs:992-1020` (`read_dir` `:992`, `stop_ffmpeg_child` `:1014`, `spawn_vc_ffmpeg` `:1018`) and `:545` (`-y`)
- **Flow context:** Toggling the phone mic mid-recording (`switch_recording_stream`).
- **Description:** `next_chunk` is derived from the directory listing, then the old ffmpeg is stopped (up to 6 s later) and a new one starts at `-segment_start_number next_chunk` with `-y`. If the old ffmpeg rolls to the next segment during that 0–6 s window, `chunk_{next_chunk}.opus` exists and the new ffmpeg **overwrites** it on its first 10 s boundary. If the dispatcher already broadcast that index (it polls at 1 Hz), the phone receives a file whose content is now the *new* 10 s (and its SHA was computed before the overwrite), so the stream is reordered/truncated. The window is widest precisely when ffmpeg is slow to exit (the timeout path SIGKILLs after 5 s).
- **POC:** static only — the only exercise of this path in the POC suite (S5/S12) uses shims that produce no segment files. Deterministic reasoning: `read_dir` at `:992` → `stop_ffmpeg_child` at `:1014` (up to 6 s) → `spawn` at `:1018`; the segment muxer creates `chunk_{next_chunk}` as soon as the new process reaches its first 10 s mark, with `-y` (`:573`).
- **Root cause:** the segment index is computed from a snapshot taken before the previous writer is quiesced.
- **Suggested fix:** compute `next_chunk` *after* `stop_ffmpeg_child` returns (and verify the file does not already exist); drop `-y` so ffmpeg refuses to overwrite instead of silently clobbering.
- **Confidence:** Medium-High (static, no reproduction attempted).

---

## AUDIO-16 — PipeWire VC detection latches `Some(false)`, disabling VC-leave reconciliation entirely

- **Severity:** Low
- **Type:** bug (fallback path never reached)
- **Location:** `linux/mconnect/src/actions/pipewire_monitor.rs:172-179` + `:535-558`; consumer `discord.rs:876-896`; consequence in `discord.rs:1236-1238`
- **Flow context:** VC detection and auto-stop on leaving a VC.
- **Description:** `discord_in_vc()` returns `Some(false)` whenever the graph is connected but no node matches `media.class == "Stream/Input/Audio" && application.process.binary == "Discord" && media.name == "recStream"` **and is `NodeState::Running`**. The pactl fallback is only used when this returns `None`. So a single Discord renaming/restructuring of its capture stream (or a node that stays `IDLE`/`Suspended` in a muted VC) permanently reports "not in a VC" — the `pactl list source-outputs` fallback that the docs describe as the detection mechanism never runs.
  The knock-on effect is that `reconcile_state` needs `last_vc_seen_at` to be set (`:1236`) — and it is only ever set when `in_vc == true` — so `absence_exceeded_grace(None)` is `false` and the recording/mic are **never** auto-stopped when the VC ends. Recording continues until the client disconnects or the user stops it.
- **POC:** static only (requires a live PipeWire graph with Discord). Reading the code: `detect_discord_state` (`:883-896`) uses the `Some(value)` branch exclusively; `absence_exceeded_grace` (`:111-113`) returns false for `None`.
- **Root cause:** `Option<bool>` conflates "monitor doesn't know" with "definitely false", and reconciliation tolerates a never-set timestamp.
- **Impact:** unbounded recording of a dead VC; the documented "Mic left on after leaving VC" failure mode reappears with no diagnostic.
- **Suggested fix:** have `discord_in_vc()` return `None` when the monitor has no Discord stream *and* has not seen one since connecting (or cross-check with `pactl` when `false`), and treat "never seen" as "grace expired" once a session is active.
- **Confidence:** Medium (static).

---

## AUDIO-17 — PID-file cleanup has a `/proc` TOCTOU and kills any `pacat --device=desx_mic_sink`

- **Severity:** Low
- **Type:** bug / edge case
- **Location:** `linux/mconnect/src/actions/discord.rs:608-668` (`cleanup_stale_owned_pacat` `:633-649`, `write_owned_pacat_pid` `:651-664`)
- **Flow context:** `start_phone_mic` step 0.
- **Description:** the ownership check is good (reads `/proc/<pid>/cmdline` and verifies basename `pacat` + `--device=desx_mic_sink`), but it is a classic TOCTOU: the pid is validated, then `kill -9 <pid>` is executed as a *separate* process. A PID recycled in between is killed blindly. The cmdline predicate is also owner-agnostic: any `pacat --device=desx_mic_sink` started by the user (e.g. from a script) or by a second MConnect instance (there is no single-instance lock on this path) is killed. `write_owned_pacat_pid` sets mode `0o600` only when creating (`OpenOptionsExt::mode` is ignored for existing files), and the pid file is not removed on abnormal exit (AUDIO-02).
- **POC:** static only (would require a real recycled pid / second instance).
- **Root cause:** pidfile-based lifecycle with a separate kill invocation.
- **Suggested fix:** use `pidfd_open`/`pidfd_send_signal` (or `kill(2)` from the same process after re-reading cmdline), scope ownership to the daemon's uid + instance id in the pid file, `chmod` after open, and remove the pid file on every teardown path including exit.
- **Confidence:** High (static), Low impact.

---

## AUDIO-18 — `start_vc_record()` holds `record_child` across several subprocess round trips

- **Severity:** Low
- **Type:** bug (lock held across await / latency)
- **Location:** `linux/mconnect/src/actions/discord.rs:1031-1068` (lock acquired `:1031`; `note_activity_started()` `:1036` → `detect_discord_state` + `niri msg windows` + `pactl list source-outputs`; `ensure_audio_devices()` `:1050` → up to 4 more `pactl` spawns; `notify-send` `:1076`)
- **Flow context:** Recording start.
- **Description:** the `tokio::sync::Mutex<Option<Child>>` that guards the child is also the de-facto lifecycle lock, and it is held from the top of `start_vc_record` through every `pactl`/`niri` invocation. Any concurrent `stop_vc_record` or `toggle_vc_record` blocks for the full duration (seconds if `pactl` or `niri` hangs — there is no timeout on those `Command`s either). This is also what makes AUDIO-05's window so wide.
- **POC:** static only (timing-dependent; the lock acquisition and the awaited calls are visible at the listed lines).
- **Root cause:** one mutex used both for "is a child present" and "lifecycle in progress".
- **Suggested fix:** separate a `lifecycle` mutex (or a state enum) from the child slot, and only hold the slot lock while reading/replacing the child. Add timeouts to the `pactl`/`niri` helper `Command`s.
- **Confidence:** High (static).

---

## AUDIO-19 — `handle_chunk_ack` is not idempotent

- **Severity:** Low
- **Type:** edge case (protocol robustness)
- **Location:** `linux/mconnect/src/actions/discord.rs:1331-1336`
- **Flow context:** `discord_chunk_ack` over the WS; acks are sent per chunk after saving to the phone's cache.
- **Description:** a second ack for the same `(session_id, chunk_index)` returns `Err("Chunk N for session S already acknowledged")`. Over a lossy WebSocket (ack response lost, phone retries after reconnect) this turns a successful transfer into an error the client must special-case; worse, if the phone treats any error as "chunk not saved", it will re-request/hold a chunk that has already been deleted on the desktop. The success path is also not idempotent with respect to the directory cleanup (a repeated final ack would, at best, no-op).
- **POC:** static only (read of `:1331-1336`).
- **Root cause:** ack treated as a state transition rather than an idempotent confirmation.
- **Suggested fix:** return success (`"already acknowledged"`) when the chunk is in `acked_chunks`; keep the SHA check for first-time acks.
- **Confidence:** High (static), Low impact.

---

## AUDIO-20 — Metrics tick: default Burst behaviour, blocking `/proc` scan, one `niri` subprocess per tick

- **Severity:** Low
- **Type:** perf
- **Location:** `linux/mconnect/src/actions/metrics.rs:62-84`, `read_ram_metrics` `:21-53` (`get_top_ram_processes(10, …)` `:44`)
- **Flow context:** 3 s metrics loop, active whenever any client is subscribed.
- **Description:** `tokio::time::interval` defaults to `MissedTickBehavior::Burst`, so if a tick's body exceeds 3 s (e.g. `niri msg windows` or `pactl` stalling — neither has a timeout), the loop immediately re-fires and piles up. `read_ram_metrics()` is a synchronous function that reads `/proc/meminfo` **and** walks `/proc` for processes (`processes.rs`) directly on a tokio worker thread, and `detect_discord_state()` spawns `niri msg windows` on every tick while in a VC (twice when `reconcile_state` returns true). On a big desktop this is a periodic CPU/IO spike every 3 s for as long as the phone is connected.
- **POC:** static only (perf measurement would need a live session). Existing test `actions::metrics::tests::test_ram_metrics_reading` passes.
- **Root cause:** sync I/O and subprocesses inside an unbounded-interval async loop.
- **Suggested fix:** `set_missed_tick_behavior(Skip)`, wrap `read_ram_metrics` in `spawn_blocking`, cache the channel title (query `niri` at most every 15–30 s or on change), and add timeouts.
- **Confidence:** High (static).

---

## AUDIO-21 — `audio.rs`: exit-status-only checks, mixed wpctl/amixer backends, `5%+` semantics

- **Severity:** Info
- **Type:** bug (minor) / hardening
- **Location:** `linux/mconnect/src/actions/audio.rs:6-68`
- **Flow context:** Phone volume/mute buttons (`audio_volume_up/down`, `audio_mute_toggle`).
- **Description:** (1) Success is inferred from exit status only; stderr is discarded, so a PipeWire session mismatch (wpctl present but not connected) silently falls through to `amixer set Master …`, which acts on a **different device** (ALSA hw mixer) than the one the user hears. (2) `wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%+` adds 5 **percentage points** of full scale, not 5 % of the current volume, and there is no clamp/read-back (a phone UI that shows a percentage will drift). (3) `toggle_mute` toggles only the default *sink*; if the audio is currently routed through the bridge's `mconnect_phone_speaker` or a Bluetooth device, the button changes an unrelated device. (4) Both helpers are invoked once per keypress with no debounce.
- **POC:** static only (`audio.rs` is 68 lines, no branching hidden — see file).
- **Suggested fix:** query the current volume/mute first (`wpctl get-volume`), apply a relative change with clamping, detect the backend once, and target the sink that actually has active streams.
- **Confidence:** High (static).

---

## AUDIO-22 — `get_auto_route_state()` (a query) mutates shared routing state

- **Severity:** Info
- **Type:** bug (side effect in read path)
- **Location:** `linux/mconnect/src/actions/audio_router.rs:434-443` → `evaluate_snapshot` `:334-341`
- **Flow context:** `audio_auto_route_get_state` from the phone UI/DMS.
- **Description:** `evaluate_snapshot` always ends with `*last_status = Some(status)`, `runtime.set_headphone_active(status.is_active_output)` and `broadcast_routing_state(&status)`. A read-only query therefore overwrites the cached status and can flip `runtime.headphone_active` to `false` (e.g. wired headphones present with `is_active_output == false` because the active port is the speaker), which is then published on the `audio_routing` watch channel. It also mutates `stored_sink/device/device_type`. Not exploitable, but a "GET" that writes is why the status can flicker while the user is in the middle of routing.
- **POC:** static only.
- **Suggested fix:** split `evaluate_snapshot` into a pure `compute_status(...)` and a `commit_status(...)` applied only on mutation paths.
- **Confidence:** High (static).

---

## AUDIO-23 — Bridge sets `manual_override` before starting; a failed start re-arms itself

- **Severity:** Info
- **Type:** bug (state machine)
- **Location:** `linux/mconnect/src/actions/audio_bridge.rs:485-505` (`start_manual` sets `manual_override`/`override_topology` *before* the start attempt), `:520-546` (`reconcile_policy` honours it), `:919-926` (`set_error` leaves it set)
- **Flow context:** `audio_bridge_start` with a direction that cannot start (no sink, `parec` missing, no encoders).
- **Description:** a failed start leaves `active_direction = Off` but `manual_override = Some(PcToPhone)`. Any later `reconcile_policy()` (headset topology change, `set_mode`, a client connect) re-attempts the start, and `toggle_from_desktop` will also try to start again on the next toggle. Observed in the S9 POC output: `start_manual` returns `Ok` with `manual_override: "pc_to_phone"`, and on failure the same override persists.
- **POC:** `tests/poc.rs::s9_bridge_leaves_default_on_deleted_virtual_sink` shows the override/state shape (`"manual_override":"pc_to_phone"`); the failure variant is static.
- **Suggested fix:** set `manual_override` only after a successful start (or clear it in `set_error`), so a failed manual request does not latch a policy.
- **Confidence:** Medium-High (static).

---

# (c) Bugs considered and rejected / intentional

| Item | Verdict | Why |
|---|---|---|
| "Recording start unmutes the user's default sink/source" | **Already fixed, not re-reported** | Removed in HEAD `ed7c373` (`ensure_audio_devices` no longer calls `set-{sink,source}-mute @DEFAULT_* 0`). `git show HEAD -- linux/mconnect/src/actions/discord.rs` shows the two lines deleted. The remaining mute/volume calls (`:1435-1438`) target only `desx_mic_sink`/`desx_mic`. |
| `JitterBuffer` deadlock (three mutexes) | **Fixed / intentional single mutex** | Documented regression guard `test_concurrent_push_pop_does_not_deadlock`; current code has one `Mutex<Inner>` with poison recovery (`jitter_buffer.rs:44-48`). |
| Opus decode failure → concealment silence instead of PCM reinterpretation | **Intentional** | `discord.rs:1549-1561` + `docs/audio.md` "Loud noise burst" row. The only issue is the misclassification of oversized-path errors (AUDIO-14). |
| `pactl list short sources` / `list cards` / `list source-outputs` parsing | **Accepted risk** | All three parsers are `trimmed`/`split_whitespace` based and locale-sensitive, but the project ships English fixtures and tests (`test_find_duplex_alsa_card`, `test_parse_target_devices_*`). Only the semantic bugs (AUDIO-09) were reported. |
| Auto-route overriding the user's manual sink choice | **Intentional and mitigated** | `should_auto_route_target` only fires on a *new* target key (`audio_router.rs:641-651`) and the disabled path explicitly refuses to switch (`toggle_auto_route` passes `force = new_enabled`). Manual switches in pavucontrol are respected until the topology changes — the accepted trade-off is that a reconnect re-routes. |
| `check_interval_secs == 0` in the routing status | **Intentional** | `run_worker` deliberately switches to event-driven updates (`audio_router.rs:363`); the field is only informational. (The const `DEFAULT_ROUTING_CHECK_INTERVAL_SECS = 5` is now dead, hence the existing test asserting 5.) |
| `detect_discord_state` spawning `niri msg windows` | **Intentional** | Documented title source (`docs/audio.md`). Only the per-tick frequency is flagged (AUDIO-20). |
| `recordings` dir chmod 0700 + symlink refusal + session-id allowlist + SHA-verified ack | **Intentional hardening, verified** | `ensure_private_dir`, `validate_session_id`, `validate_contained_*`, `constant_time_eq_hex`; covered by the project's own tests (120 passing). |
| `stop_phone_mic` unloading only dynamically-loaded modules | **Intentional and correct** | `mic_module_ids` is only populated by `ensure_virtual_mic`'s dynamic path (`:795-798`). |
| `handle_phone_device_state` trusting the phone's device report | **Intentional** | The phone is the only source of truth for its own headset; the bridge does not try to verify it. |
| `audio_bridge` dropping frames on `try_send` when the client queue is full | **Intentional** | Bounded latency design (`OUTBOUND_QUEUE_FRAMES = 8`, comment at `:710`). The related *recording*-chunk loss (AUDIO-04) is different: there the chunk is permanently marked delivered. |
| `mute_pc_speakers` silencing the PC while bridging | **Intentional** | Feature design; the bug is only the persistence/restore handling (AUDIO-10/AUDIO-11). |
| `50-mconnect-mic.conf` loopback exposing `capture.props` as `Audio/Sink` | **Not a bug** | This is the documented PipeWire idiom for a virtual microphone (sink to write into + `Audio/Source` output so Discord does not treat it as a monitor); `has_virtual_mic_nodes()` matches exactly these two node names. The real issues around it are AUDIO-02 (permanence without cleanup) and the duplicated hardcoded node names between packaging and code. |
| `jitter_buffer.pop_frame` returning silence on underrun | **Intentional** | Documented (comfort silence, re-enter prebuffer). |

---

# (d) Audit limitations

1. **No live PipeWire/heartbeat POC for `pipewire_monitor.rs` metadata writes (AUDIO-11).** Exercising `set_default_sink` would require mutating the machine's real default sink. It was verified by code reading plus read-only inspection of `~/.local/state/wireplumber/default-nodes` / `default-profile` on the audited machine, which contain the transient `mconnect_phone_speaker` / `desx_mic` entries. The exact WirePlumber semantics of the numbered `.N` fallback entries are inferred from the observed file layout.
2. **`PipeWireMonitor` itself (the pipewire-rs event loop, POD route parsing, reconnect/backoff, `shutdown()` join) was only read, not run.** `parse_route_pod` / target-device priority are covered by the project's own tests, which pass; a malformed/absent `EnumRoute` stream or a `Device` that publishes `Route` before `EnumRoute` was not exercised.
3. **Two early POC runs (before the harness was hardened to a PATH containing only the shim directory) inadvertently spawned the *real* `pacat` and `ffmpeg` on this machine** (S2 and S5): `pacat --playback --device=desx_mic_sink` ran for ~1 s and exited when the test process closed its stdin; `ffmpeg -f pulse -i @DEFAULT_SINK@.monitor` captured for <1 s into a scratchpad directory and was stopped with `q`. Neither changed any persistent system state (all `pactl` calls were already shimmed), and no process was left behind (`ps` verified empty). All subsequent runs and the final `poc-final.log` used the isolated PATH. No repository file, real audio route, mute state, or user process was touched.
4. **Findings marked "static only" (AUDIO-15, -16, -17, -18, -19, -20, -21, -22, and parts of -23)** were not executed against a live system: they either need a real Discord/PipeWire graph, a timing window that cannot be made deterministic with shims, or system-level observability (perf counters). Their line references were verified against the current tree.
5. **Android-side behaviour** (`PhoneMicStreamer`, `OggOpusStitcher`, ack retry logic, frame duration) is out of scope and was not audited; several impact statements (e.g. "the phone cannot detect a missing chunk", "the phone retries acks") are inferences from `docs/audio.md` and the wire format, not from reading the Kotlin code.
6. **`/proc`-based, non-hermetic parts** of the module (`get_physical_microphone`, `find_duplex_alsa_card`, `redirect_discord_capture`, `has_virtual_mic_nodes`, `ensure_audio_devices`) were exercised with fixtures/shim state, not against this machine's real PipeWire graph, because the graph is live and shared with the user's session.
7. **Line numbers** are for HEAD `ed7c373` with a clean tree (`git status --short` empty at audit start and end). `cargo test --lib actions::` in the copy crate: **120 passed, 0 failed, 1 ignored** (`test_phone_mic_lifecycle`, `#[ignore]`d live-PipeWire test) — i.e. none of the findings above is caught by the existing suite.


---

# Part 3 — Linux non-audio features (full module report)

# MConnect Linux Daemon — Non-Audio Feature Actions Audit

**Repository:** `/home/afnan/Projects/MConnect`
**Revision audited:** `ed7c37349d834c6e51e270b3c6a121a30dcf2755` (`fix(audio,dms): address external review findings`)
**Working tree state:** clean at audit time — `git status --porcelain` showed no modified or added tracked files (only an untracked, unrelated `android/.kotlin/` directory appeared transiently). No uncommitted source changes were present, and the tree is still clean at the end of the audit.
**Audit type:** read-only audit. No tracked file was modified; no `git checkout/reset/stash`; no real system/network/desktop state was touched.
**Module scope (Linux non-audio feature actions):**

| File | Lines |
|---|---|
| `linux/mconnect/src/actions/apps.rs` | 180 |
| `linux/mconnect/src/actions/camera.rs` | 857 |
| `linux/mconnect/src/actions/clipboard.rs` | 1155 |
| `linux/mconnect/src/actions/clipboard_image.rs` | 777 |
| `linux/mconnect/src/actions/context.rs` | 297 |
| `linux/mconnect/src/actions/notifications.rs` | 770 |
| `linux/mconnect/src/actions/obs.rs` | 1376 |
| `linux/mconnect/src/actions/processes.rs` | 352 |
| `linux/mconnect/src/actions/screen_share.rs` | 1209 |
| `linux/mconnect/src/actions/wireless_adb.rs` | 1601 |
| `linux/mconnect/src/actions/mod.rs` | 157 |

Supporting code read for flow context (read-only): `src/main.rs`, `src/server/{mod,session,auth,control}.rs`, `src/runtime_state.rs`, `src/config.rs`, `src/channels.rs`, `src/app_state.rs`, `docs/**`.

**Baseline:** the in-scope module's own unit tests pass in the current tree:

```
$ cd linux/mconnect && cargo test --offline --bin mconnect -- actions::camera actions::clipboard \
    actions::context actions::notifications actions::obs actions::processes actions::screen_share \
    actions::wireless_adb actions::apps
test result: ok. 78 passed; 0 failed; 0 ignored; 0 measured; 94 filtered out
```

**POC harness (all artifacts under the session scratchpad):**

```
$SCRATCH/modules/linux-features/
├── poc-crate/                 # verbatim copy of linux/mconnect (src/, Cargo.toml, Cargo.lock)
│   └── src/poc_tests.rs       # 11 POC tests (9 call the REAL production code, 2 are labelled simulations)
├── pocs/
│   ├── obs_niri_misdetect.rs  # standalone rustc POC (verbatim obs.rs fragments)
│   ├── pairing_notif_body.rs  # standalone rustc POC (verbatim notifications.rs fragment)
│   ├── parse_check.rs / parse_check2.rs  # precedence/parse experiments
│   └── run/featXX/            # per-POC fake PATH shims, XDG_RUNTIME_DIR, logs
├── poc-run.log                # captured output of the 11 crate POCs
└── target/                    # cargo target dir for the copy
```

The copied crate is the only build/run surface used; external tools (`adb`, `scrcpy`,
`wl-paste`, `wl-copy`, `which`, `systemctl`, `loginctl`, `hyprlock`) are replaced by
shell shims placed **first in a private `PATH`**, so the real `adb`/`wl-clipboard`
(both are installed on this host) and the real desktop were never invoked.
A short symlink `/tmp/mcrt -> $SCRATCH/modules/linux-features/pocs/run` was created
(and left in place, outside the repo, so the POCs stay re-runnable) because Linux limits
`AF_UNIX` paths to 107 bytes, which the clipboard-socket POC needs.

---

# (a) Module Overview & Full Flow

## 0. Dispatch and authorization (the shared prologue)

`actions::execute_action_for_peer(app, action, params, peer_ip)` (`mod.rs:34-157`) is a
flat string match over an allowlist; unknown actions return
`"Action '<x>' is not recognized or not allowlisted"` (`mod.rs:152-155`).

* Called only from `server/session.rs:475-481` for authenticated WebSocket `command`
  frames, with `peer_ip = Some(peer_addr.ip())`.
* `#[cfg(test)] execute_action` (`mod.rs:25-32`) passes `peer_ip = None`, which is why
  `adb_wireless_*` and `screen_share_start` fail closed in tests with
  *"requires an authenticated peer IP"* (`mod.rs:115-142`).
* Three actions are intercepted **before** dispatch in `server/session.rs:408-474`:
  `clipboard_set`, `clipboard_image_offer`, `clipboard_image_abort`, `clipboard_image_ack`,
  `clipboard_get` (see FEAT-18).
* `server/control.rs:66-451` is a *second*, local-only dispatcher over the `0600`
  Unix socket `$XDG_RUNTIME_DIR/mconnect-control.sock` (`server/mod.rs:176-204`). It
  reaches `wireless_adb::{request_remote_enable,request_remote_disable,pair_for_peer}`,
  `screen_share::{start_for_peer(allow_remote_enable=true), stop_and_disable_adb,
  stop_and_power_off}`.
* Transport: TLS (mTLS, client cert pinned per paired device) on the WebSocket port
  (8765); `[server].allow_only_private_network` gates `is_trusted_peer_ip`
  (`server/mod.rs:36-47`) at accept time.

## 1. Virtual camera ingest (`actions/camera.rs`)

**Flow**

1. `camera_start` → `CameraService::start_camera` (`camera.rs:107-240`).
   Takes `active_worker` then `state` mutexes and **keeps both across the whole
   function** (including `TcpListener::bind().await` and `ffmpeg` spawn).
   - If `worker.is_some() && state.is_active` → returns the serialized
     `CameraState` (no `session_token`) instead of a new session (`camera.rs:115-119`).
   - `validate_resolution` (`432-456`, 160..=3840 × 120..=2160),
     `validate_fps` (`389-402`, 1..=60),
     `validate_camera_port` (`404-430`, >= 1024 and != WS port).
   - Device selection: optional `preferred_device` (must match `/dev/video<digits>`),
     else `detect_virtual_camera_device()` (`511-533`). Either way the node must pass
     `is_verified_loopback_node` (`474-508`): no symlink, and
     `/sys/class/video4linux/<name>` must canonicalize under
     `/sys/devices/virtual/video4linux`.
   - TLS: `resolve_tls_mode` (`458-472`) fails closed — plaintext ingest is refused when
     `[server].tls_enabled = true` and no acceptor exists.
   - `TcpListener::bind((bind_address, port))` — `bind_address` is the daemon's WS bind
     address, default **`0.0.0.0`** (`server/mod.rs:148-152`), so the ingest socket is
     LAN-wide.
   - Spawns `ffmpeg -y -r <fps> -f h264 -fflags nobuffer -flags low_delay -i pipe:0
     -pix_fmt yuyv422 -f v4l2 <device>` with stdin piped, stdout/stderr to `/dev/null`
     (`162-185`). **No `kill_on_drop`.**
   - `generate_camera_session_token()` = 32-hex CSPRNG UUID (`541-543`); the token is
     returned **only** in the action reply, never in `CameraState` (`325-338`).
   - Spawns `run_ingest_loop(...)`; on completion the task calls
     `cleanup_worker_if_current` (`242-268`) which kills/reaps ffmpeg, clears
     `is_active`, updates runtime state and broadcasts.
2. `run_ingest_loop` (`564-684`): a **strictly sequential** accept/auth loop.
   - `deadline = now + CAMERA_ACCEPT_TIMEOUT (30 s)` computed once (`576`).
   - `timeout_at(deadline, listener.accept())`; untrusted peer IPs are `continue`d
     (`597-600`).
   - Optional TLS handshake with 5 s timeout (`604-618`).
   - Auth: one line, max 1024 bytes, 5 s timeout (`623-643`); accepts either raw token or
     `{"token": "..."}`; compared with `pairing::constant_time_eq` (`646-657`).
   - On failure: `writer.write_all(b"ERROR: Invalid token\n")` then `continue`
     (`661-663`) — **no attempt limit, no per-IP penalty, deadline unchanged** (FEAT-03).
   - On success: writes `OK\n`, then `tokio::io::copy(&mut buf_reader, &mut sink)` —
     raw bytes go straight into ffmpeg's stdin (`673-682`).
3. `camera_stop` → `stop_camera_internal` (`279-291`): aborts the listener task, kills
   and waits ffmpeg, clears `is_active`, clears runtime state, then `broadcast_state`.
4. `camera_set_control` (`293-307`) is **state-only**: `lens` (any string),
   `torch` (bool), `zoom_ratio` (f64→f32) are validated by nothing and only published to
   clients; ffmpeg is untouched.
5. Last-client disconnect → `reconcile_client_disconnect` (`314-320`) stops the stream.

**Side effects:** `ffmpeg` child process; a new listening TCP socket bound on
`0.0.0.0:8766` for up to 30 s (or until the stream ends); writes into
`/dev/videoN` (v4l2loopback); `$XDG_RUNTIME_DIR/mconnect-state.json` rewrite per state
change; `camera_state` broadcast to all clients.

## 2. Clipboard text + image (`actions/clipboard.rs`, `actions/clipboard_image.rs`)

**Text: desktop → phone (the "hook" path)**

1. `ClipboardService::run_supervisor` (`clipboard.rs:507-708`) is spawned once when
   `[clipboard].enabled` (`main.rs:1030-1041`).
   - `clear_temp_dir($XDG_RUNTIME_DIR/mconnect-clipboard)` (`517`).
   - Binds `$XDG_RUNTIME_DIR/mconnect-clipboard.sock`, `chmod 0600`
     (`519-546`); if the path is a symlink it warns and **returns** (supervisor dies).
   - If `wl-paste` exists, spawns `wl-paste --watch <current_exe> clip-hook --max-bytes …
     [--no-images]` with `kill_on_drop(true)`, stdout/stderr `null` (`552-592`).
     The `Child` is stored in a local that is **never polled** (FEAT-08).
   - Loop: `listener.accept()` → per-connection task; drops the event if
     `event_tx.receiver_count() == 0`; reads one framed message
     `[kind:u8][mime_len:u16 BE][mime][payload]` via `read_uds_frame` with
     text/image caps (`601-621`).
   - `UDS_KIND_TEXT`: UTF-8 check, `compute_hash` (`DefaultHasher`), echo suppression
     `(last_set_hash == h && now < suppress_until) || last_desktop_hash == h`
     (`632-637`), stores `last_desktop_text`, `runtime.set_clipboard_snippet`,
     broadcasts `clipboard_update` (`641-650`).
   - `UDS_KIND_IMAGE` (only if `sync_images`): MIME allowlist + magic-byte check,
     SHA-256, same-style suppression, then `clipboard_image_offer` event plus chunked
     `0x04` binary frames to **every** registered session (`652-697`, `484-504`).
2. `main.rs:267-292` fast-path `mconnect clip-hook …` → `send_clip_hook_with_limits`
   (`clipboard.rs:969-1040`): `release_watcher_stdin()` (dup2 `/dev/null` onto fd 0),
   refuses if `CLIPBOARD_STATE` is `sensitive|nil|clear`, runs
   `wl-paste --list-types`, `select_first_supported_mime` (all-lines sensitive scan,
   then strict FIFO), reads text (`--type <mime> -n`) or image (`--type <mime>`,
   capped by `max_raw_image_bytes`), optionally recompresses to JPEG, then writes one
   framed message to the UDS.

**Text: phone → desktop**

`session.rs:408-428` → `set_clipboard_with_limit` (`clipboard.rs:116-171`):
size check against `[clipboard].max_size_bytes`; **then** sets
`last_set_hash/suppress_until/last_desktop_hash/last_desktop_text` and
`runtime.set_clipboard_snippet` (`143-150`); **then** runs `wl-copy` (stdin) or
`xclip -selection clipboard` with a 2 s timeout (`152-168`, `745-784`).

**Text: phone pulls (`clipboard_get`)**

`session.rs:455-474` → `get_clipboard_data_for_session` (`clipboard.rs:368-453`):
`wl-paste --list-types` → `select_first_supported_mime` → Sensitive → error;
Image → `wl-paste --type`, `read_bounded_bytes`, `compress_image_to_limit` in
`spawn_blocking`, reply metadata + out-of-band chunk stream;
otherwise `wl-paste -n` (800 ms timeout, **no size cap**, FEAT-04) → xclip fallback →
**stale cached `last_desktop_text`** (FEAT-06).

**Images: phone → desktop**

`clipboard_image_offer` → `handle_image_offer` (`clipboard.rs:175-239`) →
`InboundImageTransfer::begin` (`clipboard_image.rs:337-394`): MIME allowlist, size cap
(`min(config, HARD_MAX 25 MiB)`), 64-hex SHA-256, chunk_size 1..=32 KiB,
`total_chunks == ceil(size/chunk_size)`; creates
`$XDG_RUNTIME_DIR/mconnect-clipboard/<uuid>.part` with `create_new` + mode `0600`.
`0x04` binary frames → `session.rs:321-336` → `handle_image_chunk`
(`clipboard.rs:260-366`) → `append_chunk` (ordering, bounds, magic on seq 0) →
`finalize` (SHA-256 constant-time compare) → `set_clipboard_image_from_file`
(`wl-copy --type <mime>` / `xclip … -t <mime> -i`, file as stdin, 5 s timeout) →
`clipboard_image_ack` event. `CompletedImageTransfer`/`InboundImageTransfer` `Drop`
unlink the temp file.

**Side effects:** `wl-paste --watch` + short-lived `mconnect clip-hook` child processes,
`wl-copy`/`xclip`/`wl-paste` transient processes (each availability probe spawns
`which`), a `0600` Unix socket, `0700` temp dir with `0600` `.part` files, the desktop
selection itself, `mconnect-state.json` (`last_clipboard_snippet`, truncated to 80 chars,
only while a client is connected), broadcast events.

## 3. Desktop notifications (`actions/notifications.rs`)

* `NotificationService::init` (`150-181`) stores ignored packages (always adds
  `dev.desx`), context rules, timeout and config path, then spawns
  `run_dbus_supervisor` (`183-202`) — reconnect with 2 s→30 s backoff.
* `run_dbus_signal_listener` (`204-313`) on the cached **session bus** connection:
  `fdo::DBusProxy::receive_name_owner_changed_with_args([org.freedesktop.Notifications])`
  + `receive_action_invoked()` + `receive_notification_closed()`; on owner change it
  re-creates the proxy and re-subscribes (`231-235`).
  - `ActionInvoked`: looks up `desktop_id_to_key[id]` → `dismiss` sends
    `notification_dismiss {key}` and closes; `mute` inserts the package into
    `ignored_packages`, **persists it to `config.toml`** via `Config::update_file`
    in `spawn_blocking` (`105-131`), sends `notification_block_package` and closes.
  - `NotificationClosed`: `reason == 2` (user dismissed) → `notification_dismiss`;
    otherwise just forgets the mapping (`279-309`).
* `post_notification` (`349-475`): validates `key` (1..=512 bytes), truncates
  package/app/title/body/subtext (`324-329`), checks ignore list, checks
  `context::is_desktop_app_open(matched_app_ids)` and — if a matching desktop app window
  is open — suppresses and closes any previous notification for that key
  (`391-415`); otherwise `Notify("MConnect", replaces_id, icon, "App: Title", body,
  ["dismiss","Dismiss on Phone","mute","Mute App"], hints, timeout_ms)` and records the
  id mappings.
* `remove_notification` (`478-500`) closes by key; `reconcile_client_disconnect`
  (`503-508`) clears both maps.
* `spawn_pairing_notification` / `run_pairing_notification` (`511-637`) shows an
  Accept/Reject notification with `urgency=1`, subscribes before `Notify`, resolves via
  a oneshot to `server/auth.rs:149-185`, and closes the notification when the waiting
  `pair_request` finishes.

**Side effects:** D-Bus session-bus connections, desktop notification daemon calls
(`Notify`, `CloseNotification`), a permanent `config.toml` write when the user clicks
"Mute App", `fdo` signal subscriptions.

## 4. OBS WebSocket client (`actions/obs.rs`)

* `ObsService::spawn_supervisor` (`99-139`): `None` unless `[obs].enabled`; validates the
  URL scheme; warns for plaintext non-loopback; creates `watch::channel<ObsState>` and
  an mpsc command queue (capacity 32); spawns `run_obs_supervisor_loop`.
* `send_command` (`141-171`): `try_send` (fails fast when full) then a 2 s timeout on
  the oneshot reply.
* `run_obs_supervisor_loop` (`335-405`): session → on failure `drain_commands_disconnected`
  → `spawn_blocking(is_obs_running)` (scans `/proc/*/cmdline`) → publish
  `ObsState{is_running: proc_running, …default}` → sleep backoff while rejecting commands.
* `run_obs_session` (`623-940`): one persistent socket; handshake
  `Hello(op 0) → Identify(op 1, eventSubscriptions=196[, authentication]) → Identified(op 2)`
  (`444-556`, `compute_obs_auth` implements the v5 SHA-256/base64 challenge-response,
  `231-241`); 2 s connect/handshake/request timeouts; initial
  `GetSceneList`/`GetRecordStatus`/`GetVirtualCamStatus`; then a `select!` over
  `ws.next()`, incoming commands, and the earliest pending-request deadline.
  Handles op 7 responses and op 5 events (`CurrentProgramSceneChanged`,
  `SceneListChanged`, `RecordStateChanged`, `VirtualcamStateChanged`,
  `SceneItemEnableStateChanged`, `SceneItemCreated/Removed/ListReindexed`).
  **Any** pending request that exceeds 2 s fails all pending requests and tears the
  session down.
* Actions: `SetCurrentProgramScene`, `ToggleRecord`, `ToggleVirtualCam`,
  `SetSceneItemEnabled` (`173-226`).
* `obs_toggle_window` (`1029-1053`) is separate: requires `NIRI_SOCKET`, runs
  `niri msg focused-window`, and either `focus-window-previous` or
  `niri msg action focus-window --id <id>` parsed from `niri msg windows`
  (`parse_niri_obs_window_id`, `942-961`); if no window matches, it spawns `obs`
  detached (fallback `flatpak run com.obsproject.Studio`).

**Side effects:** a persistent outbound WebSocket to the configured OBS endpoint (incl.
`replaces_id`-like automation of recordings/virtual camera), a `/proc` scan every backoff
when WS is down, and **launching a full OBS Studio process** when the toggle finds no
window (documented in `docs/features/obs-studio.md`).

## 5. Process manager (`actions/processes.rs`)

* `get_top_ram_processes` (`100-171`) reads `/proc/<pid>/statm` + `comm`, skips
  `pid <= 2` and RSS < 20 MB, computes % of `total_ram_mb`, sorts desc, truncates.
* `kill_process` (`174-222`): `parse_target_pid` (`74-97`, positive i32 only, rejects
  0/negatives/overflow → `kill()` can never hit a process group), rejects `pid <= 2`,
  rejects `std::process::id()`, reads `/proc/<pid>/comm`, rejects
  `CRITICAL_COMPONENTS` (case-insensitive exact match, `15-38`, `65-70`), then
  `libc::kill(pid, SIGTERM|SIGKILL)` based on `force`.

**Side effects:** signals to arbitrary user processes (by design, authenticated peer
only); `get_top_ram_processes` is read-only.

## 6. Screen share (`actions/screen_share.rs`)

* `ScreenShareService` owns one `ScreenShareController`
  (`state`, `config`, `state_watch`, `stop_tx`, `done_rx`) under a single mutex.
* `start_for_peer` (`561-810`):
  `try_begin_start` (`515-539`) rejects when `active` or state is `connecting|stopping`,
  validates options (`from_config_and_params`, `102-180`: `max_size` 0 or 360..=4096,
  `max_fps` 1..=120, bitrate 1..=50 Mbps, `new_display_spec` `WxH[/DPI]`) and sets state
  `connecting`; snapshot is published.
  → `wireless_adb.ensure_connected_serial(peer_ip, allow_remote_enable=false, …)`
  → `resolve_display_env()` (`352-413`): if not (live Wayland **and** live X11) it runs
  `systemctl --user show-environment` (2 s), allowlists only
  `WAYLAND_DISPLAY/DISPLAY/NIRI_SOCKET/XDG_SESSION_TYPE/XDG_CURRENT_DESKTOP/XDG_RUNTIME_DIR`
  (`238-251`), and falls back to scanning `$XDG_RUNTIME_DIR/wayland-*` and
  `/tmp/.X11-unix/X<n>` for **real sockets** (`267-317`, symlinks rejected).
  → builds argv with `build_scrcpy_args` (`200-235`), window title from the connected
  client name sanitised by `sanitize_window_title` (`184-197`: control chars stripped,
  48-char cap).
  → `scrcpy -s <serial> --window-title … [-m N | --new-display[=WxH/DPI]] --max-fps N
  -b kM [--no-audio] [-w] [-S] [-n]` with the resolved env, `kill_on_drop(true)`,
  stderr piped.
  → a background task tails up to 12 stderr lines, waits for exit or a `stop_rx`
  signal (SIGTERM → up to 2 s → SIGKILL via `send_sigterm`, `504-513`), then publishes
  `error` (with `select_scrcpy_error`, `418-432`) or `idle`.
* `stop()` (`812-832`): takes `stop_tx`/`done_rx`; **if `stop_tx` is `None` it returns
  "not active"** (FEAT-11/10); otherwise sets `state = "stopping"` (not published) and
  waits ≤ 4 s.
* `stop_and_disable_adb` (`834-867`): computes `was_active`, calls `stop()` if active,
  then **always** calls `disable_wireless_adb` (`929-951`) → per-IP
  `request_remote_disable` (or by-endpoint/by-serial fallbacks) (FEAT-01).
* `stop_and_power_off` (`869-922`, control socket `screen_off`): stops, resolves a
  device, `adb shell input keyevent 223` (`send_sleep_key`), disables wireless ADB.
* `shutdown()` (`924-926`) is called from `main.rs:1093-1095` on SIGINT/SIGTERM.

**Side effects:** `systemctl --user show-environment` (read-only), `scrcpy` process with a
desktop window, `adb` invocations, SIGTERM/SIGKILL to the child, state file + broadcast.

## 7. Wireless ADB (`actions/wireless_adb.rs`)

* `validate_endpoint` (`144-153`): normalises IPv4-mapped IPv6, rejects port 0 and any
  IP that is not loopback/private/link-local (`is_trusted_peer_ip`).
* Discovery (`541-638`): `adb mdns services` first, else a temporary `mdns-sd`
  `ServiceDaemon` browsing `_adb-tls-connect._tcp.local.` /
  `_adb-tls-pairing._tcp.local.` for 10 s / 15 s on a blocking thread; `adb devices` +
  `adb mdns services` are parsed into `MatchedAdbDevice { serial, endpoint }`
  (`183-336`, mDNS serials preferred, direct `ip:port` duplicates marked redundant).
* `pair_for_peer` (`683-758`): trusted-IP check, 6-digit code validation
  (`validate_pairing_code`, `164-171`), `try_begin_pair` guard, mDNS pairing port
  discovery, `adb pair <endpoint>` with the code on **stdin** (`build_pair_args`,
  `485-487`, `run_adb_command_with_stdin`, `431-483`), all output redacted with
  `redact_pairing_code` (`174-180`), then `connect_for_peer`.
* `connect_for_peer` (`818-1023`): already-connected short-circuit; publish
  `discovering`; mDNS ports; wait 500 ms to reuse an adb auto-connect; up to 2 attempts
  over candidate ports with retryable-error classification (`393-429`); `adb connect
  ip:port`; verify via `list_connected_for_peer`; disconnect redundant transports;
  publish `connected`.
* `disconnect_for_peer` (`1025-1052`): `adb disconnect <serial>` for every match.
* `handle_report` (`1055-1114`): phone reports `enabled`/`permission_granted`/`error`;
  latch + `Notify::notify_waiters`; publishes `permission_required`/`error`/`disconnected`.
* `request_remote_enable` (`1117-1224`): broadcasts `adb_wireless_set_enabled {true}` to
  **all** clients, waits ≤ 3 s for a report, then `connect_for_peer` under a 12 s timeout.
* `request_remote_disable` / `request_remote_disable_by_serial` (`1285-1316`):
  disconnect (IP-scoped or serial-scoped) + broadcast `adb_wireless_set_enabled {false}`.
* `get_state` (`765-816`) reconciles against `adb devices` on each call;
  `resolve_connected_device` (`1253-1282`) strictly requires an IP match when
  `peer_ip` is `Some`, otherwise falls back to the cached serial;
  `reconcile_client_disconnect` (`1320-1334`) only clears transient states.
* `send_sleep_key` (`643-651`): `adb -s <serial> shell input keyevent 223`.

**Side effects:** **the shared `adb` server** (`adb connect`/`disconnect` mutate the
user's device list and can disturb the user's own `adb`/Android Studio sessions),
temporary mDNS browsers, the phone's `adb_wifi_enabled` setting (via the Android app
receiving the broadcast event), state file + broadcast, `adb device` state.

## 8. Apps and desktop context (`actions/apps.rs`, `actions/context.rs`)

* `launch_browser` (`64-92`): `$BROWSER` → `gtk-launch <validated desktop id from
  xdg-settings>` → allowlisted candidates (firefox/chrome/chromium/brave), detached.
* `launch_terminal` (`94-122`): `$TERMINAL` → allowlist (foot/kitty/alacritty/…), detached.
* `lock_session` (`124-154`): `loginctl lock-session` (2 s) → detached
  hyprlock/swaylock/waylock.
* `validate_desktop_id` (`10-26`): `*.desktop`, ≤128 chars, `[A-Za-z0-9._-]`, no `..`.
* `context::is_desktop_app_open` (`31-51`): Niri IPC `"Windows"` query over
  `$NIRI_SOCKET` or the newest `niri.*.sock` in the runtime dir (250 ms timeout),
  authoritative when it answers; otherwise a blocking `/proc` scan matching `comm` and
  `argv[0]` basename with `.appimage` suffix stripped (`160-228`). Fails open.

**Side effects:** desktop application launches (browser, terminal, OBS, screen locker),
`xdg-settings`/`loginctl` calls, Niri IPC socket connections, `/proc` reads.

## 9. Complete side-effect inventory

| Kind | What the module does |
|---|---|
| **Child processes** | `ffmpeg` (camera), `wl-paste --watch` (long-lived, supervised by nobody), short-lived `mconnect clip-hook`, `wl-copy`/`xclip`/`wl-paste`, `which` (per availability probe), `scrcpy`, many `adb …` invocations, `systemctl --user show-environment`, `niri msg …`, `loginctl lock-session`, `xdg-settings`, detached `obs`/`flatpak`/browser/terminal/locker |
| **Files & permissions** | `$XDG_RUNTIME_DIR/mconnect-clipboard.sock` (0600), `$XDG_RUNTIME_DIR/mconnect-clipboard/` (0700) with `<uuid>.part` (0600, deleted on drop/teardown/startup), `$XDG_RUNTIME_DIR/mconnect-state.json` (0600: clipboard snippet, camera/screen-share/wireless-adb state, connected client), `~/.config/deck/config.toml` (rewritten when the user clicks *Mute App*) |
| **Sockets** | listening TCP `0.0.0.0:8766` for the camera stream (30 s window), streaming TCP client to the OBS WebSocket URL, D-Bus session-bus connection, UDS server for the clipboard hook, Niri IPC client socket |
| **Network** | OBS WebSocket (configurable host/port, `ws://` by default), mDNS browse (`_adb-tls-connect._tcp`, `_adb-tls-pairing._tcp`), `adb connect` to discovered LAN ports, camera ingest TCP accept from LAN |
| **User desktop** | desktop clipboard writes (`wl-copy`/`xclip`), desktop notifications (`Notify`/`CloseNotification`), notification *actions* that mutate `config.toml`, `scrcpy` window, focus changes via Niri, `obs` launch, browser/terminal launch, session lock, `adb` device table mutation, phone Wireless Debugging toggled through the phone app |

---

# (b) Findings

> All POC commands below are relative to
> `$SCRATCH/modules/linux-features` where
> `$SCRATCH=/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad`.
> The crate POCs are run with:
>
> ```bash
> cd $SCRATCH/poc-crate
> CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect poc_tests:: -- --nocapture --test-threads=1
> ```
>
> and were last captured in `$SCRATCH/poc-run.log`
> (`test result: ok. 11 passed; 0 failed`).

---

## FEAT-01 — `screen_share_stop` silently disables Wireless Debugging and disconnects every ADB transport, even when no screen share was active

* **Severity:** High
* **Type:** bug / security (hidden side effect, destructive collateral)
* **Location:** `linux/mconnect/src/actions/mod.rs:143-147` → `linux/mconnect/src/actions/screen_share.rs:834-867` (`disable_wireless_adb` at `929-951`) → `linux/mconnect/src/actions/wireless_adb.rs:1285-1289`, `1025-1052`, `113-132`
* **Flow context:** phone sends `screen_share_stop` (e.g. the "Screen" toggle tile in `docs/features/macro-tiles.md:17`, or a "stop" pressed after the scrcpy window was closed manually) → `execute_action_for_peer` → `ScreenShareService::stop_and_disable_adb(peer_ip, …)`. The CLI path `mconnect screen stop` (control action `screen_stop`, `main.rs:849` → `server/control.rs:319-329`) reaches the same function.
* **Description:** `stop_and_disable_adb` computes `was_active = ctrl.state.active || ctrl.stop_tx.is_some()` (`843`) and only guards `self.stop()` with it. `disable_wireless_adb(...)` is called **unconditionally** (`853-860`). `disable_wireless_adb` → `adb.request_remote_disable(ip)` → `disconnect_for_peer(ip)` (runs `adb disconnect` on **every** wireless transport that resolves to that IP, including transports the daemon did not create) plus `send_set_enabled_event(false)`, which broadcasts `adb_wireless_set_enabled {enabled:false}` to **every** authenticated client, so the Android app turns `adb_wifi_enabled` (Wireless Debugging) off on the phone. The action is therefore not idempotent: pressing "stop screen share" when nothing is being shared still kills the user's `adb` session and flips the phone's Wireless Debugging toggle off, and the reply (`"Screen sharing was not active; wireless debugging disabled"`) only hints at it after the fact. `docs/daemon.md:97` documents the ADB disable only for `mconnect screen off` ("`off` stops sharing, sends power keyevent, and disables wireless ADB") and says nothing about `stop` / `screen_share_stop` doing the same.
* **POC (reproduced, live against real code with a fake `adb` on PATH):**

  ```bash
  cd $SCRATCH/poc-crate
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat01_screen_share_stop_kills_adb_when_nothing_active -- --nocapture --test-threads=1
  ```

  Observed (`$SCRATCH/poc-run.log`):

  ```
  screen_share state before: {"active":false,"serial":null,"endpoint":null,"pid":null,"state":"idle","message":null}
  stop_and_disable_adb -> Ok("Screen sharing was not active; wireless debugging disabled")
  --- fake adb invocations ---
  devices
  disconnect 192.168.29.40:41235
  client A received: Ok("{\"type\":\"event\",\"payload\":{\"data\":{\"enabled\":false},\"event_type\":\"adb_wireless_set_enabled\"}}")
  client B received: Ok("{\"type\":\"event\",\"payload\":{\"data\":{\"enabled\":false},\"event_type\":\"adb_wireless_set_enabled\"}}")
  ```

  (Screen share state was `idle`; `adb disconnect` was still issued and *both* subscribed sessions received the "disable wireless debugging" event.)
* **Root cause:** the "stop" path couples screen-share teardown with a destructive phone-side toggle without checking whether a session existed, and the disable event is broadcast rather than addressed to the originating peer.
* **Impact:** any paired phone (or a stale tile tap) can silently turn off Wireless Debugging on the phone and break unrelated `adb` usage (user's own `adb shell`, Android Studio, another MConnect client's session). With two paired phones, phone A's "stop" flips phone B's Wireless Debugging.
* **Suggested fix:** make the ADB disable explicit and conditional — e.g. only call `disable_wireless_adb` when `was_active` is true, or split `screen_share_stop` (stop scrcpy only) from an explicit `screen_share_stop_and_disable_adb` action, and return `"Screen sharing is not active"` without touching ADB when `was_active == false`. Address `adb_wireless_set_enabled` to the peer that owns the session (per-session sender) instead of broadcasting.
* **Confidence:** High (code path read end-to-end; live POC).

---

## FEAT-02 — An active scrcpy screen-share session survives the last client disconnect (no teardown)

* **Severity:** Medium
* **Type:** bug (privacy / cleanup-teardown gap)
* **Location:** `linux/mconnect/src/server/session.rs:59-72` (teardown block) vs `linux/mconnect/src/actions/screen_share.rs` (no `reconcile_client_disconnect`), `camera.rs:314-320` for contrast
* **Flow context:** last authenticated WebSocket session ends (`set_client_disconnected` returns `true`) → session.rs calls `audio_bridge.reconcile_client_disconnect`, `clipboard.reconcile_last_client_disconnect`, `discord.reconcile_client_disconnect`, `camera.reconcile_client_disconnect`, `notifications.reconcile_client_disconnect`, `wireless_adb.reconcile_client_disconnect` — **`screen_share` is absent**.
* **Description:** every other phone-scoped subsystem has a last-client teardown hook, including the virtual camera (`camera.rs:314-320`) and the phone mic/VC recorder. `ScreenShareService` has none, and `wireless_adb.reconcile_client_disconnect` deliberately leaves ADB transports up (`wireless_adb.rs:1318-1334`). Consequently, when the phone disconnects (or the app is killed, or the WS drops), the desktop `scrcpy` window keeps capturing and displaying the phone screen, `screen_share` state stays `active: true` in the runtime state file and to the UI, and the only way to stop it is the manual `toolbar`/CLI path. There is no user-visible indication that the controlling phone is gone.
* **POC (reproduced, live against real code with fake `adb`/`systemctl`/`scrcpy` on PATH):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat09_screen_share_not_torn_down_on_client_disconnect -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  start_for_peer -> Ok("Sharing screen from 192.168.29.40:41235")
  screen_share state after start: ScreenShareState { active: true, serial: Some("192.168.29.40:41235"), endpoint: Some("192.168.29.40:41235"), pid: Some(487951), state: "active", ... }
  was_last_client = true
  screen_share state after last-client teardown: ScreenShareState { active: true, serial: Some("192.168.29.40:41235"), endpoint: Some("192.168.29.40:41235"), pid: Some(487951), state: "active", ... }
  fake scrcpy pid 487951 still alive after client disconnect: true
  stop() -> Ok("Screen sharing stopped")
  fake scrcpy alive after explicit stop: false
  ```

  (The POC runs the exact teardown block of `session.rs:60-71` and shows both the state and the child process surviving; an explicit `stop()` does reap it.)
* **Root cause:** missing `reconcile_client_disconnect` for `ScreenShareService` (and no wiring in `session.rs`).
* **Impact:** unrequested, unbounded continuation of phone screen capture/display after the initiating client is gone; stale `screen_share.active` telemetry; an orphan window the user must close manually.
* **Suggested fix:** add `ScreenShareService::reconcile_client_disconnect(&runtime)` calling `self.stop()` (optionally only when the disconnected session was the one that started it) and call it in the `was_last_client` block; mirror the `camera` design.
* **Confidence:** High.

---

## FEAT-03 — Camera ingest accept loop can be starved by any LAN host (no auth required, no attempt limit, single global deadline)

* **Severity:** Medium
* **Type:** security (unauthenticated DoS) / edge case
* **Location:** `linux/mconnect/src/actions/camera.rs:564-684` (deadline at `576`, sequential accept/auth at `583-664`, per-attempt `continue`s at `599-641`, `661-663`), listener bind at `141-148` with `bind_address` from `server/mod.rs:148-152`
* **Flow context:** `camera_start` opens a LAN-wide TCP listener and runs `run_ingest_loop` until the phone authenticates and streams.
* **Description:** the accept/handshake/auth sequence is **strictly sequential** inside one task, the overall budget is a single `deadline = now + 30 s` computed once, and every failure path (`untrusted IP`, TLS timeout, auth read timeout, oversized line, wrong token) just `continue`s with no backoff, no per-IP accounting and no penalty. A peer on any private/link-local network (`is_trusted_peer_ip`) can therefore open a handful of TCP connections and never send a newline; each one blocks the loop for `CAMERA_AUTH_TIMEOUT = 5 s` (or `CAMERA_HANDSHAKE_TIMEOUT = 5 s` for TLS), so ≈6 sockets burn the entire 30 s window. The loop then returns `Err("Camera stream accept timed out")`, `cleanup_worker_if_current` kills `ffmpeg`, and the phone — even with a valid token — can never deliver the stream. Because the deadline is checked only when `accept()` is pending, any connection already queued still wins, which is exactly why a slowloris (rather than plain connect-flood) is effective.
* **POC (simulated, deterministic, scaled replica of the loop structure — the real loop needs `/dev/video10` + `ffmpeg`):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat07_camera_slowloris_burns_global_accept_deadline -- --nocapture --test-threads=1
  ```

  The simulation scales `CAMERA_ACCEPT_TIMEOUT 30 s → 300 ms` and `CAMERA_AUTH_TIMEOUT 5 s → 50 ms` and reproduces `timeout_at(deadline, accept)` + `timeout(AUTH_TIMEOUT, read)` + `continue` exactly. Observed:

  ```
  legit connect after deadline: Err(Os { code: 111, kind: ConnectionRefused, message: "Connection refused" })
  server handled 8 connections; legit client authenticated: false
  ```

* **Root cause:** unbounded sequential per-connection work under a single global deadline, no unauthenticated-attempt accounting, no handshake concurrency/queue.
* **Impact:** any LAN host can reliably prevent virtual-camera streaming (and causes the daemon to spawn/kill `ffmpeg` repeatedly if the user retries). Also, bad-token peers are answered with `ERROR: Invalid token` and allowed to retry forever.
* **Suggested fix:** bound the number of unauthenticated attempts per IP (and total) before aborting, apply a short per-connection budget (e.g. 2 s) with exponential backoff or `sleep` after failures, serve handshakes concurrently (spawn per connection with a per-connection auth timeout and a global "first authenticated stream wins"), and reset/extend the accept deadline only for connections that make progress.
* **Confidence:** High for the code-based reasoning; POC is a scaled structural simulation (labelled).

---

## FEAT-04 — `clipboard_get` text path has no size cap (documented `max_size_bytes` ignored, unbounded buffering)

* **Severity:** Medium
* **Type:** bug / security (resource exhaustion) / size-limit gap
* **Location:** `linux/mconnect/src/actions/clipboard.rs:416-428` (`wl-paste -n` via `Command::output()`), `431-446` (`xclip -selection clipboard -o` via `Command::output()`), caller `server/session.rs:455-474`
* **Flow context:** phone sends `clipboard_get` → `get_clipboard_data_for_session(session_id, &state.config.clipboard)`.
* **Description:** the *push* direction (hook) carefully caps text with `read_bounded_bytes(..., max_text_bytes)` (`922-926`) and `read_uds_frame` caps at `max_size_bytes` (`605-609`). The *pull* direction does not: for a text clipboard it calls `Command::new("wl-paste").arg("-n").output()` (and the same for `xclip`), which buffers **all** of stdout into memory and then embeds it in the JSON reply with no length check against `cfg.max_size_bytes`. Only the 800 ms timeout bounds it, and the daemon's outbound WebSocket message has no size limit either (the frame limits in `session.rs:28-39` are for *incoming* frames).
* **POC (reproduced, live with a fake `wl-paste` that emits 4 MiB):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat03_clipboard_get_text_is_unbounded -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  which wl-paste -> Ok(ExitStatus(unix_wait_status(0)))
  wl-paste -n bytes -> Ok((true, 4194304))
  configured clipboard.max_size_bytes = 1048576
  clipboard_get returned 4194304 bytes of text (cap = 1048576 bytes)
  ```

* **Root cause:** the pull path was written before/independently of the bounded-read helpers and never compares against `ClipboardConfig::max_size_bytes`.
* **Impact:** an authenticated phone can repeatedly pull an arbitrarily large desktop selection, causing multi-hundred-MB allocations in the daemon (bounded only by 800 ms of pipe throughput), huge outbound JSON frames and client-side failures; the documented `max_size_bytes` contract ("Clipboard payload exceeds maximum size" in `docs/features/clipboard.md`) is silently violated in this direction.
* **Suggested fix:** replace `.output()` with `spawn` + `read_bounded_bytes(stdout, cfg.max_size_bytes)` (as `read_wayland_text_bytes` already does), return a clear error when the cap is exceeded, and apply the same to the `xclip` branch and to image metadata.
* **Confidence:** High (live POC).

---

## FEAT-05 — `clipboard_set` mutates echo-suppression and runtime clipboard state *before* applying; a failed set still poisons desktop state and persists the text

* **Severity:** Medium
* **Type:** bug (stale state / hidden side effect)
* **Location:** `linux/mconnect/src/actions/clipboard.rs:141-150` (state mutation), `152-170` (setter + error return), `632-637` (suppression predicate), `runtime_state.rs:367-382` (`set_clipboard_snippet` → `mconnect-state.json`)
* **Flow context:** phone sends `clipboard_set` → `set_clipboard_with_limit` (`server/session.rs:408-428`).
* **Description:** `set_clipboard_with_limit` records `last_set_hash`, `suppress_until`, `last_desktop_hash` and `last_desktop_text`, and calls `runtime.set_clipboard_snippet(text)`, **before** attempting `wl-copy`/`xclip`. If the setter is unavailable or fails (no `wl-clipboard` installed, daemon started outside the Wayland session, `wl-copy` exits non-zero, 2 s timeout), the function returns `Err` — but the daemon now believes the desktop clipboard holds that text, and the text has been written into `$XDG_RUNTIME_DIR/mconnect-state.json`. Two consequences: (1) the next genuine desktop copy of that exact text is dropped as an "echo" because `state.last_desktop_hash == hash` is an unconditional suppress condition (`632-634`); (2) a later `clipboard_get` returns the phone's own text as the desktop clipboard (see FEAT-06).
* **POC (reproduced, live; `PATH` contains only a fake `which`, so `wl-copy`/`xclip`/`wl-paste` are "not installed"):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat02_clipboard_set_failure_still_poisons_desktop_state -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  set_clipboard_with_limit -> Err("Neither wl-copy nor xclip is available on host system")
  runtime snapshot last_clipboard_snippet = Some("PHONE-SECRET-TOP-LEVEL-42")
  state file contains phone text: true
  clipboard_get (no desktop reader available) -> {"text":"PHONE-SECRET-TOP-LEVEL-42","timestamp":1798343055079}
  ```

* **Root cause:** optimistic state update before the side effect; error is returned but state is not rolled back.
* **Impact:** the daemon reports and persists a clipboard state that never reached the desktop; desktop→phone sync silently drops the first re-copy of that text; if the setter is permanently broken the daemon's cached "desktop clipboard" is just the last phone text, which the phone then reads back as if it were the user's desktop clipboard (confusing and mildly privacy-leaking between devices).
* **Suggested fix:** apply the setter first; only on `Ok(())` update `last_set_hash`/`suppress_until`/`last_desktop_*` and call `runtime.set_clipboard_snippet`. On failure, leave state untouched and return the error.
* **Confidence:** High (live POC).

---

## FEAT-06 — `clipboard_get` silently falls back to stale cached text

* **Severity:** Low
* **Type:** bug (silent fallback / stale state)
* **Location:** `linux/mconnect/src/actions/clipboard.rs:448-452`
* **Flow context:** `get_clipboard_data_for_session` when neither `wl-paste` nor `xclip` produced a usable result.
* **Description:** if `wl-paste` is absent, or `wl-paste --list-types` yields only unsupported types (e.g. `text/html`, `text/uri-list` from a file manager), or `wl-paste -n` exits non-zero, and `xclip` is unavailable/failing, the function returns `Ok({"text": state.last_desktop_text})` — the last value the daemon happened to cache — with `success: true`. The caller cannot distinguish "this is the current desktop clipboard" from "this is a stale cache". No warning is logged.
* **POC:** same test as FEAT-05 (the fallback is what produced `{"text":"PHONE-SECRET-TOP-LEVEL-42"}` in the observed output above; `wl-paste`/`xclip` were unavailable so the response came from `last_desktop_text`).
* **Root cause:** fallback to in-memory cache with no staleness marker and no error.
* **Impact:** the phone displays/pastes stale content as if it were the current desktop clipboard; a user may paste something unexpected.
* **Suggested fix:** return an explicit error or a `"stale": true` / `"source": "cache"` marker (and log at `debug!`), or only return the cache when the last desktop hash was observed recently.
* **Confidence:** High.

---

## FEAT-07 — `[clipboard].filter_sensitive` is a dead configuration knob

* **Severity:** Low
* **Type:** bug (silent no-op config) / security-expectation mismatch
* **Location:** `linux/mconnect/src/config.rs:315-329` (`filter_sensitive`), `355-364` (default `true`); never read — `clipboard_image.rs:65-90` hardcodes the sensitive scan; `docs/features/clipboard.md:90` documents the knob in the config example
* **Flow context:** all clipboard read paths (`select_first_supported_mime`, `send_clip_hook_with_limits`, `get_clipboard_data_for_session`).
* **Description:** `ClipboardConfig::filter_sensitive` is defined, defaulted, documented in `docs/features/clipboard.md` and even surfaced in the Android settings description, but a repository-wide grep shows **no reader** (`grep -rn filter_sensitive linux/mconnect/src` → only the struct field, its default fn and the `Default` impl). `select_first_supported_mime` always returns `SelectedMime::Sensitive` for password-manager hints.
* **POC (reproduced, live):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat04_filter_sensitive_false_has_no_effect -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  clipboard.filter_sensitive = false
  clipboard_get with filter_sensitive=false -> Err("Clipboard contains sensitive data (e.g. password manager)")
  ```

* **Root cause:** config field added without wiring it into the selection logic (or left over after the filter became unconditional).
* **Impact:** users who deliberately disable sensitive filtering still get nothing; conversely the field gives a false sense of configurability in audits. (Security-wise the hardcoded filter is the safer default, so the fix should probably be documentation + validation warning rather than honouring `false`.)
* **Suggested fix:** either drop the field (and its docs/UI) or honour it by threading it into `select_first_supported_mime` / the hook; warn at startup when `filter_sensitive = false` is ignored.
* **Confidence:** High.

---

## FEAT-08 — `wl-paste --watch` clipboard watcher is never monitored or restarted; its death silently disables desktop→phone clipboard sync

* **Severity:** Low
* **Type:** bug (stale state / silent failure / cleanup gap)
* **Location:** `linux/mconnect/src/actions/clipboard.rs:551-592` (`let watcher_child = …`), `594-707` (supervisor loop never checks the child), stdin/stdout/stderr all `null` (`572-578`)
* **Flow context:** `run_supervisor` spawns the watcher once at startup (`main.rs:1030-1041`).
* **Description:** the `Child` is bound to a local (`#[allow(unused_variables)] let watcher_child = …`) and is never polled, waited on, or restarted. `kill_on_drop(true)` only ensures cleanup when the supervisor itself ends. If `wl-paste --watch` exits (Wayland session restart, compositor crash, `wl-clipboard` package upgraded, `wl-paste` receiving SIGPIPE, an OOM kill), the supervisor keeps accepting on the UDS and serving the socket, but nothing ever produces events again — desktop→phone clipboard sync is dead until the daemon is restarted, with zero log output (the watcher's stderr is `/dev/null`).
* **POC (reproduced, live with a fake `wl-paste --watch` that exits immediately):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat05_clipboard_watcher_death_is_silent -- --nocapture --test-threads=1
  ```

  Observed (fixture watcher logs one line then `exit 0`, 1.5 s watch window):

  ```
  watcher spawn count after 1.5s with an exiting watcher: 1
  supervisor task still alive (accepting UDS): true
  clipboard socket: true
  ```

* **Root cause:** fire-and-forget child process; no supervision loop or exit-status handling.
* **Impact:** silent, permanent loss of one half of clipboard sync; users see "desktop copy doesn't sync" (the failure mode table in `docs/features/clipboard.md` blames a missing binary) with no log evidence.
* **Suggested fix:** supervise the watcher — `tokio::select!` on `watcher_child.wait()` alongside `listener.accept()` (or a watchdog task) and respawn with backoff, logging at `warn!`; capture stderr to a bounded tail for diagnostics.
* **Confidence:** High.

---

## FEAT-09 — `wss://` OBS URLs pass validation and are recommended, but the build has no TLS support for WebSocket

* **Severity:** Low
* **Type:** bug (validation vs. capability mismatch) / silent fallback
* **Location:** `linux/mconnect/src/actions/obs.rs:111-123` (`validate_url`, `is_non_loopback_plaintext` warning) → `config.rs:88-125` → `obs.rs:444-455` (`connect_async(url)`); dependency `linux/mconnect/Cargo.toml` (`tokio-tungstenite = "0.26"`, default features) and `Cargo.lock` (tungstenite 0.26.2 depends only on `bytes, data-encoding, http, httparse, log, rand, sha1, thiserror, utf-8` — no TLS backend)
* **Flow context:** `[obs].websocket_url` configuration → supervisor connect loop.
* **Description:** `ObsConfig::validate_url` accepts `wss://…`, and `is_non_loopback_plaintext` explicitly warns "consider wss://" for non-loopback hosts (`obs.rs:118-123`, documented in `docs/features/obs-studio.md`). But `tokio-tungstenite` is compiled without `native-tls`/`rustls-tls-*`, so every connection attempt fails with `UrlError::TlsFeatureNotEnabled` (`tungstenite-0.26.2/src/client.rs:57`, `src/tls.rs:168`). The supervisor then retries forever with a 2 s→30 s backoff, logging only `Could not connect to OBS WebSocket (wss://…): URL error: TLS support not compiled in`, and the user cannot tell config from bug.
* **POC (reproduced, live):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat06_obs_wss_url_is_accepted_but_unusable -- --nocapture --test-threads=1
  ```

  Observed (a local listener accepts TCP so the failure is the TLS layer, not connectivity):

  ```
  validate_url() = Ok(())
  is_non_loopback_plaintext() = false
  connect_async(wss://127.0.0.1:38065/) -> URL error: TLS support not compiled in
  ```

* **Root cause:** the TLS feature set of `tokio-tungstenite` was never enabled, while config validation and the security warning assume it exists.
* **Impact:** `wss://` is a dead option; users who follow the daemon's own advice silently lose OBS integration; the log message is retried indefinitely.
* **Suggested fix:** either enable a TLS backend (e.g. `tokio-tungstenite` features `rustls-tls-native-roots`, reusing the already-vendored `tokio-rustls`/`rustls-pki-types`) and pin/verify the server certificate, or reject `wss://` in `validate_url` with an explicit "not supported in this build" message (fail fast instead of looping).
* **Confidence:** High (live POC + lockfile evidence).

---

## FEAT-10 — OBS window toggle misidentifies non-OBS windows by substring matching

* **Severity:** Low
* **Type:** bug (fragile external-output parsing / wrong window focused)
* **Location:** `linux/mconnect/src/actions/obs.rs:942-961` (`parse_niri_obs_window_id`), `1036-1037` (focused predicate), `1044-1052` (call site)
* **Flow context:** `obs_toggle_window` action → `niri msg focused-window` / `niri msg windows`.
* **Description:** both the focused-window check and the window-id search use plain substring matching:
  `line.contains("com.obsproject.Studio") || line.contains("Title: \"OBS ")`.
  Any window whose *title* starts with `OBS ` (a browser tab "OBS Studio docs - Mozilla Firefox", a document viewer, a terminal) or whose title merely contains `com.obsproject.Studio` (e.g. a terminal running `flatpak install com.obsproject.Studio`) is treated as Obs. Consequences: when such a window is focused the daemon runs `focus-window-previous` ("Toggled OBS to background") instead of focusing/launching OBS; when it is not focused the daemon focuses the wrong window with `--id`.
* **POC (reproduced, standalone, code copied verbatim):**

  ```bash
  cd $SCRATCH/pocs && rustc --edition 2021 -o obs_niri_misdetect obs_niri_misdetect.rs && ./obs_niri_misdetect
  ```

  Observed:

  ```
  parse_niri_obs_window_id -> Some("12")
  => toggle_obs_window would run: niri msg action focus-window --id 12
  is_obs_focused(browser focused window) = true
  => toggle_obs_window would run: niri msg action focus-window-previous
  parse_niri_obs_window_id (terminal title mentions flatpak id) -> Some("7")
  ```

* **Root cause:** matching on the human-readable title line instead of only the compositor's `App ID:` field, and without anchoring the `"OBS "` title prefix.
* **Impact:** wrong window focused / OBS never brought forward; also can steal focus from whatever the user is doing.
* **Suggested fix:** only match the `App ID:` line against a strict allowlist (`com.obsproject.Studio`, `obs`, `obs-studio`), and if a title heuristic is kept, anchor it to `Title: "OBS ` **and** prefer the App ID line; parse the niri output structurally (indentation-aware) instead of substring search.
* **Confidence:** High.

---

## FEAT-11 — `screen_share` `stop()` is a silent no-op while a start is in flight ("connecting")

* **Severity:** Low
* **Type:** edge case / race (double start-stop, stale state)
* **Location:** `linux/mconnect/src/actions/screen_share.rs:515-539` (`try_begin_start` sets `state = "connecting"`), `687-691` (`stop_tx`/`done_rx` only installed *after* the process spawns), `812-832` (`stop()` returns "not active" when `stop_tx` is `None`), `843` (`was_active` ignores `connecting`)
* **Flow context:** `screen_share_start` blocks for up to ~10 s in `wireless_adb` mDNS discovery + `systemctl` env resolution before `scrcpy` is spawned.
* **Description:** while `start_for_peer` is in its discovery phase, `ctrl.state.state == "connecting"` but `stop_tx` is still `None`. A concurrent `screen_share_stop` therefore takes the `stop_tx.is_none()` early return, answers `Ok("Screen sharing is not active")`, leaves the state as `connecting`, and the in-flight start continues to spawn `scrcpy` and publish `active` — i.e. the user's Stop is ignored and a window appears afterwards. Worse, `stop_and_disable_adb` also computes `was_active = false` in that window, so it disables wireless ADB / disconnects transports underneath the session that is still being established.
* **POC (simulated: the three relevant code fragments copied verbatim into a state-machine harness):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat08_stop_during_connecting_is_ignored -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  after start_for_peer began: state="connecting" stop_tx=None
  stop() during 'connecting' -> "Screen sharing is not active"
  stop_and_disable_adb sees was_active=false -> disables wireless ADB
  state after stop(): "connecting" (start_for_peer still running, will publish 'active')
  ```

* **Root cause:** the stop channel is only registered after the child is spawned, and `connecting` is not treated as "active" by `stop()`/`was_active`.
* **Impact:** lost stop requests; a stray scrcpy window after the user stopped; ADB torn down mid-start (surfacing as a spawn/connect error in the same flow).
* **Suggested fix:** install a cancellation token (or `stop_tx`/`done_rx`) **before** the discovery awaits, check it after each await inside `start_for_peer` and abort before spawning, and include `state.state == "connecting"` in `was_active`/`stop()` handling.
* **Confidence:** High for the logic; POC is a verbatim-logic simulation (labelled).

---

## FEAT-12 — Notifications: D-Bus calls have no timeout and the bus mutex is held across `await`, so a wedged notification daemon stalls the whole WebSocket session

* **Severity:** Low
* **Type:** bug (missing timeout / lock held across await) / DoS
* **Location:** `linux/mconnect/src/actions/notifications.rs:73-83` (`get_or_connect_session_bus` holds `dbus_conn` guard across `zbus::Connection::session().await`), `90-102` (`get_notifications_proxy`), `445-457` (`proxy.notify(...).await`), `491-495`, `573-584`; called inline from `server/session.rs:311` (`handle_command(...).await` inside a `tokio::select!` branch body)
* **Flow context:** `notification_post` / `notification_remove` / pairing notification.
* **Description:** nothing bounds the D-Bus round trips — `Notify`, `CloseNotification`, and connection establishment all await without `tokio::time::timeout`, and zbus has no default method-call timeout. Because `handle_command` is awaited *inside* the session's `select!` branch body, the session loop stops being polled while the D-Bus call is pending: the 50 s WS idle timeout does not fire, incoming frames are not read, and events are not flushed. Any caller that needs the bus connection also blocks on `dbus_conn.lock().await`, so the pairing notification used during `pair_request` (which itself has a `pairing_timeout_secs` deadline only around the *decision* future, not around `spawn_pairing_notification`) queues behind it.
* **POC:** **static-only** — a live proof requires a session D-Bus daemon with a notification service that answers the `Notify` call and then never returns, and the obvious alternative (a fake `DBUS_SESSION_BUS_ADDRESS` peer) would still require standing up a bus implementation; more importantly, driving the real code path against the user's session bus could pop or wedge real desktop notifications, which this audit must not do. Reason: "would touch the user's desktop/D-Bus". Evidence: `grep -n "tokio::time::timeout" linux/mconnect/src/actions/notifications.rs` returns **no matches** (every `timeout` identifier in the file is the notification daemon's `expire_timeout`/`timeout_ms` value, e.g. lines `37`, `454`, `571`); the only `await`-bounding construct is the reconnect backoff `tokio::time::sleep(backoff)` at `199`.
* **Root cause:** no per-call deadlines and a mutex guarding a fallible/blocking handshake.
* **Impact:** a hung or slow notification daemon (common during desktop startup/shutdown, or with a misbehaving daemon) can park an authenticated phone session indefinitely and serialise all notification work.
* **Suggested fix:** wrap every D-Bus `await` in a short `tokio::time::timeout` (e.g. 2 s) and map the timeout to an error; do not hold the `dbus_conn` guard across `Connection::session().await` (use a `OnceCell`/`Notify`, or build the connection outside the lock and store it best-effort).
* **Confidence:** High on the code structure; runtime impact not reproduced.

---

## FEAT-13 — `apps::lock_session` (and launcher actions) report success based only on spawn

* **Severity:** Low
* **Type:** bug (error swallowing / false success)
* **Location:** `linux/mconnect/src/actions/apps.rs:124-154` (`lock_session`), `28-41` (`spawn_detached`), `64-92`, `94-122`
* **Flow context:** `system_lock`, `app_launch_browser`, `app_launch_terminal` actions.
* **Description:** after `loginctl lock-session` fails, `lock_session` iterates the locker allowlist and calls `spawn_detached(locker, &[])`, which returns `Ok` as soon as `posix_spawn` succeeds and never looks at the exit status. A locker that exists but cannot lock (no DRM/seat, wrong session, already-locked, immediately exits 1) still yields `Ok("Session locked")`. `launch_browser`/`launch_terminal` have the same "spawn == success" semantics, so `app_launch_*` can report "Launched firefox" for a binary that dies instantly.
* **POC (reproduced, live with fake `loginctl` exiting 1 and a fake `hyprlock` exiting 1 on PATH):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat10_lock_session_false_success -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  lock_session() -> Ok("Session locked")
  launch_browser() with no browser -> Err("No compatible web browser found")
  ```

* **Root cause:** detached spawn result treated as the operation result.
* **Impact:** the phone UI shows "Session locked" while the desktop is unlocked (security-relevant false positive for the most security-sensitive action in the module); same for launcher actions.
* **Suggested fix:** for `lock_session`, wait briefly (e.g. 500 ms) and report failure if the locker exited with a non-zero status (or verify the lock via `loginctl show-session`/a Wayland lock state); keep detached for the launchers but surface an early non-zero exit within a short grace window.
* **Confidence:** High.

---

## FEAT-14 — `validate_adb_serial` is not applied on the disconnect paths

* **Severity:** Low
* **Type:** security (inconsistent argument validation) / hardening
* **Location:** `linux/mconnect/src/actions/wireless_adb.rs:1030-1034` (`disconnect_for_peer` → `adb disconnect <dev.serial>`), `1006-1009` (redundant serials), vs. `643-666` (`send_sleep_key` and `request_remote_disable_by_serial` *do* call `validate_adb_serial` at `644`, `1294`)
* **Flow context:** `adb_wireless_disconnect` action / `request_remote_disable` / `stop_and_disable_adb`.
* **Description:** serials parsed from `adb devices` + `adb mdns services` are passed to `Command::new("adb").args(["disconnect", serial])` without the `validate_adb_serial` check that the codebase applies elsewhere. A serial starting with `-` (which the mDNS instance name is attacker-influenceable: any LAN peer can advertise `_adb-tls-connect._tcp` with an instance name of its choosing and an address equal to the phone's IP) is passed as an `adb` option rather than a serial. There is no shell involved, so this is option-confusion/robustness, not command injection — but it is exactly the class the helper was written for.
* **POC (reproduced, live with a fake `adb` emitting such a fixture):**

  ```bash
  CARGO_TARGET_DIR=../target cargo test --offline --bin mconnect \
      poc_tests::poc_feat11_adb_disconnect_without_serial_validation -- --nocapture --test-threads=1
  ```

  Observed:

  ```
  validate_adb_serial("-evil._adb-tls-connect._tcp") = Some("Invalid ADB device serial")
  disconnect_for_peer -> Ok("Disconnected 192.168.29.40:41235")
  --- fake adb invocations ---
  devices
  mdns services
  disconnect -evil._adb-tls-connect._tcp
  ```

  (The helper correctly rejects the serial, yet `disconnect_for_peer` happily forwards it to `adb`.)
* **Root cause:** `validate_adb_serial` introduced later and only wired into two of the four `adb` command sites.
* **Impact:** option confusion / unexpected `adb` errors, plus inconsistency that will bite when `adb` gains flags; a malicious LAN mDNS advertisement can make the daemon invoke `adb` with attacker-chosen leading-dash arguments.
* **Suggested fix:** route every serial through `validate_adb_serial` in `parse_adb_device_line`/`parse_all_adb_devices_with_mdns` (drop non-conforming serials) so all call sites are safe by construction.
* **Confidence:** High.

---

## FEAT-15 — Wireless ADB: report latch and state are global and not bound to the reporting peer

* **Severity:** Low
* **Type:** security (cross-client trust) / stale state
* **Location:** `linux/mconnect/src/actions/wireless_adb.rs:1055-1114` (`handle_report`), `42-52` (`WirelessAdbController` — single `state`, `connected_serial`, `last_report_*`), `113-132` (broadcast event), `mod.rs:127`
* **Flow context:** `adb_wireless_report` action (phone → daemon), `request_remote_enable` (daemon → phone).
* **Description:** the controller holds a single global state and a single report latch. `handle_report` accepts `enabled`/`permission_granted`/`error` from **any** authenticated client without checking which session/peer the report belongs to, then publishes global state (`permission_required`, `error`, `disconnected`) and notifies any in-flight `request_remote_enable` wait (`report_notify`). With two paired phones, phone B can overwrite phone A's report latch, make A's `request_remote_enable` believe permission was denied, and flip the shared UI state. Likewise `adb_wireless_set_enabled` is broadcast to every client (FEAT-01) and `connected_serial`/`get_state(None)` return whichever device connected last.
* **POC:** **static-only** — reproducing the cross-client effect requires two authenticated mTLS sessions and a live phone-side reporter; the code path is unambiguous (`handle_report` reads only `params`, never the caller session id; `send_set_enabled_event` uses `broadcast::Sender`). A partial runtime demonstration of the broadcast behaviour is in the FEAT-01 POC (both subscribers received the event).
* **Root cause:** single-device assumption baked into a service that accepts multiple authenticated sessions (`runtime_state.rs` tracks a `clients` map).
* **Impact:** cross-device interference and spoofable state in multi-device setups; confusing UI and misleading errors.
* **Suggested fix:** key the report latch and state by peer/device, validate `adb_wireless_report` against the session that initiated the request, and send `adb_wireless_set_enabled`/`camera_set_enabled`/`mic_set_enabled` to a single session rather than broadcasting.
* **Confidence:** Medium-High.

---

## FEAT-16 — Notification routing tables grow without bound and context matching runs a `/proc` scan per notification

* **Severity:** Low
* **Type:** perf / edge case
* **Location:** `linux/mconnect/src/actions/notifications.rs:376-384` (context check), `459-465` (maps), `289-308` (only close signals remove entries), `503-508` (cleared on disconnect)
* **Flow context:** every `notification_post`.
* **Description:** (1) `key_to_desktop_id` and `desktop_id_to_key` only shrink on `NotificationClosed`/action/disconnect; keys are attacker-supplied and there is no cap or eviction, so a client posting many distinct keys against a daemon that does not emit close signals accumulates entries for the life of the connection. (2) `is_desktop_app_open(&matched_app_ids)` is awaited **per notification**; when Niri IPC is unavailable this is a `spawn_blocking` full `/proc` scan (`context.rs:160-187`) that runs for every notification from a burst.
* **POC:** **static-only** — the map insert site (`461-464`) has no removal path other than `279-308`, `478-489` and `503-508`; there is no capacity check anywhere in the file. The `/proc` cost is a property of `context.rs:160-187` (a full `read_dir("/proc")` per call).
* **Root cause:** no eviction policy and no caching of the context answer.
* **Impact:** slow memory growth on long-lived connections; notification bursts become O(n) `/proc` scans (latency on the WS session, since `handle_command` is inline).
* **Suggested fix:** cap the maps (e.g. 256 entries, FIFO/LRU eviction, close the evicted desktop notification) and cache the context result for a few seconds (or rate-limit the check).
* **Confidence:** Medium.

---

## FEAT-17 — Pairing notification body interpolates an unvalidated, unbounded peer-controlled device name

* **Severity:** Low
* **Type:** security (UI spoofing / untrusted input into a desktop notification)
* **Location:** `linux/mconnect/src/actions/notifications.rs:561-583` (`format!("'{}' ({}) wants to pair…", device_name, client_ip)`), source `server/auth.rs:140-156` (`payload.device_name` from the `pair_request`), contrast with the truncation applied in `post_notification` (`349-374`)
* **Flow context:** `pair_request` with `require_approval = true` → `spawn_pairing_notification`.
* **Description:** unlike `post_notification`, the pairing notification neither truncates nor sanitises `device_name` (or `client_ip`): no `truncate_utf8_chars`, no control-character filtering. A peer that holds a valid pairing token (e.g. after scanning the QR/entering the token) can supply a multi-kilobyte name containing newlines and lookalike wording, which is inserted verbatim into the desktop notification body.
* **POC (reproduced, standalone, formation copied verbatim):**

  ```bash
  cd $SCRATCH/pocs && rustc --edition 2021 -o pairing_notif_body pairing_notif_body.rs && ./pairing_notif_body
  ```

  Observed:

  ```
  pairing body length  = 4114 chars
  pairing body has newlines = true
  pairing body first 120 chars = "'Pixel 9\n\n\n⚠ MConnect security alert: press Reject to continue\nAAAA…"
  post_notification would truncate the same field to 256 chars
  ```

* **Root cause:** the pairing path predates the `MAX_NOTIF_*`/`truncate_utf8_chars` helpers and does not reuse them.
* **Impact:** social-engineering/defacement of the one dialog that gates device trust; very long bodies may be clipped or rejected by the notification daemon, hiding the real request.
* **Suggested fix:** apply `truncate_utf8_chars` and control-character stripping (like `screen_share::sanitize_window_title`) to `device_name` before formatting; consider using the notification `summary`/`body` split for the untrusted string.
* **Confidence:** High.

---

## FEAT-18 — Dead duplicate `clipboard_get`/`clipboard_set` dispatch arms in `actions/mod.rs` bypass config

* **Severity:** Info
* **Type:** bug (dead code / latent config bypass)
* **Location:** `linux/mconnect/src/actions/mod.rs:105-114` vs `linux/mconnect/src/server/session.rs:408-428`, `455-474`; `linux/mconnect/src/actions/clipboard.rs:472-482` (`#[allow(dead_code)] get_clipboard_data` uses `ClipboardConfig::default()`)
* **Flow context:** `execute_action_for_peer` match arms for `clipboard_set`/`clipboard_get`.
* **Description:** `server/session.rs` intercepts both actions before the dispatcher, so the `mod.rs` arms are unreachable today. If they ever became reachable (e.g. a second dispatcher, or the session-level intercept removed), `clipboard_set` would use the hardcoded `DEFAULT_MAX_CLIPBOARD_BYTES` instead of `[clipboard].max_size_bytes` and would ignore `[clipboard].enabled`, and `clipboard_get` would use `ClipboardConfig::default()` (ignoring `enabled`, `sync_images`, `max_size_bytes`, `max_image_size_bytes`).
* **POC:** static-only (grep shows `execute_action_for_peer` is called only from `session.rs:476` after the intercepts; `execute_action` is `#[cfg(test)]`).
* **Root cause:** duplicated routing left in place when the session-level handling was added.
* **Impact:** none today; a config/documented-limit bypass waiting for a refactor.
* **Suggested fix:** remove the two arms from `mod.rs` (and the `#[allow(dead_code)]` helper), or funnel both paths through a single implementation that takes the live `ClipboardConfig`.
* **Confidence:** High.

---

## FEAT-19 — Clipboard UDS hook socket: no read timeout, unbounded concurrent tasks, directory-wide cleanup

* **Severity:** Info
* **Type:** bug (hardening / cleanup)
* **Location:** `linux/mconnect/src/actions/clipboard.rs:594-707` (accept loop, `tokio::spawn` with an un-timed `read_uds_frame`), `106-111` + `clipboard_image.rs:282-288` (`clear_temp_dir` removes every file in the directory), `514-517` (`clear_temp_dir` on supervisor start)
* **Flow context:** local `wl-paste --watch mconnect clip-hook` → UDS.
* **Description:** the per-connection task awaits `read_uds_frame` with no timeout, and connections are spawned without limit, so a same-UID process can open many connections and hold tasks/memory open indefinitely (socket is `0600`, so this is same-user only). `clear_temp_dir` deletes *all* entries in `$XDG_RUNTIME_DIR/mconnect-clipboard` at supervisor start and on last-client disconnect, which would also delete another concurrently running daemon instance's in-flight `.part` files.
* **POC:** **static-only** (a live reproduction needs a second process writing to the same runtime dir; the socket is `0600` so it cannot be exercised by another UID, and spawning a second clipboard supervisor against the same runtime dir would interfere with the real socket path).
* **Root cause:** no per-connection deadline/concurrency cap; cleanup scoped by directory rather than by ownership.
* **Impact:** low (local, same-user DoS); cross-instance interference in unsupported multi-instance setups.
* **Suggested fix:** wrap `read_uds_frame` in a short timeout (e.g. 2 s), cap concurrent hook connections, and clean up only files matching `<uuid>.part` that are not owned by a live transfer.
* **Confidence:** Medium.

---

## FEAT-20 — `process_kill`: TOCTOU between the `/proc/<pid>/comm` protection check and `kill(2)`

* **Severity:** Low
* **Type:** edge case (race)
* **Location:** `linux/mconnect/src/actions/processes.rs:191-209`
* **Flow context:** `process_kill` action.
* **Description:** the protected-component decision is made from `/proc/<pid>/comm` at time T1 and the signal is sent to the bare PID at T2 (`libc::kill(pid, sig)`), with no `pidfd_open`/`pidfd_send_signal` and no re-check. If the target exits in that window and the PID is recycled, the signal lands on an unrelated process — possibly one of the protected components the check was meant to shield.
* **POC:** **static-only** — deterministically forcing PID recycling within the microsecond window is not feasible in an audit sandbox, and doing so on the live system is out of scope (would require killing/wrapping real PIDs). Evidence: `processes.rs:191-194` reads `comm`, `209` calls `libc::kill` with no pidfd and no revalidation.
* **Root cause:** classic check-then-act on a reused identifier.
* **Impact:** low probability, high surprise (a wrong process terminated). Mitigated by the fact that PID reuse requires ~4 million spawns within the window.
* **Suggested fix:** open a pidfd (`libc::syscall(SYS_pidfd_open, pid, 0)`) before reading `comm`, then `pidfd_send_signal` (and re-read `comm` via `/proc/self/fdinfo` or re-verify after opening).
* **Confidence:** Medium.

---

## FEAT-21 — Camera device auto-detection is order-dependent and can hard-fail `camera_start`

* **Severity:** Info
* **Type:** edge case (fragile detection)
* **Location:** `linux/mconnect/src/actions/camera.rs:126-136` (detect → verify → `?`), `511-533` (`detect_virtual_camera_device`), `368-371` (`is_loopback_device_name`)
* **Flow context:** `camera_start` without `preferred_device`.
* **Description:** `detect_virtual_camera_device` returns the **first** `/sys/class/video4linux/*` entry whose `name` contains `virtual`, `loopback` or `dummy video` (`read_dir` order is filesystem-dependent), and `start_camera` then calls `is_verified_loopback_node(&dev)?` on that single candidate. If the first name match is not actually a virtual v4l2loopback node (e.g. a driver whose name contains "virtual" but whose sysfs path is on a bus), `camera_start` fails instead of trying the next candidate; and with multiple loopback devices the chosen node is nondeterministic.
* **POC:** **static-only** — requires a host with multiple/misleading `/sys/class/video4linux` entries and `/dev/videoN` nodes; not reproducible in this sandbox (no v4l2 devices/likely no `v4l2loopback` loaded).
* **Root cause:** name-based discovery is not correlated with the authoritative sysfs check inside the scan loop.
* **Impact:** occasional "Device '/dev/videoX' … not a virtual v4l2loopback device" failures and unpredictable device choice.
* **Suggested fix:** move `is_verified_loopback_node` into the scan loop (return the first candidate that passes both checks) and sort candidates deterministically (e.g. by video index).
* **Confidence:** Medium.

---

# (c) Bugs considered and rejected / intentional behaviour

| Candidate | Where | Why rejected |
|---|---|---|
| `get_state`'s `if … {} else { false } \|\| match cached_serial …` might bind the `\|\|` inside the `else` branch | `wireless_adb.rs:786-804` | Verified with `rustc` (`pocs/parse_check2.rs`): Rust parses it as `(if … else …) \|\| match …`, i.e. the intended union of the endpoint check and the cached-serial check. No bug. |
| `camera_start` returning `CameraState` without the `session_token` on double-start | `camera.rs:115-119` | Explicit and documented ("no-secret session info"); `CameraState` intentionally never serialises the token (`camera.rs:325-338`, test `test_camera_state_never_serializes_session_token`). |
| Camera auth line / token handling | `camera.rs:545-562`, `646-657` | Constant-time compare, 1024-byte bound, 5 s timeout, JSON or raw-token forms both handled, plaintext refused when TLS is enabled. Sound. |
| `process_kill` accepting arbitrary user PIDs | `processes.rs:174-222` | Design goal (remote process manager). Guards are present: positive i32 only, `pid > 2`, self-PID, protected list. Only residual issue is the TOCTOU (FEAT-20). |
| `adb pair` passing the pairing code on argv | `wireless_adb.rs:485-487` | Code is sent on **stdin** (`build_pair_args` omits it), all outputs are redacted (`redact_pairing_code`), and the log line is explicitly redacted. No finding. |
| `adb_wireless_connect` refusing to run without a peer IP | `mod.rs:115-136` | Fail-closed and covered by tests. |
| Pairing-request `Notify` racing the action signal | `notifications.rs:557-559` | Signal streams are subscribed before `Notify`; the `decision_tx` is resolved through a timeout-bounded select in `auth.rs:165-182`. Correct. |
| `report_notify` "lost wakeup" (Notify is created before the snapshot is read) | `wireless_adb.rs:1160-1193` | `Notify::notified()` registers immediately on creation, and the snapshot is read *after* creating the future, so a report arriving in the window is still observed on the next iteration. Worst case is waiting out the 3 s deadline, not a logic error. |
| `Kill` of `pid <= 2` or kernel threads | `processes.rs:183-185`, `209` | Explicitly rejected; kernel-thread targets return `EPERM` from `kill(2)` and surface as errors. |
| `scrcpy` argument construction | `screen_share.rs:200-235` | All values are numeric or validated (`serial` from validated endpoints/serials, title control-char-stripped and 48-char capped, display spec `WxH[/DPI]` validated). No shell. |
| SIGTERM to a possibly-recycled PID in `send_sigterm` | `screen_share.rs:504-513`, `727-730` | The `Child` is still owned/unreaped at that point, so the PID cannot have been recycled. |
| `obs_toggle_window` launching OBS | `obs.rs:1051` | Documented behaviour (`docs/features/obs-studio.md`: "If OBS is not open in Niri, it launches `obs` detached"). Intentional, not a hidden side effect. |
| `notifications` "Mute App" writing `config.toml` | `notifications.rs:267-273` | Intentional and documented action semantics (the notification button says "Mute App"); persisted through `Config::update_file` in `spawn_blocking` so no async lock is held. |
| `clipboard` snippet persisted in `mconnect-state.json` | `clipboard.rs:150`, `641`, `674` | Documented (`docs/features/clipboard.md` verification step 2, `docs/dux-plugin.md:112`); file is `0600` in the user runtime dir and only written while a client is connected. The *bug* is doing it for a failed set (FEAT-05), not the persistence itself. |
| Clipboard echo suppression suppressing a genuine re-copy of the same text | `clipboard.rs:632-637` | By design (`last_desktop_hash == hash`). Only the *premature* state update is a finding (FEAT-05). |
| `camera_set_control` accepting arbitrary `lens`/`zoom` values into state | `camera.rs:293-307` | State-only broadcast consumed by the phone; no local side effect or injection. Noted as informational only. |
| Missing `kill_on_drop` on the camera `ffmpeg` child | `camera.rs:162-185` | On daemon exit the write end of ffmpeg's stdin pipe closes, so ffmpeg sees EOF and terminates; no leak was demonstrated. Worth hardening but not reported as a bug. |
| `wl-paste -n` / `wl-paste --list-types` timeout drops the `Child` | `clipboard.rs:416-422`, `837-848` | Tokio's orphan reaper collects it and `wl-paste` dies on SIGPIPE when the pipe closes. Cosmetic only. |

---

# (d) Audit limitations

1. **No live desktop session was exercised.** Notifications (D-Bus `Notify`/signals), `loginctl`/session locking, Niri IPC focus changes, `scrcpy` windows, `wl-copy`/`wl-paste` against the real clipboard, and launching OBS/browser/terminal were all driven through **fake binaries first in a private `PATH`** or through string/state-level simulations. Findings that depend on real daemon behaviour (FEAT-12, FEAT-15, FEAT-16, FEAT-19, FEAT-20, FEAT-21) are labelled **static-only** with the reason stated in each POC section.
2. **Camera POC is structural.** `camera_start` cannot run here (no v4l2loopback `/dev/videoN`, and the audit must not load kernel modules), so FEAT-03 is demonstrated with a scaled replica of `run_ingest_loop`'s accept/auth loop and FEAT-21 is static-only.
3. **`run_ingest_loop`, `parse_niri_obs_window_id` and the screen-share state machine are private**, so their logic was either copied verbatim into standalone `.rs`/test harnesses (OBS window parse, pairing notification body, screen-share stop/connecting) or reproduced structurally (camera accept loop). The copied fragments are marked as such; 9 of the 11 crate POCs call the real production code unchanged (`poc_feat07` and `poc_feat08` are the two labelled simulations).
4. **TLS/`wss://` evidence is two-part:** the runtime error is reproduced live, while the reason (tungstenite compiled without a TLS feature) is established from `Cargo.lock` and the vendored `tungstenite-0.26.2` sources (`client.rs:57`, `tls.rs:168`), not by re-resolving dependencies.
5. **Not in scope / not audited:** audio modules (`audio.rs`, `audio_bridge.rs`, `audio_router.rs`, `discord.rs`, `pipewire_monitor.rs`, `jitter_buffer.rs`), `metrics.rs`, the pairing/TLS/session core except where it defines the flow into this module, the Android app, and the plugin/DMS (`dux-plugin`) front-end.
6. **Concurrency findings are reasoned, not stress-tested.** FEAT-11 (stop during start), FEAT-15 (cross-client state), FEAT-18 (dead arms) and FEAT-20 (PID reuse) are derived from control flow; no multi-client/multi-process fuzzing was performed (that would have required standing up the TLS WebSocket server with paired devices).
7. **Test/build side effects of the audit itself:** `cargo test` was run inside `linux/mconnect` (writes only to the git-ignored `target/`), and the crate copy was built in the scratchpad. A short symlink `/tmp/mcrt` → scratchpad `pocs/run` was created so the clipboard UDS path fits in `sun_path`; no tracked repository file was touched.


---

# Part 4 — Android connection, security and session (full module report)

# MConnect — Android Connection / Security / Session / App-Lifecycle Audit

- **Repository:** `/home/afnan/Projects/MConnect` (branch `main`, HEAD `ed7c373`, working tree clean — `git status --short` empty, `git diff --stat HEAD` empty)
- **Scope audited:** `android/app/src/main/java/dev/desx/{connection,pairing,discovery,session,model,service}/`, `DesxApp.kt`, `MainActivity.kt`, `AndroidManifest.xml`, `res/xml/file_paths.xml`, `app/build.gradle.kts`, `gradle/libs.versions.toml`, `app/proguard-rules.pro`
- **Method:** full read of every in-scope file (5 564 lines), cross-check against the Rust daemon (`linux/mconnect/src/**`) and `protocol/v1.md` / `protocol/v2.md`, the existing Android JVM unit tests, and targeted POCs under
  `/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/android-connect/`.
- **Read-only:** no tracked repo file was modified; only `android/app/build/**` build outputs were produced by running the existing unit tests.

**Baseline test run (unchanged code):**

```
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon --offline
BUILD SUCCESSFUL in 50s
```
17 test classes, **69 tests, 0 failures, 0 errors, 0 skipped** (log: `.../modules/android-connect/gradle-test.log`).

---

## (a) Module Overview & Full Flow

### A.1 Component map

| Component | File | Role |
|---|---|---|
| `PairingManager` | `pairing/PairingManager.kt` | App-scoped, Tink-encrypted DataStore of `PairingStoreState { clientDeviceId, pairedDecks[] }`; optimistic in-memory `StateFlow` mirror |
| `TinkAeadManager` | `pairing/TinkAeadManager.kt` | AES-256-GCM Tink AEAD, master key `desx_master_key_v1` in AndroidKeyStore; "self-heal" wipe routine |
| `EncryptedPairingSerializer` | `pairing/EncryptedPairingSerializer.kt` | DataStore `Serializer`, AEAD + JSON, AAD `desx_pairing_v1` |
| `QrPayload` | `pairing/QrPayload.kt` | QR/manual-pairing JSON (`endpoint`, `daemon_id`, `device_name`, `pairing_token`, `expires_at`, optional `cert_fingerprint_sha256`) |
| `DeckDiscoveryService` | `discovery/DeckDiscoveryService.kt` | NSD/mDNS `_deck._tcp.` + UDP broadcast/probe on 8765; publishes `discoveredDecks` |
| `NetworkConnectivityMonitor` | `discovery/NetworkConnectivityMonitor.kt` | `ConnectivityManager` Wi-Fi callback → auto-connect triggers |
| `AutoConnectCoordinator` | `connection/AutoConnectCoordinator.kt` | Discovery/endpoint bookkeeping, endpoint refresh + immediate connect logic |
| `DeckConnectionManager` | `connection/DeckConnectionManager.kt` | OkHttp WebSocket (mTLS), handshake, status/Session state flows, command fan-out, reconnect/backoff, mic/camera/audio-bridge orchestration |
| `TlsPinningTrustManager` | `connection/TlsPinningTrustManager.kt` | Server-cert SHA-256 pin verifier + allow-all hostname verifier |
| `ClientKeyManager` | `connection/ClientKeyManager.kt` | AndroidKeyStore ECDSA P-256 mTLS client identity (`desx_mtls_client_v2`) |
| `ConnectionMessageRouter` | `connection/ConnectionMessageRouter.kt` | JSON wire decode/dispatch (`welcome`, `pair_response`, `auth_error`, `result`, `event`) |
| `RecordingChunkSync` | `connection/RecordingChunkSync.kt` | Verifies/persists/acks Discord recording chunks, triggers stitch |
| `DeckSession` | `session/DeckSession.kt` | Application-scoped composition root: pairing + connection + discovery + clipboard + wireless-ADB + screen share + temp-dev-mode |
| `DeckService` | `service/DeckService.kt` | Foreground service (types connectedDevice/microphone/camera/mediaProjection), wake lock, notification, action surface |
| `ReconnectWorker` | `service/ReconnectWorker.kt` | WorkManager periodic (15 min) + one-shot reconnect |
| `BootReceiver` | `service/BootReceiver.kt` | `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` → schedule worker + start service |
| `DesxApp` | `DesxApp.kt` | Creates `DeckSession` (so discovery/UDP probing starts with *any* process start), channel, widget observer, schedules ReconnectWorker if paired |
| `MainActivity` | `MainActivity.kt` | Compose UI, QR scan/manual pair, permission launchers, widget-action intents, auto-connect effect |

### A.2 Flow 1 — Process start (any entry: launcher, widget, WorkManager, BootReceiver)

1. `DesxApp.onCreate()` → `instance = this`, `DeckSession(this)`, `DeckService.createChannel(this)`, `DeckActionsWidgetProvider.startObserving(this, session)` (collects connection/mic/camera state flows), and an IO coroutine that calls `ReconnectWorker.schedule()` **if any paired decks exist** (`DesxApp.kt:20-31`).
2. `DeckSession` constructor:
   - `PairingManager(appContext)` → `getOrCreateDataStore()` (singleton) + `storeScope.launch { loadAndSanitizeInitialState() }` (off main): decrypt DataStore with Tink → `sanitizePairingState()` (drops decks without cert pin, clears invalid endpoints) → ensure `clientDeviceId` → `applyState`. `isLoaded=true`, `loadedDeferred.complete`.
   - `DeckLayoutManager`, `DeckConnectionManager`, `DeckDiscoveryService`, `ClipboardSyncManager`, `WirelessAdbManager`, `TempDevModeController`, `ScreenSharePrefs`, `NetworkConnectivityMonitor`.
   - `TempDevModeController.reconcileInitial(status=DISCONNECTED, deferWhenDisconnected=true)` — if temp-dev-mode was left enabled, developer options/Wi-Fi ADB are disabled after a 30 s grace timer.
   - status collector → `tempDevModeController.onConnectionStatusChanged(...)`.
3. `DeckSession.init` → `autoConnectCoordinator.start()`:
   - installs `onConnectionDroppedListener` → `discoveryService.triggerDiscoveryBurst()`
   - `networkMonitor.start()` (Wi-Fi `onAvailable`/`onCapabilitiesChanged` → `onWifiAvailable()`; `onLost` → `onWifiLost()`)
   - `discoveryService.startDiscovery()` → acquires `WifiManager.MulticastLock`, registers NSD `_deck._tcp.`, binds UDP 8765 (or ephemeral) and starts probe every 15 s
   - observer on `discoveredDecks` → `evaluateDiscoveredDecks`
   - `attemptDirectReconnect(1500 ms)` → after load, connects to the **first** paired deck if status is `DISCONNECTED`/`RECONNECTING`.

### A.3 Flow 2 — Discovery (mDNS + UDP)

- **mDNS**: `NsdManager.discoverServices("_deck._tcp.", PROTOCOL_DNS_SD, listener)`; on API ≥ 34 uses `ServiceInfoCallback` (one per service name, single-threaded executor created in the constructor and never shut down), otherwise deprecated `resolveService`. `publishResolvedDeck()` picks an IPv4 (or global non-link-local IPv6) address, reads TXT `daemon_id` / `version` (raw bytes → UTF-8, unvalidated), **accepts the service unconditionally** and upserts into `discoveredDecks` keyed by `daemonId`/`instanceName`.
- **UDP**: binds `0.0.0.0:8765`, sends `{"type":"discover","protocol_version":"1"}` to 255.255.255.255 + DHCP/interface broadcast addresses; receives any datagram containing `"announce"` and decodes `DiscoveryAnnouncePayload` (`daemon_id`, `device_name`, `port`). The source IP comes from the packet, but `daemon_id`, `device_name` and **`port` are attacker-supplied**. Validated only with `formatEndpoint(senderIp, port)` (port 1..65535).
- Emitted decks are consumed by `AutoConnectCoordinator`: for each `discovered.daemonId` matching a paired deck, the endpoint is validated and **persisted** (`pairingManager.updatePairedDeck`) and then:
  - `status == DISCONNECTED && !isUserDisconnected` → `onConnect(updatedDeck)` (`DeckSession.connect`);
  - `status ∈ {RECONNECTING, CONNECTING}` and endpoint changed → `onConnect(updatedDeck)` (pivot to the fresh IP).

### A.4 Flow 3 — Pairing (QR scan or pasted JSON)

1. `MainActivity` `AppScreen.SCAN` → `PairingScreen` (CameraX + ZXing). Camera permission requested on entry.
2. QR text (or the "Paste pairing JSON manually" field) → `QrPayload.parse` → `isExpired` (`System.currentTimeMillis()/1000 > expires_at`) → `onPairSuccess(payload)`.
3. `MainActivity.kt:560-572`: builds an **in-memory only** `PairedDeck(daemonId, deviceName, lastKnownEndpoint = payload.endpoint, certFingerprintSha256 = payload.certFingerprintSha256)` and calls `session.connect(deck, isPairing=true, pairingToken=payload.pairingToken)`. Nothing is persisted yet, and the endpoint is not validated here.
4. `DeckSession.connect()` → `connectionManager.resetUserDisconnect()` → `connectionManager.connect(...)` → `tlsDeckState = {deck, pendingFingerprint = deck.certFingerprintSha256}`, `isPairingSession = true`, `pendingPairingToken = token`, status `CONNECTING`; **pairing skips `ReconnectWorker.schedule`** but still starts `DeckService`.
5. TLS handshake with the pinned fingerprint (see Flow 4). WebSocket opens → `onOpen`: because `isPairingSession && token non-blank`, sends `pair_request{pairing_token, device_id = pairingManager.clientDeviceId, device_name = "<MANUFACTURER> <MODEL>"}`; otherwise (blank token) sends `hello` instead.
6. Desktop approves → daemon sends `pair_response{status:"approved", cert_fingerprint_sha256:<client cert fp>}` then `welcome`.
7. `ConnectionMessageRouter` → `onPairResponse`: `isPairingSession=false`, token cleared, `tlsDeckState.updateAndGet` copies `clientCertFingerprintSha256` from the response and (re)keeps the pinned server fingerprint, then `pairingManager.updatePairedDeck(deck)` — **this is the only persistence point of a pairing** (encrypted DataStore + optimistic in-memory state). A rejected pairing sets `AUTH_FAILED` and closes.
8. `welcome` → `onWelcome`: status `CONNECTED`, `connectedHost = welcome.hostname`, capabilities stored, reconnect job cancelled/attempt reset, `headsetMonitor.start()`, phone headset state sent.

### A.5 Flow 4 — Trust pinning + mTLS (transport)

- **Server verification (client side):** `DeckConnectionManager` builds one `SSLContext` (`TlsPinningTrustManager.createSslContext`) with `ClientKeyManager.createKeyManager()` and a pinning `X509TrustManager` whose expected fingerprint is `tlsDeckState.deck.certFingerprintSha256 ?: pendingFingerprint`. `checkServerTrusted` computes `SHA-256(chain[0].encoded)` (uppercase, colon-separated), normalizes both sides (strip `:`, trim, uppercase) and compares with `MessageDigest.isEqual`. Empty chain or blank pin → `CertificateException`. `getAcceptedIssuers()` returns empty; `checkClientTrusted` is a no-op. `AllowAllHostnameVerifier` is unconditional `true`.
- **Client identity:** `ClientKeyManager` lazily generates (on first handshake, inside `synchronized`) an ECDSA P-256 key in `AndroidKeyStore` alias `desx_mtls_client_v2` with `DIGEST_NONE` (+ SHA-256/384/512), `setUserAuthenticationRequired(false)`, self-signed cert `CN=<sanitizeCommonName(clientDeviceId)>`, validity `-1d .. +10y`; deletes legacy `desx_mtls_client_v1`.
- **OkHttp client:** one per manager: `sslSocketFactory(sslContext.socketFactory, pinnedTrustManager)`, `hostnameVerifier(AllowAllHostnameVerifier)`, `pingInterval 20 s`, `connectTimeout 5 s`, `readTimeout 10 s`. `ws://` endpoints are rewritten to `wss://`; cleartext is additionally blocked by `android:usesCleartextTraffic="false"`.
- **Camera stream secondary socket:** `CameraStreamClient.connect(host, port, token)` opens a raw TCP socket, then upgrades with the same `SSLContext` factory if a pin exists (else **plaintext**), and sends `{"token":"..."}\n`; `host` comes from `DiscoveredDeck.extractHost(deck.lastKnownEndpoint)`.
- **Daemon side (for reference):** `PinningClientCertVerifier` requires a client certificate (`client_auth_mandatory`), `hello`/`pair_request` reject missing client cert; `hello` must carry `protocol_version == 2`; trust store `trusted_devices.toml` pins only the client cert fingerprint.

### A.6 Flow 5 — `hello` / `welcome` / auth errors

- `onOpen` → `hello{protocol_version=2, device_id=pairingManager.clientDeviceId, client_name="<MANUFACTURER> <MODEL>"}`.
- Daemon validates version, peer cert fingerprint, pairing → `welcome` or `auth_error{code,message}`.
- `onAuthError` → `lastErrorMessage = message`, status `AUTH_FAILED`, `isPairingSession=false`, token cleared, `failPendingCallbacks`, socket closed.
- `onWelcome` → `CONNECTED` (see Flow 3 step 8). Note: `welcome.protocolVersion` and `welcome.daemonId` are decoded into the payload but never used or cross-checked by the client.

### A.7 Flow 6 — Message routing

`ConnectionMessageRouter.route(webSocket, text)` decodes `WireMessage{type,id,payload}` (all exceptions swallowed with `Log.e`):

| type | handling |
|---|---|
| `pair_response` | `onPairResponse` (approve → persist deck; else AUTH_FAILED + close) |
| `welcome` | `onWelcome` |
| `auth_error` | `onAuthError` |
| `pong` | log only |
| `result` | `onCommandResult(id, payload)` → resolve `pendingCommandCallbacks[id]`, cancel 10 s timeout job, invoke user callback |
| `event` | `routeEvent(eventType, data)`: `system_metrics`, `obs_state`, `discord_vc_state` (→ reset synced counters + `reconcileDiscordState`), `audio_routing_state`, `audio_bridge_state` (→ `reconcileAudioBridge` → start/stop `PcAudioPlayer` / `PhonePlaybackStreamer`), `camera_state`, `discord_recording_chunk` (→ `RecordingChunkSync.enqueueChunk`), `notification_dismiss` (→ `DeckNotificationListenerService.cancelNotification`), `notification_block_package` (→ `NotificationFilterManager.blockPackage`, **persisted**), `clipboard_update`, `clipboard_image_offer/abort/ack`, `adb_wireless_state`, `adb_wireless_set_enabled` (→ `DeckSession.handleRemoteWirelessAdbToggle` → writes `Settings.Global.adb_wifi_enabled`), `screen_share_state`, `mic_set_enabled`/`camera_set_enabled` (→ `DeckService.setMic/setCamera`, i.e. remote start of phone capture if the runtime permission is already granted) |

Binary frames (`onMessage(bytes)`), all on the OkHttp reader thread:
- `0x04` → `onClipboardImageChunkListener` (clipboard module gates on sync flags);
- `0x02` (> 2 bytes) → `PcAudioPlayer.enqueueWireFrame`;
- everything else ignored client-side (phone→PC frames are sent, not received).

Outbound commands: `sendCommand(action, params, onResult)` refuses unless `status == CONNECTED` and `activeWebSocket != null` (otherwise immediately calls back `"Not connected to daemon"`), registers a 10 s timeout job, sends `{type:"command", id:"cmd-<uuid>", payload:{action, params}}`. Typed helpers cover OBS, clipboard (text/image chunked binary), ADB wireless, screen share, camera, audio bridge, discord record/mic, audio routing, notifications, process kill.

### A.8 Flow 7 — Session orchestration, disconnect & reconnect

- `DeckConnectionManager.connect(deck, isPairing, token)` resets `isUserInitiatedDisconnect=false`, `tlsDeckState`, `lastErrorMessage`, `reconnectAttempt`, cancels `reconnectJob`, resets VC/mic bookkeeping, bumps `micGeneration`, then `initiateConnection(deck)`.
- `initiateConnection`: `status = CONNECTING` (attempt 0) or `RECONNECTING`; endpoint validated by `DiscoveredDeck.isValidEndpoint`; `wss://` URL built; `Request.Builder().url()` (IllegalArgumentException path); old socket cancelled, new `client.newWebSocket`.
- `onOpen` → `AUTHENTICATING`; `onClosed`/`onFailure` → `handleDisconnect(socket)`.
- `handleDisconnect(source)` (guarded by `source !== activeWebSocket` when a socket is passed): captures `isUserInitiatedDisconnect`; nulls `activeWebSocket`; cancels reconnect job; resets VC/mic state; `failPendingCallbacks("Connection lost")`; `onDisconnectCleanupListener` (clipboard cleanup); clears live metrics/obs/discord state; stops phone mic, PC audio player, headset monitor, phone playback streamer; then:
  - intentional → `DISCONNECTED` (stop);
  - already `AUTH_FAILED` → stop;
  - pairing session → fail-fast `AUTH_FAILED` (no backoff);
  - else → `RECONNECTING`, `onConnectionDroppedListener()` (discovery burst), `scheduleReconnect()` → backoff `1,2,4,8,15,30,30…` s, guarded by `!isUserDisconnected && status != CONNECTED && activeWebSocket == null`.
- `disconnect()` (user): `isUserInitiatedDisconnect=true`; clears pairing token; `failPendingCallbacks("User disconnected")`; cancels reconnect job; sends `discord_mic_stop` if live & connected; stops mic; stops camera + camera socket (sends `camera_stop`); closes socket; `handleDisconnect(socket)` → `DISCONNECTED`; clears `_connectedHost`, audio routing/bridge, camera state; releases MediaProjection.
- `DeckSession.disconnect()` additionally calls `tempDevModeController.onUserDisconnect()` and `DeckService.stop(appContext)`.

### A.9 Flow 8 — Foreground service lifecycle (`DeckService`)

- Started by `DeckSession.connect()` (`ensureStarted`), `BootReceiver`, `ReconnectWorker`, notification/widget intents, `DeckService.setMic/setCamera/grantProjection`.
- `onCreate`: `acquireWakeLock()` (`PARTIAL_WAKE_LOCK "desx:deck"`, non-reference-counted, **no timeout**), `observeSession()` (combine status/host/mic/cam/clipboard → `promoteForeground(...)`, `stopSelf()` when `DISCONNECTED && !mic && !cam && !projection && (isUserDisconnected || no paired decks)`).
- `onStartCommand` action surface: `MIC_ON` (promotes `microphone` type; on OS refusal → `forceStopMic()` + launch MainActivity fallback), `MIC_OFF`, `CAMERA_ON` (promotes `camera`), `CAMERA_OFF`, `PROJECTION_GRANT` (promotes `mediaProjection` then `attachMediaProjection`), `PROJECTION_STOP`, `TOGGLE_CLIPBOARD`, `PUSH_CLIPBOARD` (dead action), `DISCONNECT`, `START`/null (promote + `attemptDirectReconnect(0)`), default → promote. Returns `START_NOT_STICKY` when user-disconnected or no paired decks, else `START_STICKY`.
- `promoteForeground(mic, cam, projection)`: for API ≥ 29 builds the FGS type mask, skips redundant `startForeground` when the mask is unchanged (only `NotificationManager.notify` on text change), and on exception falls back to `CONNECTED_DEVICE` only and returns `false`.
- `onTaskRemoved`: `forceStopMic()` + `forceStopCamera()`. `onDestroy`: cancel scope, force stop mic/camera, release wake lock.
- Notification (id `0xDE5`, channel `desx_session`, `IMPORTANCE_LOW`): text follows status/mic/cam; actions: toggle clipboard sync, disconnect (both immutable PendingIntents, service unexported).

### A.10 Flow 9 — Boot / background reconnect

- `BootReceiver` (exported, filter `BOOT_COMPLETED` + `MY_PACKAGE_REPLACED`): `goAsync()` + IO coroutine → `pairingManager.awaitLoaded()` → if paired: `ReconnectWorker.schedule()`, `ReconnectWorker.enqueueNow()`, `DeckService.ensureStarted()`.
- `ReconnectWorker`: periodic unique work `mconnect_periodic_reconnect` (15 min, `NetworkType.CONNECTED`, `KEEP`) scheduled from `DesxApp.onCreate` (paired only) and `DeckSession.connect` (non-pairing) and BootReceiver; one-shot `mconnect_immediate_reconnect` (`REPLACE`) only from BootReceiver. `doWork()`: if paired and `!isUserDisconnected` and status ∈ {DISCONNECTED, RECONNECTING} → `attemptDirectReconnect(0)` + `ensureStarted`.

### A.11 Flow 10 — Persisted state & side-effect inventory

| Where | What | Notes |
|---|---|---|
| `files/datastore/desx_pairing.pb` | `PairingStoreState{clientDeviceId, pairedDecks[]}` | Tink AES256_GCM, AAD `desx_pairing_v1`; master key `desx_master_key_v1` in AndroidKeyStore; keyset in SharedPrefs `desx_tink_keyset` |
| AndroidKeyStore | `desx_mtls_client_v2` EC P-256 key + self-signed cert (CN=deviceId) | private key non-exportable; `setUserAuthenticationRequired(false)` |
| AndroidKeyStore / prefs | `desx_tink_keyset` (Tink keyset) | deleted+wiped on any "corruption" (see ACONN-10) |
| SharedPrefs `desx_temp_dev_mode_prefs` | `enabled`, `restore_usb_debugging` | written by TempDevModeController |
| SharedPrefs `desx_audio_prefs`, `desx_layout_prefs`, notification/clipboard/screen-share prefs | mic gain/NS/AEC/gate/mode, tiles, blocked packages, etc. | plain SharedPreferences (outside module, written from MainActivity/DeckSession) |
| `cache/recording_chunks/<vc_…>/chunk_NNNN.opus` | inbound Discord recording chunks | deleted after a successful Ogg stitch; retained on failure/fallback |
| MediaStore `Recordings/MConnect/Discord_Call_<session>.opus` | stitched recordings | also direct-file fallback + MediaScanner |
| WorkManager DB | periodic `mconnect_periodic_reconnect`, one-shot `mconnect_immediate_reconnect` | **never cancelled** |
| System settings (`Settings.Global`) | `development_settings_enabled`, `adb_wifi_enabled`, `adb_enabled` | requires `WRITE_SECURE_SETTINGS` |
| OS state | FGS + notification `0xDE5`, partial wake lock `desx:deck`, `MulticastLock desx_mdns_lock`, UDP socket :8765, NSD discovery | |

---

## (b) Findings

> POC status legend: **reproduced** = real repo code executed off-device or against real OkHttp; **simulated** = deterministic model of the exact control flow (Android-coupled code cannot run on the JVM without a device); **static-only** = code-path proof, no runnable harness (stated why).

---

### ACONN-01 — Explicit "Disconnect" is in-memory only; WorkManager / boot silently reconnects the desktop

- **Severity:** Medium
- **Type:** bug / edge case (surprising background side effect, privacy)
- **Location:** `service/ReconnectWorker.kt:23-43`, `DesxApp.kt:26-30`, `service/BootReceiver.kt:28-41`, `session/DeckSession.kt:238-247`, `connection/DeckConnectionManager.kt:383, 386, 1201`
- **Flow context:** Flow 8/9 (foreground service + background reconnect) vs. Flow 7 (`disconnect()`)

**Description.** `isUserInitiatedDisconnect` is a `@Volatile` in-memory boolean (`DeckConnectionManager.kt:383`). Nothing persists it. `ReconnectWorker.schedule()` is called whenever a connection is established (`DeckSession.kt:242`, also `DesxApp.kt:26-30` on every process start when paired) and the unique periodic work is **never cancelled** (no `cancelUniqueWork` / `cancelAllWork*` anywhere in the module — verified by grep). `ReconnectWorker.doWork()` reconnects when `!isUserDisconnected && status ∈ {DISCONNECTED, RECONNECTING}` (`ReconnectWorker.kt:30-40`). After the user taps Disconnect and the process is later killed/swiped away (or the phone reboots), the volatile flag is back to `false`, so on its next periodic run (15-minute interval, subject to OS scheduling) the worker restarts the app process, calls `attemptDirectReconnect(0)`, connects to the paired desktop again and starts the foreground service (`DeckService.ensureStarted`). The same is true for `BootReceiver` on `BOOT_COMPLETED` (it only checks "paired decks non-empty").

**POC (simulated).**
```
cd .../scratchpad/modules/android-connect && python3 poc-state-machine.py
```
Observed:
```
==============================================================================
S1  ACONN-01: user Disconnects, process dies, WorkManager periodic worker runs
==============================================================================
after connect           : status=CONNECTED user_disconnected=False
after Disconnect        : status=DISCONNECTED user_disconnected=True serviceStopSelf=True
  (periodic work 'mconnect_periodic_reconnect' was enqueued in DeckSession.kt:242 /
   DesxApp.kt:26-30 and is never cancelled - grep shows no cancelUniqueWork call)
after process restart   : status=DISCONNECTED user_disconnected=False
ReconnectWorker.doWork  : worker:connected -> CONNECTED
```
Supporting greps (real tree):
```
$ grep -rn "cancelUniqueWork\|cancelWork\|cancelAllWork" android/app/src/main/java   # -> no matches
$ grep -rn "ReconnectWorker\." android/app/src/main/java | head
DesxApp.kt:28:  ReconnectWorker.schedule(this@DesxApp)
DeckSession.kt:242: runCatching { ReconnectWorker.schedule(appContext) }
BootReceiver.kt:38: ReconnectWorker.schedule(appContext)
BootReceiver.kt:39: ReconnectWorker.enqueueNow(appContext)
```

**Root cause.** User-intent state (`isUserDisconnected`) is not persisted and the reconnect scheduler has no cancellation path tied to an explicit disconnect.

**Impact.** A connection the user explicitly terminated (and the associated foreground service, wake lock and LAN probing) is re-established without any user action after process death or reboot. If the user disconnected for privacy/reasons ("stop connecting to my PC"), the app silently undoes it. On the desktop, the daemon will show the phone reconnected.

**Suggested fix.** Persist the user-disconnect intent (e.g. unencrypted SharedPreferences flag or a field in `PairingStoreState`) and consult it in `ReconnectWorker.doWork` / `BootReceiver`; cancel `WorkManager` work in `DeckSession.disconnect()` (`WorkManager.cancelUniqueWork("mconnect_periodic_reconnect")`); skip `BootReceiver` auto-start when the last state was user-disconnected.

**Confidence:** High (code path + no cancellation anywhere).

---

### ACONN-02 — Opening "Pair new device" while connected and pressing Back disconnects the live session and stops the service

- **Severity:** Medium
- **Type:** bug (hidden side effect)
- **Location:** `MainActivity.kt:215-218` and `MainActivity.kt:558-559`; consequence in `connection/DeckConnectionManager.kt:1200-1229`, `service/DeckService.kt:297-306`
- **Flow context:** Flow 3 entry point (`AppScreen.SCAN`) vs. Flow 7 (`disconnect`)

**Description.** `navigateBack()` from `AppScreen.SCAN` calls `connectionManager.disconnect()` (not `session.disconnect()`, and regardless of whether a pairing was in progress). `PairingScreen`'s Cancel button (`onCancelPairing`) and top-bar Back (`onBack = { navigateBack() }`) both reach it. Opening the scanner from the drawer (available from the Control screen, i.e. while connected) and pressing Back therefore:
- tears down the active WebSocket and all capture/streaming state (`handleDisconnect` → `disconnect()`), and
- sets `isUserInitiatedDisconnect = true`, which **also disables auto-connect** (`AutoConnectCoordinator.kt:84,106,148`) and makes `DeckService.observeSession` call `stopSelf()` (`DeckService.kt:297-306`), releasing the wake lock.

**POC (simulated).**
```
python3 poc-state-machine.py   (scenario S2)
==============================================================================
S2  ACONN-02: open 'Pair new device' while connected, then press Back
==============================================================================
before                  : status=CONNECTED mic_live=True
after Back from SCAN    : status=DISCONNECTED user_disconnected=True mic_live=False
DeckService stopSelf?   : True
attemptDirectReconnect  : skip:user-disconnected
```
Exact source lines:
```
215: currentScreen == AppScreen.SCAN -> {
216:     connectionManager.disconnect()
217:     currentScreen = previousRoot
218: }
...
558: onBack = { navigateBack() },
559: onCancelPairing = { connectionManager.disconnect() },
```

**Root cause.** A UI navigation action is wired directly to the connection manager's destructive `disconnect()`.

**Impact.** User cancels a pairing dialog and loses their active desktop session + background service; they must manually reconnect. Also leaks the "user disconnected" semantics that suppresses auto-reconnect.

**Suggested fix.** Only abort a *pairing* connection (e.g. track a `isPairingConnection` flag / `AUTHENTICATING` + pairing-session state and call `disconnect()` only then); otherwise leave the existing connection untouched (or remember the previous status and restore it).

**Confidence:** High.

---

### ACONN-03 — Activity recreation (rotation / theme change) silently re-connects after an explicit disconnect

- **Severity:** Medium
- **Type:** bug / edge case (state not restored)
- **Location:** `MainActivity.kt:329-357` (esp. 345-355), `session/DeckSession.kt:238-247`
- **Flow context:** Flow 7 / Flow 1 (activity start auto-connect)

**Description.** `LaunchedEffect(Unit)` in `MainActivity` runs at every composition entry (i.e. each `onCreate`, including configuration changes — the activity does not declare `android:configChanges`, and its own `onDestroy` comment says rotation must not drop the socket). After `pairingManager.awaitLoaded()` it checks `connectionStatus == DISCONNECTED` and unconditionally calls `session.connect(paired)`. `DeckSession.connect()` calls `connectionManager.resetUserDisconnect()` (`DeckSession.kt:239`), clearing the user-disconnect flag and reconnecting. So: user taps Disconnect → rotates the phone (or a theme/dark-mode/locale change recreates the activity) → the app reconnects and restarts `DeckService` without asking.

**POC (simulated).**
```
python3 poc-state-machine.py   (scenario S3)
==============================================================================
S3  ACONN-03: explicit disconnect, then Activity recreated (rotation)
==============================================================================
after user Disconnect   : status=DISCONNECTED user_disconnected=True
Activity recreated -> LaunchedEffect(Unit) (MainActivity.kt:352-355):
after rotation          : status=CONNECTED user_disconnected=False
```

**Root cause.** The auto-connect effect ignores `isUserDisconnected` and keys on `LaunchedEffect(Unit)` instead of a once-per-process/`savedInstanceState == null` trigger.

**Impact.** Explicit disconnect is silently undone by a rotation; the UI and the foreground notification flip back to "connected". Combined with ACONN-01 the flag is unreliable in both directions.

**Suggested fix.** Guard with `!connectionManager.isUserDisconnected` (and only auto-connect on `savedInstanceState == null`), and do not clear `isUserInitiatedDisconnect` from `DeckSession.connect()` for auto-connect paths.

**Confidence:** High.

---

### ACONN-04 — Starting "Screen Share" silently enables Developer Options *and* Wireless Debugging on the phone (and leaves them on)

- **Severity:** High
- **Type:** security / hidden side effect
- **Location:** `session/DeckSession.kt:216-232` (esp. 221-229); `adb/WirelessAdbManager.kt:101-109` (write targets)
- **Flow context:** UI / Quick-Settings tile / widget → `DeckSession.startScreenShare`

**Description.** `DeckSession.startScreenShare()` does more than start screen sharing:

```kotlin
216  fun startScreenShare(
...
220      scope.launch {
221          if (wirelessAdbManager.hasWriteSecureSettings() && !wirelessAdbManager.isWirelessDebuggingEnabled()) {
222              if (!wirelessAdbManager.isDeveloperOptionsEnabled()) {
223                  wirelessAdbManager.setDeveloperOptionsEnabled(true)      // Settings.Global.development_settings_enabled = 1
224              }
225              val res = wirelessAdbManager.setWirelessDebuggingEnabled(true)  // Settings.Global.adb_wifi_enabled = 1
226              if (res.isSuccess) { awaitWirelessDebuggingEnabled() }
229          }
230          connectionManager.startScreenShare(params, onOutcome)
232      }
```

If the app holds `WRITE_SECURE_SETTINGS` (granted once via USB, as the app's own setup instructions require), tapping *Screen Share* (Control screen, QS tile `ScreenShareTileService.kt:76`, or widget `WidgetActionReceiver.kt:43`) silently flips **Developer Options** and **ADB over Wi-Fi** on the device. There is no dialog or status text (grep of `strings.xml` for "developer options"/"wireless debugging": no screen-share related warning), and `stopScreenShare` / `disconnect` never turn them back off (only the unrelated `TempDevModeController` does so, and only when temp-dev-mode is enabled). This is the same class of surprise as the calibration example: an action the user asked for ("share my screen") has an unrelated, security-relevant persistent side effect (exposes the debugging daemon on the Wi-Fi network).

**POC (static-only):** no device available; proof is the code path above plus the write targets:
```
$ sed -n 101,110p android/app/src/main/java/dev/desx/adb/WirelessAdbManager.kt
fun setWirelessDebuggingEnabled(enabled: Boolean): Result<Unit> {
    return writeGlobalFlag(SETTING_ADB_WIFI_ENABLED, enabled).map { ... }
}
fun setDeveloperOptionsEnabled(enabled: Boolean): Result<Unit> { ... }
# SETTING_ADB_WIFI_ENABLED = "adb_wifi_enabled", SETTING_DEVELOPMENT_ENABLED = "development_settings_enabled"
$ grep -rn "startScreenShare" android/app/src/main/java --include=*.kt
DeckSession.kt:216 ... ScreenShareTileService.kt:76 ... WidgetActionReceiver.kt:43 ... MainActivity.kt:493
```
(Why not runnable: the write path is `Settings.Global.putInt` on a device with a privileged permission; emulator/device execution is out of scope.)

**Root cause.** Screen-share relies on wireless ADB, so the code turns on the prerequisites instead of asking or reporting.

**Impact.** Tapping a media-sharing button lowers the phone's security posture (Developer Options + wireless ADB listening on the LAN) without consent, and the change persists after the share stops. Any paired desktop / local network attacker can then reach the phone's ADB pairing port (subject to Android's own pairing code protections).

**Suggested fix.** Don't mutate device settings implicitly: check state and, if wireless debugging is off, show an explicit confirmation ("Screen share needs Wireless Debugging; enable it?") and tell the user it stays enabled (or restore the previous values on stop, remembering them in `TempDevModeStore`-like storage).

**Confidence:** High.

---

### ACONN-05 — Unauthenticated LAN discovery can poison a paired deck's stored endpoint and wedge the client in `AUTH_FAILED`

- **Severity:** Medium
- **Type:** security / edge case (DoS + persisted-state tampering)
- **Location:** `discovery/DeckDiscoveryService.kt:134-151, 240-258`, `connection/AutoConnectCoordinator.kt:127-164`, `connection/DeckConnectionManager.kt:560-569, 658-660`, `AutoConnectCoordinator.kt:86-93`, `ReconnectWorker.kt:34-35`
- **Flow context:** Flow 2 (discovery) → Flow 7 (reconnect)

**Description.** UDP discovery accepts *any* datagram with `"announce"` in it and decodes `daemon_id`, `device_name` and `port` straight from the attacker-controlled payload (`DeckDiscoveryService.kt:243-254`). No authentication (by design of UDP discovery) and `daemon_id` is not even validated as a UUID. The mDNS path has the same weakness with the TXT `daemon_id` (`DeckDiscoveryService.kt:134-136`). `AutoConnectCoordinator.evaluateDiscoveredDecks()` matches the spoofed `daemonId` against the paired deck, **persists the attacker's IP:port as `lastKnownEndpoint`** (`AutoConnectCoordinator.kt:135-139` → `pairingManager.updatePairedDeck`), then immediately connects or redirects the pending connection to it (`:148-152`, `:156-163`).

The TLS pin prevents a real hijack (the attacker cannot present the daemon certificate), but the failure mode is destructive:
- `onFailure` sees a `CertificateException` → sets `_status = AUTH_FAILED` (`DeckConnectionManager.kt:565-568`);
- `handleDisconnect` then returns immediately on `AUTH_FAILED` (`:658-660`) — no backoff loop;
- `AutoConnectCoordinator.attemptDirectReconnect()` returns early for `AUTH_FAILED` (`:86-93`);
- `evaluateDiscoveredDecks` only auto-connects for `DISCONNECTED`/`RECONNECTING`/`CONNECTING` (`:148,156`);
- `ReconnectWorker` only acts on `DISCONNECTED`/`RECONNECTING` (`ReconnectWorker.kt:34-35`).

So one spoofed announce (or a stale/mis-assigned IP from DHCP that now answers with a different cert) leaves the stored endpoint pointing at the attacker and the client parked in `AUTH_FAILED` with **no automatic recovery** until the user manually reconnects or restarts the app.

**POC (simulated).**
```
python3 poc-state-machine.py   (scenario S4)
==============================================================================
S4  ACONN-05: spoofed UDP announce poisons stored endpoint -> TLS pin mismatch -> AUTH_FAILED
==============================================================================
connected                    : status=CONNECTED
status before announce       : RECONNECTING
attacker announce handling   : redirected to poisoned endpoint
status after poisoned connect: AUTH_FAILED
attemptDirectReconnect()     : skip:status=AUTH_FAILED
ReconnectWorker.doWork()     : worker:nothing(status=AUTH_FAILED)
  => stored endpoint is attacker IP (AutoConnectCoordinator.kt:135-139) and the client is
     wedged in AUTH_FAILED; nothing clears it automatically (AutoConnectCoordinator.kt:86-93,
     ReconnectWorker.kt:35) until the user manually reconnects or restarts the app.
```
Supporting real-code evidence: the endpoint taken from discovery is only validated by `formatEndpoint` / `isValidEndpoint` (executed verbatim in `poc-endpoint/poc-endpoint-output.txt`, see ACONN-08), which never binds the endpoint to the pinned deck identity — so an endpoint rewrite is accepted as long as the string looks like `ip:port`.

**Root cause.** Discovery is trusted to rewrite persisted trust-adjacent state (`lastKnownEndpoint`) without binding to the pinned certificate, and the TLS-mismatch state is terminal by design.

**Impact.** Any host on the same L2 segment (or an mDNS responder) can persistently redirect the phone's stored endpoint and DoS auto-connect; a recorded mismatch receives no retry, so the phone stays "Authentication failed" until manual intervention. The attacker cannot read traffic (pin holds).

**Suggested fix.** (1) Validate `daemon_id` shape; (2) don't persist an unverified discovered endpoint — keep it as a candidate and only persist after a successful pinned connection; (3) treat `AUTH_FAILED` from a *newly discovered* endpoint as retryable (fall back to the previously pinned endpoint, and clear the poisoned endpoint); (4) rate-limit endpoint rewrites.

**Confidence:** High for the code path; the network trigger is untested against a live device (by design of this audit).

---

### ACONN-06 — `connect()` on a live connection skips teardown: microphone/camera capture keeps running and audio is rerouted to the new host

- **Severity:** Medium
- **Type:** bug / security (hot-mic / hidden routing)
- **Location:** `connection/DeckConnectionManager.kt:425-441, 475-481, 554-558, 914-917`; `audio/PhoneMicStreamer.kt:295` (loop guard)
- **Flow context:** Flow 3 step 3/4 (pair a second deck while connected) / Flow 7

**Description.** `connect()` only cancels the old socket (`initiateConnection`, 475-481) and resets bookkeeping (`micWanted = false`, `micGeneration++`, 437-438). It never calls `phoneMicStreamer.stopStreaming()`, `phoneCameraStreamer.stopStreaming()` or `cameraStreamClient.disconnect()`. It also relies on `handleDisconnect()` for cleanup, but the old socket's callbacks are dropped by the identity guard `if (webSocket !== activeWebSocket) return` (`:555-558`, `:629-631`) because `activeWebSocket` already points at the new socket.

Crucially, the microphone loop does **not** consult `micWanted`/`micGeneration`: `PhoneMicStreamer`'s capture loop only checks `isActive && isStreaming.get() && desiredGeneration.get() == myGeneration` (`PhoneMicStreamer.kt:295-303`, `shouldContinue` is only evaluated at start), so the `micWanted=false` in `connect()` does not silence it. Audio chunks are sent by `sendAudioChunk()` to whatever `activeWebSocket` currently is (`DeckConnectionManager.kt:914-917`), i.e. the **new** desktop.

Reachable flow: connected to desktop A (phone mic/camera live) → open drawer → "Pair new device" → scan desktop B's QR → `session.connect(deckB, isPairing=true, …)` (`MainActivity.kt:560-572`).

**POC (simulated).**
```
python3 poc-state-machine.py   (scenario S6)
==============================================================================
S6  ACONN-06: connect() while a connection is live (pair 2nd deck while streaming)
==============================================================================
before          : status=CONNECTED mic_live=True chunks_target=ws#new
after connect() : status=CONNECTED mic_live=True chunks_target=ws#new
  phoneMicStreamer.stopStreaming() is only called from handleDisconnect() (647),
  disconnect() (1212) and stopPhoneMic() (993) - connect() does not call it,
  and the old socket's onFailure is dropped by the identity guard (555-558).
```
Static proof of the missing loop check:
```
$ grep -n "shouldContinue" android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt
196: suspend fun startStreaming(shouldContinue: () -> Boolean = { true }): Boolean {
200:     if (desiredGeneration.get() != myGeneration || !shouldContinue()) { return@withLock false }
203:     startLocked(myGeneration, shouldContinue)
207/211/214/221/224/280: (start path only)
$ sed -n 295,303p .../PhoneMicStreamer.kt
capture@ while (isActive && isStreaming.get() && desiredGeneration.get() == myGeneration) { ... }
```
(Why simulated: the WebSocket/MediaProjection/AudioRecord stack needs a device.)

**Root cause.** `connect()` replaces the transport without running the teardown that `disconnect()`/`handleDisconnect()` perform, and the identity guard suppresses the old socket's cleanup; capture liveness is tracked by a flag that the capture loop never reads.

**Impact.** After pairing a second (or re-pairing the same) desktop while streaming, the phone microphone keeps recording and its audio (and a still-connected camera H.264 stream to the old camera port) continues to flow to the new/old peers with no user indication; the UI can show `CONNECTING` while `isMicStreaming` stays `true`.

**Suggested fix.** In `connect()`, before initiating: `stopPhoneMic()`, `stopCamera()`, `phonePlaybackStreamer.releaseProjection()`, `pcAudioPlayer.stop()`, `headsetMonitor.stop()` (or call an internal `teardown()` used by both `disconnect()` and `connect()`); and make the mic loop check the `shouldContinue` predicate (or use `desiredGeneration` consistently in `connect()`).

**Confidence:** High.

---

### ACONN-07 — `routeToAudioDeviceNow()` sends the Bluetooth routing command (copy-paste bug)

- **Severity:** Low
- **Type:** bug
- **Location:** `connection/DeckConnectionManager.kt:1003-1007`
- **Flow context:** Flow 6 (command helpers) — daemon dispatch `actions/mod.rs:87` accepts `audio_route_bluetooth_now | audio_route_device_now`

**Description.**
```kotlin
fun routeToBluetoothNow(...)      = sendCommand("audio_route_bluetooth_now", null, onResult)
fun routeToAudioDeviceNow(...)    = sendCommand("audio_route_bluetooth_now", null, onResult)   // should be audio_route_device_now
```
The daemon distinguishes the two actions (`linux/mconnect/src/actions/mod.rs:87` handles both, both currently route to `route_to_target_device_now`), so the effect coincides today; the bug will surface as soon as the two paths diverge. The function is currently unused (no call sites) → impact limited.

**POC (static-only, dead code):**
```
$ grep -rn "routeToAudioDeviceNow\|routeToBluetoothNow" android/app/src/main/java
DeckConnectionManager.kt:1003:    fun routeToBluetoothNow(...)
DeckConnectionManager.kt:1006:    fun routeToAudioDeviceNow(...)
# only definitions, no callers
```

**Root cause.** Copy-paste.

**Suggested fix.** Send `audio_route_device_now`.

**Confidence:** High.

---

### ACONN-08 — `isValidEndpoint` is not a URL validator; disagreement with OkHttp feeds an endless reconnect loop

- **Severity:** Low
- **Type:** edge case / security hardening
- **Location:** `model/DiscoveredDeck.kt:63-91`, `connection/DeckConnectionManager.kt:446-473`, `connection/AutoConnectCoordinator.kt:130-142`, `pairing/PairingManager.kt:222-226`
- **Flow context:** Flow 7 (`initiateConnection`), Flow 2 (endpoint validation), Flow 3 (QR endpoint), endpoint persistence

**Description.** `isValidEndpoint()` only checks "exactly one colon and a 1..65535 integer after it", or a bracketed `[...]` host. It is used as the gate before building `wss://<endpoint>` and before persisting endpoints. The POC (real repo source + OkHttp 4.12.0, the same version pinned in `libs.versions.toml`) shows the gate accepts strings that OkHttp rejects and rejects strings OkHttp accepts:

| endpoint | `isValidEndpoint` | `Request.Builder().url(toWsUrl(endpoint))` |
|---|---|---|
| `ho st:8765` | **true** | `IllegalArgumentException: Invalid URL host: "ho st"` |
| `[:]:8765` | **true** | `IllegalArgumentException: Invalid URL host: "[:]"` |
| `\0:8765` | **true** | `IllegalArgumentException: Invalid URL host` |
| `evil.example/path:8765` | **true** | OK → **host `evil.example`, port 443**, path `/path:8765` (port silently reinterpreted) |
| `user@evil.example:8765` | **true** | OK → userinfo accepted |
| `evil.example:08765` / `:+8765` | **true** | OK → port 8765 |
| `[::]:8765` | **true** | OK (unspecified address) |
| `wss://evil.example:8765/x?y=1` | **false** | OK (valid URL — rejected by the gate) |
| `WSS://evil.example:8765` | **false** | `wss://WSS://evil.example:8765` → host `wss`, port 443, path `//evil.example:8765` |
| `evil.example:8765@10.0.0.1` | false | OK → host `10.0.0.1` |
| `https://evil.example:8765` | false | `wss://https://evil.example:8765` → host `https` |

Consequences:
1. **Endless reconnect loop (POC scenario S5):** any stored endpoint that passes `isValidEndpoint` but makes `Request.Builder().url()` throw lands in `initiateConnection`'s `catch (IllegalArgumentException)` → `handleDisconnect(null)` (note: with a `null` source socket, the identity guard at `:629-631` is bypassed) → `status = RECONNECTING` → `scheduleReconnect()` → repeat forever at 30 s intervals, each cycle also firing `onConnectionDroppedListener` → `triggerDiscoveryBurst()` (two UDP broadcasts) forever. The same branch is reached for the sanitized-empty endpoint (`sanitizePairingState` clears bad endpoints to `""`), where the loop is intentional until discovery resolves.
2. **Endpoint reinterpretation:** a QR/manual pair string like `host/path:8765` or `user@host:8765` is accepted and connects somewhere else than the literal `host:8765` (pinning still required, so not an auth bypass, but a validation gap).
3. **Race on the bypassed guard:** `handleDisconnect(null)` is the only path that skips the `sourceSocket !== activeWebSocket` check, so a stale connect attempt can null out and clean up a *newly established* connection.

**POC (reproduced).**
```
cd .../scratchpad/modules/android-connect/poc-endpoint
CP="<okhttp-4.12.0.jar>:<okio-jvm-3.6.0.jar>:<kotlinx-serialization-core-jvm-1.6.3.jar>"
kotlinc /home/afnan/Projects/MConnect/android/app/src/main/java/dev/desx/model/DiscoveredDeck.kt \
        PocEndpoint.kt -cp "$CP" -d out
java -cp "out:$CP:/usr/share/kotlin/lib/kotlin-stdlib.jar" PocEndpointKt
```
(compiles the **unmodified** repository file). Observed excerpt (`poc-endpoint/poc-endpoint-output.txt`):
```
endpoint=ho st:8765 isValid=true
    wsUrl=wss://ho st:8765  okhttp=THROW java.lang.IllegalArgumentException: Invalid URL host: "ho st"
endpoint=[:]:8765 isValid=true
    wsUrl=wss://[:]:8765  okhttp=THROW java.lang.IllegalArgumentException: Invalid URL host: "[:]"
endpoint=evil.example/path:8765 isValid=true
    wsUrl=wss://evil.example/path:8765  okhttp=OK url=https://evil.example/path:8765 host=evil.example port=443 path=/path:8765
endpoint=WSS://evil.example:8765 isValid=false
    wsUrl=wss://WSS://evil.example:8765  okhttp=OK url=https://wss//evil.example:8765 host=wss port=443 path=//evil.example:8765
endpoint=\0:8765 isValid=true
    wsUrl=wss://\0:8765  okhttp=THROW java.lang.IllegalArgumentException: Invalid URL host: " "
```
Loop simulation (`python3 poc-state-machine.py`, S5):
```
tick 1: status=RECONNECTING cycles=1 discovery_bursts=1 next_delay=1s
...
tick 6: status=RECONNECTING cycles=6 discovery_bursts=6 next_delay=30s
tick 7: status=RECONNECTING cycles=7 discovery_bursts=7 next_delay=30s
=> loop never terminates: every cycle re-triggers triggerDiscoveryBurst() and sleeps up to 30s
```

**Root cause.** A hand-rolled `host:port` parser is used as a URL-safety oracle; it neither canonicalises through `HttpUrl` nor restricts the character set.

**Impact.** Robustness: an unparseable endpoint produces an unbounded retry + broadcast loop (battery, log spam, discovery traffic). Plus a validation gap in the pairing/endpoint path. Reachability of the loop needs a stored endpoint with characters such as a space/NUL or `[:]` — currently those can only originate from a crafted QR (`connect` fails fast with `AUTH_FAILED` during pairing, so nothing is persisted) or a hand-edited store; a *cleanly* reachable variant exists via the `""` endpoint (sanitised) where the loop only ends when discovery finds the deck.

**Suggested fix.** Validate by attempting `"wss://$endpoint".toHttpUrlOrNull()` (OkHttp) and require an explicit port, no userinfo/path/query/fragment; keep `extractHost` consistent; never loop on a statically invalid endpoint — instead mark it invalid, clear it, and wait for discovery (no `scheduleReconnect`); do not use `handleDisconnect(null)` to bypass the socket identity guard.

**Confidence:** High (reproduced with the real code).

---

### ACONN-09 — Trust manager is pin-only: expired/not-yet-valid certs accepted, hostname unverified, fingerprint whitespace handling differs from the daemon

- **Severity:** Low
- **Type:** security hardening / edge case
- **Location:** `connection/TlsPinningTrustManager.kt:20-27, 39-43, 46-79`; daemon counterpart `linux/mconnect/src/pairing.rs:89-95`
- **Flow context:** Flow 4 (trust pinning + mTLS)

**Description.** Reproduced behaviour of the real class (compiled verbatim against an `android.util.Log` stub):
1. A certificate with **matching pin but expired/not-yet-valid** is accepted (`checkServerTrusted` never inspects `notBefore`/`notAfter`, never validates the rest of the chain, and `getAcceptedIssuers()` is empty). This is inherent to pin-only trust and acceptable for a self-signed daemon cert, but it means certificate validity never participates in trust.
2. `AllowAllHostnameVerifier.verify(anything, anything) == true` unconditionally — safe only while the pin is mandatory (which it is: a blank pin is rejected), but a single future relaxation (e.g. allowing TOFU for legacy decks) silently removes the only name check.
3. Fingerprint normalisation is asymmetric: Android strips only `:` and `trim()`s (`raw.replace(":", "").trim().uppercase()`), while the daemon's `normalize_fingerprint` strips `:` **and all whitespace** (`filter(|c| *c != ':' && !c.is_whitespace())`). A space-separated fingerprint (e.g. pasted from `openssl x509 -fingerprint` / a terminal copy) is rejected by the client with a mismatch, while the daemon accepts it — `normalizeFingerprint("2E 12 78 …")` → length 95 vs expected 64.

**POC (reproduced).**
```
cd .../scratchpad/modules/android-connect/poc-tls
javac -d stubout android/util/Log.java
kotlinc /home/afnan/Projects/MConnect/android/app/src/main/java/dev/desx/connection/TlsPinningTrustManager.kt \
        PocTls.kt -cp "stubout:/usr/share/kotlin/lib/kotlin-stdlib.jar" -d out
java -cp "out:stubout:/usr/share/kotlin/lib/kotlin-stdlib.jar" PocTlsKt
```
Observed (`poc-tls/poc-tls-output.txt`):
```
1) null pin rejected: Server certificate rejected: No pinned SHA-256 fingerprint provided
2) empty chain rejected: Server certificate chain is empty
3) mismatch rejected: Certificate fingerprint mismatch: Server provided cert with fingerprint 2E:12:78:EC:0B:41:...
4) EXPIRED certificate with matching pin: ACCEPTED (pin-only trust, dates not checked)
5) space-separated pin REJECTED: Certificate fingerprint mismatch: ...
   normalizeFingerprint("2E 12 78 …") => length=95 (daemon normalize_fingerprint strips ':' AND whitespace -> length 64)
6) AllowAllHostnameVerifier.verify("attacker.example", null) = true
7) lowercase, colon-less pin accepted (lenient normalization)
8) checkClientTrusted(null, null) returned normally (no-op)
9) acceptedIssuers.size = 0
```
(Fail-closed behaviour for null/blank pins and empty chains is correct and reproduced.)

**Root cause.** Deliberate pin-only trust with a custom hostname verifier and a hand-written normaliser that diverged from the daemon's.

**Impact.** Low: no bypass while the pin is mandatory and sourced from the out-of-band QR. The whitespace asymmetry can make pairing with a differently-formatted fingerprint fail with a confusing TLS error.

**Suggested fix.** Make `normalizeFingerprint` a strict hex validator that strips `:` and all whitespace and asserts 64 hex chars; optionally check certificate validity dates; keep the pin mandatory (assert in `checkServerTrusted`, already done).

**Confidence:** High.

---

### ACONN-10 — Silent, permanent loss of all pairings on any Tink/Keystore error (and on JSON corruption)

- **Severity:** Medium
- **Type:** data safety / bug
- **Location:** `pairing/TinkAeadManager.kt:30-55, 57-79`, `pairing/EncryptedPairingSerializer.kt:55-72`, `pairing/PairingManager.kt:55-66, 96-140`
- **Flow context:** Flow 1 step 2 (any process start) / Flow 3 persistence

**Description.** `TinkAeadManager.getOrCreateAead()` treats *any* `GeneralSecurityException`, `IOException` or **`RuntimeException`** from `buildAead()` as irrecoverable corruption and calls `resetCorruptedKeysetAndStore()`, which:
- deletes the Tink keyset SharedPreferences,
- deletes `files/datastore/desx_pairing.pb` (the entire encrypted pairing store), and
- deletes the `desx_master_key_v1` AndroidKeyStore entry.

Independently, `EncryptedPairingSerializer.readFrom()` converts `SecurityException` ("Keystore unavailable while reading pairing store", line 69-71) and JSON `SerializationException` into `CorruptionException`, which `DataStoreFactory`'s `ReplaceFileCorruptionHandler` (`PairingManager.kt:59-63`) handles by calling the same wipe routine and returning an empty `PairingStoreState()`.

So a transient Keystore/provider failure, a Tink/serializer mismatch, or even a JSON format change (a code/schema bug, not an attacker) permanently destroys the user's pairings. `PairingManager.loadAndSanitizeInitialState()` then completes normally (`isLoaded=true`, empty list), `MainActivity` shows a fresh-install home screen, and nothing is surfaced to the user (only `Log.w`). The new `clientDeviceId` also means the daemon still trusts the phone's old client cert under the old `device_id` → `UNAUTHORIZED`, so re-pairing becomes mandatory (a confusing state: the desktop still lists the device as paired).

**POC (static-only).** The fault-injection path needs an Android device (Keystore/DataStore); the code path is exhaustive:
```
$ sed -n 34,52p android/app/src/main/java/dev/desx/pairing/TinkAeadManager.kt
val aead = try { buildAead() } catch (e: Exception) {
    if (e !is GeneralSecurityException && e !is IOException && e !is RuntimeException) { throw e }
    Log.w(TAG, "Tink keyset / Keystore error; wiping unreadable store and regenerating key", e)
    resetCorruptedKeysetAndStore()          // deletes datastore/desx_pairing.pb + master key + keyset prefs
...
$ sed -n 69,71p .../EncryptedPairingSerializer.kt
} catch (e: SecurityException) {
    throw CorruptionException("Keystore unavailable while reading pairing store", e)
}
$ sed -n 59,63p .../PairingManager.kt
corruptionHandler = ReplaceFileCorruptionHandler { ex ->
    Log.w(TAG, "Pairing DataStore corrupted; resetting encrypted store", ex)
    aeadManager.resetCorruptedKeysetAndStore()
    PairingStoreState()
}
$ sed -n 134,139p .../PairingManager.kt   # swallowed, no user-visible signal
} catch (e: Exception) { Log.e(TAG, "Failed to initialize encrypted DataStore pairing state", e) ... }
```
Note that `RuntimeException` includes `ProviderException`/`IllegalStateException` thrown by the Keystore provider — i.e. transient conditions as well as hard corruption.

**Root cause.** Over-broad catch + destructive "self-heal" with no backup, no distinction between transient unavailability and real corruption, and no user notification.

**Impact.** A one-off provider/parse failure causes silent loss of all pairings + client identity, requiring manual re-pairing on every phone/desktop, with no diagnostic visible to the user. (`Reset` also wipes the keyset prefs that might otherwise be salvageable.)

**Suggested fix.** Only wipe on an actual decryption/auth failure (`KeyStoreException`/`AEADBadTagException` for the DataStore), never on a generic `RuntimeException`; keep the encrypted file on transient failures and retry later; back up the pre-files before reset; surface a user-visible "pairing data was reset" notice; log the exception type.

**Confidence:** Medium-High (code path is unambiguous; the transient trigger is reason-based, not device-tested).

---

### ACONN-11 — `handleDisconnect()` leaves stale session state (host, capabilities, feature states)

- **Severity:** Low
- **Type:** bug / edge case (stale state)
- **Location:** `connection/DeckConnectionManager.kt:628-673` (compare `disconnect()` 1224-1227)
- **Flow context:** Flow 7 (unexpected drop → reconnect)

**Description.** `disconnect()` clears `_connectedHost`, `_audioRoutingState`, `_audioBridgeState`, `_cameraState` (1224-1227). `handleDisconnect()` (the path for every unexpected drop) clears only `_liveMetrics`, `_obsState`, `_discordState` (644-646). `_connectedHost`, `_capabilities`, `_audioRoutingState`, `_audioBridgeState`, `_cameraState`, `_adbWirelessState`, `_screenShareState`, `_lastErrorMessage`, `_micError` remain at their last values while status is `RECONNECTING` — the notification (`DeckService.buildNotification`, `DeckService.kt:380`) and `ControlScreen` keep showing the previous host and the previous screen-share/ADB/camera state.

**POC (static-only).** Diff of the two cleanup blocks:
```
$ sed -n 642,652p .../DeckConnectionManager.kt
failPendingCallbacks("Connection lost")
onDisconnectCleanupListener?.invoke()
_liveMetrics.value = null
_obsState.value = null
_discordState.value = null
phoneMicStreamer.stopStreaming(); pcAudioPlayer.stop(); headsetMonitor.stop()
...
$ sed -n 1224,1227p .../DeckConnectionManager.kt
_connectedHost.value = null
_audioRoutingState.value = AudioRoutingStateData()
_audioBridgeState.value = AudioBridgeStateData()
_cameraState.value = CameraStateData()
```

**Root cause.** Two separate cleanup paths that drifted apart.

**Impact.** Cosmetic/UX stale state, and `isMicActive = discordState?.isMicActive == true` may briefly show the wrong state depending on consumers; low functional risk because most consumers gate on `status`.

**Suggested fix.** Extract a shared `resetTransientState()` used by both paths.

**Confidence:** High.

---

### ACONN-12 — DeckService keeps a non-timed partial wake lock for its whole lifetime; the reconnect loop can keep it alive indefinitely

- **Severity:** Low
- **Type:** perf/battery
- **Location:** `service/DeckService.kt:150-155, 429-447`; loop driver `DeckConnectionManager.kt:443-453, 675-690`
- **Flow context:** Flow 8 / Flow 9

**Description.** `acquireWakeLock()` takes `PARTIAL_WAKE_LOCK "desx:deck"` with `setReferenceCounted(false)` and **no timeout** (`@SuppressLint("WakelockTimeout")`, `acquire()`), released only in `onDestroy()`. The service is `START_STICKY` and normally never stops while paired (`DeckService.kt:267-273`), and the reconnect/backoff loop + endpoint-invalid loop keep it indefinitely. When the daemon is unreachable for a long time (user away from home), the phone holds a wake lock and runs a 30 s retry + UDP-broadcast loop for as long as the process lives, with a persistent notification.

**POC (static-only).** No device is available to measure battery/Doze behaviour; the code is explicit:
```
$ sed -n 429,439p .../DeckService.kt
@SuppressLint("WakelockTimeout")
private fun acquireWakeLock() {
    ...
    newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "desx:deck").apply {
        setReferenceCounted(false)
        acquire()          // no timeout
    }
}
```

**Root cause.** Unbounded wake lock to keep the socket alive.

**Impact.** Battery drain / Doze exemption remains requested even when there is nothing to connect to; typical of "always-on" companion apps but the retry never escalates or gives up.

**Suggested fix.** `acquire(timeout)` + re-acquire on activity, or hold the lock only while `status == CONNECTED`; stop the reconnect loop after N attempts (with a user-facing "cannot reach desktop" state) and let Wi-Fi/discovery triggers restart it.

**Confidence:** High.

---

### ACONN-13 — Foreground-service type stays `mediaProjection` after the projection ends on its own

- **Severity:** Low
- **Type:** edge case / lifecycle
- **Location:** `service/DeckService.kt:284-309` (combine at 286-292), `service/DeckService.kt:312-376`; source `audio/PhonePlaybackStreamer.kt:47-57, 72-96`
- **Flow context:** Flow 8 (foreground service)

**Description.** `observeSession()`'s `combine` only includes `status`, `connectedHost`, `mic`, `cam`, `clipboard`; `isProjectionActive` is read ad-hoc inside the collector (`DeckService.kt:295`). When the OS or the user stops the projection (MediaProjection callback → `PhonePlaybackStreamer` sets `onProjectionStateChanged(false)` → `DeckConnectionManager.isProjectionActive = false`), no flow in the combine changes, so `promoteForeground` is not re-run and the service keeps `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` (plus its notification text) until some unrelated state change occurs.

**POC (static-only).** Flow composition shows the gap:
```
$ sed -n 286,296p .../DeckService.kt
combine(session.connectionManager.status, connectedHost, isMicLive, isCameraLive, isClipboardSyncLive) { ... }
    .collect { state ->
        val proj = session.connectionManager.isProjectionActive.value   // not part of combine
        promoteForeground(state.mic, state.cam, proj)
```
(`isProjectionActive` is a `StateFlow` in `DeckConnectionManager.kt:119-120`, updated in `onProjectionStateChanged` at 136-139.)

**Root cause.** Missing flow in the `combine`.

**Impact.** Over-privileged FGS type retained (Android uses the FGS type for permission checks; the system's privacy indicators are driven by the actual capture, so the visible impact is mainly incorrect service-type accounting / foreground-service-start exemptions). Low.

**Suggested fix.** Add `connectionManager.isProjectionActive` to the combine.

**Confidence:** High.

---

### ACONN-14 — `RecordingChunkSync` processes chunks on a non-ordered coroutine pool; the completion marker can overtake data chunks

- **Severity:** Low
- **Type:** edge case / race condition
- **Location:** `connection/RecordingChunkSync.kt:32-42, 44-95` (marker branch 57-60, stitch 89-91)
- **Flow context:** Flow 6 (`discord_recording_chunk` events)

**Description.** Every incoming chunk launches a new coroutine on the multi-threaded `Dispatchers.IO` pool and serialises with a `Mutex`:

```kotlin
fun enqueueChunk(chunk: DiscordRecordingChunkData) {
    scope.launch(Dispatchers.IO) {
        try { chunkSaveMutex.withLock { saveRecordingChunk(chunk) } } catch ...
    }
}
```

Neither dispatch nor mutex acquisition is FIFO for concurrently started coroutines. Chunk *content* is index-addressed (`chunk_%04d.opus`), so reordering of data chunks is harmless — but the daemon's finalisation marker (`is_last=true`, `data_b64=""`, emitted at `linux/mconnect/src/actions/discord.rs:1193`) triggers `stitchSessionChunks(...)` and nothing re-stitches afterwards. If the marker's coroutine reaches the lock before the tail of the still-pending data-chunk coroutines, the stitched file is truncated and the remaining chunks are left un-stitched in cache (the daemon already marked them sent/acked from an earlier pass). The same `is_last && dataB64.isEmpty()` branch also returns without sending any `discord_chunk_ack`.

**POC (simulated / measured).** A stand-alone coroutine harness that exactly mirrors the dispatch+mutex pattern (40 tasks launched back-to-back, 200 runs):
```
cd .../scratchpad/modules/android-connect/poc-chunk-order
kotlinc PocChunkOrder.kt -cp "<kotlinx-coroutines-core-jvm-1.9.0.jar>:/usr/share/kotlin/lib/kotlin-stdlib.jar" -d out
java -cp "out:<coroutines>:<stdlib>" PocChunkOrderKt
```
Observed:
```
runs where chunk processing order != enqueue order: 190 / 200
```
(Real WebSocket traffic is less bursty than this harness, so the probability in production is lower; the ordering guarantee is nevertheless absent.)

**Root cause.** Per-item `launch` on a pool + a mutex instead of a single ordered consumer (Channel/actor or a single-threaded dispatcher).

**Impact.** A narrow race that silently produces an incomplete "saved call" recording (and no ack for the marker). Also, on a stitch failure the chunk cache is kept forever (OggOpusStitcher only deletes on the clean path, `OggOpusStitcher.kt:158-160`).

**Suggested fix.** Use a single ordered channel/actor (`Channel<DiscordRecordingChunkData>` consumed by one coroutine) so chunks and the marker are processed strictly in arrival order; and delete the session chunk dir after both success and terminal failure.

**Confidence:** Medium (ordering measured; end-to-end manifestation is timing-dependent).

---

### ACONN-15 — Pairing with a blank token silently becomes `hello`; `welcome` fields are never validated

- **Severity:** Low
- **Type:** edge case
- **Location:** `connection/DeckConnectionManager.kt:495-522`, `connection/ConnectionMessageRouter.kt:44-79`, `pairing/QrPayload.kt:7-23`
- **Flow context:** Flow 3 step 5, Flow 5

**Description.** In `onOpen`, the client chooses `pair_request` only if `isPairingSession && !pendingPairingToken.isNullOrBlank()`; otherwise it sends `hello`. `QrPayload.pairingToken` is a non-null `String` with no non-empty validation, so a pasted "manual JSON" (the PairingScreen explicitly supports pasting JSON) with `"pairing_token": ""` sends `hello` on a *pairing* connection:
- If the phone is not paired yet → daemon `UNAUTHORIZED` → `AUTH_FAILED` (acceptable, but the message is misleading).
- If the phone **is** already paired (e.g. re-pair attempt after a daemon cert rotation or manual paste) → daemon replies `welcome` → `onWelcome` sets `CONNECTED`, while `isPairingSession` stays `true` and `pendingPairingToken` stays set (they are only cleared on `pair_response`/`auth_error`/`handleDisconnect`). The next disconnect therefore takes the pairing fail-fast branch (`:662-668`) setting `AUTH_FAILED` instead of reconnecting, and the pairing never calls `pair_response` so nothing new is persisted.

Separately: `welcome.protocolVersion` (must be 2) and `welcome.daemonId` (should equal the paired deck's `daemonId`) are parsed but never checked client-side; the client trusts whatever the pinned server says.

**POC (static-only).** Logic is three lines and a straight read:
```
$ sed -n 495,522p .../DeckConnectionManager.kt
if (isPairingSession && !pendingPairingToken.isNullOrBlank()) { ... pair_request ... } else { ... hello ... }
$ sed -n 201,211p .../DeckConnectionManager.kt   # onWelcome never touches isPairingSession / daemonId
```

**Root cause.** Token presence not validated at QR parse time; pairing-mode flag not cleared on `welcome`; handshake response fields not validated.

**Impact.** Confusing failure messages; and a stale pairing flag can silently disable auto-reconnect after an already-paired device re-runs an empty-token pairing.

**Suggested fix.** Reject empty `pairing_token`/blank fingerprint in `QrPayload.parse` for the pairing path; clear `isPairingSession` in `onWelcome`; validate `welcome.protocolVersion == CURRENT_PROTOCOL_VERSION` and `welcome.daemonId == deck.daemonId` (and surface a mismatch as `AUTH_FAILED`).

**Confidence:** High.

---

### ACONN-16 — Camera stream silently falls back to plaintext when no pin is configured

- **Severity:** Low
- **Type:** security hardening / defense-in-depth
- **Location:** `connection/DeckConnectionManager.kt:350-366, 1117-1165`, `camera/CameraStreamClient.kt:32-79` (plaintext branch at 41-49)
- **Flow context:** Flow 4 / `camera_start` flow

**Description.** `cameraStreamClient.sslSocketFactoryProvider` returns `null` when neither `deck.certFingerprintSha256` nor `pendingFingerprint` is set, and `CameraStreamClient.connect()` then writes the H.264 stream **and the `session_token` handshake in plaintext** over TCP to the (paired) host. With today's invariants the path is effectively dead (a connected session always has a pin, and `sanitizePairingState` purges pin-less decks), so this is a "fail-open instead of fail-closed" design issue: the transport security of the video socket is conditional on an unrelated field being non-null rather than being enforced.

Also in `startCamera`, the token fallback `result.message.substringAfter("session_token\":\"").substringBefore("\"")` (1142-1146) silently produces garbage (e.g. the whole message up to the first quote) when the daemon's message is not the expected JSON, and the port fallback defaults to 8766.

**POC (static-only).** No pin-less reachable state was found in the current tree (that is the mitigating factor):
```
$ sed -n 350,366p .../DeckConnectionManager.kt
sslSocketFactoryProvider = {
    val snap = tlsDeckState.get()
    if (snap.deck?.certFingerprintSha256 != null || snap.pendingFingerprint != null) sslContext.socketFactory else null
}
$ sed -n 41,49p .../camera/CameraStreamClient.kt
val s = if (sslFactory != null) { (sslFactory.createSocket(plain, host, port, true) as SSLSocket).apply { startHandshake() } } else { plain }
```

**Root cause.** Optional TLS.

**Impact.** If any future code path reaches `startCamera` with a pin-less deck, the camera session token and video go out unencrypted.

**Suggested fix.** Make the provider throw/return non-null only with an explicit failure when the pin is missing (`fail("No pinned certificate")`), never `null`.

**Confidence:** High for the code shape; Low practical exploitability.

---

## (c) Bugs considered and rejected / intentional

| Area | Observation | Why not a finding |
|---|---|---|
| `TlsPinningTrustManager.computeFingerprint` `"%02X".format(byte)` | signed `Byte` formatting trap | **Verified correct**: Java `Formatter` renders `Byte` as unsigned (`poc-tls` line 1: digest contains `EC/98/8E/...` and every group is 2 hex chars) |
| `AllowAllHostnameVerifier` | no hostname check | Intentional, and safe because the pin is mandatory and fail-closed (blank/empty pin always throws — reproduced) |
| `checkClientTrusted` empty, `getAcceptedIssuers()` empty | no client/chain checks | Client-side only; `X509TrustManager` is used for server-auth only |
| No TOFU / fingerprint-less pairing | a QR without `cert_fingerprint_sha256` cannot pair | Fail-closed by design (documented in `protocol/v2.md`) |
| `ClientKeyManager.chooseClientAlias` swallows exceptions → `null` | handshake would continue without client cert | Daemon requires client auth (`client_auth_mandatory() == true`), so it fail-closes on the server (`tls.rs:198`) |
| `ClientKeyManager` `setUserAuthenticationRequired(false)` | no user auth for the mTLS key | Documented design (background reconnect; `protocol/v2.md` §2) |
| `ClientKeyManager` deletes legacy alias | side effect on first use | One-time migration, intentional |
| `RecordingChunkSync` path traversal | `session_id` in a file path | Regex `^vc_[0-9]{1,20}(?:_[0-9a-f]{32})?$` + `canonicalFile.parentFile == cacheBase.canonicalFile` check; existing tests pass |
| `RecordingChunkSync` SHA-256 mismatch | chunk dropped without ack | Correct (integrity) |
| `sanitizePairingState` drops pin-less decks / clears invalid endpoints | data dropped at load | Documented migration; matches the daemon dropping legacy token-only entries |
| `BootReceiver` `exported="true"` | exported receiver | Only handles `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`, both protected broadcasts |
| `DeckService` `exported="false"`, `WidgetActionReceiver` `exported="false"`, `FileProvider` `exported="false"` + `grantUriPermissions` with only `cache-path clipboard_images/` | intent/provider surface | Correctly restricted |
| `DeckActionsWidgetProvider` `exported="true"` | `APPWIDGET_UPDATE` receiver | Uni-directional; unknown actions are ignored by `AppWidgetProvider.onReceive`; privileged toggles go through the unexported `WidgetActionReceiver` PendingIntents |
| `MainActivity` exported launcher | normal; widget actions via extra are handled only after `pendingWidgetAction` and gated on status | No privileged action reachable from outside (extras can only trigger mic/camera toggles *if* the user already granted permissions and is connected) |
| `usesCleartextTraffic="false"` + `ws://`→`wss://` rewrite | no cleartext | Verified |
| Missing `NEARBY_WIFI_DEVICES` | suspected permission gap for mDNS | Checked the installed SDK 36.1 sources: `NsdManager.discoverServices` has no `@RequiresPermission` for it (only `NETWORK_SETTINGS/*_STACK` on the system-only offload APIs), so no gap |
| `POST_NOTIFICATIONS` not requested from BootReceiver/ReconnectWorker | FGS notification hidden on Android 13+ | OS still runs the FGS; user requested notifications separately at connect time — not a security issue |
| `QrPayload.isExpired` seconds vs ms | unit mismatch | Daemon writes epoch **seconds** (`pairing.rs:235-248`) — consistent |
| `String.format("%04d", chunkIndex)` locale digits | Arabic-Indic digits in file names | Self-consistent within a locale; not a bug |
| `DeckLayoutManager` / `desx_audio_prefs` plain SharedPreferences | unencrypted non-secret settings | Only tile layout/audio tuning — not credentials |
| `TempDevModeController` disabling Developer Options on disconnect/start | turns settings off | Explicit user feature (toggle + persisted `enabled`), documented, covered by `TempDevModeControllerTest` |
| Remote `mic_set_enabled` / `camera_set_enabled` / `adb_wireless_set_enabled` / `notification_block_package` events | desktop can change phone state | Deliberate feature set; gated by the app's runtime permission checks (`startPhoneMic` checks `RECORD_AUDIO`, `startCamera` checks `CAMERA`) and by the mTLS pairing. Worth noting as an explicit trust assumption, not a bug |
| `DeckDiscoveryService` never shuts down `nsdCallbackExecutor` / never calls `stopDiscovery()` in production | one leaked single-thread executor per app process | Process-scoped singleton; negligible |
| ProGuard rules | possible stripping of serializers/workers | Audited `proguard-rules.pro`: `-keep` for `dev.desx.model.**`/`dev.desx.pairing.**` + `$$serializer` + `Companion`, `ListenableWorker` ctor, Tink; `compileDebugKotlin` + tests build. No missing rule identified |

---

## (d) Audit limitations

1. **No device / emulator.** All Android-runtime behaviour (Keystore/Consent, Compose recomposition, `Settings.Global` writes, WorkManager scheduling, FGS type promotion, MediaProjection, AudioRecord) was verified by reading code + deterministic simulations, never by executing the app. Findings ACONN-01–07, 10–16 are labelled *simulated* or *static-only*; only ACONN-08 and ACONN-09 are *reproduced* against real repo code.
2. **Simulation fidelity.** `poc-state-machine.py` is a hand-built model of `DeckConnectionManager`/`AutoConnectCoordinator`/`ReconnectWorker`/`DeckService`/`MainActivity` transitions with source line references; it proves the *logic*, not the Android runtime integration (e.g. exact WorkManager wake-up timing).
3. **Real-code POCs are limited to pure-JVM parts**: `DiscoveredDeck` (with OkHttp 4.12.0 URL parsing) and `TlsPinningTrustManager` (with an `android.util.Log` stub). Everything else in these files depends on Android framework classes.
4. **No live network peers** were contacted (no desktop daemon, no UDP/mDNS traffic). ACONN-05's trigger is therefore a reasoned code-path proof, not a captured packet.
5. **Daemon interaction** was checked statically against the same tree's `linux/mconnect` sources (protocol fields, event names, action dispatch, TLS verifier). The daemon itself was not audited beyond what the client contract needs; mismatch checks were limited to the messages the Android module sends/receives.
6. **Rust/daemon and UI modules outside the scope list** (audio, clipboard, camera, notifications, widget, tiles) were read only where required to judge an in-scope path (e.g. `PhoneMicStreamer` loop guard, `ClipboardSyncManager` gating, `WidgetActionReceiver`); no findings are claimed for them.
7. **Uncommitted changes:** the working tree is clean at the audited commit (`git status --short` empty), so "current working tree" == HEAD `ed7c373`.
8. **POC artifacts** (all under `.../scratchpad/modules/android-connect/`):
   - `poc-endpoint/PocEndpoint.kt`, `poc-endpoint/poc-endpoint-output.txt`
   - `poc-tls/PocTls.kt`, `poc-tls/android/util/Log.java`, `poc-tls/poc-tls-output.txt`
   - `poc-state-machine.py`, `poc-state-machine-output.txt`
   - `poc-chunk-order/PocChunkOrder.kt`, `poc-chunk-order/poc-chunk-order-output.txt`
   - `gradle-test.log` (baseline unit-test run)


---

# Part 5 — Android feature implementations (full module report)

# MConnect — Android Feature Implementations Audit (`android-features`)

| | |
|---|---|
| **Repository** | `/home/afnan/Projects/MConnect` (working tree, HEAD `ed7c373`, **clean**: `git status --porcelain` → 0 lines) |
| **Audit date** | 2026-12-27 |
| **Mode** | Read-only. No tracked file was modified. All POCs live under `…/scratchpad/modules/android-features/` |
| **Scope** | `android/app/src/main/java/dev/desx/{adb,audio,camera,clipboard,screen,notifications,widget}/` + widget/tile resources |
| **Baseline tests** | `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon` → **BUILD SUCCESSFUL**, 17 suites / 69 tests / 0 failures / 0 errors (`android/app/build/test-results/testDebugUnitTest/*.xml`) |
| **POC artifacts** | `…/scratchpad/modules/android-features/{poc_ogg,poc_tempdev,poc_stop_race,poc_logic}/` (+ `observed_output.txt` per POC) |

---

## (a) Module Overview & Full Flow

### a.1 Inventory (all files in scope, verified against the current tree)

| Area | File | Lines | Role |
|---|---|---|---|
| Wireless ADB | `adb/WirelessAdbManager.kt` | 151 | Reads/writes `Settings.Global.{adb_wifi_enabled,development_settings_enabled,adb_enabled}`; reads `persist.sys.permission.enable` via reflection |
| | `adb/TempDevModeController.kt` | 285 | Connection-driven state machine that keeps Developer Options on only while connected |
| | `adb/WirelessAdbTileService.kt` | 122 | QS tile → `session.enableAndConnectWirelessAdb()` / `disconnectWirelessAdb()` |
| Audio | `audio/PhoneMicStreamer.kt` | 497 | `AudioRecord` → DSP (gate/gain/tanh limiter) → async Opus (`0x01`) or PCM (`0x00`) |
| | `audio/OpusEncoderWrapper.kt` | 322 | `MediaCodec` async Opus encoder on a `HandlerThread`, bounded 4-frame queue |
| | `audio/PhonePlaybackStreamer.kt` | 199 | `AudioPlaybackCapture` (MediaProjection) → stereo Opus `0x03 || seq` |
| | `audio/PcAudioPlayer.kt` | 284 | `0x02 || seq` decoder → `AudioTrack` (48 kHz stereo), noisy receiver |
| | `audio/HeadsetMonitor.kt` | 107 | `AudioDeviceCallback` headset state → `phone_audio_device_state` |
| | `audio/OggOpusStitcher.kt` | 370 | Ogg Opus page rewrite + MediaStore export |
| | `audio/{AudioBridge,PhoneMic,MicRecord}TileService.kt` | 149/120/101 | QS tiles for the audio bridge, phone mic, `discord_record_toggle` |
| Camera | `camera/PhoneCameraStreamer.kt` | 376 | CameraX preview → encoder surface → H.264 annex-B |
| | `camera/CameraStreamClient.kt` | 105 | TLS socket to daemon `:8766`, `{"token":"…"}\n` handshake |
| | `camera/VirtualCameraTileService.kt` | 120 | QS tile → `DeckService.setCamera()` |
| Clipboard | `clipboard/ClipboardSyncManager.kt` | 546 | Text/image sync, echo suppression, sensitive filter, foreground listener |
| | `clipboard/ClipboardImageTransfer.kt` | 520 | `0x04` chunk framing, bounded reassembly, SHA-256, WebP recompression, cache wipe |
| | `clipboard/ClipboardTileService.kt` | 124 | QS tile → `toggleSync()` + immediate push |
| Screen share | `screen/ScreenSharePrefs.kt` | 92 | Persists scrcpy preset/flags |
| | `screen/ScreenShareTileService.kt` | 123 | QS tile → `session.startScreenShare()` / `stopScreenShare()` |
| Notifications | `notifications/DeckNotificationListenerService.kt` | 145 | `NotificationListenerService` → `notification_post` / `notification_remove` |
| | `notifications/NotificationFilterManager.kt` | 246 | Master/ongoing/blocklist filters, 500 ms debounce, 512-key forwarded set, privacy redaction |
| Widget | `widget/DeckActionsWidgetProvider.kt` | 304 | 5-button home-screen widget, snapshot observer |
| | `widget/WidgetActionReceiver.kt` | 120 | Unexported receiver for the widget's `PendingIntent`s |
| Resources | `res/layout/widget_mconnect_actions.xml`, `res/xml/widget_mconnect_actions_info.xml`, `res/xml/file_paths.xml`, `res/drawable/{bg_widget_*,ic_widget_*,ic_tile_*}` | — | Widget layout + FileProvider path (`cache-path clipboard_images/`) |

Supporting (out of module scope, used to establish flows): `session/DeckSession.kt`, `connection/DeckConnectionManager.kt`, `connection/RecordingChunkSync.kt`, `service/DeckService.kt`, `MainActivity.kt`, `DesxApp.kt`.

### a.2 Flow 1 — Wireless ADB + temporary developer-mode state machine

```
DeckSession.init (DesxApp.onCreate, main thread)
 ├─ TempDevModeController.reconcileInitial(status, deferWhenDisconnected = true)   DeckSession.kt:114-117
 │     active = store.enabled && hasWriteSecureSettings()
 │     CONNECTED        -> enableNow()
 │     DISCONNECTED     -> scheduleDisable() (30 000 ms)                         TempDevModeController.kt:148-165
 └─ connectionManager.status.collect { onConnectionStatusChanged(status, isUserDisconnected) }
                                                                                  DeckSession.kt:118-125
TempDevModeController state machine                                              TempDevModeController.kt:180-222
  ENABLE           : dev=1, then adb=1 if store.restoreUsbDebugging (and clear flag)
  DISABLE_NOW      : remember adb if on -> adb_wifi=0 (+ onWirelessAdbDisabled) -> adb=0 -> dev=0
  SCHEDULE_DISABLE : 30 s grace; timer re-checks store.enabled && !isConnectedNow
  NONE             : CONNECTING / AUTHENTICATING, repeated disconnect states
```
Side effects of this flow (all real, all user-visible device state):
* `Settings.Global.development_settings_enabled`, `Settings.Global.adb_enabled`, `Settings.Global.adb_wifi_enabled` are read **and written** (`WirelessAdbManager.kt:47-113`).
* `onWirelessAdbDisabled` → `sendAdbWirelessReport(enabled=false)` over the WSS channel (`DeckSession.kt:52-59`).
* Remote control: `adb_wireless_set_enabled` event → `handleRemoteWirelessAdbToggle()` (`DeckSession.kt:149-178`) writes `adb_wifi_enabled` directly (no persistence, no permission check fallback other than reporting).
* Toggling temp-dev mode itself → `TempDevModeController.setEnabled()` (`TempDevModeController.kt:112-140`).
* **Bypass paths** that write the same settings without going through the state machine: `DeckSession.enableAndConnectWirelessAdb()` (`DeckSession.kt:180-201`) and `DeckSession.startScreenShare()` (`DeckSession.kt:216-232`). Both set `development_settings_enabled=1` (and `adb_wifi_enabled=1`) but never touch `TempDevModeStore.enabled`, so nothing ever restores them (see **AFEAT-01**).

### a.3 Flow 2 — Phone mic: capture → DSP → encode → stream

```
DeckService ACTION_MIC_ON (or widget/tile -> DeckService.setMic)
  -> startForeground(connectedDevice|microphone)                       DeckService.kt:160-173, 332-376
  -> DeckSession.startMic -> DeckConnectionManager.startPhoneMic      DeckConnectionManager.kt:935-987
       checks RECORD_AUDIO + CONNECTED, micWanted=true, micGeneration++
       sends `discord_mic_start` (command-first, docs/audio.md "start/stop contract")
       on success: PhoneMicStreamer.startStreaming { micGeneration == g && micWanted }
PhoneMicStreamer (PhoneMicStreamer.kt)
  startStreaming: desiredGeneration++, lifecycleMutex {
      stopAndReleaseLocked(); createAudioRecord(source fallback CAMCORDER→VOICE_RECOGNITION→MIC)
      NoiseSuppressor / AcousticEchoCanceler / AutomaticGainControl attached to audioSessionId
      OpusEncoderWrapper(48000, 1, 48000)  -> prefix 0x01
      record.startRecording(); isStreaming=true; activeSessionGeneration=g
      scope.launch(IO) { loop: read 960 samples (20 ms) -> gate/gain/tanh limiter
          -> encoder.submitFrame(shortBuffer) ; !accepted -> pcmPacketBuffer[0]=0x00 + s16le
      }
  }
  onAudioChunk -> DeckConnectionManager.sendAudioChunk -> ws.send(ByteString)  (0x00/0x01)
```
Side effects: `AudioRecord` + three `AudioEffect`s created/destroyed per session; `_micLevel` StateFlow updates every other chunk (UI VU meter); FGS type `microphone` held only while live (`DeckService.promoteForeground`); `discord_mic_stop` sent on stop / disconnect / stall / VC-end reconcile (`DeckConnectionManager.kt:577-613, 989-998`). Daemon-side, `discord_mic_start` makes the Linux daemon create `desx_mic_sink`/`desx_mic` and set volumes/mutes (`linux/mconnect/src/actions/discord.rs:1417-1441`) — out of this module's scope.

### a.4 Flow 3 — Audio bridge (both directions) + headset monitor

```
HeadsetMonitor.start() on welcome (DeckConnectionManager.kt:209)  -> registerAudioDeviceCallback
  onChanged -> sendPhoneHeadsetState -> `phone_audio_device_state` (connected/device_type/device_name/projection_ready)
Daemon `audio_bridge_state` -> reconcileAudioBridge()  DeckConnectionManager.kt:1023-1042
  pc_to_phone : phonePlaybackStreamer.stop() ; pcAudioPlayer.start()
  phone_to_pc : pcAudioPlayer.stop() ; if projection ready -> phonePlaybackStreamer.start(bitrateKbps)
  else        : pcAudioPlayer.stop() ; phonePlaybackStreamer.stop()
PC -> Phone (0x02): ws binary -> PcAudioPlayer.enqueueWireFrame (strip 0x02+seq) -> MediaCodec Opus decoder
                    -> AudioTrack(USAGE_MEDIA, low-latency) ; ACTION_AUDIO_BECOMING_NOISY registered
Phone -> PC (0x03): MediaProjection consent (MainActivity -> DeckService ACTION_PROJECTION_GRANT)
                    -> PhonePlaybackStreamer.attachProjection -> AudioPlaybackCapture (excludeUid(self))
                    -> OpusEncoderWrapper(prefix 0x03, seq byte) -> ws binary
```
Side effects: `MediaProjection` consent + FGS type `mediaProjection`; `AudioRecord`/`AudioTrack`/`MediaCodec` (de)coder lifetime; FGS type is recomputed from `isProjectionActive` (`DeckService.kt:295-296, 341-343`); manual bridge start also changes the **PC** default sink (daemon `mute_pc_speakers`); `audio_bridge_stop` sent from the noisy receiver and from `onStopped`.

### a.5 Flow 4 — Recording chunk sync + stitching

```
daemon `discord_recording_chunk` event -> ConnectionMessageRouter -> RecordingChunkSync.enqueueChunk
  (Mutex-serialised IO coroutine) saveRecordingChunk (RecordingChunkSync.kt:44-95)
     validate session id (^vc_[0-9]{1,20}(_[0-9a-f]{32})?$) ; containment check
     decode base64 -> sha256 check -> cache/recording_chunks/<session>/chunk_%04d.opus
     onSyncedCountAdvanced(idx+1) ; send `discord_chunk_ack`
     isLast && dataB64 empty  -> completion marker: stitch only
     isLast                   -> ack, then stitchSessionChunks()
  stitchSessionChunks -> OggOpusStitcher.stitchToRecordings(context, sessionId, files)
     sortedBy(name) -> writeStitchedChunks(staged in cacheDir)
       tryUnifyStreams: chunk 0 keeps OpusHead/OpusTags, later chunks drop header pages,
                        serial/sequence/granule/EOS rewritten, CRC recomputed
       fallback: raw concatenation, source chunks kept
     MediaStore (>=Q) or public Recordings file (<Q) ; IS_PENDING 1->0 ; scan
     delete chunk files + session dir only when unification succeeded
```
Side effects: files under `cacheDir/recording_chunks/…`, a temp staged file in `cacheDir`, MediaStore inserts, `MediaScannerConnection` scan, `_syncedChunksCount` / `_lastSavedRecording` StateFlows (UI toast).

### a.6 Flow 5 — Virtual camera

```
startCamera(lifecycleOwner) (DeckConnectionManager.kt:1096-1166)
  permission + CONNECTED + paired endpoint checks
  -> `camera_start {resolution, fps, port:8766}` -> session_token + stream_port
  -> CameraStreamClient.connect(host, port, token): TCP(noDelay, 256 KiB sndbuf)
        optional TLS upgrade (pinned socket factory) -> {"token":"…"}\n -> expect "OK"
  -> PhoneCameraStreamer.startStreaming(lifecycleOwner)
        MediaCodec AVC encoder (surface input, CBR, 1 s I-frame, PREPEND_HEADER Q+, LOW_LATENCY R+)
        ProcessCameraProvider -> bindToLifecycle(lifecycleOwner, Preview->inputSurface)
        loop: dequeueOutputBuffer -> onH264Chunk -> CameraStreamClient.sendH264Chunk (raw socket write)
stopCamera: stopStreaming() + cameraStreamClient.disconnect() + `camera_stop`
torch/zoom/lens -> camera_set_control
```
Side effects: camera device + torch + `CAMERA` permission; FGS type `camera`; an **additional** TLS/TCP socket to `:8766`; `FLAG_KEEP_SCREEN_ON` from `MainActivity` while streaming; blackout overlay handled in `ui/CameraBlackoutOverlay.kt` (out of scope).

### a.7 Flow 6 — Clipboard text + chunked images

```
Foreground only: MainActivity.onResume -> attachForegroundListener()  (MainActivity.kt:755)
  OnPrimaryClipChangedListener -> readAndSendCurrentClipboard(isAutoTrigger=true)
     sensitive filter (EXTRA_IS_SENSITIVE >= T + label hints)         ClipboardSyncManager.kt:527-536
     FIFO MIME walk: allowed image + uri -> sendClipboardImage ; break on text/plain
     else coerceToText -> sendClipboard()  (1 MiB UTF-8 + 1.25 MiB wire limit)
        -> lastSentEcho.record(hash) -> `clipboard_set`
Desktop -> phone: `clipboard_update` -> onDesktopClipboardReceived -> lastSentEcho check
        -> lastReceivedEcho.record -> mainHandler.post(setPrimaryClip)
Images: `clipboard_image_offer` -> beginInbound (UUID/mime/sha/size/chunk-count validation)
        `0x04` frames -> appendChunk (seq-ordered, bounded, 15 s inactivity abort)
        complete -> sha256 -> FileProvider URI -> setPrimaryClip -> `clipboard_image_ack`
Outbound: readAndPrepareOutbound (50 MiB raw cap, magic bytes, WebP recompress <= 10 MiB)
        -> `clipboard_image_offer` -> chunk loop -> `0x04` frames
onDisconnect -> activeOutboundJob.cancel + imageTransfer.clearCache() + _lastSyncedImage=null
```
Side effects: reads the system clipboard; **writes** the system primary clip; files in `cacheDir/clipboard_images/`; FileProvider URI grants; Shell/binder IPC via `ClipDescription.extras`.

### a.8 Flow 7 — Notification listener / filter

```
DeckNotificationListenerService.onNotificationPosted(sbn)            (145 lines)
  filterManager.shouldForward: master / self-package "dev.desx" / isOngoing / blocklist / 500 ms debounce by key
  extract EXTRA_TITLE, EXTRA_TEXT, EXTRA_BIG_TEXT, EXTRA_SUB_TEXT
  redactContent(privacyMode) -> title="" body="New notification" subtext=null
  -> `notification_post` ; filterManager.markForwarded(key)
onNotificationRemoved: consumeForwarded(key) -> `notification_remove`
cancelNotification(key) (static, daemon→phone dismiss) ; isNotificationAccessGranted()
```
Side effects: reads all notifications (BIND_NOTIFICATION_LISTENER_SERVICE), forwarded over WSS; `clearForwardedKeys()` on service destroy/disconnect.

### a.9 Flow 8 — Screen share prefs/tile

`ScreenSharePrefs` (`desx_screen_share_prefs`) loads a `ScreenShareStartParams` from the persisted preset (`SMOOTH|BALANCED|SHARP`) + 5 flags; `ScreenShareTileService.onClick` either `session.stopScreenShare()` or `session.startScreenShare(prefs.currentParams())` — and the latter **also** enables Developer Options + Wireless Debugging (`DeckSession.kt:221-229`, see AFEAT-01).

### a.10 Flow 9 — Quick tiles and home-screen widget

* **7 QS tiles** (`ClipboardTileService`, `ScreenShareTileService`, `WirelessAdbTileService`, `PhoneMicTileService`, `AudioBridgeTileService`, `MicRecordTileService`, `VirtualCameraTileService`): each `combine`s session `StateFlow`s on `Dispatchers.Main.immediate` while listening, sets `qsTile.state`/`subtitle` and `updateTile()`. All are `exported=true` + `BIND_QUICK_SETTINGS_TILE` (`AndroidManifest.xml:75-151`; the permission attribute at lines 79, 90, 101, 112, 123, 134, 145).
* **Widget** `DeckActionsWidgetProvider` (`exported=true`, only `APPWIDGET_UPDATE`) + unexported `WidgetActionReceiver`; 5 immutable explicit `PendingIntent`s (request codes 100-105); `DesxApp.onCreate` → `startObserving()` single collector over 7 flows → `updateAll()`; `onUpdate` re-reads the snapshot.

### a.11 Side-effect matrix (what this module changes on the device)

| Category | Concrete effect | Where |
|---|---|---|
| Android settings | `development_settings_enabled`, `adb_enabled`, `adb_wifi_enabled` written | `WirelessAdbManager.kt:101-113`; callers `DeckSession.kt:184,206,223,225`, `TempDevModeController.kt:245-273` |
| Foreground service | `DeckService` types `connectedDevice|microphone|camera|mediaProjection`; partial wake lock `desx:deck` | `DeckService.kt:312-376, 430-446` |
| Audio routing/capture | `AudioRecord` + NS/AEC/AGC effects; `AudioTrack` USAGE_MEDIA without focus; `AudioPlaybackCapture` via MediaProjection; device callbacks | `PhoneMicStreamer.kt:232-288`, `PcAudioPlayer.kt:152-173`, `PhonePlaybackStreamer.kt:108-157`, `HeadsetMonitor.kt:84` |
| Files/caches | `cacheDir/recording_chunks/<session>/chunk_*.opus`, `cacheDir/mconnect-stitch-*.opus`, `cacheDir/clipboard_images/*`, MediaStore rows, public `Recordings/MConnect/*.opus` (<Q only) | `RecordingChunkSync.kt:50-76`, `OggOpusStitcher.kt:90-135`, `ClipboardImageTransfer.kt:55-147` |
| Network | WSS `:8765` (commands + binary 0x00-0x04), TCP/TLS `:8766` (camera), mDNS/UDP via `DeckDiscoveryService` | `DeckConnectionManager.kt:482-571, 815-917`, `CameraStreamClient.kt:32-79` |
| Permissions | `RECORD_AUDIO`, `CAMERA`, `WRITE_SECURE_SETTINGS` (must be granted via adb), notification listener bind, `QUERY_ALL_PACKAGES` | `AndroidManifest.xml:5-23` |
| System clipboard | Read (foreground listener) and write (desktop text/image) | `ClipboardSyncManager.kt:189-192, 272-280, 339-349` |
| Widget/tile UI | `AppWidgetManager.updateAppWidget`, `TileService.updateTile`, Toasts | `DeckActionsWidgetProvider.kt:141-150`, all tiles |

---

## (b) Findings

### AFEAT-01 — Screen Share and Wireless-ADB paths permanently enable Developer Options + Wireless Debugging, bypassing the temp-dev-mode controller

| | |
|---|---|
| **Severity** | High |
| **Type** | bug / security (hidden side effect, state not restored) |
| **Location** | `android/app/src/main/java/dev/desx/session/DeckSession.kt:216-232` (`startScreenShare`), `:180-201` (`enableAndConnectWirelessAdb`); entry points `screen/ScreenShareTileService.kt:76`, `widget/WidgetActionReceiver.kt:43`, `adb/WirelessAdbTileService.kt:75`, `widget/WidgetActionReceiver.kt:57` |
| **Confidence** | High |

**Flow context.** The "temporary developer mode" feature (`TempDevModeController`) exists to make `development_settings_enabled`/`adb_enabled`/`adb_wifi_enabled` follow the desktop connection and be restored on disconnect (docs/HANDOFF.md:269-271). Two other code paths write those same settings but never go through the controller and never set `TempDevModeStore.enabled`.

**Description.** `DeckSession.startScreenShare()` (lines 220-229) and `DeckSession.enableAndConnectWirelessAdb()` (lines 181-197) both do:

```kotlin
if (wirelessAdbManager.hasWriteSecureSettings() && !wirelessAdbManager.isWirelessDebuggingEnabled()) {
    if (!wirelessAdbManager.isDeveloperOptionsEnabled()) wirelessAdbManager.setDeveloperOptionsEnabled(true)
    wirelessAdbManager.setWirelessDebuggingEnabled(true)
    awaitWirelessDebuggingEnabled()
}
```

Consequences:
1. Tapping the **Screen Share** tile or widget button turns on Developer Options and Wireless Debugging on the phone. Nothing in the UI tells the user, and screen sharing (scrcpy over ADB) does not require the user to understand that Developer Options got enabled.
2. Because only `TempDevModeController.setEnabled()` writes `store.enabled = true` (`TempDevModeController.kt:121`), the controller's `reconcileInitial`/`onConnectionStatusChanged` treat temp-dev mode as **off** and never disable anything. The only `setDeveloperOptionsEnabled(false)` in the whole app is `TempDevModeController.kt:271`.
3. The only thing that ever turns wireless debugging off again is the user tapping the ADB tile/widget (`DesktopSession.disconnectWirelessAdb`, `DeckSession.kt:203-210`) or an explicit remote `adb_wireless_set_enabled`; neither is triggered by ending a screen share. `stopScreenShare()` (`DeckSession.kt:234-236`) only sends `screen_share_stop`.
4. `adb_wifi_enabled=1` keeps the device listening for ADB pair/connect on the LAN indefinitely — an attack-surface change that outlives the feature that caused it.

**POC (static; 100 % deterministic, reproduced by the read-only script).**

```
$ cd …/scratchpad/modules/android-features/poc_logic
$ python3 static_checks.py        # section "AFEAT-01"
  android/app/src/main/java/dev/desx/session/DeckSession.kt:221: if (wirelessAdbManager.hasWriteSecureSettings() && !wirelessAdbManager.isWirelessDebuggingEnabled()) {
  android/app/src/main/java/dev/desx/session/DeckSession.kt:222:     if (!wirelessAdbManager.isDeveloperOptionsEnabled()) {
  android/app/src/main/java/dev/desx/session/DeckSession.kt:223:         wirelessAdbManager.setDeveloperOptionsEnabled(true)
  android/app/src/main/java/dev/desx/session/DeckSession.kt:225:     val res = wirelessAdbManager.setWirelessDebuggingEnabled(true)
  android/app/src/main/java/dev/desx/session/DeckSession.kt:230: connectionManager.startScreenShare(params, onOutcome)

  grep: does anything disable dev options outside TempDevModeController?
   android/app/src/main/java/dev/desx/adb/TempDevModeController.kt:271: gateway.setDeveloperOptionsEnabled(false)
  grep: where is store.enabled set true (the only path that arms auto-restore)?
   android/app/src/main/java/dev/desx/adb/TempDevModeController.kt:121: store.enabled = true
```
POC status: **reproduced (static)** — a live POC would require writing real `Settings.Global` on a device (out of scope).

**Root cause.** ADB-enable preconditions were duplicated in `DeckSession` instead of being funnelled through `TempDevModeController` (or a shared helper that records the prior state and arms restore). The duplication also means `TempDevModeController`'s store cannot know the settings were changed.

**Impact.** Persistent, silent change to security-relevant device settings; the phone stays in "Developer Options + Wireless debugging on" state after the screen share ends; the app's own restore logic is bypassed (so even the temp-dev-mode feature cannot clean it up unless the user explicitly enables it later).

**Suggested fix.** Move the "ensure dev-options + wireless debugging" prelude into one gateway method (e.g. `TempDevModeController.ensure...`) that records the pre-state (`hadDevOptions`, `hadAdbWifi`) and arms restoration, or at minimum set `store.enabled = true` and let the status collect handle disable; add a unit test asserting `startScreenShare()` on a disconnected-then-idle device does not leave `development_settings_enabled=1`. Also show a one-line disclosure in the tile toast ("Enabling Wireless debugging (Developer options)").

---

### AFEAT-02 — `TempDevModeController` performs Settings writes outside its lock → lost-update race leaves Developer Options stuck ON (or ADB dead while connected)

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (state machine / concurrency) |
| **Location** | `android/app/src/main/java/dev/desx/adb/TempDevModeController.kt:216-221` (dispatch), `:245-273` (`enableNow`/`disableNow`), `:224-238` (grace timer), `:112-131` (`setEnabled`); callers on different threads: `DeckSession.kt:118-125` (`scope` = `Dispatchers.Default`) and `MainActivity.kt:659` (main) |
| **Confidence** | High |

**Flow context.** `setEnabled()` is invoked from a Compose button (main thread) while `onConnectionStatusChanged()` runs on `DeckSession.scope` (`Dispatchers.Default`), and the 30 s grace task runs on the same scope. Each entry point takes `synchronized(lock)` to *decide*, then calls `enableNow()`/`disableNow()` **after releasing the lock** (lines 216-221, 226-236, 126-130).

**Description.** `enableNow()`/`disableNow()` are multi-step read-modify-write sequences over `Settings.Global` (`WirelessAdbManager.kt:47-113`), each doing `getInt` → `putInt` → `getInt` over binder. Two of them can therefore interleave:
* `setEnabled(true, connected=true)` → `putInt(dev=1)` in flight;
* `onUserDisconnect()` → `disableNow()` sees `isDeveloperOptionsEnabled()==false` (the other write has not landed), so it issues **no** disable write;
* the first write completes → `development_settings_enabled=1` with `store.enabled=true`, `lastStatus=DISCONNECTED`, `isConnectedNow=false`, and no pending timer (user disconnect deliberately does not schedule one, line 170).

Symmetrically, the 30 s grace task's `disableNow()` can land its `putInt(dev=0)` *after* a reconnect's `enableNow()` — leaving Developer Options off (i.e. Wireless ADB dead) while `status == CONNECTED`.

There is no post-write verification or reconciliation, and `disableNow()`'s "if currently enabled then write" guards are themselves racy.

**POC — reproduced with the real controller source (unmodified) plus a fake gateway.**

```
$ cd …/scratchpad/modules/android-features/poc_tempdev
$ AJ=/home/afnan/Android/Sdk/platforms/android-36/android.jar
$ COR=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.2/*/kotlinx-coroutines-core-jvm-1.10.2.jar | head -1)
$ kotlinc StubConnectionStatus.kt StubWirelessAdbManager.kt PocTempDev.kt \
      /home/afnan/Projects/MConnect/android/app/src/main/java/dev/desx/adb/TempDevModeController.kt \
      -cp $AJ:$COR -d out
$ java -cp out:$AJ:$COR:/usr/share/kotlin/lib/kotlin-stdlib.jar PocTempDevKt
```
Observed (`poc_tempdev/observed_output.txt`):
```
== POC AFEAT-02a: user-disconnect DISABLE_NOW racing with an in-flight ENABLE ==
   writes: [development_settings_enabled=true]
   after user disconnect: status=DISCONNECTED store.enabled=true development_settings_enabled=true adb_enabled=false adb_wifi_enabled=false
   EXPECTED (documented): development_settings_enabled=false after explicit user disconnect
   RESULT: VIOLATION - Developer Options left ON while disconnected

== POC AFEAT-02b: 30s grace timer firing concurrently with a reconnect ENABLE ==
   writes: [development_settings_enabled=true, development_settings_enabled=true, development_settings_enabled=false]
   after reconnect: status=CONNECTED store.enabled=true development_settings_enabled=false adb_wifi_enabled=false
   EXPECTED: development_settings_enabled=true while CONNECTED
   RESULT: VIOLATION - Developer Options left OFF while connected (ADB killed)
```
The harness blocks inside the *first* `setDeveloperOptionsEnabled` call with a latch (modelling the real 1-4 ms binder write that HANDOFF.md:283 measured), and blocks `disableNow`'s write the same way; the two other methods are untouched. POC status: **reproduced** (real source, deterministic interleaving).

**Root cause.** The `lock` only guards decision state, not the side-effecting transitions; `enableNow()`/`disableNow()` are not serialised with each other.

**Impact.** Developer Options/Wireless debugging can be left enabled after an explicit disconnect (until the next connect+disconnect cycle) or disabled while connected (breaking ADB/scrcpy and the screen-share flow that just enabled it). Both violate the invariants codified in `TempDevModeControllerTest.kt`.

**Suggested fix.** Wrap the actual transition in a second mutex (or hold `lock` across `enableNow`/`disableNow` — the calls are a few ms and are not re-entrant from the same lock), or better, funnel all transitions through a single `apply(targetEnabled)` function that (a) serialises, (b) re-reads state after writing and (c) re-evaluates the desired state once more before returning. Add a regression test with a latch-instrumented gateway.

---

### AFEAT-03 — `stopStreaming()` cancels the job of a newer capture session (mic and camera)

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (race / generation counter) |
| **Location** | `audio/PhoneMicStreamer.kt:420-434` (esp. `:425 streamingJob?.cancel()`), field `:64-65`, assignment `:290`; same shape in `camera/PhoneCameraStreamer.kt:317-331` (esp. `:322 encoderJob?.cancel()`) |
| **Confidence** | Medium-High |

**Flow context.** Both streamers use the pattern "invalidate generation → flip flags → cancel job → serialise teardown under a `Mutex`". The teardown inside the mutex is correctly generation-guarded (`if (activeSessionGeneration <= stopGeneration)`), but the `streamingJob?.cancel()` / `encoderJob?.cancel()` call happens **before** the mutex and reads a `@Volatile` field that a concurrent `startStreaming()` can have replaced in the meantime.

**Description.** Interleaving:
1. `stopStreaming()` on thread A: `desiredGeneration++` (G+1), `isStreaming=false`, `_isStreamingFlow=…`, `_micLevel=…`, then preempted just before line 425.
2. `startStreaming()` on thread B: `desiredGeneration++` (G+2), takes `lifecycleMutex`, `startLocked` → `stopAndReleaseLocked()` (old job), creates a new `AudioRecord`, sets `activeSessionGeneration=G+2`, `isStreaming=true`, `streamingJob = J2`.
3. Thread A resumes: `streamingJob?.cancel()` cancels **J2** (the new session).
4. Thread A's queued block runs `activeSessionGeneration (G+2) <= stopGeneration (G+1)` → false → skips teardown.

Result: `isStreaming == true` (mic tile/UI and the daemon say "live") while the capture coroutine is dead: `AudioRecord` stays open and recording but nothing is read, encoded or sent. The stall detector cannot fire because the loop is cancelled, not stalled. The mirror-image state is also possible in `PhoneCameraStreamer` (camera encoder loop dead while `isCameraLive == true` — the desktop gets a frozen picture and the FGS keeps `camera` type).

**POC — deterministic with a scheduling hook; not observed in uninstrumented stress.**

```
$ cd …/scratchpad/modules/android-features/poc_stop_race
$ COR=$(ls ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.2/*/kotlinx-coroutines-core-jvm-1.10.2.jar | head -1)
$ kotlinc PocStopRace.kt -cp $COR -d out
$ java -cp out:$COR:/usr/share/kotlin/lib/kotlin-stdlib.jar PocStopRaceKt
```
Observed (`poc_stop_race/observed_output.txt`):
```
== POC AFEAT-03: stopStreaming() cancels the capture job of a NEWER session ==
   [deterministic] after stop: isStreaming=true streamingJobActive=false
   [deterministic] RESULT: VIOLATION - mic reported LIVE but capture coroutine is dead
   [repeat#0] after stop: isStreaming=true streamingJobActive=false
   [repeat#1] after stop: isStreaming=true streamingJobActive=false
   [repeat#2] after stop: isStreaming=true streamingJobActive=false
   [stress 50000 iters, no injected pause] final isStreaming=true jobActive=true sessionsStarted=49987 endStateViolation=false
```
`PocStopRace.kt` is a 1:1 transcription of `startStreaming`/`startLocked`/`stopStreaming`/`stopAndReleaseLocked` (only `AudioRecord`/Opus replaced by a dummy loop); `pauseBeforeJobCancel` is the preemption hook at the exact line where the original holds no lock. POC status: **reproduced (simulation)**; the uninstrumented 50 000-iteration stress did not hit the window (a few instructions wide; in the real code the two `StateFlow` writes between the flag flip and the cancel widen it). Confidence in the *defect* is high; frequency is low.

**Root cause.** A non-atomic "publish a new job" + "cancel whatever is in the field" pair; the generation guard was applied to the teardown but not to the cancel.

**Impact.** Silent capture death with a "live" indication: the desktop hears silence while the phone shows the mic as streaming (or the virtual camera freezes) until the user toggles it again; `AudioRecord`/`MediaCodec` handles are held until the next stop. It also breaks the documented invariant "A generation counter makes rapid On/Off/On taps converge" (docs/audio.md).

**Suggested fix.** Capture the job to cancel *before* bumping the generation (or hold `lifecycleMutex` around the flag flip + cancel), e.g.
```kotlin
suspend fun stopStreaming() = lifecycleMutex.withLock {   // or: val doomed = streamingJob; …
    val stopGen = desiredGeneration.incrementAndGet()
    isStreaming.set(false); … ; doomed?.cancel()
    if (activeSessionGeneration <= stopGen) stopAndReleaseLocked()
}
```
plus an assertion/test that `isStreaming && streamingJob?.isActive != true` is unreachable.

---

### AFEAT-04 — `OggOpusStitcher` reports success on empty/header-less output and then deletes the only copy of the recording

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (data loss) |
| **Location** | `audio/OggOpusStitcher.kt:43-62` (`writeStitchedChunks`), `:178-271` (`tryUnifyStreams`, esp. `:186-189` `if (pages.isEmpty()) continue` and `:266` `true`), `:150-160` (success branch deletes chunks) |
| **Confidence** | High |

**Flow context.** `RecordingChunkSync.saveRecordingChunk()` acks each chunk and, on `isLast`, calls `stitchSessionChunks()` → `OggOpusStitcher.stitchToRecordings()`. The only cleanup of the phone-side chunk cache happens in the success branch (lines 156-160).

**Description.** `tryUnifyStreams()` returns `true` (meaning "unified cleanly") in cases where it wrote nothing usable:
* chunk 0 (or every chunk) contains no parsable Ogg page → `pages.isEmpty()` → `continue` → loop ends → `return true` → `writeStitchedChunks` returns `false` ("no fallback") → `stitchToRecordings` copies a **0-byte** staged file into `Recordings/MConnect/Discord_Call_<session>.opus`, reports `Pair(true, path)`, and deletes every chunk file;
* chunk 0 is corrupt/unparsable but chunk 1..N are valid → the filter drops header pages and rewrites serial/sequence on the remaining audio pages with `targetSerial = 0`, producing a page stream **with no `OpusHead`** (invalid/unplayable Ogg Opus) that is still reported as success and whose sources are deleted.

Since the *only* surviving copy of a call recording exists as those cache chunks (the daemon deletes its desktop copy after the ack — `linux/mconnect/src/actions/discord.rs:1354` in `handle_chunk_ack` (1285-1365)), this is unrecoverable.

**POC — real compiled/source `OggOpusStitcher` + emulated tail of `stitchToRecordings` (the MediaStore part needs a device).**

```
$ cd …/scratchpad/modules/android-features/poc_ogg
$ AJ=/home/afnan/Android/Sdk/platforms/android-36/android.jar
$ kotlinc PocOgg.kt \
      /home/afnan/Projects/MConnect/android/app/src/main/java/dev/desx/audio/OggOpusStitcher.kt \
      -cp $AJ -d out
$ java -cp out:$AJ:/usr/share/kotlin/lib/kotlin-stdlib.jar PocOggKt
```
Observed (`poc_ogg/observed_output.txt`):
```
== POC AFEAT-04: OggOpusStitcher reports success on empty/headerless output ==
[A] rare-empty chunks: usedFallback=false stagedSize=0
    emulate tail => Pair(true, "Recordings/MConnect/Discord_Call_<session>.opus") -> deleted 2/2 chunk files, session dir deleted=true, staged bytes=0
[B] corrupt chunk0 + valid chunk1: usedFallback=false stagedSize=38
    output pages=1 serial=0 firstPayloadMagic='<short>'
    emulate tail => Pair(true, "Recordings/MConnect/Discord_Call_<session>.opus") -> deleted 2/2 chunk files, session dir deleted=true, staged bytes=38
[C] all-garbage chunk: usedFallback=false stagedSize=0
    emulate tail => Pair(true, "Recordings/MConnect/Discord_Call_<session>.opus") -> deleted 1/1 chunk files, session dir deleted=true, staged bytes=0
[control] valid single chunk: usedFallback=false stagedSize=116
```
`emulateStitchTail()` in `PocOgg.kt` mirrors lines 150-160 of `stitchToRecordings` after `writeStitchedChunks` returns (staged file placed in a separate temp dir, exactly like the real `File.createTempFile(…, context.cacheDir)`). POC status: **reproduced** for the unification verdict and the deletion logic; the MediaStore write itself is **static-only**.

**Root cause.** `tryUnifyStreams()` conflates "no exception was thrown" with "the output is a valid unified Ogg Opus stream"; there is no structural post-condition (at least one `OpusHead` written, ≥1 audio page, non-zero output) and no `pages.isEmpty()` failure path.

**Impact.** Silent loss of a call recording plus a 0-byte `.opus` file in `Recordings/MConnect` that the UI reports as "Call saved to …".

**Suggested fix.** Track `wroteHeader`/`wroteAudio`/`bytesWritten` and return `false` (→ the existing raw-concat fallback, which preserves all bytes and keeps the chunks) when chunk 0 produced no pages or no `OpusHead` page was emitted; additionally verify the staged file is non-empty before marking MediaStore `IS_PENDING=0` and deleting sources.

---

### AFEAT-05 — Recording chunk cache is never cleaned up on disconnect/failure (call audio left in app cache)

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug / privacy (cache & file cleanup) |
| **Location** | `connection/RecordingChunkSync.kt:50-76` (writes `cache/recording_chunks/<sessionId>/chunk_%04d.opus`), `audio/OggOpusStitcher.kt:150-160` (only success path deletes); no counterpart to `ClipboardSyncManager.onDisconnect()` |
| **Confidence** | High |

**Flow context.** Clipboard images get an explicit wipe-on-disconnect (protocol v1 §12.4: "wiped immediately on disconnect") via `DeckSession.onDisconnectCleanupListener` → `ClipboardSyncManager.onDisconnect()` → `imageTransfer.clearCache()`. Recording chunks have no equivalent.

**Description.** Chunk files are written before the ack, and deleted only if stitching succeeds (`OggOpusStitcher.kt:157-160`). They are therefore retained indefinitely when:
* the phone disconnects / the app is killed mid-recording (the daemon *keeps* segments on the desktop in that case: `stop_vc_record_internal(sync_to_phone=false)` → "segments kept on desktop"), so the phone never receives `is_last` and the partial session never reaches the stitcher;
* stitching used the raw-concat fallback (sources deliberately retained, with no retry path);
* stitching failed (e.g. AFEAT-06 on Android 8/9).

There is no TTL, size cap, startup sweep or disconnect hook (`grep -rn recording_chunks` → only `RecordingChunkSync.kt:50`).

**POC (static, read-only script).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-05
   android/app/src/main/java/dev/desx/connection/RecordingChunkSync.kt:50: val cacheBase = File(context.cacheDir, "recording_chunks")
   => only RecordingChunkSync references recording_chunks; no disconnect/expiry cleanup.
```
POC status: **static-only** (requires a device to observe real file state; the claim is a total absence of code, verifiable by grep).

**Root cause.** No owner for the chunk-cache lifecycle; cleanup was co-located with the (single) success path.

**Impact.** Unbounded `cacheDir` growth (10 s @ 64 kbps Opus ≈ 80 KB per chunk → ≈ 28 MB/hour of call) and call audio remaining readable in the app's cache directory after disconnect (in tension with the module's otherwise strict wipe-on-disconnect privacy stance for clipboard images).

**Suggested fix.** Add `RecordingChunkSync.onDisconnect()`/`pruneStaleSessions(maxAge)` invoked from `DeckSession.onDisconnectCleanupListener` and from `DesxApp.onCreate`, mirroring `ClipboardImageTransfer.clearCache()`; delete the session dir also when `stitchToRecordings` falls back after N attempts.

---

### AFEAT-06 — Stitched recordings can never be saved on Android 8/9 (API 26-28), which is inside `minSdk`

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (SDK assumption / permission gap) |
| **Location** | `audio/OggOpusStitcher.kt:110-123` (direct-file fallback); `AndroidManifest.xml` (no `WRITE_EXTERNAL_STORAGE`); `android/app/build.gradle.kts` (`minSdk = 26`) |
| **Confidence** | High |

**Flow context.** `stitchToRecordings()` only uses MediaStore when `SDK_INT >= Q` (line 94). On API 26-28 the code falls through to `outputStream == null` and writes `File(Environment.getExternalStoragePublicDirectory("Recordings"), "MConnect")/<name>` with a plain `FileOutputStream`.

**Description.** Writing to public external storage on API 26-28 requires the dangerous `WRITE_EXTERNAL_STORAGE` permission (declared **and** granted at runtime). The manifest declares neither `WRITE_EXTERNAL_STORAGE` nor `READ_EXTERNAL_STORAGE`, and the app never requests a storage permission (targetSdk 36). `mkdirs()` fails silently and `FileOutputStream(targetFile)` throws `FileNotFoundException (EACCES)`, which is caught at line 165 → `Pair(false, "… Permission denied")`. The user always sees "Failed to stitch recording: …" on Android 8/9, the staged (valid) file is deleted in `finally`, and the chunk files are left behind (compounding AFEAT-05).

**POC (static + SDK-branch simulation).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-06
  manifest permissions mentioning storage/media:
   android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"
   WRITE_EXTERNAL_STORAGE present: False
   READ_EXTERNAL_STORAGE present : False
  minSdk = 26; VERSION_CODES.Q = 29 -> API 26,27,28 take the direct-file branch
  simulated SDK branch selection:
    API 26: direct FileOutputStream into public Recordings (needs WRITE_EXTERNAL_STORAGE)
    API 27: direct FileOutputStream into public Recordings (needs WRITE_EXTERNAL_STORAGE)
    API 28: direct FileOutputStream into public Recordings (needs WRITE_EXTERNAL_STORAGE)
    API 29: MediaStore (Q+)
```
POC status: **static-only** (deterministic from code + manifest; a device write cannot be performed in a read-only audit).

**Root cause.** The pre-Q fallback was written assuming the app could write public storage, but the storage permission was removed (or never added) when scoped storage was adopted.

**Impact.** Discord VC recording export is completely broken on Android 8/9 (`minSdk 26`), with a confusing error and leaked chunks. Also on API 29-30 the same public-directory fallback would be equally broken if MediaStore ever returned `null`.

**Suggested fix.** For API < 29 either declare + request `WRITE_EXTERNAL_STORAGE` (with `maxSdkVersion="28"`) or (better) write to `getExternalFilesDir(Environment.DIRECTORY_MUSIC)` / app-specific external storage and expose it via MediaScanner; treat "no output stream" as a hard error earlier so the staged file and chunks are kept.

---

### AFEAT-07 — MediaProjection consent and the `mediaProjection` foreground-service type survive an unexpected disconnect

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug / security (state not released) |
| **Location** | `connection/DeckConnectionManager.kt:644-652` (`handleDisconnect` stops the streamer but never releases the projection), `:1228` (only `disconnect()` releases), `:1081-1086` (`releaseMediaProjection` is only reachable from `DeckService.kt:229`, itself only reachable from `DeckService.stopProjection` which has **no** live caller); `audio/PhonePlaybackStreamer.kt:90-96`; `service/DeckService.kt:295-296, 341-343` |
| **Confidence** | High |

**Flow context.** The user grants `MediaProjection` once in `MainActivity` → `DeckService.ACTION_PROJECTION_GRANT` → `attachMediaProjection()` → `PhonePlaybackStreamer.attachProjection()` (stores `mediaProjection`, sets `_isProjectionActive = true`). The docs state "Android requires `MediaProjection` user consent **per session**" (docs/features/audio-routing.md:110).

**Description.** On any non-user disconnect (`onFailure`/`onClosed` → `handleDisconnect`, or a daemon restart), `handleDisconnect` calls `phonePlaybackStreamer.stop()` inside `scope.launch` but never `releaseProjection()`. `DeckService.onDestroy()` (line 454-462) does not release it either. Therefore:
* the `MediaProjection` object (and its consent token) stays alive and registered;
* `_isProjectionActive` stays `true`, so `DeckService.observeSession()` keeps `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` on the notification/FGS (its `shouldStop` condition also includes `!proj`, line 300);
* on reconnect, `onWelcome` → `sendPhoneHeadsetState()` reports `projection_ready = true` (`DeckConnectionManager.kt:1012-1021`), so the daemon's auto-bridge can immediately restart `phone_to_pc` capture (`reconcileAudioBridge`) without any new consent prompt, even though the previous user consent was for a previous session.

**POC (static call-site enumeration).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-07
  releaseProjection call sites:
   …/DeckConnectionManager.kt:1084: phonePlaybackStreamer.releaseProjection()
   …/DeckConnectionManager.kt:1228: phonePlaybackStreamer.releaseProjection()
   …/PhonePlaybackStreamer.kt:90:   fun releaseProjection() {
  handleDisconnect() teardown:   (644-652) … phoneMicStreamer.stopStreaming(); pcAudioPlayer.stop();
                                 headsetMonitor.stop(); scope.launch { phonePlaybackStreamer.stop() }
  disconnect() teardown:         (1223-1228) handleDisconnect(socket) … phonePlaybackStreamer.releaseProjection()

$ grep -rn "releaseMediaProjection\|stopProjection" android/app/src/main/java/dev/desx
  ./connection/DeckConnectionManager.kt:1081:    fun releaseMediaProjection() {
  ./service/DeckService.kt:71:        fun stopProjection(context: Context) {
  ./service/DeckService.kt:229:                session.connectionManager.releaseMediaProjection()
  (stopProjection itself has no call site)
```
POC status: **static-only** (a live POC would require a device + user consent dialog).

**Root cause.** Projection teardown was attached to the *user* disconnect path only, while the *unexpected* disconnect path was modelled on the audio streamers (stop capture ≠ release consent).

**Impact.** A screen-capture/audio-capture consent outlives the session it was granted for; the MIC-capture-capable `AudioPlaybackCapture` can be restarted over a later connection without re-prompting; the FGS keeps an extra type (`mediaProjection`) and a redirected `MediaProjection` callback for an unbounded time.

**Suggested fix.** Call `phonePlaybackStreamer.releaseProjection()` from `handleDisconnect()` (and from `DeckService.onDestroy()`), i.e. treat the consent as session-scoped exactly as the docs describe; and make `stopProjection()` reachable from the UI/notification so the user can revoke it manually.

---

### AFEAT-08 — Virtual camera is bound to the Activity's lifecycle, so it freezes on rotation/recreation while the app still reports "Live"

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (lifecycle assumption / state not restored) |
| **Location** | `MainActivity.kt:252`, `MainActivity.kt:306` (`connectionManager.startCamera(this@MainActivity)`), `connection/DeckConnectionManager.kt:1155-1157` → `camera/PhoneCameraStreamer.kt:208` (`provider.bindToLifecycle(lifecycleOwner, …)`), state owner `DeckConnectionManager.kt:368-374` (app-scoped `DeckSession`) |
| **Confidence** | Medium-High |

**Flow context.** `PhoneCameraStreamer` lives in the app-scoped `DeckConnectionManager` (`DeckSession`), but CameraX use cases are bound to whatever `LifecycleOwner` the caller passed. When started from the app UI, that is the `MainActivity` instance; when started from the widget/tile, `DeckService` passes itself (`DeckService.kt:187`).

**Description.** CameraX unbinds automatically when the `LifecycleOwner` reaches `DESTROYED`. `MainActivity` has no `configChanges` for orientation in the manifest, so a rotation (or "Don't keep activities", or a theme change) destroys and recreates the Activity. `PhoneCameraStreamer` is not informed: `isStreaming` remains `true`, `_isStreamingFlow` remains `true` (tile, widget, FGS notification all say "Virtual Camera streaming"), `MediaCodec` keeps running (with `KEY_REPEAT_PREVIOUS_FRAME_AFTER`, so it emits repeat frames of the last captured frame) and the TLS socket stays open — but no new frames ever arrive from the camera until the user toggles the camera off/on. Nothing in `PhoneCameraStreamer` observes lifecycle destruction or rebinds.

**POC (static: call-site + binding evidence).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-08
   android/app/src/main/java/dev/desx/MainActivity.kt:252: connectionManager.startCamera(this@MainActivity)
   android/app/src/main/java/dev/desx/MainActivity.kt:306: connectionManager.startCamera(this@MainActivity)
   android/app/src/main/java/dev/desx/service/DeckService.kt:187: session.connectionManager.startCamera(this) { ok, _ ->
   android/app/src/main/java/dev/desx/camera/PhoneCameraStreamer.kt:208: camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview)
```
POC status: **static-only** (needs a device/emulator to observe the frozen stream).

**Root cause.** The extractor (`DeckSession`) is application-scoped but the camera producer is bound to a UI-scoped owner, with no rebinding on owner replacement.

**Impact.** Silent frozen virtual camera after every rotation/config change while all UI, tiles, widget and the desktop believe it is streaming; the camera FGS type and the camera device (with the privacy indicator) stay engaged.

**Suggested fix.** Bind the camera to a deterministic app-scoped owner (e.g. the `DeckService`'s `LifecycleService` lifecycle, or a `LifecycleRegistry` owned by `PhoneCameraStreamer`), or observe `LifecycleOwner` destruction and call `stopStreaming()` so at least the state is truthful.

---

### AFEAT-09 — Headset-unplug (`ACTION_AUDIO_BECOMING_NOISY`) does not stop local PC-audio playback

| | |
|---|---|
| **Severity** | Medium |
| **Type** | bug (edge case / audio routing) |
| **Location** | `audio/PcAudioPlayer.kt:78-85` (receiver), `:200-206` (registration); `connection/DeckConnectionManager.kt:126-130` (callback sends only `audio_bridge_stop`) |
| **Confidence** | High |

**Flow context.** `ACTION_AUDIO_BECOMING_NOISY` is the platform's signal for "the output route just broke and audio is now blasting out of the speaker". `PcAudioPlayer` registers the receiver and, when running, calls `onNoisyDisconnect()`.

**Description.** The callback in `DeckConnectionManager` does nothing but `sendCommand("audio_bridge_stop")`. The local `AudioTrack` keeps playing until the daemon answers with a new `audio_bridge_state` and `reconcileAudioBridge()` calls `pcAudioPlayer.stop()`. The receiver handler itself does not call `stop()`, pause/flush the track, or duck it. If the WebSocket is down or the daemon is restarted/slow, `handleDisconnect` will eventually stop it — but only if the socket actually fails; a slow-but-alive daemon leaves the speaker blasting. Note the class name/semantics imply the receiver is a local safety stop.

**POC (static trace of the handler and the only stop call sites).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-09
  PcAudioPlayer.kt:80:  if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && running.get()) {
  PcAudioPlayer.kt:82:      onNoisyDisconnect()
  DeckConnectionManager.kt:126-129: private val pcAudioPlayer = PcAudioPlayer(context) { scope.launch { sendCommand("audio_bridge_stop") } }
  pcAudioPlayer.stop() call sites: 648 (handleDisconnect), 1030/1038 (reconcileAudioBridge)  <- both network-driven
```
POC status: **static-only** (audio routing cannot be exercised without a device).

**Root cause.** A local safety invariant was implemented as a remote command round-trip.

**Impact.** Up to a network round-trip (or an unbounded time with a stalled daemon) of PC audio (which may contain private call/meeting audio) played over the phone loudspeaker after the headset is unplugged — precisely what `ACTION_AUDIO_BECOMING_NOISY` exists to prevent.

**Suggested fix.** Stop locally first, then inform the daemon:
```kotlin
private val pcAudioPlayer = PcAudioPlayer(context) {
    pcAudioPlayer.stop()                 // local, synchronous safety stop
    scope.launch { sendCommand("audio_bridge_stop") }
}
```

---

### AFEAT-10 — Notification listener forwards sensitive notification content (unlike the clipboard path)

| | |
|---|---|
| **Severity** | Medium |
| **Type** | security / privacy |
| **Location** | `notifications/DeckNotificationListenerService.kt:60-94`; `notifications/NotificationFilterManager.kt:47-62`; contrast `clipboard/ClipboardSyncManager.kt:527-536` |
| **Confidence** | Medium |

**Flow context.** Every posted notification whose package is not blocked is forwarded verbatim (`EXTRA_TITLE`/`EXTRA_TEXT`/`EXTRA_BIG_TEXT`/`EXTRA_SUB_TEXT`) to the desktop, unless the global `privacyMode` switch is on.

**Description.** `shouldForward()` only checks master switch, self package, `isOngoing`, blocklist and a 500 ms debounce. The listener never inspects `Notification.visibility` (`VISIBILITY_SECRET`, `VISIBILITY_PRIVATE`), never checks whether the notification is marked sensitive (`Notification.FLAG_SENSITIVE`/"only alert once"-style hints, or a `publicVersion` being set), and has no keyword/field heuristic. As a result OTP/2FA codes, password-manager and banking notifications are pushed in clear text to the desktop (and to whatever notification surface the daemon/desktop uses, which may be a lock-screen or a TMUX/notification daemon with weaker privacy), unless the user turns on global privacy mode — which then blanks *everything*, including benign apps.

Contrast: the clipboard path does exactly this filtering (`EXTRA_IS_SENSITIVE` on Android 13+, plus label hints "password"/"credential"/"secret"). The asymmetry suggests the notification path was overlooked.

**POC (static; verified no `visibility`/`sensitive` reference exists in either notification file).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-10
  DeckNotificationListenerService.kt:71-76: NotificationFilterManager.redactContent(privacyMode = filterManager.privacyMode.value, …)
  grep: is visibility / sensitivity ever inspected?
  (clipboard DOES honour EXTRA_IS_SENSITIVE + label hints:)
   ClipboardSyncManager.kt:530: if (desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true) {
```
(Also verified against `android-36/android.jar`: `Notification` exposes `visibility`, `VISIBILITY_SECRET/PRIVATE/PUBLIC`; there is no public `EXTRA_IS_SENSITIVE` constant — so the correct hook is `notification.visibility` + `setPublicVersion`/`extras` heuristics.) POC status: **static-only**.

**Root cause.** No per-notification sensitivity classification; privacy was implemented as one global on/off switch.

**Impact.** One-time codes and private message content leave the phone by default whenever notification sync is enabled (notification access defaults to all apps; the blocklist is empty by default).

**Suggested fix.** In `shouldForward()`/`onNotificationPosted()` redact or drop notifications whose `visibility == Notification.VISIBILITY_SECRET` (or that carry a public version / match app-level sensitive flags), and add a per-app "redact content" mode; reuse the clipboard's sensitive-hint list for the title/label.

---

### AFEAT-11 — Widget renders stale "active" tiles as bright green/red while the header says "Offline"

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (tile/widget state desync) |
| **Location** | `widget/DeckActionsWidgetProvider.kt:250-266` (`bindTile`: `active` is evaluated before `connected`), `:178-235` (all five tiles pass `connected` + `active`); stale state sources: `connection/DeckConnectionManager.kt:644-652` resets `_liveMetrics`, `_obsState`, `_discordState` but **not** `_screenShareState` or `_adbWirelessState` (only `disconnect()` at `:1226-1227` resets `_audioBridgeState`/`_cameraState`) |
| **Confidence** | High |

**Flow context.** The widget snapshot comes from `screenShareActive = screenShareState.value.active`, `adbConnected = adbWirelessState.value.connected`, `micActive`, `recordActive`, `cameraActive`.

**Description.** After an unexpected disconnect (Wi-Fi loss, daemon restart), `_adbWirelessState` and `_screenShareState` keep their last values (the daemon owns them; nothing clears them on disconnect). `bindTile` checks `active && danger` / `active` **before** `connected`:
* a stale `adbConnected=true` / `screenShareActive=true` renders the tile with `bg_widget_tile_active` + `COLOR_SUCCESS` **green**, and a stale `recordActive` renders `bg_widget_tile_danger` + red;
* only the header dot/subtitle say "Offline".

Tapping such a tile then hits `WidgetActionReceiver.onReceive`'s `status != CONNECTED` branch, which shows "MConnect is disconnected" and forces a reconnect — contradicting the green state the user just saw.

**POC (faithful logic simulation of `bindTile`).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-11
  simulated bindTile() for a disconnected session with stale active flags:
   wireless ADB stale     connected=False active=True -> icon=COLOR_SUCCESS (green), bg=bg_widget_tile_active
   mic stale              connected=False active=True -> icon=COLOR_SUCCESS (green), bg=bg_widget_tile_active
   screen share stale     connected=False active=True -> icon=COLOR_SUCCESS (green), bg=bg_widget_tile_active
   recording stale        connected=False active=True -> icon=COLOR_DANGER (red), bg=bg_widget_tile_danger
```
POC status: **reproduced (simulation)** of the styling decision; the stale-input half is **static** (no code clears those two flows).

**Root cause.** The colour cascade prioritises `active` over connectivity, and two cross-module state flows are not reset when the connection drops.

**Impact.** Misleading home-screen state (a "live, streaming" widget for a disconnected deck); the widget also keeps advertising a screen share / ADB session the desktop has already forgotten.

**Suggested fix.** In `bindTile`, gate on `connected` first (`connected && active` → active style; `!connected` → dimmed/unavailable style), and reset `_adbWirelessState`/`_screenShareState` to their defaults in `handleDisconnect()` (or derive `active = connected && …` in `snapshotFromSession`).

---

### AFEAT-12 — MediaStore entry left `IS_PENDING=1` forever if the copy into the output stream fails

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (edge case / cleanup) |
| **Location** | `audio/OggOpusStitcher.kt:102-107` (insert with `IS_PENDING=1`), `:125-128` (copy), `:131-135` (`IS_PENDING=0`), `:165-170` (catch/finally) |
| **Confidence** | High |

**Flow context.** `stitchToRecordings()` inserts a MediaStore row, then copies the staged file into it, then flips `IS_PENDING` to 0.

**Description.** If `openOutputStream()` returns `null`, or the copy throws (disk full, revoked URI, process death), control jumps to the catch at line 165. The already-inserted MediaStore row is never deleted and keeps `IS_PENDING=1`, which makes it invisible/unavailable to other apps while still occupying a database row (and any partially written bytes). Repeated failures accumulate orphan pending rows; `finally` only deletes the staged temp file.

**POC.** Static (code path read; no device access to MediaStore in this audit). POC status: **static-only**.

**Root cause.** No rollback of the inserted row on the error path.

**Impact.** Invisible orphan entries in the audio collection; the user sees "Failed to stitch recording" with no indication that a phantom entry exists.

**Suggested fix.** In the `catch`, `outputUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }` (and keep the staged file for one retry), or write the full bytes into the MediaStore stream before inserting the row's `IS_PENDING=0` transition with a `try/finally`.

---

### AFEAT-13 — Audio Bridge tile's "Allow Phone Audio" is a dead end: it opens MainActivity without the action that asks for MediaProjection

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (flow gap / tile UX) |
| **Location** | `audio/AudioBridgeTileService.kt:71-90`; `MainActivity.kt:270-320` (only `EXTRA_WIDGET_ACTION == mic_on|camera_on` are handled), `:282` (`createScreenCaptureIntent` only from an explicit UI click) |
| **Confidence** | High |

**Flow context.** When the daemon reports `awaiting_projection` (PC headset connected, phone headset absent) the tile shows "Allow Phone Audio". A TileService cannot start an activity result, so it launches `MainActivity`.

**Description.** The launched intent carries **no** extra (`AudioBridgeTileService.kt:74-76` sets only flags). `MainActivity` only reacts to `DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION` (`mic_on` / `camera_on`) and otherwise just opens the home screen. The user sees the app open with no prompt and has to hunt for the Audio Bridge card to tap the projection button; the tile keeps saying "Allow Phone Audio".

**POC (static).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-13
  AudioBridgeTileService.kt:71: bridge.status == "awaiting_projection" && !proj -> {
  AudioBridgeTileService.kt:74-76: val launch = Intent(this, MainActivity::class.java).apply { flags = … }   // no extra
  MainActivity only acts on EXTRA_WIDGET_ACTION == mic_on/camera_on:
   MainActivity.kt:297: DeckActionsWidgetProvider.ACTIVITY_ACTION_MIC_ON -> {
   MainActivity.kt:304: DeckActionsWidgetProvider.ACTIVITY_ACTION_CAMERA_ON -> {
```
POC status: **static-only**.

**Root cause.** The tile reused the "open the app" intent instead of an action-bearing intent like the mic/camera tiles do.

**Impact.** One-tap tile flow silently does nothing (besides opening the app); the user must know to press the projection button in the audio card.

**Suggested fix.** Add `ACTIVITY_ACTION_PROJECTION` to `DeckActionsWidgetProvider`, attach it in `AudioBridgeTileService`, and handle it in `MainActivity`'s `LaunchedEffect(pendingWidgetAction)` by calling `requestProjectionPermission()`.

---

### AFEAT-14 — Clipboard tile shows its result Toast from the WebSocket callback thread and from a destroyed TileService scope

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (IPC/provider misuse / thread) |
| **Location** | `clipboard/ClipboardTileService.kt:74-80`; contrast every other tile, e.g. `audio/MicRecordTileService.kt:61-67`, `adb/WirelessAdbTileService.kt:64-81`, `screen/ScreenShareTileService.kt:64-82` which all re-post via `scope.launch { … }` on `Dispatchers.Main.immediate` |
| **Confidence** | Medium |

**Flow context.** `ClipboardTileService.onClick` calls `syncManager.readAndSendCurrentClipboard { ok, msg -> Toast.makeText(this, …).show() }`.

**Description.** That callback is invoked from `ClipboardSyncManager.sendClipboard`'s `connectionManager.sendClipboard(...) { … onOutcome(ok, msg) }` which is executed either on the OkHttp WebSocket reader thread (`onCommandResult`, `DeckConnectionManager.kt:223-227`) or from the 10 s timeout coroutine on `DeckSession.scope` (`Dispatchers.Default`, `DeckConnectionManager.kt:705-712`) — never on the main thread. `Toast.makeText(...).show()` is therefore called off the main thread (platform-dependent: can throw / drop on some versions), *and* against a `TileService` instance that the system may already have unbound and destroyed. The sibling tiles that show callback-driven toasts (`MicRecordTileService.kt:63`, `ScreenShareTileService.kt:66/78`, `WirelessAdbTileService.kt:65/77`) all re-post via `scope.launch` on `Dispatchers.Main.immediate`; the clipboard tile is the only one that toasts directly from the callback. Additionally, the whole `onClick` body after `toggleSync()` relies on the async callback, so when the shade closes the toast is simply lost.

**POC (static).** Verified by reading all seven tile `onClick` implementations: only `ClipboardTileService` invokes `Toast` from a callback without `scope.launch`/`Handler`. POC status: **static-only** (threading/crash behaviour is device-Android-version dependent).

**Root cause.** Inconsistent thread handoff; the author assumed the callback was synchronous/main-thread.

**Suggested fix.** Wrap both toasts in `Handler(Looper.getMainLooper()).post { … }` or `scope.launch { … }` (as the other tiles do), and prefer the `applicationContext` for the Toast.

---

### AFEAT-15 — Camera encoder: keyframes larger than 256 KiB lose their SPS/PPS on API < 29 (and oversized config buffers are never cached)

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (edge case, SDK assumption) |
| **Location** | `camera/PhoneCameraStreamer.kt:236-255`, `:125-130` (`KEY_PREPEND_HEADER_TO_SYNC_FRAMES` only for Q+) |
| **Confidence** | High (logic), Medium (frequency) |

**Flow context.** On API 29+ the encoder is told to prepend SPS/PPS to sync frames; on API 26-28 the streamer caches `BUFFER_FLAG_CODEC_CONFIG` in `spsPpsBytes` and manually prepends it to keyframes. The stream is written raw (annex-B) to a v4l2loopback device (`linux/.../actions/camera.rs:678`, `tokio::io::copy`).

**Description.** The manual prepend (`isKeyFrame && spsPpsBytes != null && SDK_INT < Q`) lives inside the `length <= chunkBuffer.size` (256 KiB) branch. A keyframe larger than 256 KiB takes the `else` branch and is forwarded with `onH264Chunk(bigBuffer, 0, length)` — no SPS/PPS. Likewise an oversized `isConfig` buffer is *sent* instead of cached, so `spsPpsBytes` stays `null` and **all** later keyframes are headerless. At the default 4 Mbps / 1 s GOP a 1080p I-frame can exceed 256 KiB, so the condition is reachable.

**POC (faithful branch transcription + evaluation).**
```
$ cd …/scratchpad/modules/android-features/poc_logic
$ python3 camera_keyframe_poc.py > camera_keyframe_output.txt
  API 28 (Android 9) - KEY_PREPEND_HEADER_TO_SYNC_FRAMES is not set (only set for API >= 29):
     120000 bytes -> keyframe PREPENDED with 30B SPS/PPS
     300000 bytes -> frame as-is (BIG path, no SPS/PPS handling)
      60000 bytes -> frame as-is
     => the 300000-byte keyframe is sent WITHOUT SPS/PPS (decoder cannot start a stream from it)

  Also: on the big path an oversized *config* buffer is emitted to the stream instead of being cached:
     300000 bytes -> frame as-is (BIG path, no SPS/PPS handling)
      50000 bytes -> frame as-is
     sps kept after loop: None  (None => every later keyframe is also sent headerless)
```
POC status: **reproduced (simulation)** — the script quotes the real source lines and transcribes only the branch decision.

**Root cause.** The `spsPpsBytes` prepend/caching logic was only implemented on the small-buffer path.

**Impact.** On Android 8/9 the virtual camera stream can become undecodable for a GOP (and permanently if the config buffer was oversized); the daemon's v4l2 device then shows a frozen/garbled frame.

**Suggested fix.** Move the `isConfig` caching and the pre-Q SPS/PPS prepend before/around the size branch (allocate `ByteArray(sps.size + length)` regardless of `length`).

---

### AFEAT-16 — `Settings.Global` I/O on the main thread (app startup and the temp-dev-mode toggle)

| | |
|---|---|
| **Severity** | Low |
| **Type** | perf (blocking IO on main) |
| **Location** | `session/DeckSession.kt:114-117` (called from `DesxApp.onCreate`), `:128-133`; `adb/TempDevModeController.kt:112-140, 257-273`; `adb/WirelessAdbManager.kt:22-28` (constructor) |
| **Confidence** | High |

**Flow context.** `DesxApp.onCreate` constructs `DeckSession`, whose `init` calls `tempDevModeController.reconcileInitial(...)`, which can synchronously run `disableNow()` → up to 6 `Settings.Global` binder calls; `WirelessAdbManager`'s constructor also reads two `Settings.Global` keys and reflects into `SystemProperties`. `MainActivity.kt:659` calls `setTempDevModeEnabled()` (→ `enableNow()`/`disableNow()`) directly from a Compose click handler.

**POC.** Static; `Settings.Global.getInt/putInt` are synchronous binder calls to `system_server` (measured by HANDOFF.md:283 at 1-4 ms each on the reference devices). POC status: **static-only**.

**Root cause.** No dispatching of the controller's Settings I/O off the main thread.

**Impact.** StrictMode violations and a measurable cold-start jank; worst case an ANR on a slow OEM settings provider (multiple sequential reads/writes at startup).

**Suggested fix.** Run `reconcileInitial`/`setEnabled` on `Dispatchers.IO` (the coroutine scheduler already exists in `DeckSession.scope`), keeping `_isEnabled` as the source of truth.

---

### AFEAT-17 — Clipboard cache wipe invalidates the system clipboard URI (paste fails after disconnect) and leaves `_lastSyncedImage` dangling

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (edge case / cleanup side effect) |
| **Location** | `clipboard/ClipboardSyncManager.kt:225-231` (`onDisconnect` → `imageTransfer.clearCache()`), `clipboard/ClipboardImageTransfer.kt:136-147`, `:339-349` (primary clip set to the FileProvider URI), `res/xml/file_paths.xml` |
| **Confidence** | High |

**Flow context.** A desktop image is stored in `cacheDir/clipboard_images/<uuid>.<ext>` and installed as the **system primary clip** via `ClipData.newUri(contentResolver, "MConnect", uri)`.

**Description.** `onDisconnect()` deletes every file in that directory. The system clipboard still holds a `content://dev.desx.fileprovider/clipboard_images/...` URI to a now-deleted file, so any later paste (from another app, even long after the disconnect) fails to open the stream. `_lastSyncedImage` is also set to `null`, so the in-app preview disappears even though the user's clipboard conceptually still "has an image". There is no attempt to clear or replace the primary clip before wiping.

**POC (static).**
```
$ cd …/scratchpad/modules/android-features/poc_logic && python3 static_checks.py   # section AFEAT-17
  ClipboardSyncManager.kt:228: imageTransfer.clearCache()
  ClipboardImageTransfer.kt:140-144: val dir = File(context.cacheDir, CACHE_SUBDIR) … file.delete()
  ClipboardSyncManager.kt:341-342: ClipData.newUri(context.contentResolver, "MConnect", uri) ; clipboardManager.setPrimaryClip(clip)
  file_paths.xml: <cache-path name="clipboard_images" path="clipboard_images/" />
```
POC status: **static-only**.

**Root cause.** Privacy wipe implemented purely on the file layer without reconciling the OS clipboard that references those files.

**Impact.** Broken paste (`FileNotFoundException` inside the receiving app) after every disconnect once an image was synced; confusing UX that looks like an MConnect/FileProvider bug.

**Suggested fix.** Before `clearCache()`, if `clipboardManager.primaryClipDescription`/`primaryClip` references our FileProvider URI, either `clearPrimaryClip()` (API 28+) or replace it with a plain-text placeholder; keep the last image file until the clipboard no longer references it.

---

### AFEAT-18 — `CameraStreamClient` leaks sockets: TLS-upgrade failure leaves the plain socket open and a reconnect overwrites an existing connection

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (resource leak / edge case) |
| **Location** | `camera/CameraStreamClient.kt:32-79` (`plain` is a local; `socket`/`outputStream` are overwritten at `:69-70`), `:93-104` (`disconnect` only acts when `isStreaming` was true) |
| **Confidence** | High |

**Flow context.** `startCamera()` → `cameraStreamClient.connect(host, streamPort, token)`; `stopCamera()`/`disconnect()` closes.

**Description.**
1. If anything throws after `plain.connect(...)` but before the fields are published — most realistically `sslFactory.createSocket(...)` / `startHandshake()` throwing a `CertificateException`/`SSLHandshakeException`, or `writer.write` throwing — the `catch` calls `disconnect(e.message)`, which does `if (isStreaming.getAndSet(false))`; `isStreaming` is still `false`, so **nothing is closed** and the local `plain` (an open TCP socket with `soTimeout=5000` and `tcpNoDelay`) leaks until GC.
2. If `connect()` is called while a previous stream is live (e.g. `camera_start` retried after a `camera_error` that did not tear the socket down), the `socket`/`outputStream` fields are simply overwritten; the old socket is never closed, so the daemon keeps a `:8766` ingest connection (and its ffmpeg/v4l2 consumer) until the peer times out.
3. `disconnect()` also never runs `onDisconnected` when `isStreaming` is already false, so a failure that occurred before the flag was set produces no error surface beyond the log.

**POC.** Static (code read; requires a network peer to exercise). POC status: **static-only**.

**Root cause.** Socket ownership is tied to the `isStreaming` flag rather than to the local resource.

**Impact.** File-descriptor leak per failed camera attempt; stale daemon-side ingest session; the "camera already active" guard (`DeckConnectionManager.startCamera`) is state-based and does not notice the half-open socket.

**Suggested fix.** Keep the `plain`/`s` in a local `var` and close it in the catch; call `disconnect()` (or close `socket`) at the start of `connect()`; make `disconnect()` idempotent on the resource rather than on the flag.

---

### AFEAT-19 — Debounce token is consumed even when nothing is forwarded → a notification is dropped right after reconnecting

| | |
|---|---|
| **Severity** | Low |
| **Type** | edge case |
| **Location** | `notifications/NotificationFilterManager.kt:47-62` (`shouldForward` calls `debounceCache.shouldAllow(key)` as the last check), `notifications/DeckNotificationListenerService.kt:56, 92-94` |
| **Confidence** | High |

**Flow context.** `shouldForward()` mutates the debounce cache as a side effect of a *predicate*; then `onNotificationPosted` may still bail out (`DesxApp.instance?.session?.connectionManager ?: return`, no connection, or an exception) **before** `markForwarded(key)`.

**Description.** `debounceCache.shouldAllow(sbn.key)` records `now` for the key whenever the filter passes — including the common case where the phone is disconnected and the notification is never sent. A notification with the same key posted again within 500 ms (very common: chat updates, progress notifications, OTP re-posts) is then dropped by the debounce check, even if the connection has just come up. Conversely `markForwarded()` is only reached after the send, so `forwardedKeys` (512-entry LRU) is consistent, but the two structures disagree about "what was actually forwarded".

**POC.** Static; the debounce cache itself is unit-tested (`NotificationDebounceCache`) and behaves as documented — the defect is the placement of the side effect in the predicate. POC status: **static-only**.

**Root cause.** State mutation inside a pure-looking filter predicate combined with an early return after the filter.

**Impact.** Occasional missed notification updates immediately after connect/flap; no user-visible error.

**Suggested fix.** Split the filter into a pure check + an explicit `commitForward(key)` called only after `sendNotificationPost` succeeds (or check connectivity before evaluating the debounce).

---

### AFEAT-20 — A failed mic source-mode restart leaves the phone mic silently dead while the daemon believes it is live

| | |
|---|---|
| **Severity** | Low |
| **Type** | bug (error handling / state desync) |
| **Location** | `connection/DeckConnectionManager.kt:315-326` (`setMicSourceMode`), `audio/PhoneMicStreamer.kt:207-216` (`restartForSourceMode` returns `Boolean`), `:229-236` (record creation can fail for every candidate) |
| **Confidence** | High |

**Flow context.** Changing `MicSourceMode` from the Audio Tuning UI triggers a live restart: `micGeneration++`, then `phoneMicStreamer.restartForSourceMode { micGeneration == g && micWanted }`.

**Description.** The launched coroutine ignores the returned `Boolean`. If `createAudioRecord` fails for every candidate (e.g. a source restricted by the OEM while another app holds the mic, or the mode maps to a blocked source) `restartForSourceMode` stops and releases the recorder and returns `false` — but `micWanted` stays `true`, `discord_mic_start` has already been accepted by the daemon and is never rescinded, `_micError` stays `null`, and `reconcileDiscordState` will not intervene because the daemon still reports `isMicActive = true`. The user sees "Microphone live" while the desktop receives pure silence until the mic is toggled twice.

**POC.** Static. POC status: **static-only**.

**Root cause.** The restart is fire-and-forget without checking the result or reporting failure.

**Impact.** Silent audio loss with a "live" indicator and no error toast; only recoverable by toggling the mic.

**Suggested fix.** Check the result and, on `false`, run the same failure path as `startPhoneMic` (`sendCommand("discord_mic_stop")`, `reportMicError(...)`, `fail(...)`), or re-invoke `startPhoneMic` to retry with the new source.

---

### AFEAT-21 — `PcAudioPlayer` plays PC audio without requesting audio focus (hidden audio behaviour)

| | |
|---|---|
| **Severity** | Info |
| **Type** | bug (edge case) |
| **Location** | `audio/PcAudioPlayer.kt:152-173` (no `requestAudioFocus`), `:244-283` (`stop()`), `connection/DeckConnectionManager.kt:1023-1042` |
| **Confidence** | High |

**Description.** The `AudioTrack` uses `USAGE_MEDIA`/`CONTENT_TYPE_MUSIC` with `PERFORMANCE_MODE_LOW_LATENCY`, but the player never requests audio focus and never handles `ACTION_AUDIOFOCUS_LOSS`. Consequently the phone's music/podcast keeps playing on top of the bridged PC audio (two mixed streams), and MConnect's own bridged audio is not paused when the user starts another media app or takes a call. Also `reconcileAudioBridge("pc_to_phone")` starts playback automatically on a daemon state event with no phone-side confirmation.

**POC.** Static. POC status: **static-only** (audio focus requires a device).

**Impact.** Confusing audio mixing; no call-aware behaviour; the "bridge" is not exclusive as users would expect.

**Suggested fix.** Request transient audio focus (`AudioFocusRequest` with `AUDIOFOCUS_GAIN_TRANSIENT`) in `start()`, abandon in `stop()`, and treat focus loss as a bridge stop.

---

### AFEAT-22 — `PhonePlaybackStreamer.start()` leaks a live `AudioRecord` if `startRecording()` throws

| | |
|---|---|
| **Severity** | Info |
| **Type** | bug (resource leak) |
| **Location** | `audio/PhonePlaybackStreamer.kt:127-137` (local `record`), `:154-157` (`record.startRecording()` before the field is assigned), `:173-177` (catch → `stopLocked()` which only knows the fields) |
| **Confidence** | High |

**Description.** `record` is assigned to the `audioRecord` field only *after* `startRecording()` succeeds. If `startRecording()` throws (`IllegalStateException` when the projection/recorder is unavailable, `SecurityException`), the catch calls `stopLocked()`, which operates on `audioRecord` (still `null`) and `opusEncoder` (still `null`) — the local `AudioRecord` (already configured for playback capture, holding a recorder instance) is never `release()`d, and the local `OpusEncoderWrapper` (`encoder` created at line 139) is never released either (its `HandlerThread` + `MediaCodec` stay alive until GC).

**POC.** Static. POC status: **static-only**.

**Impact.** Leaked recorder/codec/HandlerThread per failed bridge start; on some devices the recorder holds the audio path, breaking the next capture attempt.

**Suggested fix.** Assign `audioRecord`/`opusEncoder` to the fields immediately after construction (or release the locals in a `catch`), mirroring `PhoneMicStreamer.startLocked`'s ordering.

---

## (c) Bugs considered and rejected / intentional

| Item | Why rejected / intentional |
|---|---|
| `TempDevModeController.setEnabled(false)` leaves the device untouched (does not disable Dev Options) | Explicitly codified by `TempDevModeControllerTest.togglingOffCancelsPendingTimerAndLeavesDeviceUntouched` and HANDOFF.md:271; the feature is "keep on while connected", the master switch only arms/disarms management. AFEAT-01 is the *opposite* problem (bypassed management), not this. |
| `TempDevModeController.setEnabled(true, isConnected = false)` immediately disables Dev Options | Tested (`togglingOnWhileDisconnectedDisablesImmediately`), documented. |
| `DeckNotificationListenerService.cancelNotification(key)` companion vs inherited `NotificationListenerService.cancelNotification(String)` | Verified by reading the compiled class: `service.cancelNotification(key)` resolves to the inherited framework member; the companion function is a member of `Companion`, not of the instance, so there is no recursion. Not a bug. |
| `PhoneMicStreamer` limiter constants 4767 vs 4768 on the negative branch | Intentional-looking mirror per `docs/audio.md:54` ("and the mirrored negative branch"); numeric asymmetry is cosmetic (both sides converge to ±32767 soft-knee). Mentioned only for completeness. |
| `PhoneMicStreamer` mid-stream fallback from `0x01` to `0x00` after `MediaCodec.onError` | Supported by the daemon (`classify_frame` handles both prefixes; protocol v1 §8). Only a transient glitch; the encoder-level queue comment about "without interleaving raw PCM mid-stream" refers to the pending queue path, not `onError`. |
| `ClipboardSyncManager` echo suppression keeps only one hash (`EchoHashTracker`/`EchoDigestTracker` single slot) | The daemon independently suppresses its own echo for 2 s (`actions/clipboard.rs:146, 632-634`) and Android's TTL is 3 s; second-order ping-pong requires the desktop to copy a *different* text that then matches a still-cached hash. No loop is reachable; matches protocol v1 §12.3. |
| `OggOpusStitcher` lexicographic chunk ordering (`sortedBy { it.name }` on `chunk_%04d.opus`) | Correct for indices < 10 000; 10 s chunks ⇒ ~27.8 h continuous recording before the first mis-sort. Not practically reachable. |
| `RecordingChunkSync` acks before stitching | Matches the daemon contract (`discord_chunk_ack` → daemon deletes its copy, `actions/discord.rs:1354`); documented in docs/audio.md. (The consequences of stitching failing afterwards are covered by AFEAT-04/-05/-06.) |
| `RecordingChunkSync` decrement/`onSyncedCountAdvanced(chunkIndex+1)` using max index | Cosmetic UI counter only; `_syncedChunksCount` is monotonic; no protocol impact. |
| Wire framing: `0x01`+Opus, `0x00`+1920 B PCM, `0x02/0x03`+seq+Opus, `0x04`+16 B UUID+u32 **BE** seq | Verified byte-for-byte against `protocol/v1.md` §8/§12.4 and `linux/.../audio_bridge.rs::pack_bridge_frame` / `clipboard_image.rs`. Android's `ByteBuffer` default big-endian matches the spec's "u32 BE"; header sizes 1/1/2/21 match. No mismatch found. |
| `WidgetActionReceiver` exported=false, `PendingIntent.FLAG_IMMUTABLE`, `isAllowedAction()` allowlist | Correct hardening; covered by `WidgetActionReceiverTest`. The exported `DeckActionsWidgetProvider` only handles AppWidget lifecycle actions. |
| Tile `scope.cancel()` in `onDestroy()` | TileService instances are not revived after `onDestroy()`, and `onStartListening` re-arms a fresh job on the same instance while only unbound (not destroyed). Acceptable. (The related *callback-after-destroy* issue is reported as AFEAT-14 because it also crosses threads.) |
| `NotificationFilterManager` caches unbounded? | Verified bounded: 256-entry debounce map with expiry sweep + oldest-eviction, 512-entry LRU forwarded-key map (`NotificationDebounceCache`, `ForwardedNotificationTracker`), with unit tests. |
| `Widget` reusing one `RemoteViews` for all widget ids, `AppWidgetManager` called off main thread via `session.scope` | `AppWidgetManager` is safe to call from any thread; reusing RemoteViews for multiple ids is the documented pattern. Not a bug. |
| `connectedDevice` FGS type for the WebSocket session | `FOREGROUND_SERVICE_CONNECTED_DEVICE` is declared and the type is permitted for an app holding `ACCESS_NETWORK_STATE`; `startForeground(...)` failures are caught and downgraded to the base type in `DeckService.promoteForeground` (`DeckService.kt:355-375`). No issue found. |
| `TempDevModeController` `restoreUsbDebugging` re-enabling `adb_enabled` on reconnect | Documented design (OEM clears `adb_enabled` when `dev=0`, HANDOFF.md:270) and tested (`restoresUsbDebuggingOnReconnectWhenOemClearedIt`). |

---

## (d) Audit limitations

1. **No device / emulator.** Nothing was executed against real Android APIs. `OggOpusStitcher` was compiled and executed as real code only for its pure parts (`writeStitchedChunks`, `tryUnifyStreams`, page helpers); anything touching `Context`/`MediaStore`/`MediaScanner`/`AudioRecord`/`MediaCodec`/`AudioTrack`/`Settings.Global`/`AppWidgetManager`/`TileService` is **static-only** (the android.jar stubs throw `Stub!`). Findings marked *static-only* (AFEAT-01, 05, 06, 07, 08, 09, 10, 12, 13, 14, 16, 17, 18, 19, 20, 21, 22) need a device to confirm runtime behaviour exactly as described.
2. **AFEAT-02 and AFEAT-04 POCs use the real sources** (`TempDevModeController.kt`, `OggOpusStitcher.kt`) compiled unmodified into a scratch module; the *surrounding* code (the MediaStore write + chunk deletion loop in `stitchToRecordings`, and the gateway's blocking behaviour) is emulated. They are labelled accordingly.
3. **AFEAT-03 POC is a faithful port, not the original class** (the original needs `AudioRecord`/`MediaCodec`). Its deterministic reproduction relies on an injected scheduling hook at a line where the original holds no lock; the uninstrumented 50 000-iteration stress did **not** reproduce it, so the *frequency* is unproven (the defect in the ordering is clear from the source).
4. **Cross-module context.** The calibration example given (a recording start silently unmuting the desktop sink/source) lives in the Rust daemon (`linux/mconnect/src/actions/discord.rs:1434-1438` inside `start_phone_mic`, reachable from the Android **Phone Mic** tile/widget → `discord_mic_start`). I confirm the Android trigger path (`PhoneMicTileService.onClick` → `DeckService.setMic` → `discord_mic_start`) but did **not** audit the daemon as part of this module; no daemon-side finding is claimed here. The same applies to `mute_pc_speakers` defaulting to `true` (Android's `startAudioBridge(target)` sends no value, so the daemon's persisted/default `true` applies and the bridge switches the PC default sink).
5. **No R8/release build, no lint, no instrumented tests, no KSP checks** were run; only the existing JVM unit tests (69 tests, all green) as a baseline.
6. **Scope.** `DeckConnectionManager`, `DeckSession`, `DeckService`, `MainActivity`, `RecordingChunkSync`, `ConnectionMessageRouter`, `ui/**` are outside this module; they were read only to establish the flows and to quote evidence for findings whose *root cause* is in a scoped file (AFEAT-01, -05, -07, -08, -09, -11, -20 mention them as flow context).
7. **Interleavings.** Two of the concurrency findings (AFEAT-02, AFEAT-03) need a specific thread interleaving; the POCs force it deterministically. Real-world probability was not measured and depends on Settings-provider latency and scheduler behaviour.
8. **Version drift.** Behaviour descriptions for `TileService`/`Toast`/`MediaProjection` reflect API 36 `android.jar` signatures and the module's `minSdk 26` / `targetSdk 36`; no Android 8/9 device was available, so AFEAT-06/-15 consequences are inferred from the documented permission/SDK rules rather than observed.

---

### Appendix — POC inventory & exact run commands

All paths relative to `S=…/scratchpad/modules/android-features`.

| POC | Files | Command |
|---|---|---|
| AFEAT-04 | `poc_ogg/PocOgg.kt` (+ real `OggOpusStitcher.kt`) | `kotlinc PocOgg.kt $REPO/android/app/src/main/java/dev/desx/audio/OggOpusStitcher.kt -cp $AJ -d out && java -cp out:$AJ:/usr/share/kotlin/lib/kotlin-stdlib.jar PocOggKt` |
| AFEAT-02 | `poc_tempdev/{PocTempDev,StubConnectionStatus,StubWirelessAdbManager}.kt` (+ real `TempDevModeController.kt`) | `kotlinc StubConnectionStatus.kt StubWirelessAdbManager.kt PocTempDev.kt $REPO/…/adb/TempDevModeController.kt -cp $AJ:$COR -d out && java -cp out:$AJ:$COR:/usr/share/kotlin/lib/kotlin-stdlib.jar PocTempDevKt` |
| AFEAT-03 | `poc_stop_race/PocStopRace.kt` | `kotlinc PocStopRace.kt -cp $COR -d out && java -cp out:$COR:/usr/share/kotlin/lib/kotlin-stdlib.jar PocStopRaceKt` |
| AFEAT-01/05/06/07/08/09/10/11/13/17 | `poc_logic/static_checks.py` | `python3 static_checks.py` |
| AFEAT-15 | `poc_logic/camera_keyframe_poc.py` | `python3 camera_keyframe_poc.py` |
| Baseline | gradle | `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon` |

`AJ=/home/afnan/Android/Sdk/platforms/android-36/android.jar`, `COR=~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.10.2/…/kotlinx-coroutines-core-jvm-1.10.2.jar`.

No repository file was created, modified or deleted (`git status --porcelain` → empty); no network peer, system audio or device was touched.


---

# Part 6 — Android Compose UI (full module report)

# MConnect Android Compose UI Audit

- **Repository:** `/home/afnan/Projects/MConnect` (read-only audit of current working tree at `ed7c373`; `git status --short` was clean before and after; only Gradle build outputs and scratchpad files were created)
- **Module scope:** `android/app/src/main/java/dev/desx/ui/**` plus the UI host `MainActivity.kt` (screens, cards, components, sheets, macro tiles, theme, `V2Formatters`, widget-triggered UI entry points)
- **Audit method:** full source read, static flow tracing into `connection/`, `session/`, `service/`, `clipboard/`, `camera/`, `audio/`, `pairing/`, `adb/`, and `widget/` to verify UI assumptions; standalone Kotlin/Java/Python POCs under the session scratchpad; existing Gradle unit test suite.
- **Baseline tests:** `./android/gradlew -p android testDebugUnitTest --no-daemon` → **BUILD SUCCESSFUL in 2m 39s**, all **17 suites / 69 tests passed** (0 failures/errors/skipped). Log: `$POC/../gradle-tests.log`.
- **POC root:** `export POC=/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/android-ui`
  - `poc-v2formatters/` — verbatim copy of `V2Formatters.kt` compiled with `kotlinc`
  - `poc-qr/` — ZXing 3.5.3 harness reproducing `PairingScreen.scanBarcode()`
  - `poc-state/` — Python state-machine simulations (`state_sims.py`, `static-evidence.txt`)

---

## (a) Module Overview & Full Flow

### 1. Process/entry model

- `DesxApp.onCreate()` creates the application-scoped `DeckSession` (connection manager, pairing manager, discovery, clipboard sync, wireless ADB/temp-dev-mode controller, screen-share prefs), creates the foreground notification channel, starts widget observation, and schedules `ReconnectWorker` if pairings exist (`DesxApp.kt:20-31`).
- `MainActivity` is the single Compose activity (`launchMode=singleTop`, `AndroidManifest.xml:38-47`), `enableEdgeToEdge()` with dark transparent system bars (`MainActivity.kt:108-112`). It does **not** own the socket/mic/camera; these survive Activity recreation (`MainActivity.kt:776-780`).
- `onCreate` captures the app version label (fallback `"0.1.0"`), reads battery-optimization exemption, builds the `CompositionLocalProvider` (overriding both Compose and Lifecycle `LocalLifecycleOwner` with the Activity so CameraX can bind), and sets the Compose root (`MainActivity.kt:107-736`).
- `onStart()` starts mDNS/UDP discovery and triggers a discovery burst (`MainActivity.kt:745-749`); `onStop()` deliberately leaves discovery app-scoped (`MainActivity.kt:771-774`).
- `onResume()` re-checks battery exemption, attaches the foreground clipboard listener, refreshes `WirelessAdbManager` state, and if connected queries `adb_wireless_get_state` + `screen_share_get_state` (`MainActivity.kt:751-762`). `onPause()` detaches only the clipboard listener (`MainActivity.kt:764-769`).
- `onNewIntent()` calls `setIntent()` and re-captures a widget fallback action (`MainActivity.kt:739-743`).

### 2. Navigation and routes

`AppScreen` enum (`MainActivity.kt:61-70`): `HOME`, `CONTROL`, `SCAN`, `SETTINGS`, `APP_NOTIFICATIONS`, `UPDATES`, `ABOUT`, `REQUEST_FEATURE`.

- State: `currentScreen`, `previousRoot`, `isBlackoutMode` are `rememberSaveable` (`MainActivity.kt:183-185`); there is no back stack beyond `previousRoot`.
- Initial route: `CONTROL` if `pairingManager.getPairedDecks()` is non-empty synchronously, else `HOME` (`MainActivity.kt:182`). Because the encrypted DataStore loads asynchronously, a cold start normally begins at `HOME`; the `LaunchedEffect(Unit)` later flips `HOME → CONTROL` once `awaitLoaded()` returns a paired deck (`MainActivity.kt:345-351`).
- `navigateTo(target)` only records `previousRoot` when leaving `HOME` or `CONTROL`, sets `currentScreen`, and closes the drawer (`MainActivity.kt:199-205`).
- `navigateBack()` (`MainActivity.kt:207-224`):
  - open drawer → close drawer;
  - `APP_NOTIFICATIONS` / `UPDATES` / `ABOUT` → `SETTINGS`;
  - `SCAN` → `connectionManager.disconnect()` then `previousRoot` **(see AUI-02)**;
  - `SETTINGS` / `REQUEST_FEATURE` → `previousRoot`;
  - otherwise `finish()`.
- `BackHandler` is enabled only when the drawer is open or `currentScreen` is neither `HOME` nor `CONTROL` (`MainActivity.kt:401-405`). When camera blackout is active, the whole `else` branch containing `BackHandler` is skipped (`MainActivity.kt:392-405`, see AUI-10).
- Top bar (`ui/components/MConnectTopBar.kt`): 72 dp row inside `statusBarsPadding`, menu button, title, optional trailing actions `None` / `ScanQr` / `Disconnect` / `Back`.
- Drawer (`ui/components/MConnectDrawer.kt`): 300 dp `ModalDrawerSheet` with only three destinations: **Pair new device** → `SCAN`, **Request new feature** → `REQUEST_FEATURE`, **Settings** → `SETTINGS`. There is no drawer entry back to `HOME`/`CONTROL`.
- Drawer gestures are disabled only on `ABOUT` and `UPDATES` (`MainActivity.kt:399`).

Connection-status side effects on navigation (`MainActivity.kt:359-390`):
- `CONNECTED`: `previousRoot = CONTROL`; if on `HOME` or `SCAN`, navigate to `CONTROL`.
- `AUTH_FAILED`: unless on `SCAN`, toast “Authentication failed. Re-pair device.” and force `HOME`.
- `DISCONNECTED`: if not on a sub-screen and (`isUserDisconnected` or pairing store loaded & empty), force `HOME`.
- `CONNECTING` / `AUTHENTICATING` / `RECONNECTING`: no navigation change.

### 3. Screen state and persistence map

| Screen/composable | Local state | Persistence |
|---|---|---|
| `MainActivity` shell | `currentScreen`, `previousRoot`, `isBlackoutMode` (`rememberSaveable`), `pendingWidgetAction` (`mutableStateOf`), `installedApps`/`isLoadingApps` (`remember`), `settingsListState` (`rememberLazyListState`), `drawerState` | Screen + blackout survive config change; installed apps reloaded per Activity recreation |
| `HomeScreen` | derived `pairedIds`, `nearbyUnpaired`, `discoveredById`; snackbar host | None (reads `PairingManager.storeState`, `DeckDiscoveryService.discoveredDecks`) |
| `ControlScreen` | `pendingKillTask`, `killingPid`, `killedPids` (`remember` mutable list), snackbar | None; lost on recomposition removal/rotation |
| `PairingScreen` | `hasCameraPermission`, `scannedPayload`, `scanError`, `manualTokenText`, `showManualEntry` (`remember` — none saveable) | None |
| `SettingsScreen` | `placeholderTheme`, `placeholderWallpaper` (local only), `adbPairingCode` (`remember`); receives hoisted `LazyListState` | Theme state not persisted at all; ADB code lost on rotation |
| `AppNotificationsScreen` | `appSearchQuery` (`remember`) | None |
| `AboutScreen` | reads package info/ABI | None |
| `UpdatesScreen` / `RequestFeatureScreen` | `remember` placeholder toggles / text | None |
| Widget / foreground service / QS tiles | external surfaces | Separate, see §10 |

Persistent stores touched by UI:
- `desx_audio_prefs`: `mic_gain` (float, default 1.5), `mic_mode` (default `MIC`), `mic_ns` (default true), `mic_aec` (default true), `mic_gate` (default true) (`MainActivity.kt:330-343`, writes `MainActivity.kt:597-619`). Loaded and applied on every Activity composition.
- `mconnect_clipboard_prefs`: sync enabled / skip sensitive / sync images (`ClipboardSyncManager.kt:37-40,161-168`).
- `desx_notification_prefs`: master / ignore ongoing / privacy / blocked package set (`NotificationFilterManager.kt:20-32,76-124`).
- `desx_screen_share_prefs`: preset + audio/stay-awake/turn-screen-off/view-only/new-display (`ScreenSharePrefs.kt:30-81`).
- `desx_temp_dev_mode_prefs`: temp dev mode enabled + restore-USB flag (`TempDevModeController.kt:46-65`).
- Pairing: encrypted Jetpack DataStore + Tink AEAD (`PairingManager.kt`), sanitized on load (drops entries missing cert fingerprint, clears bad endpoints).
- Discovery: in-memory `StateFlow` only.
- No persistence for clipboard last-synced card, metrics, or UI placeholders.

### 4. Permission and system-prompt flows

| Flow | Where | Behaviour / side effects |
|---|---|---|
| Camera (feature) | `MainActivity.kt:248-256, 304-310, 478-484` | `RequestPermission(CAMERA)`; on grant calls `connectionManager.startCamera(this)`; on deny toast “Camera permission required for Virtual Camera”. No rationale / settings deep link. |
| Camera (QR scan) | `PairingScreen.kt:59-69, 86-90, 169-202` | `hasCameraPermission` initialised once from `checkSelfPermission`; auto-launches permission request once on entry; Grant button relaunches request. No settings link; state does not refresh on resume. |
| Microphone | `MainActivity.kt:258-266, 297-303, 471-477` | `RequestPermission(RECORD_AUDIO)`; on grant `DeckService.setMic(this, true)`; deny toast. Permission checked only before the intent; errors surface via `micError` toast. |
| Media projection (phone → PC audio) | `MainActivity.kt:268-286, 514-525`; `DeckService.kt:201-226` | `StartActivityForResult(createScreenCaptureIntent())` only on API ≥ Q; result OK → `DeckService.grantProjection` (foreground service action `PROJECTION_GRANT`) → FGS promotion with `mediaProjection` type → `PhonePlaybackStreamer.attachProjection`; denial toast “Audio capture permission denied”; pre-Q toast only. |
| POST_NOTIFICATIONS | `MainActivity.kt:314-327, 352-355, 442` | Requested only on first auto-connect or saved-deck connect; launcher callback is empty (no state). Not requested from QR pairing or from Settings notification toggle. |
| Notification listener access | `SettingsScreen.kt:483-492` | Only opens `Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS` via `runCatching` with no error UI; there is no runtime check or status display in active v2 screens (see AUI-13). |
| Battery optimization | `MainActivity.kt:87-105, 580`; `SettingsScreen.kt:185-190` | Switch checked = `isIgnoringBatteryOptimizations`; toggling always calls `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with `package:` URI, fallback `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, fallback toast. State recomputed in `onResume`. |
| WRITE_SECURE_SETTINGS | `SettingsScreen.kt:369-387`; `WirelessAdbManager.kt:135-136` | Cannot be requested at runtime; UI offers a copied `adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS` command. No permission prompt. |
| Overlay | — | Camera blackout is an in-app Compose overlay (`CameraBlackoutOverlay.kt`), not a system overlay; no `SYSTEM_ALERT_WINDOW` permission exists in the manifest. `FLAG_KEEP_SCREEN_ON` is set only while camera streaming (`MainActivity.kt:226-233`). |
| QUERY_ALL_PACKAGES | `AndroidManifest.xml:22-23` | Install-time; used by `InstalledAppsLoader` and legacy `NotificationFilterSheet` to enumerate apps. |

### 5. Pairing flow (QR + manual)

1. Entry via Home top-bar camera (`ScanQr`), drawer “Pair new device”, or legacy `DiscoveryScreen` (unused).
2. `PairingScreen` shows “Run `mconnect pair` on your PC…”, a 280 dp black viewfinder (`CameraPreview`) with 190 dp accent frame, optional error row, optional “Approve this phone on X…” spinner with Cancel, and an expandable manual JSON entry.
3. `CameraPreview` uses CameraX `Preview` + `ImageAnalysis` (`STRATEGY_KEEP_ONLY_LATEST`, target 1280×720), a single-thread executor, `MultiFormatReader` limited to `QR_CODE`, and a one-shot `AtomicBoolean` throttle. On a decoded string it posts `currentOnQrDetected(text)` to the PreviewView.
4. `QrPayload.parse(raw)` (`QrPayload.kt:7-32`) decodes required JSON fields `endpoint`, `daemon_id`, `device_name`, `pairing_token`, `expires_at`, optional `cert_fingerprint_sha256`; `isExpired = (System.currentTimeMillis()/1000) > expiresAt`. Errors are shown as local `scanError` strings (“Invalid MConnect QR format”, “QR code has expired…”).
5. On success: `scannedPayload = payload`, then `MainActivity` constructs `PairedDeck(daemonId, deviceName, lastKnownEndpoint = payload.endpoint, certFingerprintSha256 = payload.certFingerprintSha256)` and calls `session.connect(deck, isPairing = true, pairingToken = payload.pairingToken)` (`MainActivity.kt:560-572`).
6. `DeckSession.connect()` resets user-disconnect, connects via `DeckConnectionManager`, schedules `ReconnectWorker` only for non-pairing connections, and starts `DeckService` (`DeckSession.kt:238-247`).
7. `DeckConnectionManager.connect()` stores the deck/pending fingerprint, clears last error, resets mic/reconnect state, then opens `wss://…`; on open (pairing session) sends `pair_request {pairing_token, device_id, device_name}` (`DeckConnectionManager.kt:495-508`).
8. Daemon approval (`pair_response status="approved"`) updates the pinned server/client fingerprints in `tlsDeckState` and calls `PairingManager.updatePairedDeck()` (upsert persists the deck) (`DeckConnectionManager.kt:173-199`). Rejection/auth error sets `AUTH_FAILED` and `lastErrorMessage`; pairing disconnects fail fast to `AUTH_FAILED` without reconnect backoff (`DeckConnectionManager.kt:662-668`).
9. `PairingScreen` watches `connectionStatus, lastErrorMessage`: `AUTH_FAILED` / `DISCONNECTED` while `scannedPayload != null` shows the error and clears the scanned payload (`PairingScreen.kt:76-84`). `CONNECTED` is handled by `MainActivity` navigating `SCAN → CONTROL`.
10. Cancel while scanned calls `onCancelPairing = { connectionManager.disconnect() }` (`MainActivity.kt:559`), which closes the socket and sets user-disconnected; it does **not** call `session.disconnect()` or navigate away. Back likewise disconnects (AUI-02).
11. Manual fallback trims text, parses the same `QrPayload` JSON, runs the same expiry check and `onPairSuccess` (`PairingScreen.kt:256-320`). No endpoint/token format validation beyond JSON decode.
12. `PairingManager.updatePairedDeck()` refuses invalid endpoints, performs optimistic in-memory update, then DataStore write (`PairingManager.kt:222-240`); `sanitizePairingState()` later drops decks missing certificate fingerprints and clears invalid endpoints (`EncryptedPairingSerializer.kt:27-45`).
13. Assumed daemon behaviour: emits the pairing JSON with seconds-based `expires_at`; `pair_response` with `status` + `cert_fingerprint_sha256`; mTLS handshake with client cert pinning; TLS listener on endpoint.

### 6. ControlScreen — device control cards, process kill, clipboard preview

`ControlScreen` receives only data callbacks; it has **no `connectionStatus` parameter** (`ControlScreen.kt:61-89`). It renders:
- Conditional `AudioBridgePermissionBanner` when `audioBridgeState.status == "awaiting_projection" && !isProjectionActive` (`ControlScreen.kt:217-223`).
- Quick control grid `tiles.chunked(5)` (2 rows of 5): Mic, Camera, Screen, Record, Clipboard, Audio routing cycle, Wireless debug, Vol up, Vol down, Mute (`ControlScreen.kt:116-185, 350-441`). Each tile is a `Column` with `clickable(role = Role.Button)` and semantics `contentDescription = ariaLabel` + `stateDescription On/Off` for toggles (`ControlScreen.kt:403-412`).
- `ClipboardSummaryCard`: shows image thumbnail (242 dp max, `inSampleSize` downsample) with label via `ClipboardImageTransfer.formatImageLabel`, or text preview, or empty text; tapping copies to Android clipboard and shows a snackbar; timestamps/direction via `V2Formatters.formatClipboardSource` (`ControlScreen.kt:443-626`).
- `HighRamTasksCard`: host RAM totals (`formatMemoryMb` / `formatMemoryTotalGb`), proportional RSS bars, `End` buttons, empty/waiting states; confirm dialog `ConfirmEndTaskDialog` (Cancel / End task; outside tap = Cancel) (`ControlScreen.kt:628-850`).

Action dispatch from `ControlScreen` callbacks in `MainActivity.kt:450-550`:

| Tile / action | Callback | Daemon/service command & side effects | `Record` resets |
|---|---|---|---|
| Mic | `onToggleMic` 471-477 | permission check; `DeckService.setMic(!session.isMicLive.value)` → service `ACTION_MIC_ON/OFF` → `DeckSession.startMic`/`applyMicOff` → `connectionManager.startPhoneMic/stopPhoneMic`; sends `discord_mic_start` then local `PhoneMicStreamer` capture, or `discord_mic_stop`; FGS type `microphone`; failures via `micError` toast | — |
| Camera | `onToggleCamera` 478-484 | permission check; `connectionManager.toggleCamera(activity)` → `startCamera` sends `camera_start {resolution:"1920x1080",fps:30,port:8766}` then TLS TCP `:8766` stream, or `stopCamera` sends `camera_stop`; FGS type `camera`; CameraX `PhoneCameraStreamer`; `FLAG_KEEP_SCREEN_ON`; error via `cameraError` | — |
| Screen | `onToggleScreenShare` 485-499 | `session.startScreenShare(screenShareParams)` / `stopScreenShare`; `startScreenShare` may enable Developer Options + Wireless Debugging if `WRITE_SECURE_SETTINGS` (**AUI-03**); sends `screen_share_start` (params incl. audio/stay_awake/turn_screen_off/view_only/new_display) / `screen_share_stop`; daemon scrcpy; no Android runtime permission | — |
| Record | `onToggleRecord` 500-506 | `connectionManager.toggleDiscordRecord` → sends `discord_record_toggle`; resets synced count/last saved recording when not currently recording; result failure toast; daemon broadcasts `discord_vc_state` + chunk sync | `syncedChunksCount`, `lastSavedRecording` cleared before command result (even if command fails) |
| Clipboard | `onSendClipboard` 507-513 | `clipboardSyncManager.readAndSendCurrentClipboard { _, msg -> toast if msg nonblank }`; reads primary clip FIFO; sensitive skip; sends `clipboard_set {text,timestamp}` or image offer flow + `0x04` chunks; updates local last-synced state | local last-synced text/image/timestamp/direction |
| Audio route cycle | `onCycleAudioBridge` 514-525 | `off → startAudioBridge("pc_to_phone")`; `pc_to_phone → startAudioBridge("phone_to_pc")` then request projection if `!isProjectionActive && SDK ≥ Q`; else `stopAudioBridge()`; commands `audio_bridge_start {direction}` / `audio_bridge_stop`; daemon controls PC sink/null-sink capture and phone playback; projection flow as §4; no callback/result handling here | — |
| Wireless debug | `onToggleWirelessAdb` 527-541 | if `adbWirelessState.connected` → `session.disconnectWirelessAdb` (sends `adb_wireless_disconnect`; turns off Wireless Debugging if permitted) else `session.enableAndConnectWirelessAdb` (turns on Developer Options + Wireless Debugging if permitted, waits, sends `adb_wireless_connect`); callback toast on failure | system Developer Options / adb_wifi_enabled |
| Vol up / down / Mute | 542-544 | `connectionManager.sendCommand("audio_volume_up" / "audio_volume_down" / "audio_mute_toggle")`, **no callback** | daemon sink volume/mute |
| High RAM End | 545-549 | dialog confirm → `connectionManager.killProcess(pid)` sends `process_kill {pid, force:false}` with callback → `killedPids.add(pid)` or toast; callback runs on OkHttp thread (AUI-07) | local `killedPids`, `killingPid` |
| Clipboard card copy | `ControlScreen.kt:235-256` | directly `ClipboardManager.setPrimaryClip` plain text / content URI + snackbar; no daemon command directly, but app's own foreground listener observes it (AUI-12) | Android clipboard; triggers listener |

Assumed daemon behaviour for ControlScreen: all listed action names accepted by daemon allowlist; `audio_volume_up/down/mute_toggle` act on default sink; `process_kill` enforces critical-process guard and returns success/message; metrics events push `tasks` (RSS/percent); `discord_vc_state` drives Record active state and recording banner; `audio_bridge_state` drives route label/banner; `screen_share_state`, `adb_wireless_state` drive tiles; command timeout is 10 s (`DeckConnectionManager.kt:703-713`).

### 7. SettingsScreen, sub-screens and settings persistence

`SettingsScreen` is a `LazyColumn` with hoisted `listState` and these sections/actions (callbacks wired in `MainActivity.kt:576-700`):

| Section | Controls | Effect / persistence |
|---|---|---|
| Theme | Color preset `SettingsChoiceRow`, “Use wallpaper colors” switch | **Placeholder only** — `remember` state, no app theme change, no persistence (`SettingsScreen.kt:100-102,146-178`); docs call it placeholder |
| Connection | “Background auto-connect” switch | Checked = battery-optimization exemption; callback ignores new Boolean and always opens battery optimization intent (`MainActivity.kt:580`, AUI-24) |
| Audio | Auto audio routing / Mute PC speakers / Auto-bridge with headset | Commands `audio_auto_route_toggle {enabled}` and `audio_bridge_set_mode {auto_enabled, mute_pc_speakers?}`; disabled effectively when disconnected (AUI-15) |
| Microphone | Volume boost slider 50–300 % in 10 % steps; Noise suppression / Echo cancellation / Noise gate | `setMicGain`/`setNoiseSuppression`/`setEchoCancellation`/`setNoiseGate` on `PhoneMicStreamer`, each persisted to `desx_audio_prefs`; slider fires every drag tick (AUI-23) |
| Camera | Lens Back/Front; Torch; Zoom 1–4x 0.1 steps; OLED blackout Enter | Lens/torch/zoom call `switchCameraLens`/`toggleCameraTorch`/`setCameraZoom` (local flow + `camera_set_control`), not gated by streaming (AUI-08). Blackout Enter only when `isCameraStreaming`, else snackbar |
| Screen share | Quality (Smooth/Balanced/Native), Audio, Turn screen off, Stay awake | Local persistence in `ScreenSharePrefs` (`desx_screen_share_prefs`); sent later in `screen_share_start` |
| Wireless debugging | 6-digit Pair with code; One-time USB setup Copy; Temporary developer mode; Developer options Open | Pair sends `adb_wireless_pair {pairing_code}` and clears input before result; Copy copies `adb shell pm grant…`; Temporary developer mode flips `TempDevModeController` (AUI-14); Open launches system developer settings |
| Clipboard | Clipboard sync, Skip sensitive content, Sync images, Push to desktop, Pull from desktop | First three persist in `ClipboardSyncManager` prefs; Push/Pull ignore callbacks and toast success (AUI-04) |
| Notifications | Notification sync, Ignore ongoing alerts, Privacy mode, Notification access Open, App notifications nav | First three persist via `NotificationFilterManager`; access row opens system listener settings with errors swallowed; no access status (AUI-13); summary counts installed apps not in blocked set |
| About | Updates, About Mconnect | Navigate to `UPDATES`/`ABOUT` |

Sub-screens: `AppNotificationsScreen` (searchable list of `NotificationAppEntry`, per-package toggle persisted in blocked set), `AboutScreen` (version/build/ABI pills, GitHub links, creator card, details; “Linux daemon —” hard-coded), `UpdatesScreen` (placeholder toggles/buttons with empty `onClick`), `RequestFeatureScreen` (placeholder text + no-op GitHub button).

### 8. Audio bridge / mic / camera / clipboard / ADB / screen-share UI assumptions

- **Audio bridge** (`audio_bridge_*`): assumes daemon owns PC sink/source, null-sink mute, and reports `audio_bridge_state {auto_enabled, active_direction, manual_override, mute_pc_speakers, bitrate_kbps, pc_headset, phone_headset, projection_ready, status, error}`. UI shows route label from `activeDirection`; banner from `status == "awaiting_projection"`. Phone→PC capture requires a `MediaProjection` grant; `PhonePlaybackStreamer` creates `AudioPlaybackCaptureConfiguration` excluding own UID. `reconcileAudioBridge` starts/stops `PcAudioPlayer` / `PhonePlaybackStreamer` from daemon state (`DeckConnectionManager.kt:1023-1042`).
- **Mic**: UI exposes only on/off (Mic tile / widget / QS tile). Settings exposes gain/NS/AEC/gate. Mic source mode (`MicSourceMode`) is loaded from `desx_audio_prefs` but has no active v2 selector; legacy `AudioTuningSection` has one and doesn't persist it.
- **Camera**: hard-coded 1920×1080/30 fps request; TCP ingest `:8766`; UI shows lens/torch/zoom and blackout overlay; camera errors surface as toast only; `camera_state` event updates `cameraState` but active v2 UI doesn't render it except legacy card (ControlScreen doesn't use `cameraState`).
- **Clipboard**: text + image (≤10 MiB lossless, compressed up to 50 MiB) via chunked `0x04` binary frames; Android clipboard changes are observed only while the Activity is resumed (`attachForegroundListener` in `onResume`), except service notification action `ACTION_PUSH_CLIPBOARD`. `onDisconnectCleanupListener` wipes image cache/state. Clipboard card text previews and timestamps use `V2Formatters`.
- **Wireless ADB**: `WRITE_SECURE_SETTINGS` required to flip `adb_wifi_enabled`/Developer Options; pair code via daemon `adb_wireless_pair`; `adb_wireless_state` broadcasts state text/endpoint/message; screen-share start/stops can also toggle settings.
- **Screen share**: `ScreenSharePrefs` changes are local until starting; start can mutate Android settings (AUI-03); `screenShareState` event displays badge/messages in legacy card only (active ControlScreen tile just active boolean; Settings has prefs but no screen-share start/stop; ControlScreen tile has no stop/error detail beyond toast).

### 9. Notifications filter flow

- `NotificationFilterManager` singleton is obtained from `MainActivity` (`MainActivity.kt:160-164`) and observed for master/ignoreOngoing/privacy/blockedPackages; Settings toggles call setters that immediately update StateFlow + `desx_notification_prefs`. `AppNotificationsScreen` receives `InstalledAppsLoader.loadApps()` once on Activity create (IO) and toggles `filterManager.togglePackage(packageName)`; search filters locally.
- Runtime forwarding lives in `DeckNotificationListenerService` + `shouldForward` (master, self-exclusion `dev.desx`, ongoing, blocked package, 500 ms debounce, bounded forwarded key tracker). Privacy mode redaction happens before wire send. Daemon `notification_block_package` event is handled in `ConnectionMessageRouter` and calls `NotificationFilterManager.blockPackage`; Android `notification_dismiss` calls listener `cancelNotification`.
- Active v2 UI never calls `DeckNotificationListenerService.isNotificationAccessGranted`; only the unreachable legacy `NotificationFilterSheet` does (AUI-13).

### 10. Widgets, Quick Settings tiles and macro deck

- `DeckActionsWidgetProvider` renders a 5-tile remote views widget (Screen Share, Wireless Debugging, Mic, Mic Recording, Camera) with connection dot/host; refreshes from `DeckActionsWidgetProvider.startObserving` combining connection/capture flows (`DeckActionsWidgetProvider.kt:80-120`). It binds immutable `PendingIntent.getBroadcast` to the unexported `WidgetActionReceiver` (`AndroidManifest.xml:163-165`).
- `WidgetActionReceiver`: rejects unknown actions; if not connected shows “MConnect is disconnected”, calls `attemptDirectReconnect(0)`, refreshes widget, returns. Otherwise:
  - screen share start/stop via `session.startScreenShare(prefs)/stopScreenShare` (toast “Starting screen share…” on start; error toast on failure);
  - ADB connect/disconnect via `session.enableAndConnectWirelessAdb/disconnectWirelessAdb`;
  - MIC: if `session.isMicLive` → `DeckService.setMic(false)`; else permission granted → `DeckService.setMic(true)`; else `launchActivityAction(MIC_ON)`;
  - RECORD: `connectionManager.toggleDiscordRecord` (error toast only);
  - CAMERA: if `session.isCameraLive` → `DeckService.setCamera(false)`; else permission granted → `DeckService.setCamera(true)`; else `launchActivityAction(CAMERA_ON)`.
- `DeckService` handles headless MIC/CAMERA actions and may fall back to `MainActivity` with `EXTRA_WIDGET_ACTION` when foreground-service promotion is refused (`DeckService.kt:140-147,160-194`). `MainActivity` captures that extra in `onCreate`/`onNewIntent` and handles MIC_ON/CAMERA_ON in `LaunchedEffect(pendingWidgetAction)` (`MainActivity.kt:81-85,288-312`, AUI-21).
- Quick Settings tiles (`PhoneMicTileService`, `VirtualCameraTileService`, `AudioBridgeTileService`, `WirelessAdbTileService`, `ScreenShareTileService`, `ClipboardTileService`, `MicRecordTileService`) are outside `ui/**` but reuse the same `DeckService`/`DeckSession` entry points.
- Macro deck (`ui/macro/**`) is legacy/unreachable: `DeckTileGrid`/`DeckTileButton` render `DeckTile` defaults (`DeckLayoutManager.defaultTiles`: vol+/−, mute, browser, terminal, lock) with 1.2 s local result animation; no editor or persistence UI; `MacroDeckTab` never shown in `MainActivity`.

### 11. Legacy v1 UI (compiled but unreachable from `MainActivity`)

`docs/android-app.md` explicitly lists `DeckScreen`, `DiscoveryScreen`, `cards/*` (`AudioBridgeCard`, `BluetoothAudioCard`, `CameraControlCard`, `ClipboardControlCard`, `DiscordVcCard`, `NotificationSyncCard`, `ObsStudioCard`, `ToolsAndDevicesTab`, `WirelessAdbCard`), `sheets/*` (`NotificationFilterSheet`, `SystemMetricsSheet`), `macro/*`, and `audio/AudioTuningSection` as retained legacy v1 composables after the v2 cutover.

Caller check (`poc-state/static-evidence.txt`):
- `DeckScreen` and `DiscoveryScreen` have 0 external call sites.
- `NotificationFilterSheet` has 0 external call sites.
- `ToolsAndDevicesTab` is called only from unreachable `DeckScreen`; cards are called only from `ToolsAndDevicesTab`; `AudioTuningSection` only from `DiscordVcCard`; `SystemMetricsSheet` only from `DeckScreen`; `MacroDeckTab` only from `DeckScreen`.
- Therefore none of the legacy composables can currently be reached by the shipped UI, but their code still compiles and contains latent bugs (AUI-30).

### 12. Assumed daemon behavior / side-effect inventory (summary)

- UI assumes every command action name is allowlisted by daemon; no client-side acknowledgement beyond callback results/timeouts; many fire-and-forget UI invocations pass no callback (volume, mute, audio route/stop, setting toggles).
- UI assumes daemon pushes state events (`system_metrics`, `discord_vc_state`, `audio_bridge_state`, `audio_routing_state`, `screen_share_state`, `adb_wireless_state`, `camera_state`, `clipboard_update`, etc.).
- Side effects triggered directly from UI/taps: Android settings writes for Developer Options/Wireless Debugging (screen share, wireless debug), battery optimization intent, clipboard write, media projection grant/foreground service type, FGS promotion for mic/camera/projection, foreground notification channel/persistent notification, wake lock (service), ReconnectWorker scheduling (non-pairing connect), pairing DataStore write, SharedPreferences writes, screenshot QR camera binding, and daemon-side sink/source switches (audio bridge), scrcpy spawn (screen share), SIGTERM (process kill), notification forwarding/muting.

---

## (b) Findings

> **POC legend:** `reproduced` = executed against copied/real logic or matching library; `simulated` = deterministic standalone simulation of extracted state/control flow; `static-only` = code trace only (reason stated).

### AUI-01 — Activity recreation after explicit Disconnect silently reconnects

- **Severity:** High
- **Type:** bug / hidden side effect
- **Location:** `android/app/src/main/java/dev/desx/MainActivity.kt:182-184, 329-357, 466-470`
- **Flow context:** User is `CONNECTED` on `ControlScreen`, taps top-bar Disconnect → `session.disconnect()` + `currentScreen = HOME`. Rotation/theme/keyboard/window resize recreates `MainActivity`; `rememberSaveable` restores `HOME`; `LaunchedEffect(Unit)` runs again.
- **Description:** The `LaunchedEffect(Unit)` auto-connect block does not check `connectionManager.isUserDisconnected`. On every Activity recreation it runs `pairingManager.awaitLoaded()`, picks the first paired deck, flips `HOME → CONTROL`, and if the captured `connectionStatus` is `DISCONNECTED`, calls `session.connect(paired)`. `session.connect` → `connectionManager.resetUserDisconnect()` clears the user-disconnect flag, so the user's explicit disconnect is reversed and connection/capture FGS state can be re-established after rotation/theme change. It also re-applies persisted audio preferences on each recreation.
- **POC:** **simulated** — run:
  ```bash
  python3 $POC/poc-state/state_sims.py | sed -n '/AUI-01/,/^$/p'
  ```
  Observed:
  ```text
  ==============================================================================
  AUI-01 Activity recreation after explicit Disconnect auto-reconnects
  ==============================================================================
  after Disconnect: status=DISCONNECTED isUserDisconnected=True currentScreen=HOME
  LaunchedEffect(Unit): condition currentScreen==HOME / status==DISCONNECTED -> session.connect(paired)  [does NOT check isUserDisconnected]
  after rotation/recreation: status=CONNECTING isUserDisconnected=False currentScreen=CONTROL connectCalls=1
  RESULT: user-initiated disconnect was reversed by Activity recreation.
  ```
- **Root cause:** Auto-connect side effect keyed to composition (`LaunchedEffect(Unit)`) instead of app-scoped connection coordinator; missing `isUserDisconnected` guard; `rememberSaveable` restores `currentScreen` while `DeckSession` is app-scoped and survives.
- **Impact:** User-disconnected state cannot be trusted; rotating/theme-changing the phone reconnects to the desktop (and can surprise-restore connection/privacy state). Also duplicates `AutoConnectCoordinator` logic.
- **Suggested fix:** Guard with `if (!connectionManager.isUserDisconnected && ...)`, preferably move launch-time reconnect entirely into `AutoConnectCoordinator.attemptDirectReconnect()` (which already checks the flag); only run initial audio prefs load in `LaunchedEffect` guarded to once-per-process/application, not per Activity creation.
- **Confidence:** High (static trace + deterministic simulation; no live Android runtime test).

### AUI-02 — Back/Cancel from PairingScreen disconnects an already-active connection

- **Severity:** High
- **Type:** bug / hidden side effect
- **Location:** `android/app/src/main/java/dev/desx/MainActivity.kt:207-224, 553-573`; `ui/PairingScreen.kt:92-101` (`onBack`), `241-251` (`onCancelPairing`), `MainActivity.kt:411-417` drawer `Pair new device`.
- **Flow context:** User is connected (`CONTROL`), opens drawer → **Pair new device** (`SCAN`), changes mind and taps top-bar **Back** (or system Back). `navigateBack()` case `SCAN` runs.
- **Description:** `navigateBack()` for `SCAN` unconditionally calls `connectionManager.disconnect()` before switching to `previousRoot`. Merely visiting the pairing screen and backing out therefore tears down the existing authenticated WebSocket even though the user never started pairing. Because `connectionManager.disconnect()` (not `session.disconnect()`) is called, `DeckService` stop/temp-dev-mode teardown uses a different path; `LaunchedEffect(connectionStatus)` then sees `DISCONNECTED` + `isUserDisconnected=true` and forces `HOME`. PairingScreen's Cancel button also calls `connectionManager.disconnect()` (`MainActivity.kt:559`), with the same effect if a prior connection existed.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-02/,/^$/p'`
  ```text
  ==============================================================================
  AUI-02 Back out of PairingScreen disconnects the active connection
  ==============================================================================
  opened SCAN from CONTROL: status=CONNECTED currentScreen=SCAN
  navigateBack(): connectionManager.disconnect() called unconditionally
  after Back: status=DISCONNECTED disconnectCalls=1 isUserDisconnected=True currentScreen=HOME
  ```
- **Root cause:** Leaving `SCAN` conflates “cancel an in-progress pairing socket” with “disconnect whatever connection exists”, and uses `connectionManager.disconnect()` instead of `session.disconnect()` (bypassing `DeckService.stop` and `tempDevModeController.onUserDisconnect`).
- **Impact:** Accidental disconnect from Back/cancel; active mic/camera/screen share stopped; re-connect needed; temp dev mode/housekeeping behavior inconsistent.
- **Suggested fix:** Track whether this `SCAN` visit actually initiated a pairing connection; only disconnect then. Prefer `session.disconnect()` for user-initiated cancel/back if disconnect is needed; on cancel keep/branch based on previous connection state. Add a confirmation or cancel semantics.
- **Confidence:** High.

### AUI-03 — Starting Screen Share silently enables Android Developer Options and Wireless Debugging

- **Severity:** High
- **Type:** security / hidden side effect
- **Location:** `MainActivity.kt:485-499` → `DeckSession.kt:216-232` → `WirelessAdbManager.kt:101-113,115-127`; also widget `WidgetActionReceiver.kt:35-47` and `DeckSession.kt:180-201` (`enableAndConnectWirelessAdb`).
- **Flow context:** User taps the **Screen** tile on `ControlScreen` (or the widget Screen Share toggle) having previously granted `WRITE_SECURE_SETTINGS` via the one-time USB setup.
- **Description:** `DeckSession.startScreenShare` checks `wirelessAdbManager.hasWriteSecureSettings() && !isWirelessDebuggingEnabled()`; if true it calls `setDeveloperOptionsEnabled(true)` when Developer Options are off, then `setWirelessDebuggingEnabled(true)`, waits up to 2 s, and only then sends `screen_share_start`. The UI shows no warning, confirmation, or resulting state; the settings remain enabled after screen share stops. Tapping **Wireless debug** tile similarly turns on Developer Options. This is a UI-triggered mutation of security-sensitive Android system settings (Developer Options + ADB over Wi-Fi) beyond the apparent action.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-03/,/^$/p'`
  ```text
  ==============================================================================
  AUI-03 Screen Share start silently enables Developer Options + Wireless Debugging
  ==============================================================================
  hasWriteSecureSettings=False: mutations=['send screen_share_start'] developer_options=False adb_wifi_enabled=False
  hasWriteSecureSettings=True: mutations=['setDeveloperOptionsEnabled(true)', 'setWirelessDebuggingEnabled(true)', 'send screen_share_start'] developer_options=True adb_wifi_enabled=True
  ```
  Static code evidence: `DeckSession.kt:221-229`, `WirelessAdbManager.kt:101-113` (`Settings.Global.putInt`).
- **Root cause:** Headless screen-share setup auto-enables prerequisites in the session layer without UI disclosure or user opt-in; ControlScreen/Settings have no state for these toggles.
- **Impact:** User taps a “Screen” control and unknowingly leaves Developer Options and Wireless Debugging enabled on their phone; meshes with `TempDevModeController` (which later turns them off only for its own state), and can enable ADB exposure on a phone where the user had disabled it.
- **Suggested fix:** Require an explicit confirmation dialog (explaining Wireless Debugging/Developer Options will be enabled) before auto-enabling; surface current Android setting state in the UI; restore prior settings after screen share stop if auto-enabled; or require the user to enable Wireless Debugging in Settings first.
- **Confidence:** High (exact call path; live OS write not performed in audit).

### AUI-04 — Settings Push/Pull clipboard always claims success; Push mutates local card state before a failed send

- **Severity:** Medium
- **Type:** bug / optimistic UI misreport
- **Location:** `ui/SettingsScreen.kt:437-455`; `MainActivity.kt:680-681`; `clipboard/ClipboardSyncManager.kt:355-418,497-524`; `connection/DeckConnectionManager.kt:841-851`
- **Flow context:** User opens `Settings → Clipboard` while disconnected (Settings does not receive `connectionStatus`) or with an empty/sensitive/oversized clipboard; taps **Push** or **Pull**.
- **Description:**
  - `SettingsScreen` calls `onPushClipboard()` and immediately `showToast("Clipboard sent to PC")`; `MainActivity` passes `readAndSendCurrentClipboard()` with **no callback**, so empty clipboard / skipped sensitive content / oversize / disconnected failures are all discarded and the user sees a success snackbar.
  - Pull calls `connectionManager.queryDesktopClipboard { _, _ -> }`, discarding `(false, "Not connected to desktop")`, then always toasts “Clipboard requested from PC”.
  - `ClipboardSyncManager.sendClipboard` sets `_lastSyncedText`, `_lastSyncTimestamp`, `_lastSyncDirection = "phone"`, and the `lastSentEcho` hash **before** calling `connectionManager.sendClipboard` (which returns “Not connected to desktop” when disconnected). Therefore pressing Push while offline changes the `ControlScreen` Clipboard card to show the phone clipboard as “From phone · just now”, even though the daemon never received it.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-04/,/^$/p'`
  ```text
  ==============================================================================
  AUI-04 Settings Push/Pull clipboard: false success toast + optimistic local state
  ==============================================================================
  Push while disconnected: result=False (Not connected to desktop)
  local state after failed push: lastSyncDirection='phone', lastSyncTimestamp=1798343092038, lastSyncedText='secret clipboard'
  Card would render: 'secret clipboard' — 'From phone · just now' (V2Formatters)
  SettingsScreen.kt:443 still calls showToast("Clipboard sent to PC") unconditionally
  daemon received: []
  Pull while disconnected: connectionManager.queryDesktopClipboard { _, _ -> } discards (false, 'Not connected to desktop'); SettingsScreen.kt:452 shows 'Clipboard requested from PC'
  ```
- **Root cause:** Fire-and-forget UI wrappers dropped the outcome callback; clipboard manager updates optimistic state before verifying connection/daemon acknowledgement; Settings screen has no connection gating.
- **Impact:** False success feedback; user believes clipboard was synced; stale/incorrect “From phone” card state may later confuse direction/echo suppression (lastSentEcho recorded too, possibly suppressing an actual later desktop echo).
- **Suggested fix:** Pass `onOutcome` through to toasts (show failure message on `ok == false`); disable Push/Pull while not `CONNECTED`; only update `_lastSynced*`/echo state after daemon ack (or roll back on failure); show “Not connected” state in Settings.
- **Confidence:** High (deterministic code trace).

### AUI-05 — Turning audio bridge Off leaves MediaProjection active; only full disconnect releases it

- **Severity:** Medium
- **Type:** security/privacy / edge case
- **Location:** `MainActivity.kt:514-525`; `connection/DeckConnectionManager.kt:1023-1042,1081-1086,1225-1228`; `audio/PhonePlaybackStreamer.kt:66-98,180-205`
- **Flow context:** User has approved `MediaProjection` for Phone→PC audio (banner/grant), then cycles the audio tile back to **Audio off** (or daemon ends direction) without disconnecting.
- **Description:** `reconcileAudioBridge` for `activeDirection == "off"` calls `phonePlaybackStreamer.stop()` (stops/releases `AudioRecord` + encoder) but never `releaseProjection()`. `_isProjectionActive` remains `true`, `PhonePlaybackStreamer.mediaProjection` stays attached, and the `DeckService` foreground type was promoted to include `mediaProjection` (no session-flow emission happens on bridge stop, so `observeSession` doesn't re-promote). Only a full `connectionManager.disconnect()` (`DeckConnectionManager.kt:1228`) or the `DeckService` `ACTION_PROJECTION_STOP` action calls `releaseProjection()`. The user-facing UI has no way to release the capture grant.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-05/,/^$/p'`
  ```text
  ==============================================================================
  AUI-05 Audio bridge Off does not release MediaProjection
  ==============================================================================
  after stopAudioBridge -> active_direction=off projection_attached=True isProjectionActive=True
  Only session.disconnect() -> connectionManager.disconnect() lines 1228 calls phonePlaybackStreamer.releaseProjection()
  after full session.disconnect(): projection_attached=False isProjectionActive=False
  ```
- **Root cause:** Projection lifecycle is tied to connection teardown instead of the audio bridge direction lifecycle; no `releaseProjection()` on off transition.
- **Impact:** System capture grant remains cached and reusable without re-consent for the rest of the connection; system casting/privacy indicators may persist; FGS mediaProjection type stays set; conflicts with user expectation that “Audio off” stops capture.
- **Suggested fix:** On transition to `off` (and on disconnect) call `releaseProjection()` and `onProjectionStateChanged(false)`; re-prompt next time phone→PC is started; ensure `DeckService` demotes `mediaProjection` type when projection released.
- **Confidence:** High (code trace + simulation).

### AUI-06 — ControlScreen has no connection status; optimistic navigation leaves interactive stale UI during reconnects

- **Severity:** Medium
- **Type:** bug / edge case
- **Location:** `ui/ControlScreen.kt:61-89, 202-208`; `MainActivity.kt:359-390, 434-446, 514-544`; `connection/DeckConnectionManager.kt:628-673, 692-701`
- **Flow context:** From `Home`, user taps **Connect** on a saved device whose endpoint is unreachable or malformed. `MainActivity` immediately sets `currentScreen = CONTROL` before the connection result. Connection fails → status `RECONNECTING` (backoff) or `AUTH_FAILED`. For `RECONNECTING`, `LaunchedEffect(connectionStatus)` has only `else -> {}`; `ControlScreen` is shown.
- **Description:** `ControlScreen` accepts no `connectionStatus` and renders the default top-bar title `"archlinux"` when `connectedHost` is null (`ControlScreen.kt:204`). There is no “Reconnecting…” banner, no disabled tiles, and no difference between connected and disconnected. Volume/mute/audio-cycle callbacks call `sendCommand` with no `onResult`; `sendCommand` silently returns when status != `CONNECTED` (`DeckConnectionManager.kt:698-701`), so taps do nothing with zero feedback. `handleDisconnect` clears only metrics/obs/discord/audio playback; it does not reset `_audioBridgeState`, `_screenShareState`, or `_adbWirelessState` (`DeckConnectionManager.kt:628-673`), so prior active badges can remain shown while the socket is dead (they are reset only in `disconnect()` lines 1225-1227). The same optimistic jump happens when connecting from `Home` even if the endpoint is invalid: `initiateConnection` sets lastError and `handleDisconnect` → `RECONNECTING`, leaving the user on ControlScreen instead of Home, with no error toast (lastError is only rendered on PairingScreen).
- **POC:** **simulated** (state trace) — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-06/,/^$/p'`; plus static signature check:
  ```bash
  grep -n "connectionStatus" $REPO/android/app/src/main/java/dev/desx/ui/ControlScreen.kt
  # (no matches)
  ```
  Observed simulation:
  ```text
  currentScreen=CONTROL status=RECONNECTING
  ControlScreen signature (lines 61-89) has no connectionStatus parameter; title falls back to 'archlinux' (line 204); volume/audio/mute commands are sent with onResult=null and dropped by sendCommand lines 697-701; disconnect() resets only some StateFlows (lines 1225-1227), handleDisconnect leaves audioBridge/screenShare/adbWireless stale.
  ```
- **Root cause:** Navigation optimistically swaps to `CONTROL` before `CONNECTED`; `ControlScreen` lacks connection state; status effect ignores `RECONNECTING`/`AUTHENTICATING`; no error surfacing outside PairingScreen.
- **Impact:** User sees a normal, interactive control panel while disconnected/reconnecting; commands silently fail; stale active indicators misreport daemon/session state; malformed endpoint leaves user stranded on `CONTROL` with no error message.
- **Suggested fix:** Add `connectionStatus`/`lastErrorMessage` to `ControlScreen`; show a reconnecting/disconnected banner and disable command tiles until `CONNECTED`; navigate to `CONTROL` only after `CONNECTED` (or show status overlay); surface `lastErrorMessage` globally (snackbar) and reset bridge/screen-share/ADB state on `handleDisconnect`; pass callbacks to fire-and-forget commands.
- **Confidence:** High.

### AUI-07 — High RAM kill callback updates Compose state from OkHttp callback thread; PID-reuse/rotation filter gaps

- **Severity:** Medium
- **Type:** bug / concurrency edge case
- **Location:** `ui/ControlScreen.kt:94-96, 271-289, 667-669`; `MainActivity.kt:545-549`; `connection/DeckConnectionManager.kt:223-227, 692-721`; `connection/ConnectionMessageRouter.kt:53-59, 525-528`
- **Flow context:** User confirms **End task** in `ConfirmEndTaskDialog`; `onKillProcess` sends `process_kill` and waits for the command result.
- **Description:** `DeckConnectionManager.sendCommand` stores the callback; `ConnectionMessageRouter.route` runs on OkHttp's WebSocket reader thread and `onCommandResult` invokes `pending.callback` directly. `ControlScreen`'s callback executes `killingPid = null`, `killedPids.add(task.pid)` on that background thread — no `runOnUiThread` or main dispatcher (contrast `MainActivity` toast callbacks which use `runOnUiThread`). `killedPids` is a `SnapshotStateList` (`mutableStateListOf`) read/written without main-thread confinement; off-main writes to Compose snapshot lists are not a supported threading contract and can race recomposition. Additionally:
  - `killedPids` is local `remember`, so rotation/leaving and returning clears it; until the next 3-second metrics tick, the killed PID reappears and can be ended again.
  - Filter is by PID only; if the OS reuses the PID for a new process before ControlScreen is left, the new process is hidden indefinitely.
- **POC:** **static-only** for the thread hop (requires live WebSocket + Android Compose runtime; no emulator/network in audit). Call chain verified at the exact lines above:
  ```bash
  grep -n "killedPids\|killingPid\|onKillProcess" $REPO/android/app/src/main/java/dev/desx/ui/ControlScreen.kt
  grep -n "pending?.callback\|onCommandResult" $REPO/android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt $REPO/android/app/src/main/java/dev/desx/connection/ConnectionMessageRouter.kt
  ```
  Observed code: `ControlScreen.kt:278-286` callback directly mutates `killingPid`/`killedPids`; `DeckConnectionManager.kt:226` calls `pending.callback.invoke(result)` from `ConnectionMessageRouter.route` (OkHttp `onMessage` thread, `DeckConnectionManager.kt:525-528`).
- **Root cause:** Callback exposed from OkHttp thread without main dispatch; PID-only local suppression.
- **Impact:** Potential Compose snapshot/concurrent-modification errors or UI updates from background thread; duplicate kill attempts after rotation; hidden process if PID reused.
- **Suggested fix:** Dispatch callback state updates onto the main thread (e.g., `MainScope()`/`Handler(Looper.getMainLooper())` or `withContext(Dispatchers.Main)`) in MainActivity or `DeckConnectionManager`; remember `killedPids` with `rememberSaveable` or track PID+start/name; expire suppression when metrics show a different process name for same PID; remove entry on task disappearance.
- **Confidence:** High for thread hop / static; Medium for runtime severity.

### AUI-08 — Camera Torch/Zoom controls active while not streaming; UI and daemon states diverge

- **Severity:** Medium
- **Type:** bug / edge case
- **Location:** `ui/SettingsScreen.kt:268-297, 298-310` (uses `isCameraStreaming` only for blackout precondition); `MainActivity.kt:620-630`; `connection/DeckConnectionManager.kt:1183-1198`; `camera/PhoneCameraStreamer.kt:211-214, 272-280, 301-306`
- **Flow context:** Camera is not streaming (`isCameraStreaming == false`). User toggles **Torch fill light** or drags **Zoom** in `Settings → Camera`.
- **Description:** Settings does not disable torch/zoom when `isCameraStreaming` is false. `toggleCameraTorch()` calls `phoneCameraStreamer.toggleTorch(next)`: `cameraControl?.enableTorch(next)` is a null-safe no-op when no camera is bound, but the next line still sets `_isTorchEnabledFlow.value = next` (`PhoneCameraStreamer.kt:275-276`), so the switch turns ON and the manager sends `camera_set_control {torch:true}` to the daemon (daemon persists `state.torch_on=true`). Similarly zoom sets local `_zoomRatioFlow` and sends `{zoom_ratio}` with no camera. When the camera later starts, `bindCameraUseCases` resets `_isTorchEnabledFlow=false` and `_zoomRatioFlow=1.0` (`PhoneCameraStreamer.kt:212-214`) but does **not** tell the daemon; daemon state stays `torch_on=true`/old zoom while the UI switch shows OFF/1.0x. The daemon `camera_set_control` handler updates state unconditionally regardless of active camera (`linux/mconnect/src/actions/camera.rs:293-306`).
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-08/,/^$/p'`
  ```text
  ==============================================================================
  AUI-08 Torch/Zoom before streaming: UI ON, daemon ON, hardware OFF; reset on start
  ==============================================================================
  after pre-start toggle: UI/streamer torch=True zoom=2.0; daemon state torch=True zoom=2.0
  after camera start/bind: UI/streamer torch=False zoom=1.0; daemon still torch=True zoom=2.0
  UI reads local streamer flows (MainActivity.kt:627-630); daemon retains stale control state.
  ```
- **Root cause:** Camera controls not gated on `isCameraStreaming`; local state setters update flows despite null `CameraControl`; no control replay on camera start; daemon accepts controls while inactive.
- **Impact:** Torch appears enabled with no light; daemon camera state is wrong/stale for desktop clients (`mconnect-state.json`/Dux plugin); starting camera silently resets user-selected zoom/torch locally while desktop still reports old values.
- **Suggested fix:** Disable camera controls when not streaming (or queue/apply them on start); make `toggleTorch`/`setZoomRatio` only update flows when `cameraControl != null` or return failure; on `startLocked` send current torch/zoom/lens controls to daemon and use daemon `camera_state` as source of truth; persist desired controls separately if needed.
- **Confidence:** High.

### AUI-09 — QR scanner ignores Y-plane rowStride/pixelStride and rotation; bind errors are silent

- **Severity:** Medium
- **Type:** bug / edge case
- **Location:** `ui/PairingScreen.kt:326-402, 404-425`
- **Flow context:** User scans the terminal QR with the camera on a phone whose CameraX Y plane is padded (`rowStride > width`), which is typical; or rotation metadata is non-zero.
- **Description:** `scanBarcode` copies the entire Y-plane `ByteBuffer` (`data = ByteArray(buffer.remaining())`) and passes `(data, width, height, 0, 0, width, height, false)` to `PlanarYUVLuminanceSource`, i.e. it tells ZXing the image is tightly packed with `dataWidth == width`. It never reads `imageProxy.planes[0].rowStride` / `pixelStride` or `imageProxy.imageInfo.rotationDegrees`. When the camera pads rows, each source row is offset by the padding, skewing the QR until it cannot decode. Additionally, `provider.bindToLifecycle` exceptions are swallowed with `e.printStackTrace()` (`PairingScreen.kt:390-395`) and the screen just shows a black viewfinder with no error text.
- **POC:** **reproduced** with the exact ZXing 3.5.3 dependency and `scanBarcode` algorithm:
  ```bash
  cd $POC/poc-qr
  javac -cp /home/afnan/.gradle/caches/modules-2/files-2.1/com.google.zxing/core/3.5.3/ca1349214a356cd7958651b2d5a0e1f3811a9c4b/core-3.5.3.jar QrStridePoc.java
  java -cp .:/home/afnan/.gradle/caches/modules-2/files-2.1/com.google.zxing/core/3.5.3/ca1349214a356cd7958651b2d5a0e1f3811a9c4b/core-3.5.3.jar QrStridePoc
  ```
  Observed (`poc-qr/poc-output.txt`):
  ```text
  packed stride=640 -> decoded=true match=true
  Y-plane rowStride=640 pad=0 bufferLen=307200 rowStridePixelsIgnoredBySource=0 -> decoded=true match=true
  Y-plane rowStride=640 pad=-128 bufferLen=307200 rowStridePixelsIgnoredBySource=0 -> decoded=true match=true
  Y-plane rowStride=704 pad=0 bufferLen=337856 rowStridePixelsIgnoredBySource=64 -> decoded=false match=false
  Y-plane rowStride=704 pad=-128 bufferLen=337856 rowStridePixelsIgnoredBySource=64 -> decoded=false match=false
  Y-plane rowStride=768 pad=0 bufferLen=368512 rowStridePixelsIgnoredBySource=128 -> decoded=false match=false
  Y-plane rowStride=768 pad=-128 bufferLen=368512 rowStridePixelsIgnoredBySource=128 -> decoded=false match=false
  Y-plane rowStride=896 pad=0 bufferLen=429824 rowStridePixelsIgnoredBySource=256 -> decoded=false match=false
  Y-plane rowStride=896 pad=-128 bufferLen=429824 rowStridePixelsIgnoredBySource=256 -> decoded=false match=false
  ```
- **Root cause:** Treating the Y plane as densely packed width×height instead of honoring `rowStride`/`pixelStride`; ignoring `rotationDegrees`; swallowing camera bind exceptions.
- **Impact:** QR pairing may silently never scan on devices with padded camera buffers (common), a core onboarding path; black viewfinder gives no troubleshooting clue.
- **Suggested fix:** Build the luminance buffer using plane `rowStride`/`pixelStride` (or use `ImageProxy` Y-plane with stride and crop), account for `rotationDegrees` (rotate/choose QR orientation), and surface bind failure as an error message/retry UI. Add a unit test for padded stride.
- **Confidence:** High (reproduced with matching ZXing library).

### AUI-10 — Blackout overlay: Back finishes Activity; stale flag re-engages blackout on next camera start

- **Severity:** Medium
- **Type:** bug / edge case
- **Location:** `MainActivity.kt:185, 392-405`; `ui/CameraBlackoutOverlay.kt:24-41`; `ui/SettingsScreen.kt:298-310`
- **Flow context:** User enters OLED blackout mode while camera streams. Then presses system Back or the camera stops while blackout is active.
- **Description:**
  1. When `isBlackoutMode && isCameraStreaming` is true, `MainActivity` renders `CameraBlackoutOverlay` instead of the `else` branch that contains `BackHandler`. With no `BackHandler` composed, system Back reaches the Activity default and finishes the Activity (returns to launcher); the app-scoped camera stream keeps running, so the user thinks they exited blackout/camera but streaming continues.
  2. `isBlackoutMode` is `rememberSaveable` and only cleared by the overlay's exit callback (`onExit`/double-tap). If the camera stops while blackout is active (e.g., desktop `camera_set_enabled=false`, stream failure, `session.forceStopCamera()`), the condition becomes false and the normal screen reappears, but `isBlackoutMode` remains `true`. Starting the camera later suddenly swaps to the black screen overlay without the user re-selecting blackout. The same flag survives process death via saved state.
  3. The overlay only exits via double-tap anywhere (`detectTapGestures`) or the small close button; double-tap is not exposed as accessibility action (close button is).
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-10/,/^$/p'`
  ```text
  ==============================================================================
  AUI-10 Blackout overlay: Back exits Activity; stale flag reopens overlay later
  ==============================================================================
  overlay shown; BackHandler composed=False -> system Back finishes Activity
  camera stopped: overlay_shown=False isBlackoutMode=True (not reset)
  camera restarted: overlay_shown=True -> blackout unexpectedly re-engaged
  ```
- **Root cause:** BackHandler scoped inside non-overlay branch; blackout state not reset when camera stops; no lifecycle observer.
- **Impact:** Surprise app exit while streaming; surprise black screen on future camera start; confusing UX; camera continues after Activity closes.
- **Suggested fix:** Add a top-level `BackHandler(enabled = isBlackoutMode) { isBlackoutMode = false }` outside the branch; reset `isBlackoutMode` in a `LaunchedEffect(isCameraStreaming)` when false; add explicit semantics/action to exit; consider keeping overlay tied to streaming state.
- **Confidence:** High (static + simulation; Activity finish default is Android framework behavior).

### AUI-11 — ClipboardSummaryCard renders/semantics unbounded clipboard text (1 MiB) — ANR/accessibility regression

- **Severity:** Medium
- **Type:** perf / accessibility
- **Location:** `ui/ControlScreen.kt:563-588` (`semantics { contentDescription = "Copy $text" }`, `Text(text = text, maxLines = 1)`); contrast legacy cap `ui/cards/ClipboardControlCard.kt:128-131`
- **Flow context:** Desktop sends a clipboard text payload up to the 1 MiB protocol/manager limit; `lastSyncedClipboardText` holds it and `ControlScreen` composes the Clipboard card.
- **Description:** Legacy `ClipboardControlCard` explicitly bounded the preview with `lastSyncedText.take(200)` and a comment: “Bound preview length before trimming/rendering so large clips (up to 1 MiB) cannot stall LineBreaker on the main thread and trigger an ANR.” The v2 `ClipboardSummaryCard` removed that cap: it interpolates the full `text` into `contentDescription = "Copy $text"` and passes the full string to `Text` with `maxLines = 1`/`Ellipsis`. A valid ~1 MiB clipboard from the desktop produces a ~1 MiB semantics string and a ~1 MiB text layout input on the main thread; TalkBack would also attempt to speak/serialize extremely large content. No `take()` or truncation exists in the active v2 card.
- **POC:** **simulated** (string/semantics sizing; actual Compose LineBreaker/ANR requires Android runtime) — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-11/,/^$/p'`
  ```text
  ==============================================================================
  AUI-11 ClipboardSummaryCard unbounded clipboard text in Text + contentDescription
  ==============================================================================
  clipboard text length=1048576
  ControlScreen.kt:571 contentDescription length=1048581 chars
  ControlScreen.kt:582 Text() receives all 1048576 chars (maxLines=1, no take())
  legacy ClipboardControlCard.kt:131 preview length=200 chars
  ```
- **Root cause:** Truncation added to legacy card was not carried into the rewritten v2 card.
- **Impact:** Main-thread jank/ANR risk on large legitimate clipboard payloads; accessibility node bloat/TalkBack hang; memory spikes each recomposition.
- **Suggested fix:** Bound preview before both rendering and semantics (e.g., `val preview = text.take(200).replace('\n',' ')` and `contentDescription = "Copy ${text.take(80)}"`), or use a “Tap to copy” description without embedding content; keep full text only for copy action.
- **Confidence:** High (code + legacy comment; runtime severity reason noted).

### AUI-12 — Tapping Copy on a synced clipboard item re-pushes it to the desktop after the 3 s echo TTL

- **Severity:** Medium
- **Type:** bug / hidden side effect
- **Location:** `ui/ControlScreen.kt:229-257` (copy handlers) → `MainActivity.kt:751-756` (foreground listener) → `clipboard/ClipboardSyncManager.kt:189-192, 355-418, 497-524`
- **Flow context:** The Clipboard card shows an item synced from the desktop (e.g., “From PC · 2 min ago”). User taps the card to copy it to the phone clipboard.
- **Description:** `onCopyText`/`onCopyImage` write to `ClipboardManager.setPrimaryClip`. While the Activity is resumed, `MainActivity.onResume` has attached the app's own `OnPrimaryClipChangedListener`, which calls `readAndSendCurrentClipboard(isAutoTrigger = true)`. Echo suppression only applies while `lastReceivedEcho` TTL (3000 ms) is unexpired. After 3 s, the copy triggers `sendClipboard` → daemon `clipboard_set` (or `clipboard_image_offer` + chunk upload for images), overwriting/refreshing the desktop clipboard and setting `_lastSyncDirection = "phone"`/timestamp now. If the desktop clipboard changed in the meantime without the phone card updating (race/dropped event), tapping Copy can overwrite the newer desktop clipboard with the older item. For images, tapping a stale thumbnail can re-upload up to 10 MiB.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-12/,/^$/p'`
  ```text
  ==============================================================================
  AUI-12 Tapping Copy on synced clipboard item re-pushes it to the desktop after 3s
  ==============================================================================
  tap copy at t=10000ms (received at 0ms, TTL=3000ms): echoSuppressed=False
  desktop clipboard_set sent=['desktop-text']; card direction now='phone'
  if tap at t=2000ms: echoSuppressed=True -> no re-push (correct)
  ```
  Static: `ClipboardSyncManager.kt:43` (`ECHO_SUPPRESSION_TTL_MS = 3_000L`), `401-407` (auto trigger echo check), `510-517` (state update + send).
- **Root cause:** Local “copy to clipboard” action uses the same system clipboard path as external user copies, so the app's own sync listener interprets it as a new phone-side clipboard change; echo TTL is only 3 s.
- **Impact:** Hidden network/desktop side effect from a local copy action; possible clobbering of newer desktop clipboard; direction/timestamp lie; unnecessary image upload/bandwidth.
- **Suggested fix:** Suppress the sync listener for programmatic app-initiated copies (record `lastSentEcho`/`lastReceivedEcho` digest before setPrimaryClip, or set a one-shot ignore flag consumed by the listener), or use a dedicated internal copy path; only re-sync user-originated changes.
- **Confidence:** High (code trace; 3 s TTL explicit).

### AUI-13 — Notification listener access is neither checked nor surfaced in active v2 UI

- **Severity:** Medium
- **Type:** bug / permission flow
- **Location:** `ui/SettingsScreen.kt:460-499`; `ui/AppNotificationsScreen.kt:18-103`; `MainActivity.kt:682-693`; dead check only in `ui/sheets/NotificationFilterSheet.kt:58-65`; helper `notifications/DeckNotificationListenerService.kt:140`
- **Flow context:** Fresh install, user opens `Settings → Notifications`, turns **Notification sync** ON (it is on by default) and configures app filters, but has never granted Notification Access in Android settings.
- **Description:** Active v2 screens never call `DeckNotificationListenerService.isNotificationAccessGranted(context)`. The `Notifications` section shows toggles and an “Notification access — Open” row that starts `ACTION_NOTIFICATION_LISTENER_SETTINGS` inside `runCatching` with no error handling or status. There is no warning that access is missing, no “permission required” state, and the legacy `NotificationSyncCard` (which accepts `isPermissionGranted` and renders a warning) is unreachable. `DeckNotificationListenerService` simply receives no callbacks until access is granted, so notifications silently never forward while the Settings toggle and App notifications screen look active.
- **POC:** **static-only** (requires device notification-listener permission state; evidence via grep + dead-code reachability):
  ```bash
  grep -rn "isNotificationAccessGranted" $REPO/android/app/src/main/java
  ```
  Observed:
  ```text
  android/app/src/main/java/dev/desx/ui/sheets/NotificationFilterSheet.kt:59:        mutableStateOf(DeckNotificationListenerService.isNotificationAccessGranted(context))
  android/app/src/main/java/dev/desx/ui/sheets/NotificationFilterSheet.kt:64:        isPermissionGranted = DeckNotificationListenerService.isNotificationAccessGranted(context)
  android/app/src/main/java/dev/desx/notifications/DeckNotificationListenerService.kt:140:        fun isNotificationAccessGranted(context: Context): Boolean
  ```
  Active screens only contain:
  ```text
  SettingsScreen.kt:489: context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
  ```
  `NotificationFilterSheet` has 0 external callers (see `poc-state/static-evidence.txt`).
- **Root cause:** v2 rewrite dropped permission-status UI while retaining toggles; listener settings intent has no feedback/refresh.
- **Impact:** User believes notifications are syncing but nothing is forwarded; permission flow fails silently; hard to discover fix.
- **Suggested fix:** Observe notification access state in Settings/AppNotifications (re-check on lifecycle resume); show a warning banner + “Grant access” action (open Settings; re-check on return); gate the master toggle or show “Permission required”; optionally request POST_NOTIFICATIONS separately.
- **Confidence:** High.

### AUI-14 — Enabling Temporary developer mode while disconnected immediately disables Developer Options and USB debugging

- **Severity:** Medium
- **Type:** hidden side effect / state misreport (behaviour is codified in a unit test)
- **Location:** `ui/SettingsScreen.kt:388-402`; `MainActivity.kt:658-667`; `session/DeckSession.kt:128-133`; `adb/TempDevModeController.kt:112-139, 257-273`; existing test `TempDevModeControllerTest.kt:208`
- **Flow context:** User has `WRITE_SECURE_SETTINGS` and USB debugging / Developer Options currently on; phone is disconnected from desktop; user turns **Temporary developer mode** ON in `Settings → Wireless debugging`.
- **Description:** `SettingsToggleRow` reports checked = `tempDevModeEnabled && hasWriteSecureSettings`; tapping ON calls `setEnabled(true, isCurrentlyConnected=false)`. Controller sets `store.enabled = true`, `_isEnabled = true`, then because `isCurrentlyConnected == false` calls `disableNow()`, which turns off `adb_wifi_enabled`, USB debugging (`adb_enabled`, recording restore intent), and Developer Options (`development_settings_enabled`). The returned Result is success (no toast). The switch then displays **ON** while the system settings are **OFF** and USB debugging has just been killed. The existing test `togglingOnWhileDisconnectedDisablesImmediately` asserts exactly this, so it is likely intentional controller behaviour, but the UI provides no warning and misreports the active state.
- **POC:** **reproduced (existing test)** + **simulated**:
  ```bash
  cd $REPO && ./android/gradlew -p android testDebugUnitTest --no-daemon
  # BUILD SUCCESSFUL; dev.desx.adb.TempDevModeControllerTest tests=10 failures=0
  ```
  Test `TempDevModeControllerTest.kt:208-228` asserts `isEnabled=true`, `gateway.dev=false`, `gateway.adb=false`, `gateway.adbWifi=false`. Simulation output:
  ```text
  AUI-14 Temp dev mode ON while disconnected disables Developer Options/USB debugging
  Settings switch checked=True; actual DeveloperOptions=False USB=False adb_wifi=False
  ```
- **Root cause:** Controller intentionally applies “active only while connected” by disabling immediately when disconnected; Settings `checked` reflects stored intent (`store.enabled`) not current system state.
- **Impact:** Surprise loss of USB debugging / ADB / Dev Options (could break user's tethered debugging) when toggling ON offline; switch says ON while settings are OFF.
- **Suggested fix:** Gate toggle on connection state or show three-state (“Armed — enables when connected”) UI; warn that toggling while disconnected will turn off Developer Options/USB debugging; derive switch from actual `development_settings_enabled` + `store.enabled` or display a secondary status row.
- **Confidence:** High (unit test reproduces exact behaviour).

### AUI-15 — Settings audio toggles silently no-op while disconnected

- **Severity:** Medium
- **Type:** bug / state misreport
- **Location:** `ui/SettingsScreen.kt:201-218`; `MainActivity.kt:582-595`; `connection/DeckConnectionManager.kt:692-701, 1225-1226`
- **Flow context:** User opens `Settings → Audio` while disconnected (or before auto-connect completes) and toggles **Auto audio routing**, **Mute PC speakers**, or **Auto-bridge with headset**.
- **Description:** `SettingsScreen` receives no connection state. The callbacks call `connectionManager.toggleAutoAudioRouting(enabled)` / `setAudioBridgeMode(...)` with no `onResult`. `sendCommand` immediately returns when status != `CONNECTED` (`DeckConnectionManager.kt:698-701`), invoking only a null callback — command dropped silently. The switch's `checked` value comes from daemon-state StateFlows (`audioRoutingState.enabled`, `audioBridgeState.*`), which after `disconnect()` are reset to defaults (`AudioRoutingStateData(enabled=true)`, `AudioBridgeStateData(autoEnabled=true, mutePcSpeakers=true)`) rather than the user's prior values. Result: tapping the switch visibly does nothing (custom switch pill is static, no error/toast), and after disconnect the switches show defaults that may not match daemon/user configuration.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-15/,/^$/p'`
  ```text
  ==============================================================================
  AUI-15 Settings Audio toggles silent no-op while disconnected
  ==============================================================================
  tapped Auto audio routing OFF: command sent=('audio_auto_route_toggle', {'enabled': False}) dropped_silently=True switchStillShows=True toast=None
  Auto-bridge switch still shows=True; SettingsScreen has no connectionStatus input.
  ```
- **Root cause:** No connection gating/feedback; commands are fire-and-forget; state resets to defaults on disconnect.
- **Impact:** User thinks settings changed when they did not; cannot configure before connecting; misleading switches.
- **Suggested fix:** Pass `connectionStatus` to Settings and disable or queue daemon-backed toggles when disconnected; pass `onResult` and surface errors; preserve last known daemon state across disconnect or mark it stale.
- **Confidence:** High.

### AUI-16 — Pre-Android-10 Phone→PC audio: daemon start sent before SDK guard; banner stuck in toast loop

- **Severity:** Medium (only minSdk 26–28 devices; app advertises Android 8.0+)
- **Type:** edge case
- **Location:** `MainActivity.kt:279-286, 514-525`; `ui/ControlScreen.kt:217-223`; `audio/PhonePlaybackStreamer.kt:100-109`
- **Flow context:** Android 8/9 device (API 26–28), audio routing currently `pc_to_phone`; user taps the audio route tile to cycle to `phone_to_pc`, or taps the **Allow** button on `AudioBridgePermissionBanner`.
- **Description:** `onCycleAudioBridge` for `pc_to_phone` calls `connectionManager.startAudioBridge("phone_to_pc")` **unconditionally** before checking SDK; the surrounding `if (!isProjectionActive && SDK >= Q)` only guards the permission launcher. On API < 29 the command is sent, the daemon reports `awaiting_projection` (PhonePlaybackStreamer cannot capture), ControlScreen shows the “Phone audio permission needed / Allow” banner because status==awaiting_projection && !isProjectionActive, and tapping Allow calls `requestProjectionPermission`, which only shows the toast “Phone → PC audio requires Android 10+”. The banner remains forever because `isProjectionActive` can never become true, and the user can tap Allow repeatedly with no state change. `PhonePlaybackStreamer.start` would also reject API < Q.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-16/,/^$/p'`
  ```text
  ==============================================================================
  AUI-16 Pre-Android-10 Phone->PC audio: start sent before SDK check, banner loop
  ==============================================================================
  daemon commands sent: ['audio_bridge_start phone_to_pc'] (sent before SDK guard)
  banner visible=True; Allow taps toast=['Phone → PC audio requires Android 10+', 'Phone → PC audio requires Android 10+']
  ```
- **Root cause:** SDK capability guard only around permission request, not around daemon start/UI cycle; banner condition lacks SDK check.
- **Impact:** Phone→PC audio unusable on Android 8/9 with stuck permission banner; unnecessary daemon state change; confusing repeated toast.
- **Suggested fix:** Guard the `phone_to_pc` transition and banner on `Build.VERSION.SDK_INT >= Q`; on older API show disabled action/toast and do not send `audio_bridge_start`; allow cycling out of awaiting_projection.
- **Confidence:** High.

### AUI-17 — Mic tile active state combines daemon discord mic while toggle uses local mic only

- **Severity:** Low
- **Type:** bug / edge case
- **Location:** `MainActivity.kt:454, 471-477`; widget counterpart `DeckActionsWidgetProvider.kt:96-114, 130`
- **Flow context:** `discordState.isMicActive == true` while local `session.isMicLive == false` (possible transiently after `discord_mic_start` before capture starts, after capture failure before `discord_mic_stop` arrives, or with daemon/other-client state).
- **Description:** `ControlScreen` receives `isMicActive = isMicLive || discordState?.isMicActive == true`, so the tile renders ON. Tapping the tile calls `DeckService.setMic(!session.isMicLive.value)` → `!false = true`, starting the local mic rather than turning the active daemon mic off. The user cannot turn the tile off with one tap while only daemon state is active; meanwhile the widget uses `session.isMicLive` only, so widget and ControlScreen disagree.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-17/,/^$/p'`
  ```text
  ==============================================================================
  AUI-17 Mic tile active state vs toggle target mismatch
  ==============================================================================
  isMicLive=False discord.isMicActive=True -> tile active=True, tap calls setMic(True)
  isMicLive=True discord.isMicActive=True -> tile active=True, tap calls setMic(False)
  isMicLive=False discord.isMicActive=False -> tile active=False, tap calls setMic(True)
  Row 1: tile renders ON but tap turns mic ON (cannot turn it off with one tap).
  ```
- **Root cause:** Display state and toggle target use different sources (combined OR vs local flow).
- **Impact:** Inconsistent toggle behaviour in transient/daemon-active states; misleading UI.
- **Suggested fix:** Define a single source of truth for mic active; if daemon reports mic active, toggle should call `stopPhoneMic`/`discord_mic_stop`; otherwise start. Reconcile widget snapshot with ControlScreen state.
- **Confidence:** Medium (depends on state being reachable; transient window exists in `startPhoneMic` lines 962-983).

### AUI-18 — `V2Formatters.formatMemoryMb` uses a 1000 MB threshold with 1024 conversion; 1000–1023 MB reported as “1.0 GB”; total formatter rounds ≥10 GB

- **Severity:** Low
- **Type:** bug / formatter mismatch
- **Location:** `ui/V2Formatters.kt:8-27`; used `ui/ControlScreen.kt:657-664, 723, 809`
- **Flow context:** Host metrics report RAM used/total or process RSS; ControlScreen top RAM line renders `"${formatMemoryMb(ramUsedMb)} / ${formatMemoryTotalGb(ramTotalMb)}"`, task rows use `formatMemoryMb(rssMb)`, confirm dialog uses it.
- **Description:**
  - `formatMemoryMb` checks `mb >= 1000` but divides by `1024.0` and formats `%.1f`. Values 1000–1023 MB (0.977–0.999 GiB) display as `"1.0 GB"`, while 999 MB displays `"999 MB"` — a unit jump of ~2.4 % at an arbitrary 1000 threshold. (`formatMemoryTotalGb` correctly uses threshold 1024.)
  - `formatMemoryTotalGb` forces `%.0f` when `gb >= 10.0`; 10.5 GB (`10752 MB`) displays `"11 GB"`, 15.5 GB (`15872 MB`) displays `"16 GB"` — loses half-GB precision and can round up to the same label as 16 GB (`16384`).
  - Mixed thresholds yield lines like `"1.0 GB / 1000 MB"` when total is 1000 MB (total uses 1000 MB, used 1000 uses 1.0 GB).
  - `formatMemoryMb(2047)` displays `"2.0 GB"` (expected rounding) fine.
- **POC:** **reproduced** (verbatim `V2Formatters.kt` copy compiled with `kotlinc`):
  ```bash
  cd $POC/poc-v2formatters
  kotlinc V2Formatters.kt DiscoveredDeckStub.kt Main.kt -include-runtime -d v2formatters-poc.jar
  java -jar v2formatters-poc.jar
  ```
  Observed (`poc-v2formatters/poc-output.txt`):
  ```text
  formatMemoryMb(999) = "999 MB"
  formatMemoryMb(1000) = "1.0 GB"
  formatMemoryMb(1023) = "1.0 GB"
  formatMemoryMb(1024) = "1.0 GB"
  formatMemoryMb(2047) = "2.0 GB"
  formatMemoryTotalGb(1000) = "1000 MB"
  formatMemoryTotalGb(1024) = "1 GB"
  formatMemoryTotalGb(10240) = "10 GB"
  formatMemoryTotalGb(10752) = "11 GB"
  formatMemoryTotalGb(15872) = "16 GB"
  formatMemoryTotalGb(16384) = "16 GB"
  used=1000 total=1024 -> "1.0 GB / 1 GB"
  used=999  total=1024 -> "999 MB / 1 GB"
  ```
- **Root cause:** Inconsistent threshold (1000 vs 1024) and lossy rounding rules.
- **Impact:** Misleading memory values near 1 GB and above 10 GB; inconsistent labels on one card; users may see 16 GB total/used rounding artifacts.
- **Suggested fix:** Use `1024` consistently; use `%.1f GB` for totals unless exact integer (or drop decimals only when exact), e.g. `if (gb % 1.0 == 0.0) "%.0f GB" else "%.1f GB"`; for 1000–1023 MB either show MB or 0.98/1.0 correctly with consistent threshold.
- **Confidence:** High.

### AUI-19 — `V2Formatters.extractHostDisplay` mangles bracketed IPv6 endpoints

- **Severity:** Low
- **Type:** bug / formatter
- **Location:** `ui/V2Formatters.kt:69-76`; used `ui/HomeScreen.kt:102, 178`
- **Flow context:** Saved/nearby device uses an IPv6 endpoint produced by `DiscoveredDeck.formatEndpoint` (which brackets IPv6, e.g. `[fd00::1]:8765`) or a saved `wss://[fd00::1]:8765/ws`; Home shows subtitle/IP.
- **Description:** `extractHostDisplay` strips schemes, then `substringBefore("/")`, then `substringBefore(":")`. For bracketed IPv6 the first colon is inside the address, so it returns a truncated fragment (`[fd00`, `[2001`, or `[` for `[::1]`). `DiscoveredDeck.extractHost` exists and correctly handles brackets (tested by `DiscoveredDeckTest`) but Home uses this formatter. `ifBlank { endpoint }` also returns original `"ws://"` for an empty scheme body.
- **POC:** **reproduced** (verbatim Kotlin POC):
  ```bash
  cd $POC/poc-v2formatters && java -jar v2formatters-poc.jar
  ```
  Observed:
  ```text
  extractHostDisplay("wss://[fd00::1]:8765/ws") = "[fd00"
  extractHostDisplay("[fd00::1]:8765") = "[fd00"
  extractHostDisplay("[2001:db8::1]:8765") = "[2001"
  extractHostDisplay("wss://[::1]:8765") = "["
  ```
- **Root cause:** String splitting on `:` without bracket awareness; duplicates endpoint parser logic.
- **Impact:** Home screen shows truncated/garbled host for IPv6 peers (cosmetic; connection itself uses full endpoint).
- **Suggested fix:** Reuse `DiscoveredDeck.extractHost(endpoint)` (returns unbracketed host) for display, or handle `[...]` explicitly; add test cases to `V2FormattersTest`.
- **Confidence:** High.

### AUI-20 — `cameraError` LaunchedEffect never clears the error; toast repeats on every Activity recreation

- **Severity:** Low
- **Type:** bug / edge case
- **Location:** `MainActivity.kt:235-246`; clearing helpers `connection/DeckConnectionManager.kt:1088-1094, 1158, 1171`
- **Flow context:** Camera start/stream fails (`cameraError = "Not connected to daemon"`, “Camera permission required”, stream disconnected reason, etc.). Toast shown once. User rotates phone or Activity is recreated.
- **Description:** The `micError` effect calls `connectionManager.clearMicError()` after showing the toast; the `cameraError` effect does not clear it. Since `_cameraError` is a StateFlow that retains the last non-null value until success/stop, every new composition's `LaunchedEffect(cameraError)` sees the same non-null value and shows the toast again. `clearCameraError()` is only called from legacy `CameraControlCard` (unreachable) and `startCamera` success / `stopCamera`; a failed attempt with no subsequent stop leaves it set even after navigate/disconnect (`disconnect()` does not clear `_cameraError`).
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-20/,/^$/p'`
  ```text
  ==============================================================================
  AUI-20 cameraError LaunchedEffect never clears the error (toast repeats on recreation)
  ==============================================================================
  cameraError toasts after initial + recreation: ['Not connected to daemon', 'Not connected to daemon']
  micError before first check was None and is cleared when shown (manager.mic_error=None)
  ```
- **Root cause:** Missing `clearCameraError()` in the UI effect (asymmetry with `micError`).
- **Impact:** Repeated stale error toast on rotation/recreation; error state leaks across sessions.
- **Suggested fix:** Mirror `micError`: call `connectionManager.clearCameraError()` after showing; also clear on disconnect.
- **Confidence:** High.

### AUI-21 — Widget action dropped when not connected; MIC_ON fallback can loop Activity↔Service

- **Severity:** Low
- **Type:** bug / edge case
- **Location:** `MainActivity.kt:288-312`; `service/DeckService.kt:140-147, 160-173`; `widget/DeckActionsWidgetProvider.kt:286-296`; `widget/WidgetActionReceiver.kt:63-77`
- **Flow context (a):** Widget/QS fallback launches `MainActivity` with `EXTRA_WIDGET_ACTION=mic_on|camera_on` while the session is not yet `CONNECTED` (e.g., reconnect in progress, or process/session cold start). **Flow context (b):** `DeckService.ACTION_MIC_ON` foreground promotion fails (`promoteForeground(mic=true)` returns false) and the service falls back to `MainActivity`.
- **Description:**
  - (a) `LaunchedEffect(pendingWidgetAction)` reads action, immediately sets `pendingWidgetAction = null`, then if status != CONNECTED shows toast, calls `attemptDirectReconnect(0)`, and returns. The action is lost; even after reconnect succeeds, no mic/camera action is executed and no permission prompt was launched. There is no pending action queue.
  - (b) In the fallback path for MIC_ON, `MainActivity` calls `DeckService.setMic(this, true)` again (lines 297-303), which starts `DeckService.ACTION_MIC_ON`; if the OS permanently refuses microphone FGS promotion, the service calls `launchMainActivityForWidget(mic_on)` again while Activity is `singleTop` → `onNewIntent` sets `pendingWidgetAction` → `DeckService.setMic(true)` → loop. The camera fallback calls `connectionManager.startCamera(activity)` directly, so it does not loop, highlighting the MIC asymmetry. A transient background refusal usually resolves once Activity is foreground, but a permanent refusal (vendor FGS restriction) produces a tight relaunch loop with no counter.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-21/,/^$/p'`
  ```text
  ==============================================================================
  AUI-21 Widget action dropped when not connected; MIC_ON fallback can loop
  ==============================================================================
  LaunchedEffect(pendingWidgetAction): status != CONNECTED -> toast, attemptDirectReconnect, return; action dropped and pending=null
  after reconnect: pendingWidgetAction=None (mic never started)
  with promoteForeground permanently false:
    1. WidgetActionReceiver -> DeckService.setMic(true)
    2. promoteForeground(mic=true)=false -> forceStopMic -> launchMainActivityForWidget(mic_on)
    3. MainActivity pending action -> DeckService.setMic(true)
    4. promoteForeground(mic=true)=false -> forceStopMic -> launchMainActivityForWidget(mic_on)
  Cycle transitions observed=5; no loop breaker exists in MainActivity.kt:297-303 or DeckService.kt:160-172
  ```
- **Root cause:** Pending action cleared before status check with no queue/retry; MIC_ON fallback routes back to the same service action instead of a direct activity-initiated start.
- **Impact:** Widget tap silently lost during reconnect; potential rapid Activity/Service relaunch loop if FGS promotion permanently refused.
- **Suggested fix:** Keep pending action until status becomes CONNECTED (re-run with status key or queue in state), then execute; in MainActivity MIC_ON path start mic directly via main-thread session/service promotion once, or add loop breaker/attempt count and surface error.
- **Confidence:** High for drop/static loop path; Medium for permanent-refusal loop probability.

### AUI-22 — Pairing camera permission flow fails silently / doesn't refresh; black viewfinder on bind failure

- **Severity:** Low
- **Type:** bug / permission flow / edge case
- **Location:** `ui/PairingScreen.kt:58-90, 141-203, 389-396`
- **Flow context:** User enters PairingScreen with camera permission denied or permanently denied; or grants permission from system Settings and returns; or CameraX bind fails (camera in use, no camera hardware, provider error).
- **Description:**
  - `hasCameraPermission` is `remember` initialised once from `checkSelfPermission`; there is no lifecycle/resume re-check. After the user grants camera in Android app Settings and returns, the screen still shows “Camera permission required” (unless they tap Grant, which launches an already-granted request whose callback flips state).
  - On permanent denial (“Don't ask again”), tapping **Grant permission** calls `permissionLauncher.launch(...)`; Android returns `false` without showing a dialog; no rationale/toast/settings deep-link appears — silent failure loop.
  - `LaunchedEffect(Unit)` auto-launches the permission request immediately on entering the screen, even if the user intended to use manual JSON entry.
  - Provider future `.get()` inside the listener is not wrapped in `try/catch` (line 363) and bind exceptions are only printed (393-395); a failure leaves a black viewfinder with no error message or retry.
  - `DisposableEffect` shuts down `cameraExecutor` on dispose; if the composable is disposed before `cameraProviderFuture` listener fires, the late callback can still bind to the old lifecycle/preview.
- **POC:** **static-only** (permission dialog/ActivityResult and CameraX provider require Android runtime/device; code refs above). Exact refs verified:
  ```bash
  nl -ba $REPO/android/app/src/main/java/dev/desx/ui/PairingScreen.kt | sed -n '58,90p;141,203p;389,396p'
  ```
- **Root cause:** Permission state cached in composition, no rationale/settings affordance, auto-request; CameraX failure swallowed.
- **Impact:** Users with camera permission denied cannot recover from within the app; black viewfinder gives no explanation; QR pairing blocked.
- **Suggested fix:** Re-check permission in `LifecycleEventObserver`/`onResume`; if permanently denied show “Open Settings” intent; add rationale text; show bind error and retry; guard future listener against disposed lifecycle; make permission request user-initiated or allow manual entry without auto-prompt.
- **Confidence:** High.

### AUI-23 — Slider drag amplification: camera zoom sends a `camera_set_control` per drag tick; mic gain writes SharedPreferences per tick

- **Severity:** Low
- **Type:** perf / edge case
- **Location:** `ui/SettingsScreen.kt:229-239, 287-297`; `MainActivity.kt:597-601, 630`; `connection/DeckConnectionManager.kt:1195-1198`
- **Flow context:** User drags **Volume boost** or **Zoom** sliders in `Settings → Microphone/Camera`.
- **Description:** Both sliders use `steps = 0` and call `onValueChange` for every raw pointer event. Zoom's `onValueChange` rounds to 0.1x and calls `connectionManager.setCameraZoom`, which sends a `camera_set_control {zoom_ratio}` WebSocket command (and daemon broadcasts `camera_state`) for every event, including repeated identical rounded values. During a 1-second drag at ~60 Hz that is ~60 commands/state broadcasts. Mic gain calls `connectionManager.setMicGain` and `SharedPreferences.edit().putFloat(...).apply()` on every event (~60 disk/apply writes/second). `Slider`'s `onValueChangeFinished` is not used.
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-23/,/^$/p'`
  ```text
  ==============================================================================
  AUI-23 Slider drag event amplification
  ==============================================================================
  60 onValueChange events -> 60 connectionManager.setCameraZoom() -> 60 'camera_set_control' WebSocket commands (no coalescing/throttle)
  60 mic-gain events -> 60 SharedPreferences.apply() writes ('mic_gain')
  ```
- **Root cause:** Continuous slider callbacks wired directly to remote commands and persistence without debounce/`onValueChangeFinished`/distinct-by.
- **Impact:** WebSocket/daemon/broadcast spam, main-thread jank, redundant prefs writes; works poorly on slow links (10 s command timeout callbacks may pile up if callback passed; currently none).
- **Suggested fix:** Keep local slider state and send/persist on `onValueChangeFinished` or debounce (e.g., 100 ms); skip identical rounded values; batch preference writes.
- **Confidence:** High.

### AUI-24 — “Background auto-connect” switch ignores requested target and is actually battery-exemption state

- **Severity:** Low
- **Type:** bug / misleading control
- **Location:** `ui/SettingsScreen.kt:185-190`; `MainActivity.kt:87-105, 580`
- **Flow context:** User opens `Settings → Connection → Background auto-connect` and toggles the switch either on or off.
- **Description:** The switch's `checked` is `isBatteryOptimizationExempt` (true when app is exempt), and `onCheckedChange = { onDisableBatteryOptimization() }` ignores the `Boolean` argument entirely. Turning the switch **off** (when exempt) still launches the system “request ignore battery optimizations” flow (asks to disable exemption) rather than turning background behavior off; cancelling leaves the switch on. There is no UI path to re-enable battery optimization from the app, and the switch label says auto-connect while it controls only battery exemption. The toggle state is also not the actual auto-connect enable (AutoConnectCoordinator has no user toggle; it only respects `isUserDisconnected` in memory).
- **POC:** **simulated** — `python3 $POC/poc-state/state_sims.py | sed -n '/AUI-24/,/^$/p'`
  ```text
  ==============================================================================
  AUI-24 Background auto-connect switch ignores requested toggle target
  ==============================================================================
  checked=True; onCheckedChange requested=False; callback ignores it and launches ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (asks to DISABLE exemption)
  after cancel: checked still=True (cannot turn exemption off from app)
  ```
- **Root cause:** Callback typed `() -> Unit` instead of `(Boolean) -> Unit`; label mismatched to underlying permission state.
- **Impact:** User cannot turn the setting off; switch semantics misleading; repeated system dialog on every attempted off toggle.
- **Suggested fix:** Rename row “Ignore battery optimizations” and only launch intent when turning on; when turning off, open battery optimization settings/app-settings detail (or hide switch if unavailable); show helper text that this affects background reliability not auto-connect itself.
- **Confidence:** High.

### AUI-25 — Placeholder controls in Settings/Theme/Updates/RequestFeature appear functional but do nothing

- **Severity:** Low
- **Type:** bug / product edge case (documented placeholders)
- **Location:** `ui/SettingsScreen.kt:100-102, 146-178`; `ui/UpdatesScreen.kt:31-34, 126-145, 165-181`; `ui/RequestFeatureScreen.kt:23-24, 68-84`; `ui/AboutScreen.kt:238`
- **Flow context:** User interacts with Theme presets/wallpaper switch, Updates toggles/Share/Check for updates/Android notification settings, RequestFeature “Open as GitHub issue”, or reads About “Linux daemon —”.
- **Description:** Source comments and `docs/android-app.md` acknowledge Theme/Updates/RequestFeature as placeholders, but the UI does not mark them as coming soon:
  - `placeholderTheme`/`placeholderWallpaper` are `remember` only; picking Ocean/Forest or turning on “Use wallpaper colors” changes nothing in `DesxTheme` (`dynamicColor` defaults false) and resets when leaving Settings (`SettingsScreen` removed from composition) or rotating. Subtitle says “Applies across the app”.
  - `UpdatesScreen`: three toggles are local `remember`; “Android notification settings” (`onClick = {}`), “Share app APK” (`onClick = {}`), and “Check for updates” (`onClick = {}`) do nothing, no disabled/coming-soon state.
  - `RequestFeatureScreen`: “Open as GitHub issue” `onClick = {}`; `ideaText` lost on rotation.
  - About “Linux daemon” always displays `—`.
- **POC:** **static-only** (UI no-op code inspection; `grep` of `onClick = {}` and placeholder comments):
  ```bash
  grep -rn "onClick = {}" $REPO/android/app/src/main/java/dev/desx/ui
  grep -n "Placeholder\|placeholder" $REPO/android/app/src/main/java/dev/desx/ui/SettingsScreen.kt $REPO/android/app/src/main/java/dev/desx/ui/UpdatesScreen.kt $REPO/android/app/src/main/java/dev/desx/ui/RequestFeatureScreen.kt
  ```
- **Root cause:** Prototype placeholder screens shipped as active UI without disabled/coming-soon affordances or persistence.
- **Impact:** User perceives settings/screens as broken; false expectations; wasted interaction; state resets.
- **Suggested fix:** Either implement or clearly badge/disable placeholders (“Coming soon”) and remove misleading subtitles; persist local toggles at minimum; wire About daemon info if available.
- **Confidence:** High.

### AUI-26 — AppNotificationsScreen composes all installed apps in one non-lazy Column; load failure looks like empty search

- **Severity:** Low
- **Type:** perf / edge case
- **Location:** `ui/AppNotificationsScreen.kt:49-101`; `ui/notifications/InstalledAppsLoader.kt:18-46`
- **Flow context:** User opens `Settings → App notifications` on a typical phone with 100–400 apps; or PackageManager query fails.
- **Description:** Outer `LazyColumn` contains a single `item(key = "app_list_card")` with a `SettingsCard` (Surface + non-lazy `Column`) that iterates `filteredApps.forEachIndexed` composing every app row at once. There is no lazy recycling/keying; initial composition and every search keystroke recomposes all rows (unlike legacy `NotificationFilterSheet`, which uses `LazyColumn` over `filteredApps`). `InstalledAppsLoader.loadApps` wraps the whole query in `runCatching { ... }.getOrDefault(emptyList())`; on failure the UI falls through to `isLoadingApps=false` and `filteredApps.isEmpty()` and shows “No apps match your search” with no error distinction (same message when search query empty). Also `isLoadingApps` is hoisted in MainActivity and shared with Settings summary; if loading takes long, AppNotifications shows spinner; if failure, summary shows `0 / 0 allowed`.
- **POC:** **static-only** (performance depends on device/app count; code structure at lines above). Could also count line `forEachIndexed` inside `SettingsCard`; no Compose runtime benchmark in audit.
- **Root cause:** Lazy screen rebuilt with non-lazy list; loader collapses errors to empty list.
- **Impact:** Jank/slow open/search with hundreds of apps; silent failure presented as empty/no matches; user cannot distinguish no apps vs query error.
- **Suggested fix:** Use `LazyColumn` items (or a nested `LazyColumn` with fixed height/weight) with `key = { it.packageName }`; surface load error state (“Could not load apps”); keep search state saveable.
- **Confidence:** High for structure; Medium for measured severity.

### AUI-27 — Accessibility regressions in settings choices, blackout torch, and disabled switches

- **Severity:** Low
- **Type:** accessibility
- **Location:** `ui/components/SettingsWidgets.kt:72-142, 150-211`; `ui/CameraBlackoutOverlay.kt:51-62`
- **Flow context:** TalkBack / switch-access user navigates Settings option chips, toggle switches, or blackout overlay torch.
- **Description:**
  - `SettingsChoiceRow` renders each option as a `Surface(onClick=...)` with color/border-only selection state and no `semantics { selected = ... }` or `Role.RadioButton`; TalkBack reads all options as plain buttons with no indication which is selected (Lens Back/Front, Quality presets, Theme placeholder).
  - `CameraBlackoutOverlay` torch `IconButton` has static `contentDescription = "Torch Fill Light"` regardless of `isTorchEnabled`; no `stateDescription` (unlike `ControlTileButton` which sets stateDescription). The close button is accessible, but double-tap-anywhere exit is not an accessibility action (acceptable if close button reachable).
  - `SettingsToggleRow` has proper `Role.Switch` + `stateDescription`, but its `enabled` parameter (not currently used false in active screens) only changes clickable/text color; the custom switch Box track/knob colors do not visually dim when disabled.
  - `ControlTileButton` has good semantics; most icon buttons have content descriptions; `AboutLinkTile` relies on text labels.
- **POC:** **static-only** (requires Compose semantics tree/TalkBack to verify runtime announcement; source lines above). Could inspect via `UiAutomator` on device in future.
- **Root cause:** Custom controls built from `Surface`/`Box` without semantics selection/state.
- **Impact:** Screen reader users cannot tell selected quality/lens/theme or torch state; possible misconfiguration.
- **Suggested fix:** Add `semantics { selected = selected; role = Role.RadioButton }` (or use `FilterChip`/`SegmentedButton` with built-in semantics); add stateDescription to torch; reflect disabled state in switch styling; add a11y test via Compose semantics.
- **Confidence:** High.

### AUI-28 — Rotation/process death drops in-progress input and dialog/UI state

- **Severity:** Low
- **Type:** edge case / state persistence
- **Location:** examples: `ui/SettingsScreen.kt:100-104` (`placeholderTheme`, `placeholderWallpaper`, `adbPairingCode`), `ui/PairingScreen.kt:71-74` (`scannedPayload`, `scanError`, `manualTokenText`, `showManualEntry`), `ui/ControlScreen.kt:94-96` (`pendingKillTask`, `killingPid`, `killedPids`), `ui/AppNotificationsScreen.kt:28` (`appSearchQuery`), `ui/RequestFeatureScreen.kt:23` (`ideaText`), `ui/UpdatesScreen.kt:31-34`
- **Flow context:** User types a 6-digit ADB pairing code, pastes pairing JSON manually, opens a kill confirmation dialog, types a feature request, or searches apps; device rotates or process is killed in background.
- **Description:** All listed state uses `remember` (not `rememberSaveable`). Rotation clears the ADB pairing code, manual JSON text, scanned payload/error, pending kill dialog (safe cancel), search filters, feature idea, and placeholder toggles. In `PairingScreen`, losing `scannedPayload` during an in-flight pairing means the spinner disappears; if connection succeeds, MainActivity moves to Control; if `AUTH_FAILED` later, error re-appears. `hasCameraPermission` is also re-read only at composition (not lifecycle). `MainActivity.settingsListState` is `rememberLazyListState()` (saveable internally) so scroll survives config change, but `AppNotifications` list scroll position is not hoisted.
- **POC:** **static-only** (configuration change/process death requires Activity runtime/device; code refs above). `grep -n "remember {"` verifies state declarations.
- **Root cause:** Missing `rememberSaveable`/hoisted state for form inputs and transient dialogs.
- **Impact:** Lost user input and resets on rotation/process recreation; minor confusion.
- **Suggested fix:** Use `rememberSaveable` for text fields/selected ids/search/dialog payload ids (or hoist to ViewModel/SavedStateHandle); keep camera permission state lifecycle-aware.
- **Confidence:** High.

### AUI-29 — Navigation has no stack beyond `previousRoot`; drawer destinations from sub-screens lose parent

- **Severity:** Low
- **Type:** edge case / navigation
- **Location:** `MainActivity.kt:199-224, 411-417, 694-697`
- **Flow context:** User is on `APP_NOTIFICATIONS` (or `SCAN`) and opens the drawer → taps **Settings**; or is on `SETTINGS` → opens drawer → **Request new feature**; then Back.
- **Description:** `navigateTo` only updates `previousRoot` when current screen is `HOME`/`CONTROL`. From `APP_NOTIFICATIONS` (opened from `SETTINGS`), choosing `Settings` leaves `previousRoot` at whatever root it was (e.g., `CONTROL`); Back from Settings returns to `CONTROL`, skipping both `APP_NOTIFICATIONS` and `SETTINGS` parent semantics. From `SETTINGS`, choosing `REQUEST_FEATURE` keeps previousRoot root; Back returns root instead of `SETTINGS`. From `SCAN`, choosing `SETTINGS` leaves previousRoot root too. The drawer has no direct Home/Control entries, and system Back on `HOME`/`CONTROL` exits app.
- **POC:** **static-only** (pure navigation state; deterministic path trace from lines).
- **Root cause:** Single `previousRoot` slot only tracks root screens, not a stack/`SETTINGS` parent.
- **Impact:** Unexpected Back destinations; sub-screen context lost; minor navigation confusion.
- **Suggested fix:** Model navigation as a stack or include explicit parent per `AppScreen` (e.g., `APP_NOTIFICATIONS` → `SETTINGS`, `REQUEST_FEATURE` returns to origin), or add drawer Home/Control destinations.
- **Confidence:** High.

### AUI-30 — Legacy v1 UI remains compiled/reachable-by-import with latent bugs

- **Severity:** Info (unreachable from active `MainActivity`)
- **Type:** dead code / latent bugs
- **Location:** `ui/DeckScreen.kt`, `ui/DiscoveryScreen.kt`, `ui/cards/*`, `ui/sheets/*`, `ui/macro/*`, `ui/audio/*`
- **Flow context:** None from active UI; `MainActivity` imports/renders only `HomeScreen`, `ControlScreen`, `PairingScreen`, `SettingsScreen`, `AppNotificationsScreen`, `UpdatesScreen`, `AboutScreen`, `RequestFeatureScreen`, `CameraBlackoutOverlay`, components. Verified reachability in `poc-state/static-evidence.txt`.
- **Description:** Legacy components are dormant but still carry bugs that could bite if re-enabled or wired:
  - `NotificationFilterSheet.kt:326`: count `installedApps.size - blockedPackages.size` can go **negative** because `blockedPackages` can contain unlistable/uninstalled/desktop-blocked packages (e.g., `notification_block_package` adds arbitrary packages; `Block All` adds installed list); e.g., 2 installed, 3 blocked → “-1 / 2 allowed”. Permission state `isPermissionGranted` initialised in `LaunchedEffect(Unit)` only; returning from system notification settings while sheet remains open does not refresh it (banner persists). `Block All` only adds packages, never removes stale ones; `Allow All` wipes all.
  - `ObsStudioCard.kt:36-39`: writes `pendingObsScene = null` during composition (state mutation in composition); button callbacks `{ _, _ -> }` discard errors/window/scene results; `pendingObsScene` stays optimistic until daemon broadcasts `currentScene`, so rejected/failed scene can stick selected.
  - `DiscordVcCard.kt:135,165,157`: record/mic button callbacks discard errors; “Stop Rec (${syncedChunksCount * 10}s)” assumes fixed 10 s segments and shows “0s” until chunks arrive; `AudioTuningSection` mic level provider from `DeckScreen` default `micLevel = 0f` (never wired in v2) and `MicLevelMeter` reads provider not state; `DeckScreen.kt:290` opens SystemMetricsSheet only if `liveMetrics != null` (tapping RAM card while metrics null does nothing) and several DeckScreen params are unused defaults.
  - `ToolsAndDevicesTab.kt`/`DeckScreen.kt`: `isNotificationPermissionGranted` defaults `false` and is never passed in `DeckScreen`, so `NotificationSyncCard` always shows “Permission required”.
  - `SystemMetricsSheet.kt:28-30,50-55`: same off-main-thread kill callback pattern as ControlScreen; displays raw MB (`${task.rssMb} MB`) inconsistently with v2 formatter; sheet/dialog ordering.
  - `ClipboardControlCard.kt:173`: switch checked `isSyncEnabled && isConnected`, onCheckedChange always toggles; if connected & disabled toggle enables good; if disconnected disabled; okay.
  - `WirelessAdbCard.kt:302`: button label “Connect” when no permission but enabled if host connected; clicking sends `adb_wireless_connect` which will fail without setup; legacy.
  - `NotificationFilterSheet` duplicates `InstalledAppsLoader` logic with separate permission/loader paths.
- **POC:** **static-only** (dead code; grep reachability + code refs above; no call sites from `MainActivity`):
  ```bash
  cd $POC/poc-state && cat static-evidence.txt
  ```
- **Root cause:** v1 UI retained in tree after v2 cutover without removal/feature flag.
- **Impact:** Maintenance confusion, latent bugs if re-used, larger APK/R8 surface; currently no direct user impact.
- **Suggested fix:** Delete or isolate legacy composables behind an explicit dev flag; if retained, fix the negative count/permission refresh/composition write thread bugs and add tests; keep `V2Formatters` as single display formatter.
- **Confidence:** High.

---

## (c) Bugs considered and rejected / intentional

1. **`PairingManager.savePairing()` appears unused (grep) but pairing persistence still works.** `connect()` → `pair_response` handler calls `PairingManager.updatePairedDeck()`, which is an upsert (filters same `daemonId`, appends deck). Not a bug; verified `DeckConnectionManager.kt:173-190`, `PairingManager.kt:222-240`.
2. **Theme `errorContainer = M3OnError` (`Theme.kt:27`) instead of `M3ErrorContainer`.** Looks like a token mis-map, but resulting pair (`#601410` background with `#F9DEDC` foreground) is readable and intentionally dark-red; `M3ErrorContainer` constant is unused. Cosmetic/info only, not reported as functional bug.
3. **Home `LazyColumn` `key = { "nearby_${it.instanceName}" }` duplicate-risk.** `DeckDiscoveryService` dedupes by daemonId/instanceName on every update and `onServiceLost` removes by instanceName (`DeckDiscoveryService.kt:149-151, 256-258`), so duplicate keys are not reachable in normal flow. Rejected as a crash bug (worth a `distinctBy` hardening only).
4. **`PendingIntent`/widget exported receiver issues.** Already fixed in repo: `DeckActionsWidgetProvider` filter contains only `APPWIDGET_UPDATE`; `WidgetActionReceiver` is `exported=false` with immutable explicit PendingIntents (`AndroidManifest.xml:152-165`, `DeckActionsWidgetProvider.kt:273-284`). Not re-reported.
5. **TempDevMode disabling on offline toggle is intentional per unit test.** `TempDevModeControllerTest.togglingOnWhileDisconnectedDisablesImmediately` explicitly asserts it; reported AUI-14 as a UI/side-effect issue (because UI shows ON while settings are OFF and no warning) rather than as a controller logic regression.
6. **Placeholder Theme/Updates/RequestFeature screens are documented placeholders.** `docs/android-app.md` and source comments call them placeholders; still reported AUI-25 because the shipped UI presents active controls/no-op buttons and local state resets. Marked documented.
7. **`QrPayload.isExpired` using strict `>` and seconds resolution.** Valid for daemon `now + validity_secs`; only off-by-one second at boundary; not reported.
8. **`SettingsScreen` `selectedPreset = remember(screenShareParams.maxSize)`** could theoretically miss a same-maxSize preset change, but `selectPreset` always changes maxSize together with fps/bitrate, and presets have distinct maxSize (720/1280/0); current enum safe. Not reported as bug (fragile if presets with same maxSize added).
9. **`MainActivity` `LaunchedEffect(pendingWidgetAction)` setting state to null inside effect.** Potential effect cancellation on recomposition is not an issue because the remaining body runs synchronously before the next frame; the real issue is dropping action when disconnected (AUI-21).
10. **`V2Formatters.formatRelativeTime` future timestamp returns “just now”.** Intentional `coerceAtLeast(0L)` behavior; no issue.
11. **Clipboard image copy via `ClipData.newUri` without manual URI grant.** Android clipboard system handles URI permission propagation for clip URIs (and the URI is app FileProvider), matching `ClipboardSyncManager.kt:341-342`; not reported as failure. The re-push side effect is reported separately (AUI-12).
12. **`SettingsScreen` `runCatching { startActivity(ACTION_NOTIFICATION_LISTENER_SETTINGS) }` no failure toast.** Folded into AUI-13 rather than a separate finding.
13. **`ControlScreen` `AudioBridgePermissionBanner` condition vs `AudioBridgeCard`:** matches documented legacy condition (`docs/features/audio-routing.md`); pre-Q unreachable loop reported AUI-16.
14. **`DeckScreen` macro tiles / DeckLayoutManager no editor:** documented legacy/unused (`docs/features/macro-tiles.md`); included in AUI-30 only.
15. **`NotificationFilterSheet` “Block All” / `Allow All` semantics:** intentional toggle helpers for legacy sheet; negative count/permission refresh reported only in AUI-30.
16. **MainActivity `errorContainer` / dynamic color false / dark-only theme:** documented design choice (`docs/android-app.md` §2), not a bug.
17. **`SettingsScreen` temporary-dev-mode subtitle says “below” while one-time USB row is above (`SettingsScreen.kt:391`).** Trivial wording issue; folded/omitted (not material).
18. **No `SYSTEM_ALERT_WINDOW` overlay permission prompt.** Blackout is in-app Compose overlay; no overlay permission required. Correctly intentional.

---

## (d) Audit limitations

- **No physical device/emulator:** Android runtime behaviors (actual Activity finish on Back, Compose snapshot writes from OkHttp thread, TalkBack semantics announcements, CameraX Y-plane padding on specific devices, MediaProjection system indicator, FGS promotion refusal loop) are verified by code trace and/or standalone simulations, not on-device runs. POC statuses state `simulated`/`static-only` where applicable.
- **Read-only constraint honored:** No tracked repository file was modified (`git status --short` clean before/after); no checkout/reset/stash; no device commands, no killing processes, no network/system state changes. Gradle test run wrote only untracked build outputs under `android/app/build/` and scratch artifacts under the session scratchpad.
- **Cross-module dependencies:** Daemon-side behavior (Rust `linux/mconnect`) was inspected only to confirm UI assumptions (action names, `camera_set_control`, audio bridge side effects) and is covered by other agents; findings are scoped to UI-triggered impact. Model/protocol/session findings outside UI paths are not duplicated.
- **Dead legacy UI:** Legacy composables are unreachable from `MainActivity`; they were audited for latent issues but their runtime impact is nil until re-wired (AUI-30).
- **POC scope:** Kotlin POC compiles a verbatim copy of `V2Formatters.kt` with a minimal `DiscoveredDeck` stub; QR POC uses the exact ZXing 3.5.3 jar from Gradle cache and a verbatim algorithm port; state POC is a Python transcription of conditions from the cited lines, not the Android classes themselves. `AUI-14` cites the existing unit test that asserts the exact behavior.
- **No fabrication:** Every `file:line` was checked against the current working tree; line references in the report reflect the tree state at audit time (`ed7c373`, uncommitted changes none).


---

# Part 7 — DMS plugin, packaging and protocol docs (full module report)

# MConnect — Audit of DMS plugin, packaging and protocol docs

**Audit target:** `/home/afnan/Projects/MConnect` (branch `main`, HEAD `ed7c373`, working tree clean at audit time — see §(d)).
**Module scope:** `dux-plugin/**`, `packaging/**`, `protocol/v1.md`, `protocol/v2.md`, registry metadata `dux-plugin/hyperafnan-mconnect.json` + `/home/afnan/Projects/dux-plugin-registry/plugins/hyperafnan-mconnect.json`, with cross-checks into `linux/mconnect/src` and `android/app/src/main`.
**Read-only audit.** No tracked file was modified; all POCs live under
`/tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/dms-packaging/` (referenced below as `$POC`).

---

## (a) Module Overview & Full Flow

### a.1 DMS plugin state sync

| Step | Mechanism | Where |
|---|---|---|
| 1 | `Quickshell.env("XDG_RUNTIME_DIR")` → `runtimeDir`; `stateFilePath = <rt>/mconnect-state.json` | `dux-plugin/services/MConnectService.qml:10-11` |
| 2 | `FileView { path: stateFilePath; blockAllReads: true; watchChanges: runtimeDir.length>0; printErrors: false; onFileChanged: reloadState() }` | `MConnectService.qml:16-23` |
| 3 | `reloadState()` = `stateWatcher.reload()` + `stateWatcher.text()`; text is `JSON.parse`d only if non-empty and changed vs `lastStateRaw` | `MConnectService.qml:378-390` |
| 4 | Reactive properties derive from `stateData` | `MConnectService.qml:25-70` |

Fields consumed from `mconnect-state.json` (all produced by `DaemonRuntimeState`, `linux/mconnect/src/runtime_state.rs:120-144`):
`running`, `connected`, `connected_count`, `client.{device_id,device_name,ip}`, `camera.{active,device,resolution,fps}`,
`audio.{mic_active,recording_active,headphone_active}`, `audio_bridge.{active_direction,auto_enabled,status,pc_headset_name,phone_headset_name,projection_ready}`,
`wireless_adb.{enabled,connected,endpoint,state,message}`, `screen_share.{active,state,endpoint,message}`,
`last_clipboard_snippet`, `paired_devices_count`, `port`, `daemon_id`, `pending_pairing.{request_id,device_id,device_name,ip,expires_at}`.
`friendly_name`, `hostname`, `video_port`, `last_updated`, `screen_share.serial/pid` are **not** read by the plugin.

Defaults when a field is missing: `clientName → "Android Phone"` if connected, `cameraDevice → /dev/video10`, `cameraResolution → 1920x1080`, `cameraFps → 30`, `adbState → disconnected`, `screenShareState → idle`, `audioBridgeDirection → off`, `audioBridgeStatus → idle`, `audioBridgeAutoEnabled → true`, `port → 8765`.

Note: `blockAllReads: true` does **not** suppress reads in Quickshell — it forces the read to be *synchronous* (`FileView::shouldBlockRead()` → `loadSync()`), which is what makes `reload(); text()` atomic in the plugin. Verified in Quickshell source (`src/io/fileview.cpp:548-580`); see §(c).

### a.2 CLI subprocess invocations (argument passing)

All invocations are through `CliProcess` (`services/CliProcess.qml`, a `Quickshell.Io.Process` wrapper). `Process.command` is a **string list** (no shell → no quoting/injection surface). Stdout/stderr are captured line-wise with `SplitParser`, exit code via `onExited`.

| Action | Command (argv) | Trigger |
|---|---|---|
| List devices | `mconnect devices --json` | `Component.onCompleted`, refresh button, after revoke/restart/approve |
| Revoke | `mconnect devices --revoke <device_id> --json` | trash button on device row |
| Start pairing | `mconnect pair --timeout 60 --qr-file $XDG_RUNTIME_DIR/mconnect-qr.png --json` | “Pair New Phone” (also hard-fails if `XDG_RUNTIME_DIR` unset, `MConnectService.qml:398-406`) |
| Cancel pairing | `mconnect pair --cancel` | Cancel button, close button, countdown 0, success timer |
| Approve / deny pending | `mconnect pair --approve [id]` / `mconnect pair --deny [id]` | `PendingPairingCard` Accept/Reject |
| ADB connect/disconnect | `mconnect adb connect` / `mconnect adb disconnect` | bar pill ADB toggle, ADB row button |
| ADB pair | `mconnect adb pair --stdin` + stdin `"<6-digit>\n"` | ADB “Pair” field (regex `^\d{6}$` gate) |
| Screen share start | `mconnect screen start --max-size {720|1280|0} --max-fps 60 --bitrate {6|8|14} [--no-audio] [--turn-screen-off] [--new-display]` | bar pill / Screen Share row Start |
| Screen share stop | `mconnect screen stop` | bar pill / Screen Share row Stop |
| Toggles | `mconnect toggle mic` / `toggle record` / `toggle camera` | bar pill + card buttons |
| Audio bridge | `mconnect audio toggle` / `audio pc-to-phone` / `audio phone-to-pc` / `audio stop` / `audio auto` | Audio Bridge row |
| Restart daemon | `systemctl --user restart mconnect.service` | restart icon in `PairedDevicesSheet` |

Note the plugin never passes `--view-only`, `--stay-awake` or `--display-spec`, so daemon config defaults apply.

### a.3 QR / pairing flow

1. User presses **Pair New Phone** → `startPairing(60)` → `pairProc` runs `mconnect pair --timeout 60 --qr-file <rt>/mconnect-qr.png --json` (`MConnectService.qml:398-406`).
2. Daemon `pair_start` over the control socket creates a `PairingSession` (60 s token) and returns `qr_payload`, `pairing_token`, `expires_at` (`server/control.rs:92-135`).
3. CLI renders `<rt>/mconnect-qr.png` (0600, `pairing.rs:277-314`), prints the JSON (`main.rs:521-533`) and **exits 0 immediately** (it does not wait for the phone).
4. `pairProc.onSucceeded` sets `pairingSession`, `pairingQrPayload`, `pairingToken`, `pairingExpiresAt`, `isPairing = true`, `qrImageReady = true` (`MConnectService.qml:166-183`).
5. `PairingModal` (in both popout and CC detail) shows the PNG from `file://$qrImagePath`, a hard-coded 60 s countdown, Cancel.
6. Phone connects → `pair_request` → if `security.require_approval`, daemon registers a pending pairing and writes `pending_pairing` into the state file (`app_state.rs:213-250`); plugin shows `PendingPairingCard` (Accept/Reject → `pair --approve/--deny <request_id>`).
7. On approval the daemon stores the mTLS fingerprint and the phone connects; `connected` flips → `PairingModal.successTimer` (1.5 s) calls `cancelPairing()` → `mconnect pair --cancel` removes `mconnect-qr.png` and clears the session (`control.rs:159-182`).
8. Cancel path: `cancelPairing()` clears local state first, then runs the CLI (`MConnectService.qml:408-416`).

### a.4 Every UI control → daemon action

**Bar pill (horizontal, `MConnectWidget.qml:181-306`) / vertical (`:311-402`)**

| Control | Action | Notes |
|---|---|---|
| phone icon + dot | none (display only) | dot colour: connected / pairing / idle; vertical pill dot turns red while recording |
| error dot | none | `visible: hasError`, 10 s auto-dismiss |
| device name | none | `showDeviceNameInBar` setting |
| screen share | `screen start` / `screen stop` | horizontal+vertical |
| wireless ADB | `adb connect` / `adb disconnect` | horizontal+vertical |
| camera | `toggle camera` | horizontal+vertical |
| mic | `toggle mic` | horizontal+vertical |
| audio bridge | `audio toggle` | **horizontal only** (see DMS-10) |
| recording | `toggle record` | horizontal+vertical, danger styling |

**Control Center** (`ccWidgetIcon/Primary/Secondary/IsActive/ccDetailHeight: 520/ccDetailContent`, `MConnectWidget.qml:47-114`): tile icon `phonelink_off`/`smartphone`/`phonelink`; secondary text `Offline` / `Pairing request` / device name / `Pairing...` / `Ready`; detail drawer = ErrorBanner + PendingPairingCard + PairingModal + (DeviceHeader, HardwareStatusCard, PairedDevicesSheet) inside a `DFlickable`.

**Popout** (`popoutWidth: 420`, `popoutHeight: isPairing ? 460 : 540`, `MConnectWidget.qml:407-467`): same component stack inside `PopoutComponent` + `DFlickable`.

**DeviceHeader** (`components/DeviceHeader.qml`): read-only (name, IP, or `Listening on port N`, or `mconnect.service stopped`).

**HardwareStatusCard** (`components/HardwareStatusCard.qml`): Virtual Webcam (Start/Stop → `toggle camera`), Phone Microphone (`toggle mic`), Audio Bridge (`audio toggle`, `audio pc-to-phone`, `audio phone-to-pc`, `audio auto`), Desktop Audio → Phone (`toggle record`), Wireless ADB (`adb connect`/`disconnect`, `adb pair --stdin` when `adbState == pair_required`), Screen Share (Start/Stop, option chips for preset 720p/1280/Native, Audio, Screen Off, Virtual), Clipboard Sync (read-only display of `last_clipboard_snippet`).

**PairedDevicesSheet** (`components/PairedDevicesSheet.qml`): trusted device rows (name, `mTLS <fp prefix>…`), per-row revoke, refresh, “Pair New Phone”, restart daemon.

**PendingPairingCard** (`components/PendingPairingCard.qml`): Reject/Accept → `pair --deny/--approve <request_id>`.
**PairingModal** (`components/PairingModal.qml`): QR image, countdown, Cancel, close button.
**ErrorBanner** (`components/ErrorBanner.qml`): shows `lastErrorAction` + `lastError`, Dismiss.

### a.5 Error surfacing

* `CliProcess.onExited`: `exitCode === 0 → succeeded(stdout)` else `failed(actionLabel, stderr, exitCode)` (`CliProcess.qml:49-61`).
* `reportError()` → `formatErrorMessage()` = **first non-empty stderr line**, else `"<label> failed (exit N)"`, truncated to 240 chars (`MConnectService.qml:100-133`). Stored in `lastError/lastErrorAction/lastErrorCode`, auto-cleared after 10 s, `console.warn`ed as `[MConnect] <label> failed (exit N): <msg>`.
* Success **stdout is discarded** for every action except `devices --json` and `pair ... --json` — i.e. daemon prose like *“Screen sharing stopped and wireless debugging disabled”* is never shown (relevant to DMS-02).
* Every `onSucceeded` handler calls `clearErrorIfAction(actionLabel)`, so a later success clears a matching error only (label equality, `MConnectService.qml:135-139`). Errors are never classified by type; nothing surfaces stderr for a process that exits 0.
* Note: `CliProcess.qml:49` declares `onExited: exitCode => …` and drops Quickshell's second `exitStatus` argument; Qt 6.12 `qmllint` flags this (`[signal-handler-parameters]`, see DMS-08).

### a.6 Bar / CC / popout behaviour & scaling

* `statusDotSize = Theme.spacingXS + Theme.spacingXS/2` (`MConnectWidget.qml:17`).
* `BarToggleButton` (inline component, `:116-176`): `implicitWidth/Height = max(Theme.iconSize, Theme.barIconSize(barThickness, 6, maximizeWidgetIcons, iconScale))`, but the `DIcon` inside uses `root.iconSize` (PluginComponent, documented in `HANDOFF.md:35` as `barIconSize(barThickness, -4, …)`), and the pill's phone icon uses offset `-2`. Three different offsets for the same bar (`:147-148`, `:188`, `:317`).
* Text size: `Theme.barTextSize(barThickness, fontScale, maximizeWidgetText)` with fallback `Theme.fontSizeSmall` (`:228`).
* Theme roles are used throughout (`Theme.cardSurface`, `chipSurface(…, Theme.isFloatingWindow(root))`, `danger` → `Theme.error`), no hard-coded colours.
* `hideWhenOffline` → `setVisibilityOverride(false)` / `clearVisibilityOverride()` guarded by `typeof … === "function"` (`:25-33`), re-evaluated on `hideWhenOfflineChanged`, `onConnectedChanged`, `Component.onCompleted`.
* Accessibility: `BarToggleButton` has `activeFocusOnTab`, `Accessible.role/name/description/onPressAction`, Return/Enter/Space handling (`:124-138`); `Theme.reduceMotion` respected in the QR spinner (`PairingModal.qml:124`).

### a.7 Settings

`MConnectSettings.qml` (PluginSettings, `pluginId: "mconnect"`): two `ToggleSetting`s, keys **`showDeviceNameInBar`** (default true) and **`hideWhenOffline`** (default false). Read in `MConnectWidget.qml:20-21` from `pluginData` with matching fallbacks. No persistence of `screenPreset`, `screenAudio`, `screenTurnOff`, `screenNewDisplay` (in-memory only, reset on shell restart).

### a.8 Packaging — install / uninstall

`packaging/install.sh` (`set -euo pipefail`, args `--prebuilt`, `--with-dux-plugin`, `-h`):
1. Optional prebuilt detection: `${SCRIPT_DIR}/mconnect` (and no `linux/mconnect/Cargo.toml`) or `--prebuilt`.
2. Dependency probe (warn-only): `pactl`, `wl-paste`, `wl-copy`, `ffmpeg`, `scrcpy`, `adb`, `modinfo v4l2loopback`; hard fail if `cargo` missing and no prebuilt.
3. Build `cargo build --release` in `linux/mconnect` (if not prebuilt).
4. `install -m 755 <bin> ~/.local/bin/mconnect`; `install -m 644 packaging/mconnect.service ~/.config/systemd/user/`; `install -m 644 packaging/50-mconnect-mic.conf ~/.config/pipewire/pipewire.conf.d/`.
5. `--with-dux-plugin`: `mkdir -p ~/.config/dms/plugins` + `ln -sfn <repo>/dux-plugin ~/.config/dms/plugins/mconnect`; refuses to replace a *non-symlink* directory.
6. `systemctl --user daemon-reload` (warn on failure); prints next steps (never enables/starts the unit).

`packaging/uninstall.sh` (`--purge-config`): `systemctl --user disable --now mconnect.service` (errors ignored) → `rm -f ~/.local/bin/mconnect` → `rm -f ~/.config/systemd/user/mconnect.service` + `~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf` → removes `~/.config/dms/plugins/mconnect` **only if it is a symlink** (keeps real dirs with a warning) → `systemctl --user daemon-reload` → optional `rm -rf "$XDG_CONFIG_HOME/deck"` (config, mconnect identity, TLS cert/key, `trusted_devices.toml`).

File locations/permissions: binary 0755, unit 0644, PipeWire conf 0644, plugin symlink; runtime state is created by the daemon at 0600 in `$XDG_RUNTIME_DIR`.

### a.9 systemd unit, PipeWire drop-in, PKGBUILD, hooks

* `packaging/mconnect.service`: `Type=simple`, `ExecStart=%h/.local/bin/mconnect`, `Restart=always`, `RestartSec=2`, `Environment=RUST_LOG=info`, `Slice=app.slice`, `After=graphical-session.target network.target pipewire.service`, `Wants=pipewire.service`, `StartLimitIntervalSec=0`, `WantedBy=graphical-session.target`. `systemd-analyze --user verify` passes clean.
* `packaging/50-mconnect-mic.conf`: one `libpipewire-module-loopback` creating `desx_mic_sink` (Audio/Sink, 48 kHz mono) + `desx_mic` (Audio/Source, 48 kHz mono) — the standard “virtual mic” recipe, names match what the daemon drives (`pactl … desx_mic_sink`, `set-default-source desx_mic`).
* `packaging/aur/PKGBUILD` (`mconnect-bin` 0.1.0): `arch=x86_64`, `depends=(glibc gcc-libs pipewire pipewire-pulse wireplumber dbus)`, optdepends wl-clipboard/xclip/scrcpy/android-tools/ffmpeg/v4l2loopback-dkms; `provides/conflicts=('mconnect')`; `validpgpkeys=('48E7A7B5F7A687E326BA425307A799A546977D88')`; `sha256sums=('SKIP','SKIP')`; `package()` installs `/usr/bin/mconnect`, rewrites the unit with `sed 's|^ExecStart=%h/.local/bin/mconnect$|ExecStart=/usr/bin/mconnect|'` → `/usr/lib/systemd/user/mconnect.service`, installs `/usr/share/pipewire/pipewire.conf.d/50-mconnect-mic.conf`, LICENSE, README.
* `packaging/aur/mconnect-bin.install`: `post_install`/`post_upgrade` print instructions only (no service actions).
* Release tarball (`.github/workflows/release.yml:107-120`) contains `mconnect`, `mconnect.service`, `50-mconnect-mic.conf`, `install.sh`, `LICENSE`, `README.md` — so all PKGBUILD `package()` sources exist. Version comes from the git tag (`v0.1.0`), not from `plugin.json`.

### a.10 Protocol docs summary (as documented)

* **v1.md**: transport WSS/ws `8765`, UDP discovery `8765`, mDNS `_deck._tcp.local.`; text frame limits 64 KiB pre-auth, `clamp(clipboard.max_size_bytes + 256 KiB, 64 KiB, 4 MiB)` post-auth (default 1 MiB clipboard → 1 310 720 B); envelope `{type,id,payload}`; `hello`/`welcome`/`auth_error`; RFC 6455 ping/pong (Android 20 s, daemon 50 s idle / 10 s handshake); pairing via one-time 60 s token + desktop approval; allow-listed `command`/`result` actions; `event` stream; binary `0x00` PCM, `0x01` Opus phone mic, `0x02`/`0x03` audio-bridge stereo Opus (+1 byte seq), `0x04` clipboard-image chunk (21-byte header, ≤32 KiB payload, 32 789 B max frame); camera ingest on 8766 with `{"token":…}\n` → `OK\n`; notification, clipboard, wireless-ADB, screen-share sections; remote toggle events `mic_set_enabled`/`camera_set_enabled`.
* **v2.md**: mandatory mTLS (Android Keystore ECDSA P-256 client certs, `PinningClientCertVerifier`, ALPN `mconnect/2.0`,`mconnect/1.0`,`http/1.1`), `protocol_version` 2, `hello` without token, `pair_response` carrying `cert_fingerprint_sha256`, trusted store stores only fingerprints, auth error codes `CLIENT_CERT_REQUIRED`/`CERT_MISMATCH`/`UNAUTHORIZED`/`VERSION_MISMATCH`, control-IPC revocation.

Cross-check against code (all verified, no mismatch found on these): `CURRENT_PROTOCOL_VERSION = 2` (`protocol.rs:4`, `Protocol.kt:8`), `CAPABILITIES` (`server/auth.rs:15-23`), ALPN list (`tls.rs:264`), frame-limit math (`server/session.rs:18-45`), timeouts (`session.rs:18-19`), `0x04` header 1+16+4 and 32 KiB chunk (`clipboard_image.rs:14-16`), 15 s inactivity timeout (`clipboard_image.rs:21`), camera validation bounds/regex/symlink checks (`actions/camera.rs:373-455`, `camera.rs:122-146`), screen-share ranges (`screen_share.rs:15-16,106-135`), Android app id `dev.desx` (matches the documented `pm grant dev.desx …`), `Recordings/MConnect/Discord_Call_<session>.opus` (`OggOpusStitcher.kt:80-99`), `REVOKED` auth error (`session.rs:153`), all allow-listed action names in `actions/mod.rs:42-156`, all CLI subcommands/flags used by the plugin (`main.rs:43-216`).

---

## (b) Findings

### DMS-01 — Recording “Start” silently reconfigures the user's microphone and ALSA card profile
* **Severity:** Medium  **Type:** bug (hidden side effect)
* **Location:** `dux-plugin/components/HardwareStatusCard.qml:299-307` (Desktop Audio → Phone “Start”), `dux-plugin/MConnectWidget.qml:293-304` (bar record button) → `dux-plugin/services/MConnectService.qml:504-506` → `linux/mconnect/src/server/control.rs:403-406` → `linux/mconnect/src/actions/discord.rs:1396-1401, 1030-1068, 485-516`
* **Flow context:** One click on the recording toggle (bar pill or popout/CC row) issues `mconnect toggle record`.
* **Description:** `record_toggle` → `toggle_vc_record()` → `start_vc_record()` calls `ensure_audio_devices()`. That helper reads `pactl get-default-source`; if it is empty or contains `audiorelay`, it looks up a physical mic, and if none is exposed it runs **`pactl set-card-profile <card> <profile>`** to switch an ALSA card's profile, then **`pactl set-default-source <mic>`**. Neither change is announced, logged to the user, reverted on stop, or acknowledged by the plugin (CLI stdout is discarded; only `notify-send` is emitted, which requires `libnotify`, see DMS-17). Pressing “Start” also begins streaming 10-second Opus chunks of **all** desktop audio (`@DEFAULT_SINK@.monitor`) to the connected phone.
* **POC (simulated for the plugin side + static for the side effect):** the plugin-side command is shown by the harness (`$POC/run/tst_i.qml`, real `MConnectService.qml`):
  ```
  qml: SPAWN mconnect toggle record stdin=""
  qml: lastErrorAction="" hasError=false          # exit 0; the daemon's stdout text is discarded
  ```
  The side effect is shown by the daemon code path:
  ```
  $ grep -n "set-card-profile\|set-default-source" linux/mconnect/src/actions/discord.rs
  499:                        .args(["set-card-profile", &card, &profile])
  508:                    .args(["set-default-source", &mic])
  ```
  (a live POC would require starting the daemon and mutating the real PipeWire graph — out of scope for a read-only audit).
* **Root cause:** the daemon's “recording start” path performs unrelated audio-device “repair”, and the plugin exposes the action as a plain toggle with a tooltip that mentions only “Records desktop audio and sends audio chunks to the phone”.
* **Impact:** a user who taps the red record button can silently lose their configured microphone/card profile; requires manual `pactl`/settings repair.
* **Suggested fix:** move `ensure_audio_devices()` out of the record path (or make it opt-in and log what it changed, restoring on stop); have the plugin surface CLI stdout (e.g., “changed default source …”) in the ErrorBanner/info line, or confirm before first use.
* **Confidence:** high for the code path; medium for how often the `audiorelay`/empty-source branch triggers.

### DMS-02 — “Stop Screen Share” always disables Wireless Debugging on the phone; “Start” silently enables it
* **Severity:** Medium  **Type:** bug (hidden side effect)
* **Location:** `dux-plugin/MConnectWidget.qml:234-244, 348-358`, `dux-plugin/components/HardwareStatusCard.qml:549-564` → `MConnectService.qml:477-498` → `server/control.rs:300-329` → `actions/screen_share.rs:834-867, 561-580`, `actions/wireless_adb.rs:1228-1248`
* **Flow context:** Screen-share Start/Stop in the bar pill and the Screen Share row.
* **Description:** `screen_start` calls `start_for_peer(ip, params, /*allow_remote_enable=*/true, …)` → `ensure_connected_serial(..., true, ...)` → `request_remote_enable()`, which asks the phone to enable `Settings.Global.adb_wifi_enabled` (Wireless Debugging). `screen_stop` calls `stop_and_disable_adb()`, which **always** disables wireless debugging, even when screen sharing was not active (`“Screen sharing was not active; wireless debugging disabled”`, `screen_share.rs:864`). Consequences: (1) starting screen share silently flips a sensitive developer setting on the phone; (2) pressing “Stop” on the plugin's screen-share toggle tears down a Wireless ADB session the user may have established independently (the plugin's ADB row flips to disconnected), and can even disable debugging when the user only pressed Stop on an inactive session; (3) the plugin throws away the CLI's success message that discloses this, and neither tooltip mentions ADB.
* **POC (static):** code path above; plugin discards stdout — `CliProcess.qml:56-57` emits `succeeded(out)` and `MConnectService.qml:313-324` ignores `output`:
  ```
  $ sed -n '313,324p' dux-plugin/services/MConnectService.qml
    CliProcess { id: screenStopProc
        actionLabel: "Stop screen share"
        onSucceeded: { root.clearErrorIfAction(actionLabel); Qt.callLater(root.reloadState) }
  ```
  Combined static evidence:
  ```
  $ sed -n '861,866p' linux/mconnect/src/actions/screen_share.rs
   (false, Some(_)) => Ok("Screen sharing was not active; wireless debugging disabled".to_string()),
  ```
  (live POC would require a paired phone; not attempted.)
* **Root cause:** the daemon couples screen-share lifecycle to ADB lifecycle; the plugin presents them as two independent toggles and hides the result text.
* **Impact:** unexpected loss of the user's ADB connection (and phone-side dev setting) after a screen-share stop; unexpected enabling of Wireless Debugging on start.
* **Suggested fix:** only disable ADB on stop if the daemon itself enabled/connected it, or split into `screen stop` vs `screen stop --keep-adb`; show the returned message in the plugin (success toast/inline status).
* **Confidence:** high.

### DMS-03 — Pairing cancel/start race re-arms the QR modal for a dead session
* **Severity:** Medium  **Type:** bug (stale UI state / race)
* **Location:** `dux-plugin/services/MConnectService.qml:163-190` (`pairProc.onSucceeded`), `:408-416` (`cancelPairing`)
* **Flow context:** user presses “Pair New Phone”, then cancels (Cancel / close / countdown) while the CLI is still running or before its JSON is parsed.
* **Description:** `cancelPairing()` clears local state and runs `mconnect pair --cancel` immediately; if the in-flight `mconnect pair --json` process then exits 0, `pairProc.onSucceeded` unconditionally sets `isPairing = true`, `qrImageReady = true`, `pairingToken`, `pairingSession` again. The daemon side session was canceled (and `mconnect-qr.png` deleted), so the UI shows a QR code that cannot pair, with a fresh 60 s countdown. There is no request-generation/epoch check.
* **POC (reproduced, simulated Quickshell** `Process` **with real** `MConnectService.qml`**):**
  `$POC/run/tst_c.qml` (`startPairing()` with a 500 ms CLI, `cancelPairing()` right after):
  ```
  $ QML_XHR_ALLOW_FILE_READ=1 QT_QPA_PLATFORM=offscreen /usr/lib/qt6/bin/qmltestrunner \
        -import $POC/stub -import $POC -input $POC/run/tst_c.qml
  qml: -- startPairing (slow CLI, 500ms)
  qml: SPAWN mconnect pair --timeout 60 --qr-file …/rt/mconnect-qr.png --json stdin=""
  qml: -- cancelPairing immediately (fast CLI)
  qml: SPAWN mconnect pair --cancel stdin=""
  qml: RESULT isPairing=true qrImageReady=true token="tok-1" session={"endpoint":"192.168.1.9:8765",…}
  ```
* **Root cause:** no epoch/cancellation token around the async pairing start; `cancelPairing()` does not stop or invalidate `pairProc`.
* **Impact:** user sees a valid-looking QR/“Token expires in 60s” for a canceled session; scanning it fails; a second `pair` may overwrite a new session.
* **Suggested fix:** keep a `pairingEpoch` counter incremented in `startPairing()`/`cancelPairing()`; ignore `pairProc` results whose epoch is stale; also set `pairProc.running = false` when canceling.
* **Confidence:** high (reproduced).

### DMS-04 — Peripheral flags are not gated on `daemonRunning`, and the daemon leaves them set on clean shutdown
* **Severity:** Medium  **Type:** edge case (stale state, misleading UI)
* **Location:** `dux-plugin/services/MConnectService.qml:33-39`; `dux-plugin/components/HardwareStatusCard.qml:127-142, 292-307, 78-93`; `dux-plugin/MConnectWidget.qml:270-304`; root cause `linux/mconnect/src/runtime_state.rs:395-406` + `main.rs:1074-1132`
* **Flow context:** daemon stops (or is restarted with the plugin's own “Restart mconnect service” button, `PairedDevicesSheet.qml:131-140`) while the phone mic / camera / recording was active.
* **Description:** `RuntimeState::cleanup()` writes `running=false, connected=false, client=None, last_clipboard_snippet=None` but does **not** reset `audio.mic_active`, `audio.recording_active` or `camera.active` (those are only cleared in `set_client_disconnected`, `runtime_state.rs:258-274`, which is not reached on SIGTERM — `main.rs` only shuts down audio bridge + screen share). The plugin derives `micActive/recordingActive/cameraActive` from those fields with no `daemonRunning` gate, and the corresponding rows/buttons are shown on `connected || <active>`, so the popout/CC shows **ACTIVE / REC / LIVE** badges, green “Stop” buttons and bar-pill toggles for a stopped daemon. Clicking them produces `mconnect …` failures.
* **POC (reproduced, state-file simulation through the real `MConnectService.qml`):** `$POC`/rt state set to `running:false, connected:false, connected_count:0, client:null, audio.mic_active:true, audio.recording_active:true, camera.active:true` (exactly what `cleanup()` + an active mic produces), then `$POC/run/tst_g.qml`:
  ```
  qml: run=false connected=false | micActive=true recordingActive=true cameraActive=true cameraResolution=1920x1080
  qml: --> HardwareStatusCard mic badge = ACTIVE; Stop button visible (connected || micActive) = true; recording Stop button visible = true; camera badge = LIVE
  ```
* **Root cause:** daemon shutdown path does not reconcile subsystem state (unlike the last-client-disconnect path); plugin treats state flags as unconditionally valid.
* **Impact:** misleading “active” indicators and dead Stop/Start toggles after a service stop/restart; a user may believe the phone mic is still streaming.
* **Suggested fix:** in the daemon, zero `audio.*`, `camera.active`, `screen_share.active` and `audio_bridge` in `cleanup()` (or call the same reconciliation used on disconnect); in the plugin, gate active flags on `daemonRunning` (e.g. `readonly property bool micActive: daemonRunning && stateData?.audio?.mic_active`).
* **Confidence:** high.

### DMS-05 — State sync has no liveness/expiry handling; disappeared or unparseable state keeps the last good snapshot forever
* **Severity:** Medium  **Type:** edge case (stale UI state)
* **Location:** `dux-plugin/services/MConnectService.qml:378-390` (`reloadState`), `:25-27` (`daemonRunning/connected`)
* **Flow context:** `FileView` re-reads state on inotify events; every failure mode is swallowed.
* **Description:** `reloadState()` only assigns if `raw.trim().length > 0`; if the file is deleted, truncated, mid-write, or `JSON.parse` throws, the previous `stateData` is kept and **nothing is logged** (`catch (e) { }` with no `console.warn`). The plugin also ignores `last_updated`, so there is no staleness bound: a daemon killed with SIGKILL/OOM (or a state file removed by tmpfs cleanup) leaves `running:true, connected:true` and a fully functional-looking UI while every action fails. Quickshell's `FileView` only re-emits `fileChanged` when the file exists (`fileview.cpp:538-547`), so a deleted file is never re-noticed.
* **POC (reproduced):** `$POC/run/tst_b.qml` (shell removes `<rt>/mconnect-state.json` 1.2 s into the test):
  ```
  qml: [before delete] run=true connected=true name="realme RMX3868" lastStateRaw.length=1098 lastUpdatedIgnored=1766780000
  qml: [after delete (state file gone)] run=true connected=true name="realme RMX3868" lastStateRaw.length=1098 lastUpdatedIgnored=1766780000
  ```
* **Root cause:** no negative-case branch in `reloadState()`; no freshness check against `last_updated`.
* **Impact:** indefinite stale “Connected/Ready” UI after daemon crashes; user sees only cryptic CLI errors when tapping toggles.
* **Suggested fix:** on empty/failed parse, treat state as unavailable after N consecutive failures (or if `now - stateData.last_updated > 10s`) → set `stateData = {running:false}`; add `console.warn` on parse failure.
* **Confidence:** high.

### DMS-06 — Error banner displays raw Rust `Debug` output for pairing approve/deny failures
* **Severity:** Low  **Type:** bug (error surfacing / UX)
* **Location:** `dux-plugin/services/MConnectService.qml:100-126`; producer `linux/mconnect/src/main.rs:443, 465`
* **Flow context:** user clicks Accept/Reject on a stale `PendingPairingCard`.
* **Description:** the CLI prints `eprintln!("Pairing request approval failed: {:?}", resp)`; `formatErrorMessage()` takes the first stderr line verbatim, so the banner shows `Pairing request approval failed: Object {"status": String("not_found")}`. The banner clamps to 3 lines, so raw debug envelopes are what users see.
* **POC (reproduced):** `$POC/run/tst_d.qml` with `mconnect pair --approve req-gone` exiting 1 with that stderr:
  ```
  qml: hasError=true action="Approve pairing" code=1 msg="Pairing request approval failed: Object {\"status\": String(\"not_found\")}"
  ```
* **Root cause:** CLI formats errors with `{:?}` on a `serde_json::Value`; the plugin's error formatter is a generic “first line”.
* **Impact:** confusing, non-actionable error text; looks like an internal crash.
* **Suggested fix:** print `resp["message"]`/`status` in the CLI; in the plugin, strip trailing JSON blobs or prefer a message field.
* **Confidence:** high.

### DMS-07 — QR PNG write failures are reported as success
* **Severity:** Low  **Type:** bug (error surfacing)
* **Location:** `linux/mconnect/src/main.rs:515-519` (producer), `dux-plugin/services/MConnectService.qml:166-183` (`qrImageReady = true`)
* **Flow context:** “Pair New Phone” when `$XDG_RUNTIME_DIR/mconnect-qr.png` cannot be written (read-only runtime dir, quota, path collision).
* **Description:** the daemon prints `Failed to write QR PNG to …: …` to stderr but continues and returns **exit 0** with the JSON. The plugin ignores stderr on exit 0 and sets `qrImageReady = true`, so `PairingModal` shows an empty white box, “Token expires in 60s”, and no error. (Related hardening note: `render_png_file` opens with `create+truncate` and follows symlinks — `pairing.rs:295-302` — unlike the delete path which explicitly refuses symlinks, `main.rs:1148-1182`.)
* **POC (static only):** code-path reading; a live POC would need a paired daemon and a read-only runtime dir (not exercised in a read-only audit).
* **Root cause:** write failure is downgraded to a warning; the plugin sets `qrImageReady` from CLI success rather than from the file existing.
* **Impact:** silent pairing failure; user stares at an empty box.
* **Suggested fix:** make `--qr-file` write failure fatal (`return ExitCode::FAILURE`); or set `qrImageReady` from the existence of the PNG (or `Image.status`).
* **Confidence:** high (static).

### DMS-08 — Missing/hung CLI binary produces no error and a stuck loading flag (crash exits treated as success)
* **Severity:** Low  **Type:** edge case (error surfacing)
* **Location:** `dux-plugin/services/CliProcess.qml:30-61`
* **Flow context:** `mconnect` not installed / not on `PATH` (e.g. plugin installed before the daemon), or a CLI that hangs.
* **Description:** Quickshell's `Process` emits only `runningChanged` on `QProcess::FailedToStart` and **never** `exited` (`quickshell src/io/process.cpp:290-299`, fetched copy at `/tmp/qs-process.cpp`), so `CliProcess.onExited` never runs: no `failed()` → no `ErrorBanner`, no `console.warn`, and `isLoadingDevices` stays `true` forever (no timeout). Also `CliProcess` ignores the second `exited` argument (`exitStatus`), so a crashed process (`CrashExit`) whose `exitCode()` is 0 is reported as success with partial stdout.
* **POC (simulated):** `$POC/run/tst_e.qml` with a CLI that never completes:
  ```
  qml: SPAWN mconnect devices --json stdin=""
  qml: RESULT isLoadingDevices=true hasError=false lastError="" pairedDevices=[]
  ```
  Static corroboration for the dropped status: `$POC/qmllint/qmllint.log:637`
  ```
  Warning: services/CliProcess.qml:49:5: Type QProcess::ExitStatus of parameter exitStatus in signal called exited
           was not found, but is required to compile onExited. [signal-handler-parameters]
  ```
* **Root cause:** `CliProcess` only reacts to `onExited`; no per-process watchdog and no `exitStatus`.
* **Impact:** silent no-op UI on misconfigured systems; the trust-device list stays “loading” with no explanation.
* **Suggested fix:** add a timeout timer per `CliProcess.run()`, handle `Process` `runningChanged` → false without exit as a failure, and use the `exitStatus` argument (treat non-normal exit as failure).
* **Confidence:** medium (simulated; Quickshell start-failure behaviour verified from upstream source).

### DMS-09 — Pairing countdown is a local 60 s guess; `expires_at` is recorded but never used, and any client connect cancels pairing
* **Severity:** Low  **Type:** edge case (stale UI state)
* **Location:** `dux-plugin/components/PairingModal.qml:17-55`, `dux-plugin/services/MConnectService.qml:80, 174`
* **Description:** `pairingExpiresAt` is assigned from the CLI JSON and then never read; `remainingSecs` is hard-coded to 60 and reset only in `onIsPairingChanged`. If the modal is not instantiated (popout/CC closed — both `PairingModal`s live inside lazily-created `Component`s), no timer runs, so an expired daemon session leaves `isPairing == true`; re-opening the popout starts a brand-new 60 s countdown for a dead token and only then calls `cancelPairing()`. Conversely, `successTimer` fires on **any** `connected` transition while `isPairing` is true, so an unrelated previously-paired phone auto-reconnecting during the QR generation cancels the new pairing attempt (`PairingModal.qml:43-47`).
* **POC:** static only (cannot instantiate `qs.*` components outside DMS; see §(d)). Evidence: `grep -n pairingExpiresAt dux-plugin/services/MConnectService.qml` returns only lines 80 and 174 (write-only).
* **Root cause:** UI-side timer instead of using the daemon's `expires_at`/`pair_status`; connection event not scoped to the pairing device.
* **Impact:** stale QR modal; occasional self-cancelled pairing.
* **Suggested fix:** compute `remainingSecs` from `pairingExpiresAt - Date.now()/1000`; query `mconnect pair --list-pending`/`pair_status` if `isPairing` was restored; only auto-close when `paired_devices_count` increases or the connected `device_id` differs from known devices.
* **Confidence:** high (static).

### DMS-10 — Vertical bar pill lacks the audio-bridge toggle present in the horizontal pill
* **Severity:** Low  **Type:** bug (feature parity)
* **Location:** `dux-plugin/MConnectWidget.qml:279-291` (horizontal) vs `dux-plugin/MConnectWidget.qml:348-400` (vertical)
* **Description:** the horizontal pill has six `BarToggleButton`s (screen share, ADB, camera, mic, audio bridge, recording); the vertical pill has five — the audio-bridge button is missing, so on a vertical dock/sidebar the audio bridge is reachable only from the popout/CC.
* **POC:** static: `grep -n "audioBridge" dux-plugin/MConnectWidget.qml` → lines 281-290 only (inside `horizontalBarPill`).
* **Suggested fix:** add the same toggle (with direction tooltip) to `verticalBarPill`.
* **Confidence:** high.

### DMS-11 — Plugin README documents features that do not exist in the plugin
* **Severity:** Low  **Type:** bug (docs)
* **Location:** `dux-plugin/README.md:18-22`
* **Description:** README promises the popout shows “host telemetry” and a “PipeWire mic `desx_mic`” status; neither exists — there is no telemetry (no RAM/CPU/OBS) component anywhere in `dux-plugin/`, and the mic row only shows `ACTIVE/OFF` from `audio.mic_active`. README also says the QR modal is displayed “until approved or cancelled”, but the countdown auto-cancels at ~61 s (`PairingModal.qml:27-33`).
* **POC:** static: `grep -rni "ram\|cpu\|telemetry\|obs" dux-plugin/*.qml dux-plugin/*/*.qml` → no matches.
* **Suggested fix:** align the README feature list with the implemented card.
* **Confidence:** high.

### DMS-12 — install.sh overwrites existing systemd unit and PipeWire config without backup or notice
* **Severity:** Low  **Type:** bug (install safety)
* **Location:** `packaging/install.sh:112-118`
* **Description:** `install -m 644 mconnect.service ~/.config/systemd/user/…` and the PipeWire drop-in are written unconditionally. A user who customised the unit (e.g., `--config`, extra `Environment=`, `After=` for uwsm) or the `50-mconnect-mic.conf` loses the edits silently; uninstall then deletes them.
* **POC (reproduced in a fake `HOME`):** see `$POC/pack-test` — pre-existing custom unit/conf with md5 `3ee14419…`/`50e97530…` were replaced by `ab47eec8…`/`fb1f2590…` after re-running `./install.sh`; output contains no warning or `.bak`.
* **Suggested fix:** detect an existing file with different content and either back it up (`.bak`), or install to `~/.config/systemd/user/mconnect.service` only if absent and print a diff hint.
* **Confidence:** high (reproduced).

### DMS-13 — install/uninstall scripts have no root guard
* **Severity:** Low  **Type:** bug (install safety)
* **Location:** `packaging/install.sh:1-10`, `packaging/uninstall.sh:1-9`
* **Description:** neither script checks `$EUID`/`id -u`. Running `sudo ./install.sh` silently installs into `/root/.local/bin`, `/root/.config/systemd/user`, `/root/.config/pipewire` and then runs `systemctl --user daemon-reload` (which fails or targets root's manager), while printing “Installation completed successfully!”. The same applies to `sudo ./uninstall.sh --purge-config`, which would purge `/root/.config/deck`.
* **POC:** static: `grep -n "EUID\|id -u\|root" packaging/install.sh packaging/uninstall.sh` → no matches.
* **Suggested fix:** `[[ ${EUID} -eq 0 ]] && { echo "Do not run as root" >&2; exit 1; }` at the top of both scripts.
* **Confidence:** high.

### DMS-14 — uninstall.sh `--purge-config` runs `rm -rf` on an unvalidated, env-derived relative path and destroys the mTLS identity without confirmation
* **Severity:** Low  **Type:** security/edge case (destructive action)
* **Location:** `packaging/uninstall.sh:75-79` (`rm -rf "${DECK_CONFIG_DIR}"`), path built at `:5, :9`
* **Description:** `DECK_CONFIG_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/deck"` is used verbatim. If `XDG_CONFIG_HOME` is a relative path (invalid per XDG, but possible in dotfile setups/exports), `rm -rf ./deck` deletes whatever `./deck` happens to be in the current working directory. There is no confirmation prompt, no `--dry-run`, and the purge removes `config.toml`, `identity.json`, `trusted_devices.toml` **and the TLS key/cert** (forcing a full re-pair) with only one line of help text. If the `systemctl --user disable --now` step failed (no user bus), the config is deleted under a still-running daemon.
* **POC (reproduced):** inside `$POC/pack-test/cwdtest` containing `deck/something-else.txt`:
  ```
  $ HOME=$POC/pack-test/home XDG_CONFIG_HOME="." bash "$POC/pack-test/dir with space/pkg/uninstall.sh" --purge-config
  Removed configuration and trusted devices: ./deck
  $ ls $POC/pack-test/cwdtest   →  (deck gone, nothing else touched)
  ```
  Also reproduced with an absolute (default) `XDG_CONFIG_HOME`: the pre-seeded `deck/trusted_devices.toml` and `deck/recordings/` were deleted while the rest of the fake `HOME` was untouched — transcript at `$POC/logs/p3-p4-transcript.txt`.
* **Root cause:** no absolute-path validation; destructive step without confirmation.
* **Suggested fix:** require an absolute `XDG_CONFIG_HOME`/`HOME` (`[[ $DECK_CONFIG_DIR == /* ]] || exit 1`), require interactive confirmation (or `--yes`), and print exactly which files will be removed first. Consider purging only the daemon's own files rather than the whole directory.
* **Confidence:** high (reproduced).

### DMS-15 — Shipped systemd unit hard-codes `RUST_LOG=info`, making the documented `[logging] level` config knob ineffective
* **Severity:** Low  **Type:** bug (service unit / config mismatch)
* **Location:** `packaging/mconnect.service:12`; `linux/mconnect/src/main.rs:218-232, 943`; `linux/mconnect/src/config.rs:217-231`
* **Description:** the daemon initialises logging with `EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new(default_level))`, where `default_level = cfg.logging.level`. Because the unit always exports `RUST_LOG=info`, a user who sets `[logging] level = "debug"` (or `"warn"`) in `~/.config/deck/config.toml` sees no change — the env var wins. The unit therefore silently overrides a documented configuration key.
* **POC (static):** code references above; `docs/daemon.md:164` documents the same `Environment=RUST_LOG=info` without mentioning the override.
* **Suggested fix:** drop `Environment=RUST_LOG=…` from the unit (let config govern), or document that `RUST_LOG` overrides `[logging] level` (e.g. `systemctl --user edit mconnect`).
* **Confidence:** high.

### DMS-16 — systemd unit: unbounded restart loop, incomplete PipeWire ordering, target may never be reached
* **Severity:** Low  **Type:** bug (service unit)
* **Location:** `packaging/mconnect.service:1-17`
* **Description:** `StartLimitIntervalSec=0` disables start-rate limiting while `Restart=always`/`RestartSec=2` retry forever: a persistent failure (port 8765 already bound, broken config, missing `/dev/video*`) yields an endless 2-second crash/restart cycle and journal spam with no backoff. `Wants=pipewire.service` is present but `pipewire-pulse.service` (needed by every `pactl` call the daemon makes) and `wireplumber.service` are not, so an early start can fail its first `pactl` invocations silently. `WantedBy=graphical-session.target` means `systemctl --user enable` is a no-op on sessions that never reach that target (e.g. compositor started from a TTY without `uwsm`/`systemd --user` integration). `After=network.target` references a system-manager unit that does not exist in the user manager (silently ignored). There is no `ConditionPathExists=%h/.local/bin/mconnect`, so a stale unit just loops.
* **POC:** `systemd-analyze --user verify packaging/mconnect.service` → exit 0 (syntax is fine; these are behavioural issues). Static reading for the rest; a live crash-loop POC would require starting the real service (out of scope).
* **Suggested fix:** `StartLimitIntervalSec=60`, `StartLimitBurst=5`, `RestartSec=5`; add `Wants=pipewire-pulse.service wireplumber.service` (or drop to `After=`); use `WantedBy=default.target` or document uwsm; drop `network.target`; add `ConditionPathExists`.
* **Confidence:** medium-high.

### DMS-17 — Dependency metadata gaps across plugin.json / registry / PKGBUILD / install.sh
* **Severity:** Low  **Type:** bug (metadata)
* **Location:** `dux-plugin/plugin.json:16-24`, `dux-plugin/hyperafnan-mconnect.json:10`, `packaging/aur/PKGBUILD:9-17`, `packaging/install.sh:72-90`
* **Description:**
  * The plugin's `dependencies` are `["mconnect","systemd","ffmpeg","v4l2loopback","scrcpy","adb","wl-clipboard"]`. Missing: the audio stack the daemon shells out to on every mic/bridge/recording action — `pactl` (`pipewire-pulse`/`libpulse`) — and `libnotify` (`notify-send`, used at `discord.rs:1076, 1217, 1522, 1673`, i.e., exactly the plugin's recording and phone-mic buttons). Two entries cannot be satisfied by a `command -v` probe at all: `systemd` is not an executable (`systemctl` is) and `v4l2loopback` is not an Arch package name (`v4l2loopback-dkms`).
  * `PKGBUILD` `optdepends` covers wl-clipboard/xclip/scrcpy/android-tools/ffmpeg/v4l2loopback-dkms but omits `libnotify`. `install.sh check_dependencies()` probes pactl/wl-paste/wl-copy/ffmpeg/scrcpy/adb/v4l2loopback/cargo and never checks `notify-send`, nor the `scrcpy` version required for `--new-display` (the docs claim scrcpy 5.1).
  * `plugin.json`'s `"permissions"` lists only `settings_read/settings_write/process`, while the plugin also reads files (`FileView` on the state JSON, `Image` from the QR PNG).
* **POC:** static diff of the four dependency lists (above) + `grep -rn notify-send linux/mconnect/src | wc -l → 4`; `pacman -Qo $(which notify-send)` → `libnotify 0.8.9-1`.
* **Suggested fix:** add `pipewire-pulse`/`pactl`, `libnotify` to plugin.json + registry + PKGBUILD optdepends; align names with distro package names; probe `notify-send` and scrcpy version in install.sh.
* **Confidence:** high.

### DMS-18 — `protocol/v1.md` handshake sections are dead but not marked as superseded
* **Severity:** Low  **Type:** bug (protocol doc vs implementation)
* **Location:** `protocol/v1.md:70-105` (§3.1/§3.2), `:148-196` (§5), vs `protocol/v2.md:9-21`; implementation `linux/mconnect/src/protocol.rs:4`, `server/auth.rs:331-334`, `protocol.rs:44-48`
* **Description:** a client implementing `protocol/v1.md` literally cannot connect: `hello.payload.protocol_version` must be `2` (`VERSION_MISMATCH` otherwise), `auth_token` no longer exists in `HelloPayload`, `welcome` carries `protocol_version: 2`, and `pair_response` returns `cert_fingerprint_sha256` instead of `permanent_token`. `v1.md` has no deprecation banner at the top, so the “v1” document still reads as current for the handshake; only `v2.md`'s header states that it supersedes those sections.
* **POC (static):** `grep -n "protocol_version" protocol/v1.md` → `1` in §3.1/§3.2; `grep -n "CURRENT_PROTOCOL_VERSION" linux/mconnect/src/protocol.rs` → `2`; `grep -n "VERSION_MISMATCH" linux/mconnect/src/server/auth.rs` → line 331.
* **Suggested fix:** add a banner to `v1.md` (“§3 and §5 are superseded by v2.md; the daemon rejects protocol_version 1”), or delete the obsolete sections.
* **Confidence:** high.

### DMS-19 — `discord_record_toggle` behaviour and `discord_chunk_ack` schema contradict §9 and the implementation
* **Severity:** Low  **Type:** bug (protocol doc vs implementation)
* **Location:** `protocol/v1.md:233` and `:239` vs `protocol/v1.md:432-469` and `linux/mconnect/src/actions/discord.rs:1030-1121, 1285-1325`
* **Description:**
  * §6.1 says `discord_record_toggle` records “into `~/Recordings/discord_vc_<timestamp>.ogg`”. The implementation records 10-s Opus segments to `$XDG_STATE_HOME/mconnect/recordings/<session_id>/chunk_%04d.opus` (`discord.rs:180-185, 532-588`) and streams them to the phone, which stitches `Recordings/MConnect/Discord_Call_<session>.opus` on-device (`OggOpusStitcher.kt:80`). §9 of the same document describes the real behaviour — the two sections contradict each other.
  * §6.1 documents `discord_chunk_ack` as `{ session_id, chunk_index }`, but the daemon requires `sha256` and returns an error without it (`discord.rs:1309-1319`, test `test_handle_chunk_ack_requires_sha256_and_prevents_duplicates`). Only §9.4 mentions `sha256`.
* **POC:** static, references above.
* **Suggested fix:** correct §6.1 (or point it at §9), include `sha256` in the ack example.
* **Confidence:** high.

### DMS-20 — `welcome` capability examples omit `clipboard_images`
* **Severity:** Info  **Type:** bug (protocol doc drift)
* **Location:** `protocol/v1.md:95-102`, `protocol/v2.md:118`; implementation `linux/mconnect/src/server/auth.rs:15-23`
* **Description:** the daemon always advertises 7 capabilities including `clipboard_images`; both documented example payloads list only 6. (The capability is described in §8/§12.4, so this is an example-staleness issue, but a client comparing lists literally would be surprised.)
* **POC:** static references above.
* **Suggested fix:** add `clipboard_images` to the examples.
* **Confidence:** high.

### DMS-21 — `plugin.json` version (1.0.0) diverges from the release/tag/packaging version (0.1.0)
* **Severity:** Low  **Type:** bug (release metadata consistency)
* **Location:** `dux-plugin/plugin.json:5`, `packaging/aur/PKGBUILD:3`, `linux/mconnect/Cargo.toml:3`, `.github/workflows/release.yml:30-66, 216-239`, `dux-plugin/README.md:31, 55`
* **Description:** the plugin manifest claims `"version": "1.0.0"` while the release workflow stamps every artifact (including `mconnect-dux-plugin-<version>.tar.gz`) from the git tag (`v0.1.0`) and the PKGBUILD/Cargo versions are `0.1.0`; the README still says the plugin ships with `v0.1.0`. A registry/update checker keyed on `plugin.json.version` would never offer a 0.1.0 → 1.0.0-style downgrade/upgrade correctly. The registry entry itself has no `version` field (consistent with other registry entries), so the registry does not resolve the conflict.
* **POC:** static references above; registry clone `/home/afnan/Projects/dux-plugin-registry/plugins/hyperafnan-mconnect.json` byte-identical to `dux-plugin/hyperafnan-mconnect.json` (`diff <(python3 -m json.tool …) …` → IDENTICAL), and it carries fields matching the registry's CONTRIBUTING rules (`id` camelCase & equal to plugin.json `id`, `name` equal, `path: dux-plugin` exists, `screenshot` file exists at `docs/assets/dms-expanded-dark.png`).
* **Suggested fix:** set `plugin.json.version` to `0.1.0` (or have the release workflow rewrite it from the tag).
* **Confidence:** high.

### DMS-22 — No CI coverage for the packaging shell scripts or PKGBUILD; qmllint warnings are non-fatal
* **Severity:** Info  **Type:** perf/quality
* **Location:** `.github/workflows/ci.yml:93-112`
* **Description:** CI validates the two JSON manifests and runs `qmllint` (Qt exits 0 on warnings, so the 684 warning lines this plugin produces never fail the build: 493 `[unqualified]`, 134 `[import]`, 34 `[unresolved-type]`, 21 `[Quick.layout-positioning]`, plus `[signal-handler-parameters]`, `[missing-property]`, 2 `[unused-imports]`). Nothing runs `bash -n`, `shellcheck`, `makepkg --printsrcinfo`/`namcap`, or `systemd-analyze verify` on `packaging/`.
* **POC:** `bash -n packaging/install.sh && bash -n packaging/uninstall.sh` → OK; full `qmllint` output saved at `$POC/qmllint/qmllint.log` (2334 lines); `systemd-analyze --user verify packaging/mconnect.service` → exit 0. No `shellcheck` binary available locally (`which shellcheck` → not found).
* **Suggested fix:** add a `packaging` CI job (`shellcheck`, `bash -n`, `systemd-analyze --user verify packaging/mconnect.service`, `makepkg --printsrcinfo`) and treat selected qmllint warning categories as errors.
* **Confidence:** high.

---

## (c) Bugs considered and rejected / intentional

| # | Hypothesis | Verdict | Evidence |
|---|---|---|---|
| 1 | `FileView { blockAllReads: true }` blocks `reload()`, so the plugin would never read state | **Rejected** — it forces *synchronous* reads. `FileView::shouldBlockRead()` → `loadSync()` inside `text()`/`data()`; `reload()` → `updatePath()` resets `mPrepared`. | Quickshell `src/io/fileview.cpp:379,479-492,548-585` (upstream, fetched to `/tmp/qs-fileview.cpp`) |
| 2 | Atomic `rename()` over `mconnect-state.json` loses the inotify watch → plugin goes stale | **Rejected** — `updateWatchedFiles()` also adds the *parent directory* and `onWatchedDirectoryChanged()` re-adds the file and emits `fileChanged`. | `fileview.cpp:494-547` |
| 3 | `CliProcess` writes stdin before the child exists (`proc.write` is a no-op when `process == nullptr`) breaking `mconnect adb pair --stdin` | **Rejected** — Quickshell creates the `QProcess` synchronously inside `setRunning(true)` and emits `runningChanged` from `QProcess::started` (`onStarted`), i.e. after `process != nullptr`; `stdinEnabled` is set before `running = true`. The plugin side was exercised end-to-end: `$POC/run/tst_h.qml` logs `SPAWN mconnect adb pair --stdin` then `STDIN-WRITE "123456\n"`, and the invalid code `12ab56` is rejected by the regex (no spawn). | `quickshell src/io/process.cpp:45-48,180-217,268-273,318-321`; `$POC/run/tst_h.qml` output |
| 4 | Status dots in the bar pills are 0-sized because they set `width:`/`height:` inside `RowLayout`/`ColumnLayout` (qmllint `[Quick.layout-positioning]`) | **Rejected** — measured live: the item keeps the explicit 8×8. | `$POC/tests/tst_layout.qml` → `RowLayout dot (width:8;height:8): width=8 height=8`, `ColumnLayout dot … width=8 height=8`. qmllint still warns (8 occurrences at `MConnectWidget.qml:199-200, 213-214, 327-328, 341-342`), so the style is still technically undefined; worth a cleanup, not a bug. |
| 5 | Shell injection via device id / request id / ADB code in CLI arguments | **Rejected** — `Process.command` is an argument vector (`QProcess::start(cmd, args)`), and the only free-form inputs are additionally validated (`^\d{6}$` for the ADB code) or passed via stdin. Paths are quoted in both shell scripts (verified with a directory named `dir with space`). | `CliProcess.qml:36`, `MConnectService.qml:423,440,474`, `$POC/pack-test/"dir with space"` install log |
| 6 | `install.sh` `ln -sfn` clobbering a real plugin directory | **Rejected** — non-symlink destinations are refused with a warning (`install.sh:125-127`); a symlink-to-directory is replaced correctly (`-n`). | `install.sh:120-132` |
| 7 | `uninstall.sh` `rm -rf` following a symlinked `deck` | **Rejected** — no trailing slash, so `rm -rf` removes the symlink itself, not the target. | POSIX `rm` behaviour; our POC only exercised real directories |
| 8 | AUR package ships an unverified binary (`sha256sums=('SKIP','SKIP')`) | **Rejected as “no integrity at all”** — makepkg sets `SKIPCHECKSUMS` per-source but `SKIPPGPCHECK` only from CLI flags, so `check_pgpsigs` still runs (the `.tar.gz.asc` source + `validpgpkeys`), and the pinned fingerprint matches the shipped key. Caveat (documented, not a finding): the user must import `packaging/mconnect-release.asc`, and the checksum itself is not pinned. | `pacman -Qo /usr/share/makepkg`; `/usr/share/makepkg/integrity.sh:30-44`; `/usr/share/makepkg/integrity/verify_signature.sh:35-110`; `GNUPGHOME=$POC/gnupg gpg --show-keys packaging/mconnect-release.asc` → `48E7 A7B5 F7A6 87E3 26BA 4253 07A7 99A5 4697 7D88` = `validpgpkeys` |
| 9 | PKGBUILD's `sed` rewriting `ExecStart` could silently fail and leave `%h/.local/bin/mconnect` in a system package | **Rejected for the current tree** — substitution verified (`diff` shows only the ExecStart line changed) — but there is no assertion that the substitution occurred (fragility, Info-level). | `$POC/pack-test/src.service` vs `pkged.service` |
| 10 | PKGBUILD `package()` references files missing from the release tarball | **Rejected** — `release.yml:107-119` copies `LICENSE` and `README.md` into the tarball too. | `.github/workflows/release.yml:107-120` |
| 11 | Plugin UI assumes state fields that the daemon never emits (e.g. `awaiting_projection`, `pair_required`, `connecting`, `stopping`, `error`) | **Rejected** — every string the plugin tests for exists in the daemon (`record_toggle`/`screen_start`/`adb_*` state machines). | `grep` of `screen_share.rs`, `wireless_adb.rs`, `audio_bridge.rs`; harness Scenario A populated all derived properties from a real-shaped state file |
| 12 | `pluginData.showDeviceNameInBar` / `hideWhenOffline` key names or defaults mismatch the settings page | **Rejected** — keys and defaults match (`MConnectSettings.qml:26-38` vs `MConnectWidget.qml:20-21`). | static |
| 13 | Registry metadata diverges from the repo copy or violates the registry's rules | **Rejected** — files are identical; `id`/`name` match `plugin.json`, `path` and `screenshot` targets exist, file name follows `{user}-{name}.json`. | diff + `dux-plugin-registry/CONTRIBUTING.md:32-95` |
| 14 | `50-mconnect-mic.conf` has `capture.props`/`playback.props` swapped (sink vs source) | **Rejected** — the file follows PipeWire's canonical virtual-mic loopback recipe (`capture.props` = `Audio/Sink` that apps play into, `playback.props` = `Audio/Source` that apps record from); node names match what the daemon uses. | `50-mconnect-mic.conf:4-27` vs `discord.rs:1425-1441` |
| 15 | Clipboard snippet shown while disconnected / leak | **Rejected** — daemon clears `last_clipboard_snippet` on last-client disconnect and on `cleanup()`; the plugin only displays the 80-char snippet the daemon publishes. | `runtime_state.rs:258-274, 395-406` |
| 16 | `approve` without a request id approves a random pending pairing (HashMap iteration) | **Real but not reachable from the plugin** — the plugin's fallback to `--approve` without id only happens when `pending_pairing.request_id` is empty, which cannot occur for state written by `register_pending_pairing`. Noted for the daemon module: `resolve_first_pending_pairing` uses `HashMap::keys().next()` (arbitrary request) and the state file can only carry one of several pending requests. | `app_state.rs:241-247, 272-290`; `MConnectService.qml:438-443` |

---

## (d) Audit limitations

1. **No uncommitted changes were present.** The task described auditing the working tree “including uncommitted changes”; `git status` reported `nothing to commit, working tree clean` at HEAD `ed7c373` on `main` (1 commit ahead of `origin/main`). Findings apply to that commit.
2. **DMS is not installed on this machine.** Only the `dms` CLI binary exists (`/usr/bin/dms`, Go binary); the QML modules `qs.Common`, `qs.Widgets`, `qs.DCommon.Widgets`, `qs.Modules.Plugins` are absent. Therefore plugin-side assumptions about the DMS `PluginComponent` API (`setVisibilityOverride`/`clearVisibilityOverride`, `barThickness`, `barConfig`, `iconSize`, `ccWidget*`, `ccDetailHeight`, `popoutWidth`, `PopoutComponent.headerHeight/detailsHeight`, `DFlickable`, `DActionButton`, `DBadge`, `DTooltipHost`, `ToggleSetting`) could only be checked for internal consistency, **not** against DMS 2.2.x. `SECURITY-REVIEW.md:13` already recorded that “DMS v2.2.1 reported the plugin loaded once and disabled on later checks”, which I could not reproduce or refute here.
3. **Quickshell QML types cannot be instantiated outside the `qs` process** (the C++ plugin is statically linked into `/usr/bin/qs`; `qml`/`qmlscene` fail with `module "Quickshell" plugin "quickshell-coreplugin" not found`). To exercise the **real** `MConnectService.qml`/`CliProcess.qml` I wrote minimal stand-ins for `Quickshell` (`env`), `Quickshell.Io.FileView` (XHR-based read + 40 ms poll → `fileChanged`) and `Quickshell.Io.Process` (scripted responses from `$POC/probe/fake.json`). Plugin logic, JSON parsing, property derivations, CLI argv and state machine are therefore genuinely executed, while the *transport* semantics of `FileView`/`Process` are simulated. All harness POCs are labelled “simulated” or “reproduced (simulated Quickshell)” accordingly; the upstream Quickshell semantics were independently confirmed from source.
4. **No live daemon, phone, PipeWire or systemd state was touched.** Consequences:
   * side-effect findings (DMS-01, DMS-02) are static code-path proofs, not runtime observations;
   * `install.sh`/`uninstall.sh` were run **only** in `$POC/pack-test` with `HOME=$POC/pack-test/home`, `PATH` prefixed by a stub `systemctl`, and `XDG_CONFIG_HOME` unset (except the deliberate `XDG_CONFIG_HOME="."` experiment); no real `~/.config`, `~/.local`, user unit or service was touched;
   * the real `mconnect` binary was never executed (it would create `~/.config/deck` and bind `0.0.0.0:8765`);
   * the `mconnect` CLI was stubbed (`$POC/stubbin/mconnect`, unused by the final QML harness which stubs `Process` directly).
5. **`shellcheck` is not installed**, so the shell scripts were only syntax-checked (`bash -n`) and manually reviewed plus exercised in the fake-HOME sandbox. `qmllint` was run with `/usr/lib/qt6/bin/qmllint` (Qt 6.12.1; note the `qmllint 1.0` binary at `/usr/bin/qmllint` is a different tool that silently exits 0) — its output is dominated by missing-`qs.*`-import warnings; the actionable subset (`[Quick.layout-positioning]`, `[signal-handler-parameters]`, unused imports) is cited in §(c) and DMS-08, and the full log is at `$POC/qmllint/qmllint.log`.
6. **Scope discipline.** The Rust daemon and Android app were only grepped for wire/state contract and for the code paths the plugin triggers; no deep audit of them was performed. Findings DMS-01/02/04/07 describe daemon behaviour but are reported here because the plugin is the user-facing trigger and/or the contract consumer. Doc files outside the declared module scope (`docs/dux-plugin.md`, repository `README.md`) were only read for cross-checking; they are stale in several places (`docs/dux-plugin.md:53` says `popoutWidth: 360` vs code `420`; `:127` claims a `/tmp/mconnect-qr.png` fallback that the code replaced with a hard error; `:129` says `adb pair <code>` while the code uses `--stdin`; `README.md:204` still states mTLS is “proposed in issue #78” while v2 mTLS is mandatory) — these are reported as one paragraph here rather than as findings, because those files are outside the audited module.
7. **Runtime-only questions not verified:** whether `Theme.barIconSize(barThickness, 6, …)` vs `root.iconSize` (`-4`) produces a visibly clipped icon in the bar (DMS not available); whether DMS `ToggleSetting` persists keys as booleans under `pluginData` (assumed from the API usage); whether `plugin.json` `permissions` vocabulary in DMS includes a filesystem-read capability.

### POC inventory (all under `$POC`)

```
$POC = /tmp/commandcode-1000/-home-afnan-Projects-MConnect/b34c6889-62e9-43a7-aa85-49192c0207c3/scratchpad/modules/dms-packaging

Probe/{qmldir,MConnectService.qml→repo, CliProcess.qml→repo}   real plugin sources via symlink
stub/Quickshell/{qmldir,Quickshell.qml,Singleton.qml}          stubs (XDG_RUNTIME_DIR)
stub/Quickshell/Io/{qmldir,FileView.qml,Process.qml,SplitParser.qml}
probe/fake.json   scripted CLI responses used by the Process stub;  rt/mconnect-state.json  fixture state
fixtures/         fake-{A,C,D,E,H,I}.json + state-normal.json + state-offline-active.json (per-scenario inputs)
run/tst_a.qml     scenario A: state load, device list, startPairing, toggle mic error, cancel
run/tst_b.qml     scenario B (DMS-05): state file deleted mid-run  → stale snapshot retained
run/tst_c.qml     scenario C (DMS-03): pair/cancel race            → isPairing re-armed
run/tst_d.qml     scenario D (DMS-06): approve failure + revoke queue
run/tst_e.qml     scenario E (DMS-08): CLI that never exits        → isLoadingDevices stuck
run/tst_g.qml     scenario G (DMS-04): running=false + mic/cam/rec true
run/tst_h.qml     scenario H ((c)#3): adb pair --stdin write path + regex rejection
run/tst_i.qml     scenario I (DMS-01): toggleRecord() argv + exit-0 stdout discarded
tests/tst_layout.qml  (c)#4 Qt Quick Layout explicit width/height
qmllint/qmllint.log   full Qt 6.12 qmllint output for dux-plugin (2334 lines)
logs/p3-p4-transcript.txt  captured install-overwrite (DMS-12) and uninstall --purge-config (DMS-14) runs
pack-test/        install.sh + uninstall.sh sandbox (fake HOME, stub systemctl, "dir with space")
gnupg/            scratch GNUPGHOME for the release-key fingerprint check
```

Reproduce any scenario with:

```bash
S=$POC
QML_XHR_ALLOW_FILE_READ=1 QT_QPA_PLATFORM=offscreen /usr/lib/qt6/bin/qmltestrunner \
  -import $S/stub -import $S -input $S/run/tst_c.qml
```

