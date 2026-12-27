# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-12-28 (DMS review dead-code cleanup uncommitted on top of `47d0c70`; prior DMS review fixes also uncommitted on top of `8d22f07`)

> Older session logs (Sessions 1–39) and superseded issue trackers (`issues.md`, `bugs.md`) are archived in git history (up to commit `30debe7`).
> **Audit Status:** Confirmed fixed: **AUD-01..08, AUD-10, AUD-14, RST-01, RST-05, CON-03, CON-06, LIF-05, LIF-06, SEC-01..12, PRT-01, LNT-01, DOC-01, W1-B01 (`#1`), W2-B01 (`#17`), W4-B01..06 (`#48`–`#53`), W4-B09..11 (`#56`–`#58`), A12 (`#88`), `#92`, Docs `#59`–`#73` & `#76`, `#86`, Batches 1–15 (all 46 bugs + `#83`, `#84`, `#85`, `#89`, `#90`, `#91`), Tier 4 Batch B16 (`#79`, `#82`, `#80`), Bidirectional Wireless Audio Bridge (`269162d`), Audio Bridge Quick Tile + DMS UI (`f55061e`), and Tier 4 Batch B17 (`#77` `99f8af8`, `#78` committed on top of `99f8af8`)**.
> **Confirmed Open:** **0** architectural issues remain in the renamed `v1.0.0` milestone! Open v1.0.0 issues are `#98` (logo, now implemented) and `#99` (DMS registry push); `#95`/`#100` are in `v2.0.0`.

## 🧹 Session 2026-12-28 — Implemented DMS Review Dead-Code Cleanup (uncommitted)

**Current State:**
- Implemented the plan for the DMS registry review notes: removed the 14 unused service properties reported in the note plus `lastErrorCode` (caught by the pre-fix unused-property POC) and their write-only assignments from `dux-plugin/services/MConnectService.qml`. Changes are uncommitted on top of `47d0c70`; nothing committed and no registry changes.

**Recent Changes:**
- `dux-plugin/services/MConnectService.qml`: removed `connectedCount`, `clientId`, `cameraDevice`, `cameraFps`, `headphoneActive`, `audioBridgePcHeadset`, `audioBridgePhoneHeadset`, `audioBridgeProjectionReady`, `adbEnabled`, `daemonId`, `isLoadingDevices`, `pairingSession`, `pairingQrPayload`, `pairingToken`, `lastErrorCode`; removed their writes in `listDevicesProc` handlers, `refreshDevices()`, `pairProc.onSucceeded`, `cancelPairing()`, `reportError()`, and `clearError()`. `refreshDevices()` now calls `listDevicesProc.run(...)` directly.
- `HANDOFF.md`: this entry.

**Verified (pre/post POC):**
- Scratchpad POC `check_unused_props.py` (reads MConnectService.qml declarations, scans all `dux-plugin/**/*.qml` for read references): pre-fix `POC FAIL: 15 dead properties` (the 14 listed in the review note plus `lastErrorCode`), exit 1; post-fix `POC PASS: no dead properties`, exit 0.
- `grep` sweep for the 15 removed names in `dux-plugin/`: no matches.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0.
- `jq` valid for `dux-plugin/plugin.json` and `dux-plugin/hyperafnan-mconnect.json`; registry `python3 .github/generate.py --validate` → `Validation successful!`.
- Live DMS reload of the linked source (`~/.config/dms/plugins/mconnect` resolves to `dux-plugin`): `dms ipc plugin-scan reload mconnect` → `RELOAD_TRIGGERED: mconnect`; `dms ipc plugin-scan status mconnect` → `loaded widget`.

**Next Steps:**
1. Review the uncommitted diff in `/home/afnan/Projects/MConnect` (`git diff`); do not commit until approved.
2. When updating PR #1352's body, add the overlap rationale sentence for Phone Connect (`dankKDEConnect`): MConnect pairs with its own Android app and Linux daemon and exposes different controls.
3. Commit/push the review fixes and the pending registry metadata diff when approved.

**Decisions & Rationales:**
- The note's dead-code finding was treated as one cleanup: the POC showed `lastErrorCode` was also write-only, so it was removed with the 14 properties listed in the review.
- Kept `client`, `audioBridge`, `wirelessAdb`, and `screenShare` helper properties because they are read by other property bindings; the POC only excludes each property's own declaration line.
- No changes to timers, CLI calls, UI bindings, `plugin.json`, or the registry entry.

**Known Issues & Blockers:**
- None. Changes intentionally left uncommitted for user review.

## 🔧 Session 2026-12-28 — Fixed DMS Registry Review Findings

**Current State:**
- Addressed the local DMS registry review of the MConnect plugin (1 issue, 4 notes) in `dux-plugin/`; changes are uncommitted on top of local commit `8d22f07` (`chore(release): prepare MConnect v1.0.0`). No commits, pushes, tags, or registry PR state changes.
- Registry checkout `/home/afnan/Projects/dux-plugin-registry` still has the uncommitted metadata diff from the release prep.

**Recent Changes:**
- `dux-plugin/services/MConnectService.qml`: pairing completion now also starts `pairingSuccessTimer` when `hasPendingPairing` clears after being seen (approval/deny from any surface) and when `pairedDevicesCount` exceeds the baseline captured at `startPairing()`; `pairingSuccessTimer` calls `refreshDevices()` after `cancelPairing()`. Fixes the QR modal staying open when pairing a second phone while one is already connected.
- `dux-plugin/components/PairingModal.qml`: removed the unreachable loading spinner (`DIcon` + `RotationAnimator`, since `isPairing` and `qrImageReady` are set together); fallback width and border widths use Theme tokens.
- `dux-plugin/components/{DeviceHeader,ErrorBanner,HardwareStatusCard,PairedDevicesSheet,PendingPairingCard}.qml`: fallback width `Theme.listItemHeight * 6`; all `border.width: 1` → `Theme.outlineWidth`.
- `dux-plugin/MConnectWidget.qml`: `BarToggleButton` focus border uses `Theme.outlineWidthFocused` instead of `2`.
- `dux-plugin/README.md`: popout bullet corrected to actual contents (removed "host telemetry" and `desx_mic` claim). Phone Connect overlap note requires no code change; existing distinct-from-KDE-Connect/Phone-Connect wording kept.

**Verified:**
- Offscreen QML POC (`pairing-state-poc.qml` in scratchpad): scenario A (already connected) `preFixStuck=true postFixDone=true`; scenario B (first device) both complete; scenario C (auto-approved while connected) `postFixDone=true`; `POC PASS` exit 0. Negative control without the new handlers: `POC FAIL` exit 1.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml` exit 0; `jq` valid for `dux-plugin/plugin.json` and `dux-plugin/hyperafnan-mconnect.json`.
- Static checks clean: no `border.width: <number>`, `: 340`, `RotationAnimator`, `host telemetry`, or `desx_mic` left in `dux-plugin`; `git diff --check` clean.

**Next Steps:**
1. Review/commit the `dux-plugin/` review fixes and push `main` (this also pushes `8d22f07` and the cropped DMS preview screenshots).
2. Commit/push the registry metadata diff and mark PR #1352 ready for review; keep the Phone Connect distinction rationale in the PR body.
3. When DMS is available, smoke-test pairing a second phone while one is connected and confirm the QR modal closes.

**Decisions & Rationales:**
- Made pairing completion state-driven (`hasPendingPairing`/`pairedDevicesCount`) instead of only `connected`, because daemon `connected` stays true with multiple clients.
- Removed the dead spinner rather than adding a separate pairing-start state; QR generation is immediate and no spinner was ever rendered.
- Corrected the README claim instead of adding host telemetry to the plugin (kept scope to the review notes).

**Known Issues & Blockers:**
- DMS shell is not installed on this host, so no live DMS smoke test was run; verification is qmllint plus the offscreen state-machine POC.
- Pairing fix POC models the reactive handler logic, not a full DMS/daemon integration run.

## 🚀 Session 2026-12-28 — MConnect v1.0.0 Release Prep (Logo, Version Bump, Docs Sync, DMS Preview)

**Current State:**
- New MConnect logo integrated across Android (adaptive foreground, monochrome themed icon, notification icon, About logo), Dux plugin (`assets/icon.svg` + `assets/icon.png`), and README. Source `~/Downloads/MConnect logo.png` already had alpha-0 rounded corners (viewers rendered them white); alpha was normalized and all assets generated from it.
- Release prep for **v1.0.0** completed in the working tree (uncommitted): all version pins, README release copy, `Pre-release` pill removed, stale docs synced, dux-plugin/registry descriptions updated.
- DMS PR #1352 review feedback addressed: `docs/assets/dms-expanded-{dark,light}.png` cropped 614×1048 → 614×688 to remove the top bar (matches maintainer `hthienloc` example).
- Arch AUR readiness audited: all 8 CI secrets present; local `~/.ssh/aur` authenticates as `hyperafnan`; `mconnect-bin` not yet on AUR (CI empty-repo clone+push creates it); `PKGBUILD` missing runtime deps fixed (`libnotify`, `which` depends; `alsa-utils`, `niri` optdepends); `pkgver=1.0.0`.
- Nothing committed, tagged, or pushed yet; DMS registry checkout also has uncommitted metadata changes.

**Recent Changes:**
- **Logo**: replaced XML vectors `ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml`, `ic_desx_notification.xml` with `drawable-{mdpi..xxxhdpi}/` PNGs; `ic_launcher_background.xml` solid `#0C2B47`; added `drawable-xxxhdpi/app_logo.png`; `AboutScreen.kt` uses `R.drawable.app_logo`; `dux-plugin/assets/icon.svg` now embeds a 512 px PNG + new `icon.png`; `.gitignore` exceptions for `android/app/src/main/res/**/*.png`, `dux-plugin/assets/*.png`, `.kotlin/`.
- **Version bump**: `linux/mconnect/Cargo.toml` + `Cargo.lock`, `android/app/build.gradle.kts`, `MainActivity.kt`, `AboutScreen.kt`, `update/UpdateManager.kt` fallbacks, `packaging/aur/PKGBUILD` `pkgver`, `.github/workflows/release.yml` default `1.0.0-dev.<sha>`, `docs/android-app.md`, `docs/daemon.md`.
- **README.md**: release/license/platform badges replace v0.1.0 placeholder; 1.0 Status; prerequisites add `libnotify`/`which`/`alsa-utils`/`niri`; removed the "Verify Downloaded Release Files" section; Android install points to the latest release APK and DMS plugin install points to the Dux plugin registry (manual symlink kept as dev fallback); Security Model rewritten for protocol v2 mTLS; `protocol/v2.md` links.
- **Dux plugin**: description clause updated in `plugin.json`, `hyperafnan-mconnect.json`, `docs/dux-plugin.md` (both snippets), and `dux-plugin-registry/plugins/hyperafnan-mconnect.json`; `dux-plugin/README.md` install copy updated.
- **Docs sync**: rewrote `docs/limitations.md` around current constraints; updated `operations.md`, `connectivity.md` (mTLS pairing/revocation/hello/capabilities/timing), `security.md` (updater hardening, mTLS wording, allowlist), `daemon.md` (crate layout/revocation/trust store), `architecture.md`, `docs/README.md`, `development.md` (DMS 2.2+, Gradle 9.4.1, test counts, releases section, protocol v2), `testing.md` (counts, mTLS/updater/theme QA, RSS range), `troubleshooting.md`, `features/README.md`, and headers.
- **Screenshots/AUR**: cropped DMS expanded previews; PKGBUILD deps + `pkgver=1.0.0`.
- `HANDOFF.md`: this entry.

**Verified:**
- `cargo test --manifest-path linux/mconnect/Cargo.toml --locked --offline` — **180 passed, 0 failed, 1 ignored** (3.20 s); `cargo build --release --locked --offline` — clean (0 warnings, 34.43 s).
- `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon --offline` — **BUILD SUCCESSFUL** (123 tests, 0 failures, 0 skipped; R8 + `lintVitalRelease`); `aapt2 dump badging` shows `versionName='1.0.0'`.
- `jq` valid for `dux-plugin/plugin.json`, `dux-plugin/hyperafnan-mconnect.json`, registry entry; `qmllint dux-plugin/*.qml dux-plugin/*/*.qml` exit 0; registry `python3 .github/generate.py --validate` → `Validation successful!`; `makepkg --printsrcinfo` on temp copy shows `pkgver = 1.0.0`.
- Stale-string sweep (`0.1.0`/`v0.1.0`/`Pre-release`/`2.1.0`/`44 tests`/`permanent_token`/`bhang-bhosda`) across README/docs/dux-plugin → no matches outside historical `docs/plan.md` and test fixtures.
- `git diff --check` clean.

**Next Steps:**
1. Review/commit the release-prep working tree (suggested commits: branding, DMS screenshot crop, AUR deps, `chore(release): prepare v1.0.0`); push `main` and confirm `ci.yml` green.
2. Push the cropped DMS screenshots and registry metadata in `/home/afnan/Projects/dux-plugin-registry`, then mark PR #1352 ready for review (#99).
3. Run the Release `workflow_dispatch` dry-run (`version: 1.0.0`, `test_gpg_signing: true`), then tag `v1.0.0`, push the tag, verify GitHub Release assets + AUR `mconnect-bin` publish.

**Decisions & Rationales:**
- Kept historical `docs/plan.md`, `SECURITY-REVIEW.md`, old `HANDOFF.md` entries, and SemVer test fixtures on `0.1.0` untouched; only live version pins/docs synced to `1.0.0`.
- Adaptive icon uses the full logo scaled into the central 72 dp of the 108 dp foreground over a matching `#0C2B47` background so all launcher masks look full-bleed; monochrome/notification icons derive from a background-distance silhouette that keeps the link glyph as a cutout.
- README Security Model now reflects protocol v2 (mTLS client certs in Android Keystore, fingerprint-only trust store, no static bearer tokens).
- Kept `docs/limitations.md` focused on real remaining gaps (camera UI hardcoding, DRM capture silence, manual `WRITE_SECURE_SETTINGS`, Realme permission monitoring, no Linux GUI, Android-only updater, DMS 2.2+ requirement) instead of resolved audit rows.

**Known Issues & Blockers:**
- Nothing committed/pushed in either repo; `HANDOFF.md` update pending commit.
- `docs/assets/android-settings.png` still predates the theme presets (recapture after the release build if desired).
- AUR publish path cannot be dry-run locally; first real validation happens on the `v1.0.0` tag.

## 📦 Session 2026-12-27 — Implemented Android In-App Updater (Issue #94)

**Current State:**
- Android-only GitHub Releases updater is wired end-to-end: checks `HyperAfnan/Mconnect` releases on throttled cold start (24 h), daily via WorkManager, and manually from `Settings → Updates`; compares SemVer tags against the installed build; notifies on update (or downloads + SHA-256-verifies the signed APK and opens the system installer when "Install updates automatically" is enabled).
- `UpdatesScreen` now reflects real check/download state, wires all three toggles (`Automatically check for updates`, `Install updates automatically`, `Update notifications`), the notification-settings row, changelog (latest release notes), install button, and "View release" link.
- No Linux daemon or protocol changes (Linux update notifications intentionally out of scope per user).
- Uncommitted in a working tree that also contains the concurrent theme-preset session's changes.

**Recent Changes:**
- Added `android/app/src/main/java/dev/desx/update/`: `UpdateModels.kt` (GitHub API + cached `UpdateInfo` models), `UpdateVersion.kt` (SemVer 2.0 parse/compare, `versionCode` derivation, prerelease detection), `UpdatePolicy.kt` (eligible release selection, asset/checksum pick, URL allowlist, 24 h startup throttle), `UpdatePreferences.kt` (`desx_update_prefs` toggles + cached release + ready APK path/version), `UpdateApi.kt` (plain unpinned OkHttp GitHub client + `parseSha256Sums`), `ApkDownloader.kt` (streamed SHA-256 download/verify/atomic rename under `cacheDir/updates/`), `UpdateNotifier.kt` (channel `desx_updates`, update/install-ready notifications, deep-link extras), `UpdateInstaller.kt` (unknown-sources settings + FileProvider installer intents), `UpdateManager.kt` (serialized checks, download/install orchestration, StateFlow/SharedFlow state).
- Added `android/app/src/main/java/dev/desx/service/UpdateCheckWorker.kt` (24 h periodic WorkManager check, `NetworkType.CONNECTED`).
- Added tests under `android/app/src/test/java/dev/desx/update/`: `UpdateVersionTest.kt` (6), `UpdatePolicyTest.kt` (9), `UpdateApiTest.kt` (3), `ApkDownloaderTest.kt` (3).
- Modified `session/DeckSession.kt` (`updateManager`), `DesxApp.kt` (`UpdateNotifier.createChannel`, worker schedule, throttled startup check), `service/BootReceiver.kt` (`onPackageReplaced` on `MY_PACKAGE_REPLACED`), `MainActivity.kt` (update StateFlows, `EXTRA_OPEN_UPDATES`/`EXTRA_INSTALL_UPDATE` deep links, foreground tracking, install permission/installer handoff with dedupe + permission-return guard, `UpdatesScreen` wiring), `ui/UpdatesScreen.kt`, `AndroidManifest.xml` (`REQUEST_INSTALL_PACKAGES`), `res/xml/file_paths.xml` (`updates` cache path), `res/values/strings.xml` (update strings), `docs/android-app.md` (architecture diagram/module table/updater section/permissions/tests).
- Smoke-test follow-up: `UpdateManager.init` now restores `UpToDate`/`NoReleases` from cached release + `lastCheckedAt` so a relaunch inside the 24 h throttle no longer shows the generic Idle card.

**Verified:**
- `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon --offline` — **BUILD SUCCESSFUL in 2m 40s**; **123 tests across 26 suites, 0 failures, 0 errors, 0 skipped** (incl. 21 new update tests); R8 + `lintVitalRelease` passed; `app-release-unsigned.apk` `2.5M`.
- Live API check: `curl -sS -H "User-Agent: MConnect-Android/0.1.0" "https://api.github.com/repos/HyperAfnan/Mconnect/releases?per_page=30"` → `[]` (no tags published yet; manual check surfaces "No releases published yet").
- **On-device smoke tests (`realme RMX3868`, `dev.desx` 0.1.0, user-signed V3 cert `c70b80b5…`, installed & verified with `apksigner`):**
  - `EXTRA_OPEN_UPDATES` cold/hot deep links open `Settings → Updates`; defaults Auto-check ON / Install-auto OFF / Notifications ON and all toggles persist across force-stop + relaunch.
  - Manual check → "No releases published yet · Installed: 0.1.0 · Checked N minutes ago"; offline check (airplane mode + Wi-Fi/data off) renders "Couldn't check for updates — Unable to resolve host api.github.com…" and logs `UpdateManager: Update check failed (trigger=MANUAL)`; zero crashes / FATAL exceptions in logcat.
  - Channel `desx_updates` registered (`IMPORTANCE_DEFAULT`, badge); "Android notification settings → Open" opens system MConnect notification settings showing **MConnect session** + **MConnect updates**.
  - Auto-check toggle cancels the `UpdateCheckWorker` JobScheduler job OFF and reschedules (`+23h59m`) ON; ReconnectWorker job unaffected.
  - Back navigation `Updates → Settings → Control` works.
  - Post-restart status restore fix verified: relaunch 9 min after a successful check (inside throttle) shows "No releases published yet · Checked 9 minutes ago".
- `git diff --check` clean.
- Note: the first test attempt collided with a concurrent Gradle build (`testDebugUnitTest assembleDebug` from the theme session) and failed with `NoSuchFileException: .../in-progress-results-generic*.bin`; the rerun after that build finished passed.

**Next Steps:**
1. Review/commit the updater changes alongside the concurrent theme-preset work (or split commits), then push when ready to close `#94`.
2. Publish a newer tag (e.g. `v0.1.0`) so the live update-available notification, SHA-256 APK download, and installer handoff flow can be exercised end-to-end on device.
3. Optional: on-device check of the "Update ready" notification + unknown-sources permission prompt once a release exists.

**Decisions & Rationales:**
- Version comparison uses SemVer from `tag_name` (leading `v` stripped) vs installed `versionName`, with `longVersionCode` fallback derived as `MAJOR*10000 + MINOR*100 + PATCH` (matches `.github/workflows/release.yml`); unknown/malformed versionNames fall back to versionCode.
- Stable, prerelease-aware channel: prerelease tags are ignored unless the installed `versionName` contains `-` (prerelease/dev build), so release builds stay stable while dev/rc installs can receive prereleases.
- Startup check is throttled to 24 h; daily worker uses 24 h initial delay; manual check always runs; all checks serialize behind a `Mutex`.
- `Install updates automatically` ON downloads the signed `mconnect-<version>.apk`, verifies SHA-256 against the release's `SHA256SUMS.txt` (fail closed), then requests install (foreground direct, background via "Update ready" notification); OFF posts an "Update available" notification once per tag and opens `UpdatesScreen`.
- Install handoff always goes through `MainActivity` (avoids Android background activity-launch restrictions), uses `REQUEST_INSTALL_PACKAGES` + `ACTION_MANAGE_UNKNOWN_APP_SOURCES` when needed, and hands the verified APK to the system installer via `FileProvider`; Android still asks the user to confirm (silent install requires Device Owner).
- Dedicated unpinned OkHttp client for GitHub (never the pinned deck client); only HTTPS and `https://github.com/HyperAfnan/Mconnect/releases/download/` asset URLs are accepted; cached APKs live in app-private `cacheDir/updates/`.
- Left the "Share app APK" row untouched as an out-of-scope placeholder.

**Known Issues & Blockers:**
- Repo has no release tags yet, so the live update-notification/installer path is covered only by unit tests + API schema/empty-list check; on-device smoke test pending.
- Background check failures are logged and keep cached state silently; manual checks render the error in `UpdatesScreen`.
- Concurrent theme-preset changes from another session share the same uncommitted working tree; updater work layered onto `MainActivity.kt`/`DeckSession.kt` without touching theme code.

## 🎨 Session 2026-12-27 — Implemented Android Theme Presets and Wallpaper Colors

**Current State:**
- Settings → Theme is no longer a placeholder: the **Lavender / Ocean / Forest** color presets and the **Use wallpaper colors** toggle now apply app-wide, update immediately, and persist across restarts (`desx_theme_prefs`). Resolves the REPORT.md audit item AUI-25 Theme-section placeholder.
- App remains dark-only. Material You uses `dynamicDarkColorScheme` on Android 12+ (API 31); the toggle is disabled with an explanatory subtitle on older versions.
- Unrelated uncommitted Update-checker work is present in the working tree from a concurrent session; not touched by this session.

**Recent Changes:**
- `android/app/src/main/java/dev/desx/ui/theme/ColorPreset.kt` (new): `ColorPreset` enum (`LAVENDER`/`OCEAN`/`FOREST`) with curated dark M3 schemes built via a shared `presetColorScheme` helper (shared neutral surfaces/outline/error; only primary/secondary/tertiary accents vary so Lavender stays identical to the old `M3DarkColorScheme`); `swatch` = `colorScheme.primary`; `fromName` falls back to `LAVENDER`.
- `android/app/src/main/java/dev/desx/ui/theme/ThemePrefs.kt` (new): `ThemeState` + `ThemePrefs` (`SharedPreferences` + `MutableStateFlow`/`StateFlow`); `selectPreset` also turns wallpaper colors off; `setUseWallpaperColors` keeps the stored preset.
- `android/app/src/main/java/dev/desx/ui/theme/Theme.kt`: `MConnectTheme`/`DesxTheme` accept `colorPreset` + `dynamicColor`; `shouldUseDynamicColor(dynamicColor, sdkInt)` gates API 31; `M3DarkColorScheme` moved to `ColorPreset.kt`.
- `android/app/src/main/java/dev/desx/session/DeckSession.kt`: owns `themePrefs` alongside `screenSharePrefs`.
- `android/app/src/main/java/dev/desx/MainActivity.kt`: collects theme state above `DesxTheme`, passes preset/dynamic flag, root `Surface` uses `MaterialTheme.colorScheme.background` instead of `DeckDarkBg`, passes state and callbacks to `SettingsScreen`.
- `android/app/src/main/java/dev/desx/ui/SettingsScreen.kt`: removed `placeholderTheme`/`placeholderWallpaper`; options built from `ColorPreset.entries`; toggle bound to state/callbacks with API 31 `enabled` gate.
- `android/app/src/test/java/dev/desx/ui/theme/ColorPresetTest.kt` (new): `fromName` round-trip/fallback, distinct swatches, Material You API gate.
- `docs/android-app.md`, `README.md`, `HANDOFF.md`: updated theme descriptions and module responsibilities.

**Verified:**
- `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleDebug --no-daemon --offline` → **BUILD SUCCESSFUL**; 26 test suites, `ColorPresetTest` 3/3 pass, 0 failures (an earlier run hit a transient `ApkDownloaderTest` failure while the concurrent session was writing that file mid-build; re-run passed).
- Manual emulator/device check not performed in this session (no display/device attached).

**Next Steps:**
1. Review/commit the theme changes (alongside the concurrent session's update-checker diff).
2. On-device check: Settings → Theme → switch presets, restart app, toggle wallpaper colors on Android 12+, verify disabled toggle on API < 31.

**Decisions & Rationales:**
- Dark-only preserved (documented in README); presets are hand-authored dark M3 schemes (no new dependencies) with Lavender byte-for-byte unchanged.
- Semantic `ExtendedColorScheme` (`success`/`warning`/`info`) stays fixed across presets; only accent roles change, keeping status colors reserved for alerts.
- Widget (`DeckActionsWidgetProvider`, RemoteViews) and `CameraBlackoutOverlay` keep their own hardcoded colors — out of scope for Compose theming.
- Reused `ChoiceOption.borderColor` for preset swatches without changing `SettingsChoiceRow` API.

**Known Issues & Blockers:**
- None for theme implementation; visual Material You behavior only verified by compilation and JVM tests.

## 🧹 Session 2026-12-27 — Removed Browser/Terminal Launch and OBS Opener

**Current State:**
- Removed daemon browser launch (`launch_browser`), terminal launch (`launch_terminal`), and OBS opener/focus (`spawn_obs_detached`, `toggle_obs_window`) plus the allowlisted actions `app_launch_browser`, `app_launch_terminal`, `obs_toggle_window` and the `app_launch` capability.
- Kept `system_lock`, `process_kill`, OBS WebSocket control/state, volume/mute, and all other actions.
- Android v2 UI was untouched; legacy `DeckConnectionManager.toggleObsWindow()`, browser/terminal default tiles, and `app_launch_` label stripping were removed.
- Plugin metadata drops `obs`, `flatpak`, `xdg-settings`, `gtk-launch` and the "launch apps" description clause. Changes uncommitted in both working trees.

**Recent Changes:**
- `linux/mconnect/src/actions/apps.rs`: now only `spawn_detached` + `lock_session`; removed `XDG_SETTINGS_TIMEOUT`, `validate_desktop_id`, `resolve_default_browser_desktop_id`, `launch_browser`, `launch_terminal`, and `test_validate_desktop_id`.
- `linux/mconnect/src/actions/obs.rs`: removed `NIRI_CMD_TIMEOUT`, `parse_niri_obs_window_id`, `run_niri_command_with_bin`, `spawn_obs_detached`, `toggle_obs_window`, and their 2 tests; dropped unused `Stdio`/`Command` imports.
- `linux/mconnect/src/actions/mod.rs` & `server/auth.rs`: removed the 3 action arms and `"app_launch"` from `CAPABILITIES`.
- Android `connection/DeckConnectionManager.kt`, `model/DeckTile.kt`, `ui/macro/DeckTileButton.kt`: removed `toggleObsWindow()`, legacy Browser/Terminal defaults (Lock now position 3), and `app_launch_` label trimming.
- `protocol/{v1,v2}.md`, `docs/{architecture,connectivity,daemon,limitations,security}.md`, `docs/features/{macro-tiles,obs-studio}.md`, `docs/dux-plugin.md`, `dux-plugin/{plugin.json,hyperafnan-mconnect.json}`, registry `plugins/hyperafnan-mconnect.json`: removed action/capability docs, removed `obs`/`flatpak`/`xdg-settings`/`gtk-launch` from `dependencies`, and removed "launch apps" from descriptions.

**Verified:**
- `cargo test --manifest-path linux/mconnect/Cargo.toml --locked --offline`: **180 passed, 0 failed, 1 ignored** (3 opener tests removed).
- `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked --offline`: succeeded (0 warnings).
- `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon --offline`: **BUILD SUCCESSFUL**.
- POC: no `Command::new("obs"|"flatpak"|"xdg-settings"|"gtk-launch")` remains; removed action identifiers absent from `linux/`, `android/`, `dux-plugin/`, `protocol/`, `docs/`; `system_lock` and `obs_toggle_record` still present.
- `qmllint`, `jq`, registry `python3 .github/generate.py --validate` (`Validation successful!`), `git diff --check` clean.

**Next Steps:**
1. Review/commit the uncommitted diffs in both repos.
2. Optional: rebuild/sign the Android release APK to ship the legacy `DeckTile`/`DeckConnectionManager` cleanup.

**Decisions & Rationales:**
- Removed the full `obs_toggle_window` chain (Niri focus + OBS/flatpak launch) because the v2 Android UI has no OBS card (and the legacy OBS UI is unused); OBS WebSocket control/state remains intact.
- Left legacy v1 Android screens (`DeckScreen.kt`, `ObsStudioCard.kt`, `ToolsAndDevicesTab.kt`) untouched; only unused command senders/default tiles were removed.
- Kept `niri` dependency because `discord.rs` still uses `niri msg windows` for Discord VC title detection.

**Known Issues & Blockers:**
- `cargo fmt --check` reports pre-existing formatting drift across untouched files (`audio_bridge.rs`, `server/tests.rs`, `tls.rs`, etc.); no repo-wide reformat was applied.

## 🧩 Session 2026-12-27 — Fixed Registry & DMS Plugin Review Findings

**Current State:**
- Addressed the four actionable findings from the MConnect plugin review in both working trees (`MConnect` and `dux-plugin-registry`); changes are uncommitted.
- Plugin metadata now declares every fixed binary the daemon invokes: the review's four (`pactl`, `pacat`, `parec`, `notify-send`) plus the follow-up audit findings (`wpctl`, `amixer`, `xclip`, `which`, `xdg-settings`, `gtk-launch`, `niri`, `obs`, `flatpak`), and tells users the plugin requires the separate `mconnect` daemon (installed from source until `v0.1.0`).
- Pairing countdown/expiry/success timers now live in `MConnectService` and countdown is computed from `pairingExpiresAt`, so closing/reopening the DMS popout no longer shows a fresh 60s countdown or resurrects an expired pairing.
- `ccDetailHeight`, `popoutWidth`, and `popoutHeight` are derived from `Theme.listItemHeight` / spacing tokens instead of hardcoded pixels.

**Recent Changes:**
- `dux-plugin-registry/plugins/hyperafnan-mconnect.json`, `dux-plugin/hyperafnan-mconnect.json`, `dux-plugin/plugin.json`, `docs/dux-plugin.md`: added `pactl`, `pacat`, `parec`, `notify-send` from the review, plus `wpctl` (`audio.rs`), `amixer` (`audio.rs` fallback), `xclip` (`clipboard.rs` X11 fallback), `which` (`clipboard.rs` probe), `xdg-settings` (`apps.rs`), `gtk-launch` (`apps.rs`), `niri` (`discord.rs`/`obs.rs`), `obs` and `flatpak` (`obs.rs` launch fallback) from the follow-up audit; appended the daemon/source-install requirement to `description` (all three manifests kept identical).
- `dux-plugin/services/MConnectService.qml`: added `pairingTimeoutSecs`, `pairingClockMs`, `readonly pairingRemainingSecs` (computed from `pairingExpiresAt`), `pairingCountdownTimer` (runs while `isPairing`, cancels at expiry), `pairingSuccessTimer` (1500 ms after `connected`), and `onIsPairingChanged`/`onConnectedChanged` handlers; `expires_at` now falls back to `now + pairingTimeoutSecs` if absent.
- `dux-plugin/components/PairingModal.qml`: removed local `remainingSecs`, `countdownTimer`, `Connections`, and `successTimer`; the label now reads `MConnectService.pairingRemainingSecs`.
- `dux-plugin/MConnectWidget.qml`: `ccDetailHeight: Theme.listItemHeight * 9 + Theme.spacingL`; `popoutWidth: Theme.listItemHeight * 7 + Theme.spacingXL`; `popoutHeight` uses `Theme.listItemHeight * 8 + Theme.spacingM` while pairing and `Theme.listItemHeight * 9 + Theme.spacingXL + Theme.spacingM` otherwise.
- `docs/dux-plugin.md`: synced sizing expressions, manifest/registry snippets, and PairingModal description.
- `HANDOFF.md`: this session entry.

**Verified (pre/post POC):**
- Metadata POC (scratchpad `poc-prefix.sh`): pre-fix all three manifests reported `MISSING: pactl/pacat/parec/notify-send` and missing daemon/source notes; post-fix all 13 reviewed/audited binaries (`pactl`, `pacat`, `parec`, `notify-send`, `wpctl`, `amixer`, `xclip`, `which`, `xdg-settings`, `gtk-launch`, `niri`, `obs`, `flatpak`) are present in all three manifests and both description notes matched.
- Subprocess audit: every literal `Command::new("...")` in `linux/mconnect/src` and every `run([...])` command in `dux-plugin/*.qml` is now covered by `dependencies`; only `kill` (base `util-linux`) and test-only `sleep` remain uncovered, plus user-chosen browser/terminal/locker targets (`BROWSER`/`TERMINAL`/candidate lists) and `loginctl`/`systemctl` covered by `systemd`.
- Pairing POC (`pairing-poc.qml`, run with `QT_QPA_PLATFORM=offscreen qml6`): pre-fix behavior (modal-local timer/remainingSecs) produced fresh 60s on reopen and left `isPairing` set past expiry while closed; post-fix model computed remaining from `pairingExpiresAt` (35s at t+25, 0 at expiry) and cleared `isPairing` via a service-level Qt timer with no modal loaded — exit 0; deliberately broken copy exited 1.
- Static POC: `PairingModal.qml` has no `remainingSecs`/`Timer`/`Connections` left; `MConnectWidget.qml` has no hardcoded `popoutWidth`/`popoutHeight`/`ccDetailHeight` values left.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml` → exit 0; `jq` validation passed for all three JSON files; registry `python3 .github/generate.py --validate` → `Validation successful!`; `git diff --check` clean in both repos.

**Next Steps:**
1. Review uncommitted diffs in both repos (`MConnect` and `dux-plugin-registry`) and commit/push when approved.
2. Optional live DMS check: point `~/.config/dms/plugins/mconnect` at `MConnect/dux-plugin`, reload, start pairing, close/reopen popout, and confirm the countdown matches `pairingExpiresAt` and expires cleanly.

**Decisions & Rationales:**
- Kept the existing registry dependency naming style (binary names as listed in the review) so the entry matches its other declared executables and DMS `PluginRanking.dependencyCommands` can probe them via `command -v`.
- Countdown is derived from daemon-issued `pairingExpiresAt` rather than a client-side counter, and all timers moved into the plugin singleton so DMS unloading popout content cannot lose them.
- Derived dimensions use `Theme.listItemHeight`/`Theme.spacing*` tokens preserving the prior approximate sizes (520/416/460/540 at default metrics).
- The overlap note (`dankKDEConnect`) and `AGENTS.md` note from the review require no code change: the description already states the plugin is for the author's own app/daemon and distinct from KDE Connect/Valent, and `AGENTS.md` is a contributor guide for this repo.

**Known Issues & Blockers:**
- Runtime DMS smoke test not run against this checkout: local `~/.config/dms/plugins/mconnect` symlink points at `/home/afnan/Projects/bhang-bhosda/dux-plugin`.
- Pending user review; nothing committed or pushed.

## 🔁 Session 2026-12-27 — Fixed `mconnect.service` Staying Stopped After Restart

**Current State:**
- Root cause: `~/.config/systemd/user/mconnect.service` was `disabled` (missing the `graphical-session.target.wants/mconnect.service` symlink), so after the 15:49 reboot the niri session never pulled it in and it stayed `inactive` (current-boot journal had zero mconnect starts). Manual `systemctl --user restart mconnect.service` itself worked normally.
- Live state fixed: ran `systemctl --user enable --now mconnect.service`; service is now `enabled` and `active (running)` and starts with `graphical-session.target` at login/reboot.
- `packaging/install.sh` fixed so installs no longer leave the service disabled.

**Recent Changes:**
- `packaging/install.sh`: `[5/5]` step now runs `systemctl --user daemon-reload` followed by `systemctl --user enable --now mconnect.service` (keeping the no-user-bus warning behavior); next-steps output updated.
- `docs/operations.md`: automatic install section notes the service is enabled and started so it auto-starts with `graphical-session.target` on login/reboot.
- Live system state: `systemctl --user enable --now mconnect.service` created `~/.config/systemd/user/graphical-session.target.wants/mconnect.service`.

**Verified (pre/post POC):**
- Pre-fix: `is-enabled` → `disabled` (rc 1), `is-active` → `inactive` (rc 3), wants symlink missing, `systemctl --user list-dependencies graphical-session.target` had no `mconnect`, current-boot journal had 0 mconnect start entries. Installer POC (scratch HOME + stub `systemctl`, `git show HEAD:packaging/install.sh`) logged only `systemctl --user daemon-reload` (no `enable`).
- Post-fix: `is-enabled` → `enabled`, `is-active` → `active`, symlink present, `graphical-session.target` dependency list includes `mconnect.service`, `mconnect devices --json` works. Restart test: `systemctl --user restart mconnect.service` logged `Stopping`/`Stopped`/`Started` with `MainPID 6999 → 7112`, still `active`/`enabled`. Post-fix installer POC logged `daemon-reload` + `enable --now mconnect.service`. `bash -n packaging/install.sh` and `git diff --check` clean.

**Next Steps:**
1. Review/commit the uncommitted `packaging/install.sh`, `docs/operations.md`, and `HANDOFF.md` changes.
2. Optional: verify autostart on the next real reboot (`systemctl --user status mconnect.service` should be `active (running)` after login).

**Decisions & Rationales:**
- Enabled the unit on the live machine instead of relying on `Restart=always`, which only recovers crashes while the unit is active and cannot start a disabled unit at boot.
- Made `install.sh` enable/start the unit so a reinstall/update cannot silently leave the daemon disabled; kept the graceful no-user-bus warning pattern.
- Left the AUR `mconnect-bin.install` hook as instructions only (standard Arch practice: packages must not enable per-user services).

**Known Issues & Blockers:**
- None. Note: paired Android devices were revoked before this session, so `mconnect devices --json` returns `[]` until re-paired.

## 🛠️ Session 2026-12-27 — Fixed All 12 High-Severity Audit Findings (`REPORT.md`)

**Current State:**
- Fixed and verified every High finding from `REPORT.md`: `CORE-01`, `AUDIO-01`–`AUDIO-05`, `FEAT-01`, `ACONN-04`, `AFEAT-01`, `AUI-01`, `AUI-02`, `AUI-03` (scope: High only; no Medium/Low/Info items fixed, no protocol changes, no new dependencies). Changes are uncommitted in the working tree.
- **Rust:** `cargo test --manifest-path linux/mconnect/Cargo.toml --locked --offline` → **183 passed, 0 failed, 1 ignored** (baseline 171 + 12 new regression tests); `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked --offline` → **0 warnings**.
- **Android:** `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon --offline` → **21 suites / 99 tests, 0 failures, 0 errors, 0 skipped** (baseline 17/69 + 30 new JVM tests).
- `REPORT.md` gained §1.2 “High-severity fix status” table; all affected `docs/*.md` updated.

**Recent Changes:**
- **Linux core (`CORE-01`)** — `linux/mconnect/src/server/{mod,session,tests}.rs`: recoverable `accept()` errors back off 25–500 ms and keep serving; TLS + WebSocket handshakes bounded at 10 s (`TLS_HANDSHAKE_TIMEOUT`, `WS_HANDSHAKE_TIMEOUT`); 64-permit pre-auth semaphore released on authentication or connection close. 5 regression tests; netns POC (`ulimit -n 48` fd flood + idle-handshake + cap) run pre- and post-fix. Docs: `docs/connectivity.md`, `docs/security.md`.
- **Linux audio (`AUDIO-01`–`AUDIO-05`)** — `linux/mconnect/src/actions/discord.rs`, `linux/mconnect/src/main.rs`: `stop_phone_mic()` gated on active/saved state, restores only a captured source, preserves user-changed default; `DiscordService::shutdown()` wired to SIGINT/SIGTERM before task aborts + `kill_on_drop` on `ffmpeg`/`pacat`; feeder timeout drops a frame and stays active, hard errors tear down/reap/restore/notify; recording chunks marked sent only after receiver acceptance with rollback; `recording_lifecycle` mutex serializes start/stop/switch and stop finalizes only its captured session. 5 tests; POCs `s1`/`s4`/`s6`/`s12` + daemon-shutdown POC. Docs: `docs/audio.md`, `docs/features/discord-recording.md`, `docs/operations.md`.
- **Linux features (`FEAT-01`)** — `linux/mconnect/src/actions/screen_share.rs`: inactive `screen_share_stop` returns `Screen sharing is not active` before touching ADB/events; active stop keeps existing scrcpy teardown + wireless ADB disable. 2 tests + fake-`adb` POC. Docs: `docs/daemon.md`, `docs/features/macro-tiles.md`.
- **Android (`ACONN-04`, `AFEAT-01`, `AUI-01`, `AUI-02`, `AUI-03`)** — `MainActivity.kt`, `session/DeckSession.kt`, `adb/TempDevModeController.kt`, new `adb/TempDevModeFeatures.kt`, new `connection/{LaunchPolicy,PairingExitPolicy,ScreenShareAdbPolicy}.kt`, `ui/ControlScreen.kt`, `screen/ScreenShareTileService.kt`, `widget/WidgetActionReceiver.kt`, `res/values/strings.xml`, 4 new test classes (30 tests): explicit confirmation dialog for screen share prerequisites; tile/widget never write settings; feature-scoped persisted prior-state records through `TempDevModeController` with restore on stop/explicit disconnect/controller disable/remote stop/cold start; wireless-ADB disclosure + restore; AUI-01 launch policy guard against Activity-recreation reconnect; AUI-02 SCAN exit policy that only disconnects a pairing-initiated connection via `session.disconnect()`. Post-fix static check `43 PASS / 0 FAIL` + state simulations. Docs: `docs/android-app.md`, `docs/security.md`.

**Verified:**
- Rust full suite + release build (0 warnings) after all Linux changes.
- Android full JVM unit-test suite after Android changes + the desktop-initiated screen-share stop hook in `DeckSession.kt` (21 suites / 99 tests, 0 failures).
- Pre-fix POCs reproduced each bug; post-fix POCs showed absence (netns fd flood/handshake/cap, fake-`pactl`/`pacat`/`ffmpeg`/`adb` shims, state sims/static checks). `git diff --check` clean.

**Next Steps:**
1. Review the uncommitted working-tree diff (no commits/pushes made).
2. Optional Android hardware follow-up: verify the confirmation dialog, `Settings.Global` writes/restores, tile/widget refusal, and Toast disclosure on a device.
3. Continue with Medium findings from `REPORT.md` (e.g. `AUDIO-06`, `AFEAT-02`, DMS-02) when ready.

**Decisions & Rationales:**
- Split work into 4 independent subagents by non-overlapping file ownership/root-cause clusters (Linux core, Linux audio, Linux features, Android) to avoid concurrent edits to `discord.rs`/`MainActivity.kt`/`DeckSession.kt`; all 12 High IDs covered.
- Android screen-share policy: confirm + restore (explicit dialog in-app; tile/widget refuse without writes; prior state persisted per feature; restore only what the feature enabled; user-owned/temp-dev-mode settings preserved; desktop-initiated stop also releases via `screen_share_state`).
- Added permanent regression tests alongside hermetic POC evidence; docs + `HANDOFF.md` + `REPORT.md` updated (audit narrative preserved, status section added).

**Known Issues & Blockers:**
- Android `Settings.Global` writes, Compose dialog rendering, tile/widget UX, and Toast disclosure are verified by JVM tests + deterministic simulations only; no device/emulator smoke test.
- Out-of-scope residual notes: `AUDIO-06` remains unfixed by design; `AUDIO-02` `kill -9`/power-loss crash recovery still relies on the documented manual playbook; `AUDIO-04` slow-receiver 64-slot broadcast lag still cannot retry after `RecvError::Lagged`; `FEAT-01` active stop still broadcasts `adb_wireless_set_enabled=false` daemon-wide (peer-addressed routing needs per-session senders); `CORE-01` genuinely fatal listener errors still stop the accept loop.
- POC artifacts live in the session scratchpad (session-scoped); commands/observed outputs and the fix-status table are embedded in `REPORT.md`.

## 🔎 Session 2026-12-27 — Full Codebase Weird-Bug & Edge-Case Audit (`REPORT.md`)

**Current State:**
- Completed a seven-module parallel audit of the whole codebase at `ed7c373`; full report written to [`REPORT.md`](REPORT.md) (6,724 lines) with a combined findings index, cross-module root-cause clusters, and the full per-module reports.
- **157 findings:** 12 High, 51 Medium, 79 Low, 15 Info, 0 Critical. Each finding includes file:line, full flow context, POC (reproduced / simulated / static-only) with commands and observed output, root cause, impact, and suggested fix.

**Recent Changes:**
- Added `REPORT.md` (untracked). No tracked source file was modified.

**Verified:**
- Baseline tests at audit time: Rust `cargo test --offline` → 171 passed / 0 failed / 1 ignored; Android → 17 suites / 69 tests / 0 failures; DMS `qmllint` baseline available.
- Audit POCs ran in isolation (netns, PATH shims, fake HOME, off-device Kotlin/Java/Python simulations); no stray POC processes remain.

**Next Steps:**
1. Triage the 12 High findings first, starting with the screen-share/ADB settings cluster (`ACONN-04`, `AFEAT-01`, `AUI-03`, `FEAT-01`, `DMS-02`) and the WebSocket accept-loop DoS (`CORE-01`).
2. Address the recording / phone-mic state-restoration cluster (`AUDIO-01`–`AUDIO-05`, `AUDIO-07`, `AUDIO-09`; `DMS-01`).
3. Work through the Medium findings per module; decide which Low/Info items to accept as intentional or document.

**Decisions & Rationales:**
- Split the codebase into 7 modules (Linux core, Linux audio, Linux features, Android connection, Android features, Android UI, DMS/packaging/protocol) and audited each with an independent agent.
- Every finding is labelled reproduced / simulated / static-only with exact artifact paths; static-only findings include concrete code paths and reasons execution was skipped.

**Known Issues & Blockers:**
- POC artifacts live in the session scratchpad (session-scoped); commands, observed outputs, and findings are embedded in `REPORT.md` to remain durable.
- Android device-only paths and DMS/Quickshell headless paths are static/simulated as documented per module.

## 🔧 Session 2026-12-27 — Addressed External Review Findings (uncommitted)

**Current State:**
- All findings from the latest MConnect footprint review are addressed in the working trees of `MConnect` and `dux-plugin-registry`; changes are uncommitted.
- Recording no longer unmutes the user's default sink/source, phone-mic stop restores the pre-start default source, DMS bar icons/text follow `barConfig` scale settings, and plugin metadata reflects LAN behavior, paired-phone actions, and full dependencies.

**Recent Changes:**
- `linux/mconnect/src/actions/discord.rs`: removed both mute calls from `ensure_audio_devices()`; added `previous_default_source: Mutex<Option<String>>` to `DiscordService`, a `get_default_source()` helper, save on `start_phone_mic()`, and restore-with-fallback on `stop_phone_mic()`.
- `dux-plugin/MConnectWidget.qml`: passed `barConfig.maximizeWidgetIcons`/`iconScale` to `Theme.barIconSize` calls (ternary), used `root.iconSize` for the -4 icon, passed `barConfig.fontScale`/`maximizeWidgetText` to `Theme.barTextSize`, removed the no-op `showCloseButton: true`.
- `dux-plugin/{plugin.json,hyperafnan-mconnect.json}` and registry `plugins/hyperafnan-mconnect.json`: expanded description (own app/daemon distinction, LAN listen/broadcast, paired-phone app launch/session lock/process kill/OBS control) and dependencies (`ffmpeg`, `v4l2loopback`, `scrcpy`, `adb`, `wl-clipboard`).
- `docs/audio.md` and `docs/dux-plugin.md`: synced recording/phone-mic behavior and manifest/registry snippets.

**Verified:**
- `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **171 passed, 0 failed, 1 ignored**.
- `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: succeeded, 0 warnings.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0.
- `jq .` passed for all three JSON files; registry `python3 .github/generate.py --validate`: `Validation successful!`; `git diff --check` clean in both repos.

**Next Steps:**
1. Review uncommitted diffs in both repos.
2. Optional live checks: mute default sink/source then `mconnect toggle record`; note default source, toggle phone mic on/off, confirm restoration; reload DMS plugin and verify non-default `iconScale`/`fontScale`.
3. Commit and push when approved.

**Decisions & Rationales:**
- Used ternary `root.barConfig ? root.barConfig.x : undefined` instead of optional chaining (`?.`) because the installed `qmllint` exits 255 silently on `?.` in `MConnectWidget.qml`; `Theme.barIconSize`/`barTextSize` already default `undefined` arguments.
- Used `root.iconSize` for the -4 icon call because `PluginComponent.iconSize` is exactly `Theme.barIconSize(barThickness, -4, barConfig?.maximizeWidgetIcons, barConfig?.iconScale)`.
- Restoration checks `pactl set-default-source` success and falls back to the detected physical microphone only when the saved source is unavailable.

**Known Issues & Blockers:**
- Pending user review; live PipeWire/DMS smoke tests were not run this session.

## ♿ Session 2026-12-27 — Accessibility and Layout Fixes (uncommitted)

**Current State:**
- Popout scrolls inside a 420px-wide window; cards and rows use DMS accessibility metrics; fixed 20px badges are replaced by `DBadge`; DActionButtons expose 48px hit areas with tooltips; text sizes are at least `Theme.fontSizeSmall`; long text elides; option rows wrap; bar toggle buttons are keyboard/screen-reader accessible; QR spinner respects `Theme.reduceMotion`. Changes uncommitted.

**Recent Changes:**
- `dux-plugin/MConnectWidget.qml`: `popoutWidth: 420`; popout content wrapped in clipped `DFlickable` sized from `root.popoutHeight - popout.headerHeight - popout.detailsHeight - Theme.spacingXL`; `BarToggleButton` adds `activeFocusOnTab`, focus border, `Accessible.role/name/description/onPressAction` and Return/Enter/Space handling.
- `dux-plugin/components/HardwareStatusCard.qml`: row height formula (`max(buttonHeightS + spacingM*2, listItemHeight + densityStepM)` = 64 default), card padding 16, row horizontal padding 16, nested vertical padding 12, DButton height `Theme.buttonHeightS`, `DBadge` status pills, `Flow` wrapping option/preset rows, 48px DActionButton for screen options, all sub-12px text moved to `Theme.fontSizeSmall`, row labels elide.
- `dux-plugin/components/{DeviceHeader,PendingPairingCard,PairedDevicesSheet,PairingModal,ErrorBanner}.qml`: card padding 16; DeviceHeader subtitle and device fingerprint get `Layout.fillWidth` + elide; two-line device rows use `listItemTwoLineHeight` (72 default); all DActionButtons use `Theme.minimumTouchTargetSize`, `stateLayerInset`, `iconSize`, and descriptive `tooltipText`; DButtons use `Theme.buttonHeightS`; PairingModal QR spinner is gated on `!Theme.reduceMotion`; error body uses `Theme.fontSizeSmall`.

**Verified:**
- Static audit: no `fontSizeSmall -`, `badgeHeight`, `badgePadding`, `buttonHeight: Theme.buttonHeightXS`, or `buttonSize: Theme.iconSize` in components; every DActionButton has a tooltip; popout content is inside a clipped DFlickable.
- Verified DMS tokens/components exist: `Theme.minimumTouchTargetSize`, `Theme.iconButtonSize`, `Theme.buttonHeightS`, `Theme.listItemHeight`, `Theme.listItemTwoLineHeight`, `Theme.densityStepM`, and `DBadge` from `qs.DCommon.Widgets`.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0; `jq` JSON validation passed; registry `generate.py --validate`: Validation successful; `git diff --check` passed in both repos.
- Runtime DMS smoke not run: local `~/.config/dms/plugins/mconnect` symlink points at `/home/afnan/Projects/bhang-bhosda/dux-plugin`, so this checkout was not loaded by DMS.

**Next Steps:**
1. Review uncommitted working-tree diffs in both repos.
2. Test in DMS at 768p height, `fontScale` 1.5+, multiple paired devices, expanded Screen Share options, Tab/Enter keyboard navigation, screen-reader names and reduced-motion mode.

**Decisions & Rationales:**
- Adopted DMS metrics (`minimumTouchTargetSize` 48, `buttonHeightS` 40, `listItemHeight` 56, `listItemTwoLineHeight` 72, spacingL 16/spacingM 12) instead of ad-hoc sizing.
- Used `stateLayerInset: Theme.spacingS` on DActionButton so the 48px hit area keeps a compact visual hover circle.
- Used `Flow` for option/preset rows to avoid clipping at larger font scales and narrower widths.
- Used `DBadge` for dynamic text-metric height and `Accessible.StaticText` semantics.

**Known Issues & Blockers:**
- Pending user visual/keyboard review; runtime DMS smoke not run against this checkout.

## 🎨 Session 2026-12-27 — Redesigned MConnect Popout/Control Center Theme Colors (uncommitted)

**Current State:**
- Popout and Control Center detail components now follow theme surface, button and selection roles instead of fixed success/error traffic-light fills. Bar pill remains on widget color tokens. Changes uncommitted.

**Recent Changes:**
- `dux-plugin/components/{DeviceHeader,ErrorBanner,HardwareStatusCard,PairedDevicesSheet,PairingModal,PendingPairingCard}.qml`: moved cards to `Theme.foregroundColor(Theme.cardSurface, ...)` + `Theme.outlineMedium`; rows/chips to `chipSurface`/`chipSurfaceNested`; removed `Theme.success` and custom success/error/warning row fills; mapped active states to `primary`/`primaryContainer`/`onPrimaryContainer`/`accentOnPrimaryContainer`, warnings to `warning`/`warningHover`, errors/danger to `error`/`errorHover`/`errorContainer`/`onErrorContainer`.
- Replaced hand-rolled buttons/chips with `DButton` (filled/tonal/outlined, `danger` on recording Stop) and `DActionButton` (refresh, delete, close, restart, screen tune); option/preset chips use `DButton` tonal/outlined; pairing modal Cancel DButton outlined; pairing prompt Accept filled / Reject outlined.
- Removed obsolete custom sizing properties (`actionHeight`, `actionPadding`, `compactPadding`) where buttons now use Theme button height tokens.

**Verified:**
- Static grep: no `Theme.success`, `#ffffff`, or `withAlpha(Theme.success/error/warning/primary/surface)` remains in `dux-plugin/components`; remaining `withAlpha` uses are only widget-token hovers/alpha in `MConnectWidget.qml`.
- Verified DMS 2.3-beta defines `cardSurface`, `chipSurface`, `chipSurfaceNested`, `primaryContainer`, `onPrimaryContainer`, `accentOnPrimaryContainer`, `errorContainer`, `onErrorContainer`, `warningHover`, `errorHover`, `primaryHover`, `outlineMedium`, `foregroundColor`, `isFloatingWindow`; `DButton`, `DActionButton`, `StateLayer` exist in `qs.DCommon.Widgets`.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0; `jq` JSON validation passed; registry `generate.py --validate`: Validation successful; `git diff --check` passed in both repos.
- Runtime DMS smoke not run: local `~/.config/dms/plugins/mconnect` symlink points at `/home/afnan/Projects/bhang-bhosda/dux-plugin`, so this checkout was not loaded by DMS.

**Next Steps:**
1. Review uncommitted diffs in both repos.
2. Test in DMS against light/dark/custom themes and surface/button settings (point symlink at MConnect/dux-plugin first).

**Decisions & Rationales:**
- Removed `Theme.success` entirely because it resolves to fixed `#4CAF50` rather than theme JSON.
- Used `cardSurface`/`chipSurface`/`chipSurfaceNested` with `foregroundColor` to honor surface overrides and popup opacity.
- Kept warning/error only for real alert states: pairing attention, busy/awaiting, errors, recording danger, destructive delete/revoke.
- Used DButton/DActionButton to inherit button color mode, hover/press/disabled state layers, and contrast roles.

**Known Issues & Blockers:**
- Pending user visual review; runtime DMS smoke not run.

## 🎨 Session 2026-12-27 — Aligned Bar Widget Colors with User Widget Settings (uncommitted)

**Current State:**
- Bar pill icons, status dots, active toggle buttons and device label now follow DMS Widget colors settings via widget tokens. DMS minimum raised to >=2.2.0 for active widget tokens. Changes left uncommitted.

**Recent Changes:**
- `dux-plugin/MConnectWidget.qml`: replaced `Theme.success` in bar pill/BarToggleButton on-states with `Theme.widgetActiveIconColor`; connected device label uses `Theme.widgetActiveTextColor`; kept `Theme.warning` for pairing attention and `Theme.error` for CLI errors/recording danger.
- `dux-plugin/{plugin.json,hyperafnan-mconnect.json}`, registry `plugins/hyperafnan-mconnect.json`, `dux-plugin/README.md`, `docs/dux-plugin.md`: bumped `requires_dms` from `>=2.0.0` to `>=2.2.0` because widget active color tokens are DMS 2.2+.

**Verified:**
- DMS `Theme.qml` defines `widgetActiveIconColor` and `widgetActiveTextColor`; `MConnectWidget.qml` has no `Theme.success` left.
- `jq .` validated all three JSON files; registry `generate.py --validate`: Validation successful.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0.
- `git diff --check` passed in both repos.
- Runtime DMS smoke not run because local symlink points to `/home/afnan/Projects/bhang-bhosda/dux-plugin` and reports disabled.

**Next Steps:**
1. Review uncommitted working-tree diffs in both repos.
2. Reload/test in DMS if desired (point symlink at MConnect/dux-plugin first), then approve committing/pushing.

**Decisions & Rationales:**
- Raised requires_dms to >=2.2.0 instead of using an active-token fallback, per the DMS plugin guide for the 2.2 widget active tokens.
- Kept warning/error for alerts per the DMS widget color guidance.

**Known Issues & Blockers:**
- Pending user review; runtime DMS smoke test not run against this checkout.

## 🛠️ Session 2026-12-27 — Fixed DMS Plugin Review Findings (uncommitted)

**Current State:**
- All findings from the MConnect DMS plugin review are addressed in `/home/afnan/Projects/MConnect/dux-plugin` and `/home/afnan/Projects/dux-plugin-registry/plugins/hyperafnan-mconnect.json`.
- Changes are left in the working trees, uncommitted, for user review.

**Recent Changes:**
- `dux-plugin/components/HardwareStatusCard.qml`: removed unsupported `inputMethodHints` from `DTextField` (the blocker that aborted HardwareStatusCard creation), added `recordingHover` MouseArea and `hoverArea` for the recording-row tooltip, and replaced fixed row/badge/action sizes and text padding with `Theme`-derived properties.
- `dux-plugin/components/PairingModal.qml`: replaced hardcoded `#ffffff` with `Theme.surface`; replaced fixed QR, close, dot and cancel geometry with `Theme`-derived sizes.
- `dux-plugin/{MConnectWidget.qml,components/{DeviceHeader,ErrorBanner,PairedDevicesSheet,PendingPairingCard}.qml}`: replaced remaining fixed dot, icon, box, button and row sizes and the top margin with `Theme` tokens; border widths, fallback widths and popup/CC dimensions remain intentional.
- `dux-plugin/{plugin.json,hyperafnan-mconnect.json}` and registry `plugins/hyperafnan-mconnect.json`: added `requires_dms: ">=2.0.0"` to the registry entry (mirrored in source), added `"systemd"` to `dependencies` (code runs `systemctl --user restart mconnect.service`), and updated the description consistently across all three files.
- `dux-plugin/README.md`: documented that MConnect pairs with its own Android app and daemon and is distinct from KDE Connect/Valent plugins such as Phone Connect.
- `docs/dux-plugin.md`: synced the manifest/registry snippets and removed stale `1500ms` Timer fallback references.

**Verified:**
- `jq .` validation passed for `dux-plugin/plugin.json`, `dux-plugin/hyperafnan-mconnect.json` and `dux-plugin-registry/plugins/hyperafnan-mconnect.json`.
- `python3 .github/generate.py --validate` in `dux-plugin-registry`: `Validation successful!`.
- `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: exit 0.
- Static scan: no `inputMethodHints` or `#ffffff` remains; remaining numeric dimensions are only 1px borders, 340 fallback widths and `radius: width / 2`.
- `git diff --check` passed in both repos.
- Runtime DMS smoke was not run because the local `~/.config/dms/plugins/mconnect` symlink points at `/home/afnan/Projects/bhang-bhosda/dux-plugin` and reports `disabled`.

**Next Steps:**
1. Review the uncommitted working-tree diffs in both repos.
2. Reload/test in DMS if desired (point the plugin symlink at `MConnect/dux-plugin` first), then approve committing/pushing.

**Decisions & Rationales:**
- Removed `inputMethodHints` instead of replacing it because `DTextField` exposes no such property and the service/button already enforce six digits.
- Used only existing documented `Theme` spacing/font/icon tokens and `Theme.fieldHeight` for geometry, keeping `requires_dms >=2.0.0`.
- Kept border widths, fallback widths and popup/CC dimensions fixed because no Theme token exists for them.
- Did not commit or push per user request.

**Known Issues & Blockers:**
- Pending user review; runtime DMS smoke test not run against this checkout.

## 🔎 Session 2026-12-27 — Reviewed DMS Registry PR #1352

**Current State:**
- DMS v2.2.1 reports MConnect as disabled on the final status check (an earlier check reported loaded). Review verdict for registry PR #1352 is needs-changes.
- No plugin source or registry files were changed; `SECURITY-REVIEW.md` records the findings.

**Recent Changes:**
- Reviewed the registry entry, PR body, plugin manifest, README, and all files under `dux-plugin/`.
- Confirmed two issues: the registry entry omits `requires_dms: ">=2.0.0"` despite the plugin manifest declaring it, and `PairingModal.qml` uses a hardcoded white background.
- Added `SECURITY-REVIEW.md` with the verdict, footprint, all issues and notes, and review limitations.

**Next Steps:**
1. Address the registry `requires_dms` omission and the QR panel's hardcoded color before merging PR #1352.
2. Consider the non-blocking description, overlap, and fixed-geometry notes documented in the report.

**Decisions & Rationales:**
- Classified the missing registry minimum and hardcoded UI color as issues under the supplied review criteria.
- Confirmed commands are launched as argument arrays rather than shell strings; plugin actions use the `mconnect` CLI and `systemctl --user`.

**Known Issues & Blockers:**
- The registry checkout has no `review/CONTEXT.md` or `review/dms` snapshot. The open PR body was checked remotely; component/API availability could not be independently checked against the missing DMS source snapshot.
- DMS plugin status differed between checks (`loaded`, then `disabled`); pairing and device control were not smoke-tested during this review.

## 🎛️ Session 2026-12-27 — Implemented DMS Plugin Review Fixes

**Current State:**
- DMS plugin reload succeeds and reports `loaded`; registry metadata parses and includes the DMS minimum version and reviewed features.
- Changes are intended for user review in a local commit; they have not been pushed.

**Recent Changes:**
- `dux-plugin/services/MConnectService.qml`: removed the always-running 1.5-second state poll; state reloads through `FileView.watchChanges`.
- `dux-plugin/MConnectWidget.qml` and `dux-plugin/components/PairingModal.qml`: apply hide-setting changes immediately, gate the QR animation to active pairing, replace raw `ScrollView`/`ToolTip` with `DFlickable`/`DTooltipHost`, and clarify both recording tooltips.
- `dux-plugin/components/PendingPairingCard.qml` and `dux-plugin/components/HardwareStatusCard.qml`: read pending IP from `ip`, use `DTextField`, and clarify desktop-audio recording to phone.
- `dux-plugin/components/{DeviceHeader,ErrorBanner,PairedDevicesSheet,PairingModal,PendingPairingCard,HardwareStatusCard}.qml`: use DMS spacing, corner-radius, and icon-size tokens for applicable values; circular indicators retain geometry-based radii.
- `dux-plugin/hyperafnan-mconnect.json`: add `requires_dms` and expand the feature description.
- `dux-plugin/README.md`: document the reviewed feature set, event-driven state updates, and source-install link for the daemon.

**Verified:**
- `dms ipc call plugins reload mconnect`: `PLUGIN_RELOAD_SUCCESS: mconnect` (repeated after final QML changes).
- `dms ipc call plugins status mconnect`: `loaded`.
- `jq` metadata validation passed; stale-reference scan found no polling timer, old recording labels, raw `ScrollView`/`ToolTip`, incorrect `client_ip`, or numeric radius/spacing/icon-size values.
- `git diff --check` passed. Interactive device pairing/recording behavior was not separately smoke-tested.

**Next Steps:**
1. Review the local commit. Do not push until review is complete and explicitly requested.

**Decisions & Rationales:**
- No daemon or protocol changes were required: the daemon already publishes `pending_pairing.ip`.
- Used `Theme.spacing*`, `Theme.cornerRadius`, and `Theme.iconSize*` tokens, retaining proportional radii for circular indicators.

**Known Issues & Blockers:**
- No known blockers. Interactive pairing and recording flows were not live-tested in this session.

## 🖼️ Session 2026-12-27 (98) [05:07 IST] — Implemented & Live Smoke-Tested Issue #96: Clipboard Image Sync

**Current State:**
- Implemented full end-to-end **bidirectional clipboard image synchronization** for [Issue #96](https://github.com/HyperAfnan/Mconnect/issues/96) per locked [clipboard_images_implementation_plan.md](file:///home/afnan/.gemini/antigravity/brain/1dc5c162-d266-4958-a5ca-d7f38351fff1/clipboard_images_implementation_plan.md):
  - **Protocol (`protocol/v1.md` §8 & §12.4, `protocol/v2.md`):** Added `0x04` binary chunk frames (`[0x04][16B UUID][u32 BE seq][<= 32 KiB]`), `clipboard_image_offer` / `clipboard_image_abort` / `clipboard_image_ack`, `clipboard_get` image response, and `"clipboard_images"` capability. `1.25 MiB` text limit, `64 KiB` pre-auth limit, and `4,096` B audio binary cap remain intact.
  - **Linux (`linux/mconnect/`):**
    - `Cargo.toml`: enabled `["png", "jpeg", "webp", "gif"]` on existing `image = "0.25"` (zero new crates).
    - `src/config.rs`: added `sync_images = true`, `max_image_size_bytes = 10 MiB`, `max_raw_image_size_bytes = 50 MiB` to `[clipboard]`.
    - `src/actions/clipboard_image.rs` (new): MIME allowlist (`image/png`, `image/jpeg`, `image/webp`, `image/gif`; rejects SVG), magic-byte validation, FIFO MIME picker (sensitive check across all lines first), lossless pass-through `<= 10 MiB` & pure-Rust `JpegEncoder` compression ladder `> 10 MiB`, `0x04` encode/decode, `InboundImageTransfer` (`0700`/`0600` temp files, incremental SHA-256, `15 s` timeout, drop cleanup), and framed UDS IPC helpers (`[kind: u8][mime_len: u16 BE][mime][payload]`).
    - `src/actions/clipboard.rs`: framed `mconnect-clipboard.sock`, `clip-hook` FIFO selection + `CLIPBOARD_STATE` check + compression in short-lived hook process, `kill_on_drop(true)` on `wl-paste --watch`, SHA-256 echo suppression, zero-copy `Stdio::from(file)` `wl-copy --type <mime>` setter, per-session bounded `clipboard_rx` (`8 * 32 KiB`), and `clipboard_get` image streaming solely to the requesting session.
    - `src/server/{auth,session}.rs` & `src/main.rs`: advertised `"clipboard_images"`, routed `0x04` before `4,096` B audio cap, used `tokio::select! { biased; ... }` prioritizing `audio_rx` and `ws.next()` ahead of `clipboard_rx`, wired `clipboard_image_*` commands, and cleaned up partial/temp files on disconnect.
  - **Android (`android/app/src/`):**
    - `AndroidManifest.xml` & `res/xml/file_paths.xml`: registered non-exported `FileProvider` (`${applicationId}.fileprovider`) over `cacheDir/clipboard_images/`.
    - `model/Protocol.kt`: added `ClipboardImageOfferData`, `ClipboardImageAbortData`, `ClipboardImageAckData`, and image fields on `ClipboardGetResult`.
    - `clipboard/ClipboardImageTransfer.kt` (new): `0x04` codec, allowlist + magic bytes, `InboundImageSession` (SHA-256 verified, injectable clock for JVM tests), `BitmapFactory` + `WEBP_LOSSY`/`WEBP` compression `> 10 MiB` (`50 MiB` raw safety cap), and `clearCache()`.
    - `clipboard/ClipboardSyncManager.kt`: `EchoDigestTracker` (SHA-256, `3000 ms` TTL), FIFO MIME reading with `item.uri` + `SecurityException` handling, capability guard, `onDisconnect()` wipe-on-disconnect, and `syncImages` preference.
    - `connection/{ConnectionMessageRouter,DeckConnectionManager}.kt`, `session/DeckSession.kt`, `MainActivity.kt`: wired `0x04` binary frames, `clipboard_image_*` events/commands, `clipboard_get` image pull, and `onDisconnectCleanupListener`.
    - `ui/{ControlScreen,SettingsScreen}.kt`: downsampled thumbnail preview (`inSampleSize`) + MIME/size label + tap-to-copy on `ClipboardSummaryCard`, and **Sync images** toggle under `Settings → Clipboard`.
    - `test/java/dev/desx/clipboard/ClipboardImageTransferTest.kt` (new): 5 JVM unit tests.
  - **Docs:** Updated `docs/features/clipboard.md`.
- **Verified (builds & unit tests):**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **171 passed, 0 failed, 1 ignored** (`3.20s`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`39.81s`; rebuilt after `wl-paste --watch` deadlock fix in `29.36s`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 47s** (69 tests passed, R8, `lintVitalRelease`, `app-release-unsigned.apk`).
- **Live dual-device smoke test (`archlinux` `MainPID=346447`, `realme RMX3868` `lastUpdateTime=05:01:49`, `samsung SM-X200` `lastUpdateTime=05:01:50`, `targetSdk=36`):**
  - **Bug caught & fixed during live test (`actions/clipboard.rs`):** `wl-paste --watch` deadlocked on images `> 64 KiB` (`3.76 MiB` PNG) because `wl-paste --watch` blocked writing the child's stdin pipe while `clip-hook` spawned `wl-paste --type <mime>`. Fixed with `release_watcher_stdin()` (`dup2(/dev/null, 0)`) and `read_wayland_text_bytes()`/`read_wayland_image_bytes()`, dropping hook latency to **4–11 ms**!
  - **PC → Phone full stress sequence:** `text` (`10 B`) → `102 KB` lossless PNG (`4` chunks) → `3.76 MiB` lossless PNG (`121` chunks) → **`11.33 MiB` noisy PNG auto-compressed to `5.97 MiB` JPEG (`191` chunks)** → `text` (`12 B`). All 5 applied on Android with echo suppression and zero crashes/exceptions.
  - **Phone → PC round-trip (`RMX3868` → `archlinux`):** Cleared desktop clipboard, tapped `Send clipboard` on `RMX3868` → daemon accepted `4` chunks, applied `wl-copy --type image/png` in **31 ms**, and `wl-paste --type image/png | sha256sum` matched byte-for-byte (`c00b7507f1acbc92abf86f702101657aa0f6fe6f76aa8b72cdd2eccb74543cf3`).
  - **Isolated `Pull` (`clipboard_get`):** Verified on `RMX3868` (`Applied desktop clipboard image (image/png, 104739 bytes)` + echo suppressed).
  - **Wipe on disconnect:** Stopping daemon logged `Cleared clipboard image cache on disconnect` on **both** devices and cleared `ControlScreen`'s card to `No synced clipboard items yet`.
  - **UI screenshots verified:** `ControlScreen` lavender thumbnail preview (`PNG · 102 KB`, `From PC · just now`, Android 16 system clipboard chip) and `Settings → Clipboard` (**Sync images** toggle ON, `Lossless up to 10 MB, compressed above`).
  - **Runtime hygiene:** `/run/user/1000/mconnect-clipboard/` is `0700` and completely empty; final daemon RSS **`16.4 MiB`** (`16,840 KiB`, `< 20 MB` target); zero `FATAL EXCEPTION` / `KeyStoreException` / `CorruptionException` / `SecurityException` in `logcat`.

**Recent Changes:**
- Modified: `protocol/{v1,v2}.md`, `linux/mconnect/Cargo.toml`, `linux/mconnect/src/{config,main}.rs`, `linux/mconnect/src/actions/{mod,clipboard}.rs`, `linux/mconnect/src/server/{auth,session}.rs`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/java/dev/desx/{MainActivity.kt,model/Protocol.kt,clipboard/ClipboardSyncManager.kt,connection/ConnectionMessageRouter.kt,connection/DeckConnectionManager.kt,session/DeckSession.kt,ui/ControlScreen.kt,ui/SettingsScreen.kt}`, `docs/features/clipboard.md`.
- Added: `linux/mconnect/src/actions/clipboard_image.rs`, `android/app/src/main/res/xml/file_paths.xml`, `android/app/src/main/java/dev/desx/clipboard/ClipboardImageTransfer.kt`, `android/app/src/test/java/dev/desx/clipboard/ClipboardImageTransferTest.kt`.

**Next Steps:**
1. Commit and push cleanly when ready (closes `#96`).
2. Optional: test copying an image during live Audio Bridge streaming to confirm zero audible stutter in real-world listening.

**Decisions & Rationales:**
- Kept `1.25 MiB` text / `64 KiB` pre-auth / `4 KiB` audio limits intact by using chunked `0x04` binary frames (`32 KiB`).
- Enforced FIFO MIME selection (no cross-type priority), wipe-on-disconnect image cache on Android, and lossless pass-through `<= 10 MiB` with auto-compression above `10 MiB` (`50 MiB` raw safety cap).
- Used pure-Rust `JpegEncoder` inside short-lived `clip-hook` because `image 0.25.10`'s `WebPEncoder` is lossless-only.
- Redirected `clip-hook` fd 0 to `/dev/null` on entry (`release_watcher_stdin()`) to eliminate the `wl-paste --watch` circular pipe deadlock on payloads `> 64 KiB`.

**Known Issues & Blockers:**
- None! All live smoke tests passed on `archlinux`, `realme RMX3868`, and `samsung SM-X200`.

## 🛡️ Session 2026-12-27 (97) [04:01 IST] — Implemented Issue #97: Temporary Developer Mode (`area:android`)

**Current State:**
- Implemented **Temporary developer mode** (Issue `#97`) purely on Android (zero Linux daemon / `protocol/v2.md` changes):
  - `android/app/src/main/java/dev/desx/adb/WirelessAdbManager.kt`: extracted `readGlobalFlag`/`writeGlobalFlag` helpers; added `SETTING_DEVELOPMENT_ENABLED`, `SETTING_ADB_ENABLED`, `isDeveloperOptionsEnabled()`, `setDeveloperOptionsEnabled()`, `isUsbDebuggingEnabled()`, and `setUsbDebuggingEnabled()`.
  - `android/app/src/main/java/dev/desx/adb/TempDevModeController.kt`: new testable controller (`DevSettingsGateway`, `TempDevModeStore`, `TempDevModeScheduler`, `AndroidDevSettingsGateway`, `SharedPrefsTempDevModeStore`).
    - Enables `development_settings_enabled=1` on `CONNECTED`, restores `adb_enabled=1` only if USB Debugging was active prior to disable (`restoreUsbDebugging`).
    - Disables `adb_wifi_enabled`, `adb_enabled`, and `development_settings_enabled` immediately on explicit user disconnect, cold-start reconcile when disconnected, or toggling the setting ON while disconnected.
    - Uses a **30-second debounce** (`DEFAULT_DISCONNECT_DEBOUNCE_MS = 30_000L`) on unexpected disconnects (`RECONNECTING` / `DISCONNECTED` / `AUTH_FAILED`) and cancels immediately on reconnect or toggle OFF.
    - Reports wireless ADB disabled (`adb_wireless_report`) when disabling while still connected so daemon `mconnect-state.json` stays accurate.
  - `android/app/src/main/java/dev/desx/session/DeckSession.kt`: owns `tempDevModeController`, reconciles on init, observes `connectionManager.status`, hooks `onUserDisconnect()` before `connectionManager.disconnect()`, ensures `development_settings_enabled=1` before enabling Wireless Debugging, and replaces fixed `delay(350)` with `awaitWirelessDebuggingEnabled()` (200ms poll, 2s timeout) for One UI 6.1 lag.
  - `android/app/src/main/java/dev/desx/ui/SettingsScreen.kt` & `MainActivity.kt`: added `Temporary developer mode` toggle under **Wireless debugging** with permission-missing feedback and Realme/OPPO/OnePlus one-time manual note for **Disable permission monitoring**.
  - `android/app/src/test/java/dev/desx/adb/TempDevModeControllerTest.kt`: added **8** deterministic unit tests (connect/user-disconnect, One UI `adb_enabled` clear+restore, preserves `adb_enabled=0`, 30s debounce + cancel on reconnect, cold-start reconcile, toggle ON while disconnected, toggle OFF leaves device untouched, missing permission no-op).
- **Live hardware feasibility findings:**
  - **`realme RMX3868` (Android 16 / SDK 36, Realme UI `V16.0.0`):** `WRITE_SECURE_SETTINGS: granted=true`, `development_settings_enabled=0` immediately killed Wireless ADB. `persist.sys.permission.enable` (`false`, SELinux `u:object_r:system_prop:s0`) cannot be written even by `adb shell` (`setprop` exit `1`), so "Disable permission monitoring" remains a one-time manual toggle (root-only).
  - **`samsung SM-X200` (Android 14 / SDK 34, One UI `6.1`):** Standalone `dev.desx.devmodetest` (`targetSdk=36`, `WRITE_SECURE_SETTINGS`) verified full app-side `dev 1 → 0 → 1` and `adb 0 → 1` round-trip with automatic USB ADB reconnect and `WRITE_SECURE_SETTINGS` surviving `dev=0`. Confirmed One UI clears `adb_enabled=0` on `dev=0` and does NOT auto-restore it on `dev=1` (fixed by `restoreUsbDebugging`), and lags >1s flipping `adb_wifi_enabled=1` (fixed by `awaitWirelessDebuggingEnabled()`). Test APK uninstalled and tablet restored to `dev=1 adb=1 adb_wifi=0`.
- **Live dual-device smoke test (`dev.desx.smoketest`, `targetSdk=36`, `WRITE_SECURE_SETTINGS`):**
  - **Passed on BOTH `RMX3868` (Android 16 / Realme UI `V16.0.0`) and `SM-X200` (Android 14 / One UI `6.1`):**
    - Full `TempDevModeController` cycle (`dev=1, adb=1 → dev=0, adb=0, adb_wifi=0 → dev=1, adb=1`) succeeded from an unprivileged app UID and auto-reconnected USB ADB on both devices (`transport_id:6`, `transport_id:4`).
    - `WRITE_SECURE_SETTINGS` stayed `granted=true` across `dev=0` on both devices.
    - On **`RMX3868`**: `persist.sys.permission.enable` stayed **`false`** through the entire off/on cycle **and** is **readable** by an unprivileged app via `SystemProperties.get(...)` (only writing is SELinux-blocked).
  - **Gotcha caught (async `adb_wifi_enabled` race):** `Settings.Global.putInt("adb_wifi_enabled", 1)` reads back `1` in `1–2 ms` while `AdbDebuggingManager` processes it asynchronously (~0.5–2 s later). Rapid `1 → 0` bursts left `adb_wifi=1` momentarily on both `RMX3868` (host check after `8_FINAL: adb_wifi=0`) and `SM-X200` (`6_AFTER_RESTORE: adb_wifi=1`). Follow-up recommended: keep a minimum `delay(500)` floor inside `DeckSession.awaitWirelessDebuggingEnabled()` rather than returning at `1–2 ms`.
  - **Post-smoke-test fixes applied:**
    - `DeckSession.kt`: added `minSettleMs = 500L` floor inside `awaitWirelessDebuggingEnabled()` so callers wait for async `AdbDebuggingManager` instead of returning at `1–2 ms`.
    - `WirelessAdbManager.kt`: added live read-only `isPermissionMonitoringDisabled: StateFlow<Boolean?>` (via `SystemProperties.get("persist.sys.permission.enable")`, refreshed in `refreshState()`) + `parsePermissionMonitoringDisabled()`.
    - `SettingsScreen.kt` & `MainActivity.kt`: subtitle now reflects live `permission monitoring off` / `Turn off permission monitoring in Developer options.` state on Realme/OPPO/OnePlus.
    - `TempDevModeControllerTest.kt`: added `parsesPermissionMonitoringProperty` test.
  - Test APKs uninstalled from both devices; both restored cleanly to `dev=1 adb=1 adb_wifi=0` (`RMX3868` `perm_prop=false`).
  - Re-staged zipaligned `app-release-aligned.apk` (`2.5M`) in scratch dir for user release signing (`~/.config/mconnect-signing/mconnect-release.p12`).
- **Verified (live signed release APK end-to-end on BOTH `realme RMX3868` & `samsung SM-X200`, `targetSdk=36`, signature `144541bf`, `lastUpdateTime=2026-12-27 04:13:26`):**
  - `WRITE_SECURE_SETTINGS: granted=true` on both; **zero** crashes / `KeyStoreException` / `CorruptionException` / `SecurityException` in `logcat` on both.
  - Visually screenshot-verified `Settings → Wireless debugging` on both:
    - `RMX3868`: `Temporary developer mode` → **`On while connected, off 30s after disconnect · permission monitoring off`** (live `SystemProperties` read!).
    - `SM-X200`: `Temporary developer mode` → **`On while connected, off 30s after disconnect`**.
  - **Brief daemon restart test** (`systemctl --user restart mconnect.service`): both devices stayed `dev=1 adb=1` with unchanged USB transport IDs (`6` / `4`) and auto-reconnected (`connected_count=2`).
  - **Full 30 s grace → auto-OFF → auto-reconnect → auto-ON test** (`systemctl --user stop mconnect.service` → wait → `start`):
    - At **`+15 s`**: both still `dev=1 adb=1` (`transport_id:6` / `4`).
    - At **`+36 s`**: **both** dropped cleanly off `adb devices` (MTP-only in `lsusb`).
    - On `start mconnect.service`: **both auto-reconnected & restored `dev=1 adb=1` in ≤ 5 s** (`transport_id:8` / `9`, `connected_count=2`); `RMX3868` kept `persist.sys.permission.enable=false` and `adb_wifi=0` on both.
- **Verified (build + tests):** `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon` — **BUILD SUCCESSFUL in 1m 26s** (**63 tests, 0 failures**, R8, `lintVitalRelease`, `app-release-unsigned.apk` `2.5M`).

**Recent Changes:**
- Modified: `WirelessAdbManager.kt`, `DeckSession.kt`, `SettingsScreen.kt`, `MainActivity.kt`.
- Added: `TempDevModeController.kt`, `TempDevModeControllerTest.kt`.

**Next Steps:**
1. Commit and push cleanly when ready (closes `#97`).

**Known Issues & Blockers:**
- Realme/Oplus **Disable permission monitoring** (`persist.sys.permission.enable`) cannot be written without root (live status is now read-only displayed and survives `dev=0 → 1`).

## 📝 Session 2026-12-27 (96) [03:31 IST] — Synced README, Screenshots & Docs to Android v2 UI

**Current State:**
- Replaced v1 Android UI screenshots in `docs/assets/` (`android-tools.png`, `android-macro.png`, `android-metrics.png`) with live v2 captures (`android-control.png` with High RAM task names blurred, `android-home.png`, `android-settings.png`).
- Updated `README.md` (`targetSdk 36`, 5×2 quick controls, v2 screenshot table), `docs/android-app.md`, `docs/architecture.md`, `docs/features/{README,telemetry,process-manager,macro-tiles,clipboard,camera,audio-routing,obs-studio,notifications}.md`, `docs/operations.md`, `docs/testing.md`, and `docs/troubleshooting.md` to match the v2 Android UI (`HomeScreen`, `ControlScreen`, `PairingScreen`, `SettingsScreen`, `AppNotificationsScreen`, `AboutScreen`, `UpdatesScreen`, `RequestFeatureScreen`).

**Next Steps:**
1. Optionally recapture `docs/assets/android-control.png` and `docs/assets/android-settings.png` after installing the Session 95 polish build so they reflect the `LinkOff` disconnect icon and removed `Settings` `Back` pill.
2. Commit and push when ready.

**Known Issues & Blockers:**
- `docs/assets/android-control.png` and `docs/assets/android-settings.png` were captured from the Session 94 build (before the Session 95 polish tweaks).

## 🎨 Session 2026-12-27 (95) [03:27 IST] — Android v2 UI Polish Pass & RAM Metrics Cross-Verification

**Current State:**
- Applied all post-smoke-test polish updates on top of Session 94:
  - `MConnectTopBar.kt`: replaced `Icons.Default.Close` (`×`) with `Icons.Outlined.LinkOff` for `TopBarTrailingAction.Disconnect`.
  - Added `ui/AppNotificationsScreen.kt` (dedicated searchable per-app notification filter screen with `Back` pill) and moved it out of `SettingsScreen.kt` so `About` and `Updates` stay immediately reachable.
  - `SettingsScreen.kt`: removed top-bar `Back` pill (`TopBarTrailingAction.None`; system back still returns to `previousRoot`), added `App notifications` nav row (`X / Y allowed`) inside `Notifications`, set `steps = 0` on `Volume boost` and `Zoom` sliders (keeping `10%` / `0.1x` snapping in `onValueChange`), and accepted hoisted `listState`.
  - `MainActivity.kt`: added `AppScreen.APP_NOTIFICATIONS`, hoisted `settingsListState` (preserves scroll position when returning from `App notifications` / `Updates` / `About`), and loaded `installedApps` once on IO to share across `Settings` and `AppNotificationsScreen`.
- **Cross-verified `High RAM tasks` (`metrics.rs`, `processes.rs`):** 100% live `/proc/meminfo` (`MemTotal - MemAvailable`) and `/proc/<pid>/statm` RSS (`libc::sysconf(_SC_PAGESIZE)` = `4096`), zero fake/error offset. Live check matched `free -m` (`15,689 MiB` total → `15 GB`, `10,573 MiB` used → `10.4–10.6 GB`) and `ps -eo pid,rss,comm` (`discord-phoenix` `1.85 GB`, `zen-bin` `660 MB`, `antigravity` `637 MB`).
- **Verified (build + tests):** `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon` — **BUILD SUCCESSFUL in 1m 25s** (54 unit tests, R8, `lintVitalRelease`, `app-release-unsigned.apk` `2.5M`). Re-aligned to scratch dir for signing/install.

**Next Steps:**
1. Sign & install updated `app-release-aligned.apk` to spot-check the new `LinkOff` icon, `Settings` without `Back` button, dedicated `App notifications` screen, clean sliders, and preserved scroll position.
2. Update `docs/android-app.md` and commit the v2 Android UI changes cleanly.

**Known Issues & Blockers:**
- Updated polish build is compiled, unit-tested, R8-shrunk, and lint-verified; not yet re-signed/installed on `realme RMX3868`.

## 🎨 Session 2026-12-27 (94) [03:20 IST] — Implemented & Live Smoke-Tested Android v2 UI Redesign

**Current State:**
- Implemented the full Android v2 UI redesign from `/home/afnan/Downloads/Mconnect app prototype.html` per locked [android_v2_implementation_plan.md](file:///home/afnan/.gemini/antigravity/brain/9045a14f-739d-44af-9ab7-08758099c532/android_v2_implementation_plan.md) with **zero** changes to `linux/`, `protocol/v2.md`, `DeckSession`, `DeckService`, mTLS/DataStore+Tink, Quick Settings tiles, or `DeckActionsWidgetProvider`.
- **Verified (build + tests):** `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon` — **BUILD SUCCESSFUL in 1m 16s** (all **54** unit tests passed including 5 new `V2FormattersTest` cases, R8 minification, `lintVitalRelease`, and `app-release-unsigned.apk` `2.5M`; only pre-existing CameraX `setTargetResolution` deprecation warning in `PairingScreen.kt`).
- **Verified (live signed APK smoke test on `realme RMX3868` / `LBN75TE6ZXMFDAYD`, `targetSdk=36`, signature `144541bf`, `lastUpdateTime=2026-12-27 03:17:30`):**
  - Clean in-place upgrade over mTLS Build B17; cold launch landed directly on `Control` auto-connected to `archlinux` (`daemon RSS = 16,800 KiB` / `16.4 MiB`, `< 20 MB` target).
  - Visually screenshot-verified **all 7 routes + overlays**: `Control` (`archlinux`, 5×2 tile grid, `Clipboard`, inline `High RAM tasks` `10.5 GB / 15 GB`), `ConfirmEndTaskDialog` (`End discord-phoenix?`), `Drawer`, `Settings` (top, mid, bottom including inline searchable `App notifications` + `About`), `Updates`, `About Mconnect` (reusing `ic_launcher_foreground.xml`, `0.1.0`, `ARM64-V8A`, `Pre-release`, rounded link strip, `HA` `HyperAfnan`, `Linux daemon: —`), `Request a feature`, `Home` (`Saved devices` `arch linux` / `Online on LAN`, `Nearby devices` `Searching your network...`), and `Scan` (`Pair new device`, live camera indicator dot, `280.dp` viewfinder with `190.dp` lavender frame, manual JSON fallback).
  - Live toggle round-trips over mTLS verified: `Auto-bridge with headset` toggled daemon `auto_enabled` live (restored back to `true` via `mconnect audio auto`), `mconnect audio pc-to-phone` flipped tile to active lavender `PC → phone` squircle, `mconnect audio phone-to-pc` flipped tile to `Phone → PC`, `mconnect audio stop` returned cleanly to `idle` / `Audio off`.
  - Clean `logcat`: **zero** `FATAL EXCEPTION`, `KeyStoreException`, `CorruptionException`, `NoSuchMethodError`, `ClassNotFoundException`, or `VerifyError`.

**Recent Changes:**
- **Theme (`ui/theme/Color.kt`, `ui/theme/Theme.kt`):** Explicit M3 dark container tokens (`#1D1B20` / `#211F26` / `#2B2930`, `outline` `#79747E`, `outlineVariant` `#49454F`) and `dynamicColor = false` default matching the Lavender prototype palette.
- **Shared Components (`ui/components/`):** `MConnectTopBar.kt`, `MConnectDrawer.kt`, `SettingsWidgets.kt`.
- **Helpers (`ui/V2Formatters.kt`, `ui/notifications/InstalledAppsLoader.kt`, `test/.../V2FormattersTest.kt`).**
- **Screens:** `HomeScreen.kt`, `ControlScreen.kt`, restyled `PairingScreen.kt`, `SettingsScreen.kt`, `AboutScreen.kt`, `UpdatesScreen.kt`, `RequestFeatureScreen.kt`.
- **Wiring (`MainActivity.kt`):** Replaced `ScreenState` with `AppScreen` + `previousRoot` + `ModalNavigationDrawer` + `BackHandler`; wired `skipSensitive`, `ignoreOngoing`, `privacyMode`, conditional lens switch, and `mediaProjection` permission launch.
- **Left intact (unused in v2 UI):** `DiscoveryScreen.kt`, `DeckScreen.kt`, `DeckHeader.kt`, `ToolsAndDevicesTab.kt`, `MacroDeckTab.kt`, `SystemMetricsSheet.kt`, `NotificationFilterSheet.kt`, and `ui/cards/*.kt`.

**Next Steps:**
1. Optional minor polish from live smoke test:
   - Remove tick dots (`steps = 0`) on `Zoom` & `Volume boost` sliders in `SettingsScreen.kt` (keeping `0.1x` / `10%` snap in `onValueChange`).
   - Hoist `Settings` `LazyListState` so returning from `Updates` or `About` preserves scroll position instead of jumping back to the top.
2. Update `docs/android-app.md` and commit the v2 Android UI changes cleanly.
3. Implement placeholder backends later when ready (`Theme` switcher, multi-item `Clipboard` history, `Updates` checker/installer, `Request a feature` submission, daemon version in `WelcomePayload`, live mute/volume sync).

**Decisions & Rationales:**
- Kept all new prototype features as clean local UI placeholders with zero `"Coming soon"` text/badges/snackbars.
- Added the Audio Bridge `mediaProjection` permission banner directly on `ControlScreen` matching `AudioBridgeCard.kt` (`status == "awaiting_projection" && !isProjectionActive`).
- Left omitted v1 features out of v2 UI while leaving old source files intact; reused `ic_launcher_foreground.xml` on `AboutScreen`; kept `Mute` tile momentary.

**Known Issues & Blockers:**
- Two minor polish items noted above (`Zoom`/`Volume boost` slider tick dots; `Settings` scroll position reset on Back from `Updates`/`About`).
- `ControlScreen` `Phone → PC` projection banner didn't trigger during CLI check because daemon had `projection_ready = true` or `active_direction = "phone_to_pc"`; condition matches `AudioBridgeCard.kt` & `AudioBridgeTileService.kt`.

## 🔐 Session 2026-12-27 (93) [02:42 IST] — Completed Tier 4 Batch B17 (`#77` DataStore+Tink & `#78` Mandatory mTLS / Protocol v2)

**Current State:**
- **Phase 1 — `#77` (`99f8af8`):** Replaced deprecated `androidx.security:security-crypto` with **Jetpack DataStore (`1.1.1`) + Google Tink AEAD (`tink-android:1.8.0`)**:
  - Added `TinkAeadManager.kt` (`AndroidKeysetManager`, `android-keystore://desx_master_key_v1`, `AES256_GCM`, self-healing recovery on Keystore/keyset corruption, zero plaintext fallback).
  - Added `EncryptedPairingSerializer.kt` (`Serializer<PairingStoreState>`, `kotlinx.serialization.json`, AAD `desx_pairing_v1`, throws `CorruptionException` on tag/JSON failure + `sanitizePairingState()`).
  - Rewrote `PairingManager.kt` around process-singleton `DataStore<PairingStoreState>` with eager IO warm-up (`StateFlow` + `awaitLoaded()`) and non-blocking reads; updated `DesxApp.kt`, `BootReceiver.kt` (`goAsync()`), `ReconnectWorker.kt`, `DeckService.kt`, `AutoConnectCoordinator.kt`, and `MainActivity.kt`.
  - Added `PairingStoreTest.kt` (round-trip, empty stream, tampered ciphertext, AAD mismatch, wrong key, endpoint sanitization).
- **Phase 2 — `#78` (Protocol v2 — Mandatory Mutual TLS, KDE Connect Model):**
  - **Linux (`linux/mconnect/src/`):**
    - `tls.rs`: replaced `.with_no_client_auth()` with `PinningClientCertVerifier` (`client_auth_mandatory() == true`, `ring` TLS 1.2/1.3 signature verification), added `extract_peer_cert_fingerprint()`, added `mconnect/2.0` ALPN.
    - `pairing.rs`: replaced `auth_token` in `PairedDevice` with `client_cert_fingerprint_sha256`, added `normalize_fingerprint()` and `parse_toml_dropping_legacy()` (cleanly drops v1 token-only entries on startup/reload with warning), constant-time fingerprint comparison in `is_trusted()`, `contains_device()` for `CERT_MISMATCH` vs `UNAUTHORIZED`.
    - `protocol.rs`: bumped `CURRENT_PROTOCOL_VERSION` `1 → 2`, removed `auth_token` from `HelloPayload`, replaced `permanent_token` with `cert_fingerprint_sha256` on `PairResponsePayload`.
    - `server/{mod,session,auth}.rs` & `app_state.rs`: threaded `peer_cert_fingerprint` from `TlsStream::get_ref().1` through `handle_connection` → `run_ws_session` → `auth.rs`; rejected missing certs with `CLIENT_CERT_REQUIRED`, spoofed `device_id` certs with `CERT_MISMATCH`; persisted **zero** bearer tokens on disk.
    - `main.rs`: `mconnect devices` prints truncated `client_cert_fingerprint_sha256`.
    - Added live Rust mTLS tests: `test_mtls_requires_client_cert_and_extracts_fingerprint`, `test_hello_rejects_missing_cert_and_spoofed_device_id`, `test_pair_request_pins_cert_without_storing_bearer_tokens`, `test_parse_toml_drops_legacy_token_only_entries`.
  - **Android (`android/app/src/`):**
    - Added `ClientKeyManager.kt` (lazy Android Keystore ECDSA P-256 `secp256r1` keypair, `alias = "desx_mtls_client_v1"`, `CN = <sanitized_device_id>`, validity `-1d..+10y`, `setUserAuthenticationRequired(false)` for locked background reconnect).
    - Updated `TlsPinningTrustManager.kt` (`createSslContext(trustManager, keyManager)`), `DeckConnectionManager.kt` (wired `ClientKeyManager` into OkHttp `sslContext` — also secures `CameraStreamClient` ingest socket), `PairingManager.kt`, `Protocol.kt` (`CURRENT_PROTOCOL_VERSION = 2`), `MainActivity.kt`.
    - Updated `TlsPinningTrustManagerTest.kt` (`testClientKeyManagerSanitizeCommonName`) and `PairingStoreTest.kt`.
  - **DMS & Docs:**
    - `dux-plugin/components/PairedDevicesSheet.qml`: shows truncated `mTLS <fp>…` under paired device names.
    - Added `protocol/v2.md`; updated `docs/security.md`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **164 passed, 0 failed, 1 ignored** (`2.00s`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`28.89s`).
  - Deployed `~/.local/bin/mconnect` (`MainPID=285343`, **`RSS=14.5 MiB` / `MemoryCurrent=13.5 MiB`**). Verified legacy token-only entry dropped (`~/.config/deck/trusted_devices.toml` is `0600` containing `devices = []`, `mconnect devices --json` returns `[]`), live fail-closed proof (`error=peer sent no certificates` on old APK reconnect attempt), DMS reloaded (**`PLUGIN_RELOAD_SUCCESS: mconnect`**).
  - Android Phase 1 (`99f8af8`): `testDebugUnitTest assembleRelease` **BUILD SUCCESSFUL in 1m 59s** (`2.5M` APK).
  - Android Phase 2 (`#78`): `testDebugUnitTest assembleRelease` **BUILD SUCCESSFUL in 1m 33s** (all 49 unit tests, R8, `lintVitalRelease` passed).
- **Decisions & Rationales:**
  - Dropped `security-crypto` immediately in `#77` (no dual-dep migration wrapper) because `#78` already requires 1 QR re-pair to enroll the Android Keystore mTLS client certificate.
  - Hard cutover to mandatory mTLS (`client_auth_mandatory() == true`) with `CURRENT_PROTOCOL_VERSION = 2` and `protocol/v2.md`.
  - `ClientKeyManager` creates/loads Keystore entries lazily on first TLS handshake rather than in `DeckSession` init so it never blocks app startup or reads an unloaded `PairingManager.clientDeviceId`.
- **Commit/push status:** Phase 1 (`99f8af8`) and Phase 2 committed locally on `main` (9 commits ahead of `origin/main`, not pushed).

**Next Steps:**
1. Push `main` to `origin/main` when ready to auto-close `#77`, `#78`, `#79`, `#80`, and `#82`.
2. Pick next feature backlog item (`#93`–`#99`) if desired.

**Known Issues & Blockers:**
- None! **Full live hardware smoke test passed on `realme RMX3868` (`LBN75TE6ZXMFDAYD`) at `02:51 IST`:**
  - Caught & fixed `ClientKeyManager.kt` Keystore2 `Error::Km(r#INCOMPATIBLE_DIGEST)` (`NONEwithECDSA` requires `KeyProperties.DIGEST_NONE` for Conscrypt TLS 1.2/1.3 client auth); bumped alias to `desx_mtls_client_v2` and auto-deletes `desx_mtls_client_v1`.
  - Live mTLS QR/manual pairing approved (`client_cert_fp=A0:07:2B:7E:96:4C:49:53:DC:DB:D2:DC:FC:76:8E:F2:AE:C5:FB:C5:5C:F1:99:73:0A:A4:6C:FE:17:28:79:FA`); `~/.config/deck/trusted_devices.toml` (`0600`, 258 bytes) contains zero bearer tokens; `mconnect devices --json` leaks zero secrets.
  - Cold-start persistence & auto-reconnect (`am force-stop dev.desx` → relaunch): DataStore + Tink AEAD + `desx_mtls_client_v2` reconnected automatically over mTLS in `< 2 s` and landed directly on `CONTROL_DECK`.
  - No-cert `openssl s_client` probe rejected with `error=peer sent no certificates`.
  - `mconnect audio pc-to-phone` → `streaming` (`mconnect_phone_speaker`) → `mconnect audio stop` → clean restore to `alsa_output.pci-0000_00_1f.3.analog-stereo` over mTLS.
  - `dev.desx/.audio.AudioBridgeTileService` registered; daemon RSS **`15.9 MiB`** (`16,300 KiB`); zero `FATAL EXCEPTION` / `KeyStoreException` / `CorruptionException` in `logcat`.

## 🎛️ Session 2026-12-27 (92) [01:03 IST] — Added Audio Bridge Android Quick Tile & DMS UI Toggles

**Current State:**
- Exposed **Bidirectional Wireless Audio Bridge** controls in both **Android Quick Settings** and **DMS desktop UI** (committed locally on top of `269162d`):
  - **Linux IPC/CLI (`linux/mconnect/src/`):**
    - Added `AudioBridgeRuntimeInfo` to `DaemonRuntimeState` in `runtime_state.rs` (`active_direction`, `auto_enabled`, `status`, `pc_headset_name`, `phone_headset_name`, `projection_ready`) and updated `AudioBridgeService::publish_state()` to sync it to `mconnect-state.json`.
    - Added `audio_bridge_toggle`, `audio_bridge_start`, `audio_bridge_stop`, `audio_bridge_auto_toggle` in `server/control.rs` and `toggle_from_desktop()` in `actions/audio_bridge.rs`.
    - Added `mconnect toggle audio` and `mconnect audio {toggle|pc-to-phone|phone-to-pc|stop|auto}` in `main.rs`.
  - **DMS UI (`dux-plugin/`):**
    - `services/MConnectService.qml`: exposed `audioBridge*` reactive properties and `toggleAudioBridge()`, `startAudioBridgePcToPhone()`, `startAudioBridgePhoneToPc()`, `stopAudioBridge()`, `toggleAudioBridgeAuto()`.
    - `MConnectWidget.qml`: added `BarToggleButton` (`headset`/`headphones`) on the horizontal bar pill with direction tooltip.
    - `components/HardwareStatusCard.qml`: added **Audio Bridge** row with live badge (`PC → PHONE` / `PHONE → PC` / `NEEDS PERM` / `IDLE`), `Start`/`Stop`, `PC → Phone`, `Phone → PC`, and `Auto: ON/OFF` controls.
  - **Android Quick Settings Tile (`android/app/src/`):**
    - Added `AudioBridgeTileService.kt` (mirrors `PhoneMicTileService.kt`, clean coroutine scope cancellation in `onDestroy()`, `STATE_ACTIVE` while streaming, `Allow Phone Audio` collapse-launch into `MainActivity` when `awaiting_projection`, `STATE_UNAVAILABLE` when disconnected).
    - Added `res/drawable/ic_tile_audio_bridge.xml`, `tile_audio_bridge` string in `res/values/strings.xml`, and registered the service in `AndroidManifest.xml`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **160 passed, 0 failed, 1 ignored** (`2.00s`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`35.96s`).
  - Deployed `~/.local/bin/mconnect` (`MainPID=250778`, **`RSS=15,372 KiB` / `15.0 MiB`**); verified live `mconnect-state.json` `audio_bridge` JSON (`active_direction: "phone_to_pc"`, `projection_ready: true`), `mconnect audio --help`, and reloaded DMS plugin (**`PLUGIN_RELOAD_SUCCESS: mconnect`** / **`mconnect [loaded]`**).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 40s** (all unit tests, R8, `lintVitalRelease` passed).
- **Commit/push status:** Committed locally on `main` right after `269162d` (not pushed to `origin/main`).

**Next Steps:**
1. Sign & install the updated release APK to add/test the new **Audio Bridge** Quick Settings tile on `realme RMX3868` (also picks up the `AudioBridgeCard.kt` toggle spacing tweak).
2. Push `main` to `origin/main` when ready to auto-close `#79`, `#80`, and `#82`.
3. Plan and implement final Tier 4 Batch **B17** (`#77` DataStore + Tink migration, `#78` breaking mTLS upgrade).

**Known Issues & Blockers:**
- B17 (`#77`, `#78`) remains open.

## 🔁 Session 2026-12-27 (91) [00:55 IST] — Implemented & Live-Verified Bidirectional Wireless Audio Bridge (`PC ↔ Phone`)

**Current State:**
- Implemented full end-to-end **Bidirectional Wireless Audio Bridge** per approved [audio_bridge_implementation_plan.md](file:///home/afnan/.gemini/antigravity/brain/4f602411-5149-4356-9218-141d04e4c9eb/audio_bridge_implementation_plan.md) and verified **both** directions live on `archlinux` + `realme RMX3868` (`LBN75TE6ZXMFDAYD`):
  - **Protocol (`protocol/v1.md` Section 8.1):** Added `0x02` (`PC → Phone`) and `0x03` (`Phone → PC`) `[type, seq, opus_bytes...]` binary framing, `audio_bridge_start`, `audio_bridge_stop`, `audio_bridge_set_mode`, `audio_bridge_get_state`, `phone_audio_device_state` actions, and coalesced `audio_bridge_state` event (`watch` channel).
  - **Linux (`linux/mconnect/src/`):**
    - Added `[audio_bridge]` config (`enabled = true`, `mute_pc_speakers = true`, `bitrate_kbps = 96`) in `config.rs`.
    - Created `actions/audio_bridge.rs` (`AudioBridgeService`, zero globals, owned on `AppState`): `decide_auto_direction()` truth table, `mconnect_phone_speaker` null-sink capture via `parec` + `opus::Encoder` (stereo 48 kHz 20 ms) → bounded drop-oldest `mpsc::channel(8)` per client, `opus::Decoder` + stereo `JitterBuffer` + `pacat` playback with silence concealment on corrupt frames, automatic default-sink restore & module unload on stop/disconnect/`SIGTERM`, and `reconcile_policy()` inside `register_outbound_client()` so newly authenticated clients immediately receive accurate `awaiting_projection` / `streaming` state.
    - Wired `audio_bridge` into `channels.rs`, `app_state.rs`, `actions/mod.rs`, `server/session.rs` (binary prefix demux + outbound `audio_rx` branch + disconnect teardown), and `main.rs`.
  - **Android (`android/app/src/`):**
    - Parameterized `OpusEncoderWrapper.kt` with `framePrefix` and `includeSeqByte` (backward-compatible defaults for phone mic `0x01`).
    - Added `HeadsetMonitor.kt` (`AudioDeviceCallback`, BT > USB > Wired), `PcAudioPlayer.kt` (async `MediaCodec` Opus decoder + low-latency `AudioTrack` + `ACTION_AUDIO_BECOMING_NOISY` stop + `BoundedPacketQueue`), and `PhonePlaybackStreamer.kt` (`AudioPlaybackCapture`, API 29+, `excludeUid(Process.myUid())`, `MediaProjection.Callback.onStop()` cleanup).
    - Added `FOREGROUND_SERVICE_MEDIA_PROJECTION` + dynamic `mediaProjection` promotion in `DeckService.kt` strictly on consent grant.
    - Wired `DeckConnectionManager.kt`, `ConnectionMessageRouter.kt`, `Protocol.kt`, `MainActivity.kt`, `DeckScreen.kt`, `ToolsAndDevicesTab.kt`, and created `AudioBridgeCard.kt` (with clean toggle spacing).
    - Added `android/app/src/test/java/dev/desx/audio/AudioBridgeTest.kt`.
  - **Docs:** Updated `docs/features/audio-routing.md`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **160 passed, 0 failed, 1 ignored** (`2.00s`; +5 new `audio_bridge` tests).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`28.44s`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 44s** (unit tests including `AudioBridgeTest`, R8, `lintVitalRelease` passed).
  - **Live signed APK smoke tests (`realme RMX3868`, `targetSdk=36`, `lastUpdateTime=2026-12-27 00:50:42`):**
    - **`PC → Phone`:** Created `mconnect_phone_speaker`, switched both `default.configured.audio.sink` & `default.audio.sink`, streamed via `parec` at **`19.0 KB/s`** (`RSS=15.6 MiB`), `PcAudioPlayer` decoded 48 kHz stereo Opus cleanly (`C2SoftOpusDec`), and tapping **Off** restored `AirBass Earbuds`, unloaded the null-sink, and stopped `parec` in **11 ms**.
    - **`Phone → PC`:** Auto-started on reconnect (`MainPID=246967`, `RSS=15.3 MiB`) once `MediaProjection` was granted; `OpusEncoderWrapper` streamed 96 kbps stereo (skipped 83-byte codec-config cleanly) into `pacat` (`MConnect Audio Bridge`, `pulse.corked = "false"`, `stream.is-live = "true"`) playing live into `AirBass Earbuds` with **0 crashes / 0 exceptions**.
- **Commit/push status:** Committed locally on `main` right after `09881bc` (not pushed to `origin/main`).

**Next Steps:**
1. Optionally rebuild/re-sign Android APK to pick up the minor `AudioBridgeCard.kt` toggle-row spacing tweak (purely visual).
2. Push `main` to `origin/main` when ready to auto-close `#79`, `#80`, and `#82`.
3. Plan and implement final Tier 4 Batch **B17** (`#77` DataStore + Tink migration, `#78` breaking mTLS upgrade).

**Known Issues & Blockers:**
- `Phone → PC` requires Android 10+ and per-session `MediaProjection` consent; DRM apps (`ALLOW_CAPTURE_BY_NONE`) output silence per Android OS policy.
- B17 (`#77`, `#78`) remains open.

## 🎧 Session 2026-12-27 (90) [00:33 IST] — Fixed Native `pipewire-rs` Audio Routing Bugs

**Current State:**
- Diagnosed and fixed 5 bugs + 1 `pactl` bypass in `linux/mconnect/src/actions/{pipewire_monitor,audio_router}.rs`:
  1. **Critical (`pipewire_monitor.rs`):** Fixed off-by-one `SPA_PARAM_ROUTE_AVAILABLE` constant from `6` (`SPA_PARAM_ROUTE_priority`, `Int`) to **`7`** (verified against `/usr/include/spa-0.2/spa/param/route.h`), restoring 3.5mm wired headphone jack-sense detection.
  2. **High (`pipewire_monitor.rs`):** `SetDefaultSink` now sets both **`default.configured.audio.sink`** (WirePlumber persistent default) and `default.audio.sink` (active runtime sink) so policy re-evals/reconnects/restarts don't revert to a stale sink.
  3. **High (`audio_router.rs`):** Removed unconditional `force_route = true` from `toggle_auto_route(false)` and `get_auto_route_state()`. Read-only state queries never switch sinks, and toggling auto-routing OFF never force-routes.
  4. **Medium (`audio_router.rs`):** Moved `last_seen_target_key` onto `AudioRouterService` and stopped updating it when `enabled == false` (or during read-only queries) so headsets connected while disabled auto-route cleanly once re-enabled.
  5. **Medium (`pipewire_monitor.rs`, `audio_router.rs`):** Added two-stage `core.sync(0)` before publishing the first snapshot (eliminates startup `default_sink = None` race) and `oneshot` reply ack on `SetDefaultSink` (2s timeout + `pactl` fallback) so success is logged only after metadata execution.
  6. **Minor (`audio_router.rs`):** Routed `route_to_target_device_now()` through `PipeWireMonitor` with `pactl` fallback when disconnected.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **155 passed, 0 failed, 1 ignored** (`2.01s`; +2 new regression tests: `test_parse_route_pod_uses_key_7_for_available_not_priority` and `test_disabled_or_readonly_evaluate_does_not_poison_last_seen_target`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`33.09s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service`: `ActiveState=active`, `MainPID=236851`, **`RSS=14,512 KiB` (`14.2 MiB`)**, `MemoryCurrent=13,066,240` B (`12.5 MiB`), **0 `pactl` processes**, **no spurious auto-route log on startup** (two-stage sync worked), phone WSS auto-reconnected in `21ms`, manual `wpctl set-default 82` preserved with `headphone_active: false`, restoring `118` flipped back to `headphone_active: true`.
  - **End-to-end signed APK smoke test on `realme RMX3868` (`LBN75TE6ZXMFDAYD`, `targetSdk=36`):**
    1. Manual switch to `Built-in Audio` (`82`) → phone live-updated to amber **`Connected`**, **`Output not routed to Bluetooth (event-driven)`**, and **`Route Now`** button while `Auto Audio Routing` stayed ON.
    2. Toggled **`Auto Audio Routing` OFF** via phone UI → `config.toml` persisted `enabled = false`, UI showed `Auto-switching disabled (manual mode)`, and both `default.configured.audio.sink` and `default.audio.sink` **stayed on `Built-in Audio`** (no force-route).
    3. Toggled **`Auto Audio Routing` ON** via phone UI → `config.toml` persisted `enabled = true`, `mconnect-pw` updated **both** `default.configured.audio.sink` and `default.audio.sink` to `bluez_output.3C_B2_62_B8_80_79.1`, `Set default audio sink` logged **before** `Successfully auto-routed` (`23µs` ack).
    4. Manual switch to `82` → tapped **`Route Now`** on phone UI → routed natively via `PipeWireMonitor` (0 `pactl`), updated both metadata keys, UI flipped back to green **`Active Output`**. Clean logcat (0 crashes/exceptions).
- **Commit/push status:** `86c9ee8`, `e9791fd`, `4aabce2`, `408f9f5` (+ handoff note) committed locally on `main` (not pushed to `origin/main`).

**Next Steps:**
1. Push `main` to `origin/main` when ready to auto-close `#79`, `#80`, and `#82`.
2. Optional: physically unplug/replug a 3.5mm wired headset to double-check `SPA_PARAM_ROUTE_available = 7` on real jack-sense hardware.
3. Plan and implement final Tier 4 Batch **B17** (`#77` DataStore + Tink migration, `#78` breaking mTLS upgrade).

**Known Issues & Blockers:**
- B17 (`#77`, `#78`) remains open.

## 🏗️ Session 2026-12-27 (89) [00:14 IST] — Completed Zero-Global `AppState` Migration (`Fixes #79`)

**Current State:**
- Completed the remaining half of **`#79`** on top of `86c9ee8`, eliminating **all** mutable global singletons across `linux/mconnect/src/`:
  - Migrated all 8 action modules into explicit service structs owned as `Arc<...Service>` fields on `AppState`: `AudioRouterService`, `CameraService`, `ClipboardService`, `DiscordService`, `NotificationService`, `ObsService`, `ScreenShareService`, and `WirelessAdbService`.
  - Deleted `runtime_state::PROCESS_RUNTIME` and all global wrapper functions; threaded explicit `runtime: &RuntimeState` parameters through action methods, `server/{mod,auth,control,session}.rs`, `actions/mod.rs`, `actions/metrics.rs`, and `main.rs`.
  - Cleaned up `wireless_adb.rs` (`list_connected_for_peer`/`check_already_connected` free helpers, restored call-site args), `discord.rs` (moved session/mic helpers into `impl DiscordService`, cloned `Arc` before `tokio::spawn` tasks, updated unit tests), `notifications.rs` (restored `PAIRING_ACTION_ACCEPT`/`REJECT`), `screen_share.rs`, `clipboard.rs`, `audio_router.rs`, and `camera.rs`.
  - Verified only **3** intentional non-mutable-state statics remain in the entire crate: `config::CONFIG_SAVE_LOCK` (process-wide file-save mutex), `processes::PAGE_SIZE_BYTES` (immutable `sysconf` cache), and `discord::SILENCE_FRAME` (immutable zeroed PCM array).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **153 passed, 0 failed, 1 ignored** (`2.01s`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`28.05s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service`: `ActiveState=active`, `MainPID=228714`, **`RSS=14,508 KiB` (`14.2 MiB`)**, `MemoryCurrent=12,587,008` B (`12.0 MiB`, `< 20 MB` target); **0 `pactl` processes running**; native `pipewire-rs` detected `AirBass Earbuds` and set default sink natively; `realme RMX3868` auto-reconnected & authenticated over WSS in `20ms`.
  - Live IPC smoke checks: `mconnect devices --json`, `mconnect pair --json`, `mconnect pair --cancel --json`, `{"action":"get_state"}` (`status: ok`, `connected: true`, `headphone_active: true`), and `mconnect-state.json` all verified.
  - **Signed API 36 R8 APK hardware smoke test on `realme RMX3868` (`LBN75TE6ZXMFDAYD`):**
    - Verified `targetSdk=36`, signature `144541bf`, `DeckService` foreground (`types=0x00000010` / `connectedDevice`), `DeckNotificationListenerService` still bound, WSS auto-reconnect in ~1.4s, and clean logcat (0 crashes/exceptions/R8 errors).
    - Inspected edge-to-edge screenshots across `Tools & Devices`, `Macro Deck`, `SystemMetricsSheet`, and `NotificationFilterSheet`; transparent dark status bar and bottom insets look clean.
  - **Live `pipewire-rs` manual override test:** Switched default sink manually from `AirBass Earbuds` (`118`) to `Built-in Audio Analog Stereo` (`82`) — stayed on `82` after 3s (manual override preserved) and `get_state` updated immediately to `headphone_active: false`; restoring `118` updated immediately to `headphone_active: true` with 0 `pactl` processes and zero log spam.
  - **Android UI polish (committed locally on top of `e9791fd`, verified on `realme RMX3868`):**
    - `BluetoothAudioCard.kt`: replaced `(checks every 0s)` / `Scans every 0s` with `(event-driven)` copy when `checkIntervalSecs <= 0`.
    - `NotificationFilterSheet.kt`: stacked `App Filtering` and `X / Y allowed` cleanly in a single-line `Column` beside `Allow All` / `Block All` (verified with `163 / 163 allowed` expanded on device).
    - Rebuilt via `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 25s**, signed/installed (`lastUpdateTime=2026-12-27 00:26:34`, `targetSdk=36`), screenshot-verified, clean logcat.
- **Decisions & Rationales:**
  - Kept `list_connected_for_peer` and `check_already_connected` in `wireless_adb.rs` as pure free functions (no `self` needed) above `impl WirelessAdbService`.
  - Kept `watcher_child` in `clipboard.rs` alive for the supervisor loop lifetime with `#[allow(unused_variables)]` to preserve zero-warning builds.
- **Commit/push status:** `86c9ee8`, `e9791fd` (`Fixes #79`), and the Android UI polish commit are on local `main` (not pushed to `origin/main`).

**Next Steps:**
1. Push `main` to `origin/main` when ready to auto-close `#79`, `#80`, and `#82`.
2. Optional: test physical 3.5mm/BT disconnect & reconnect hotplug + camera blackout overlay on device.
3. Plan and implement final Tier 4 Batch **B17** (`#77` DataStore + Tink migration, `#78` breaking mTLS upgrade).

**Known Issues & Blockers:**
- B17 (`#77`, `#78`) remains open.

## 🏗️ Session 2026-12-26 (88) [23:05 IST] — Completed Tier 4 Batch B16 (`#79`, `#82`, `#80`)

**Current State:**
- Implemented all 4 phases of the approved B16 plan in the working tree on top of `702d988` (`origin/main`), with **zero wire-protocol breaks** and full `mconnect-state.json` compatibility for `dux-plugin`:
  1. **`#79` — Unified IPC, `watch`/`broadcast` Split & `AppState`/`RuntimeState`:**
     - Added `linux/mconnect/src/channels.rs` (`StateWatchers`, `StateWatchReceivers`, `DaemonChannels`) splitting 7 continuous state streams (`system_metrics`, `obs_state`, `discord_vc_state`, `audio_routing_state`, `camera_state`, `screen_share_state`, `adb_wireless_state`) onto `tokio::sync::watch` while keeping discrete events on `broadcast::Sender<WireMessage>` with explicit `RecvError::Lagged` snapshot resync.
     - Added `linux/mconnect/src/app_state.rs` (`AppState` owning `RuntimeState`, `DaemonChannels`, trust list, active pairing, rate limiter, and TLS state); converted `runtime_state.rs` to an explicit cloneable `RuntimeState` handle (keeping a temporary `OnceLock` bridge solely for unmigrated action internals).
     - Extended `mconnect-control.sock` with `pair_start`, `pair_status`, `pair_cancel`, `devices_list`, `devices_revoke` (immediate `disconnect_tx` eviction), `devices_reload`, and `get_state`; routed `mconnect pair`, `pair --cancel`, `devices`, and `devices --revoke` through IPC (offline fallback retained for `devices`/`cancel`).
     - Removed the 500ms `trusted_devices.toml` mtime poller and `active_pairing.json` file fallback from the daemon hot path.
  2. **`#80` (Part A) — Module Decomposition:**
     - Replaced `linux/mconnect/src/server.rs` (`1,967` LOC) with `linux/mconnect/src/server/{mod,control,auth,session,tests}.rs`.
     - Extracted `RecordingChunkSync.kt` and `ConnectionMessageRouter.kt` out of `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt` (`1,225` LOC → `~700` LOC) with full public API compatibility.
  3. **`#82` — Native `pipewire-rs` Event Monitor:**
     - Added `pipewire = "0.10.1"` (`libpipewire-0.3 1.6.12` + `clang` build deps) and `linux/mconnect/src/actions/pipewire_monitor.rs` using `MainLoopRc`/`ContextRc`/`CoreRc`/`RegistryRc` on a dedicated `mconnect-pw` thread with `2s → 30s` reconnect backoff.
     - Monitors `Audio/Sink` nodes, `Audio/Device` `EnumRoute`/`Route` jack availability, `default.audio.sink` metadata, and Discord `Stream/Input/Audio` `recStream` nodes (replacing the 3s `pactl list source-outputs` check in `discord::detect_discord_state()` when connected).
     - Rewrote `audio_router::run_audio_router_worker()` to react strictly to PipeWire graph changes (zero 5s polling) and track `last_seen_target_key` so manual default-sink overrides in `pavucontrol`/DMS are preserved until replug.
  4. **`#80` (Part B) — Android `compileSdk`/`targetSdk = 36` & Edge-to-Edge:**
     - Upgraded `android/app/build.gradle.kts` from SDK `34` → `36`.
     - Added `enableEdgeToEdge()` with dark transparent system bars in `MainActivity.kt`, `.systemBarsPadding()` in `CameraBlackoutOverlay.kt`, `.navigationBarsPadding()` in `SystemMetricsSheet.kt`, and `.navigationBarsPadding().imePadding()` in `NotificationFilterSheet.kt`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **153 passed, 0 failed, 1 ignored** (`2.02s`; +7 new tests covering `StateWatchers`, `pair_start/status/cancel`, live IPC `devices_revoke`, broadcast `Lagged` resync, `should_auto_route_target`, and `pipewire_monitor`).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`50.94s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service`: `ActiveState=active`, `MainPID=206509`, **`RSS=14,372 KiB` (`14.0 MiB`)**, `MemoryCurrent=14,032,896` B (`< 20 MB` target); native `pipewire-rs` monitor & event-driven router active, `realme RMX3868` auto-reconnected & authenticated over WSS in `16ms`.
  - Live smoke checks: `mconnect devices --json`, `mconnect pair --json`, `mconnect pair --cancel --json`, `get_state` IPC (`status: ok connected: True paired: 1`), `mconnect-state.json` intact, **0 `pactl` processes running**.
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 48s** (all unit tests, R8, and `lintVitalRelease` passed; `app-release-unsigned.apk` = **`2.4M`**).
- **Docs updated:** `docs/features/audio-routing.md`, `docs/development.md`.
- **Commit/push status:** Uncommitted in working tree on top of `702d988`.

**Next Steps:**
1. Commit B16 cleanly (recommended: 4 commits or 1 feature commit closing `#79`, `#82`, `#80`) and push to `origin/main` when ready.
2. Sign and visually smoke-test the API 36 R8 release APK on `realme RMX3868` (verify edge-to-edge top/bottom bars across Discovery, Pairing, Deck, Blackout overlay, and bottom sheets; test `MY_PACKAGE_REPLACED` FGS startup + live mic/camera/recording).
3. Live-test 3.5mm jack / Bluetooth headset hotplug and manual sink override preservation with `pipewire-rs`.
4. Plan final Tier 4 Batch B17 (`#77` DataStore + Tink migration, `#78` breaking mTLS upgrade).

**Known Issues & Blockers:**
- Action-module internal `LazyLock<Mutex<...>>` pools (`camera`, `clipboard`, `discord`, `notifications`, `obs`, `screen_share`, `wireless_adb`, `audio_router::ROUTER_STATE`) remain private to their modules; `AppState` now owns `RuntimeState`, `DaemonChannels`, trust, pairing, auth, and TLS state.
- `pipewire-rs` requires `libpipewire-0.3` dev headers and `clang` at build time (runtime `pipewire` already in `packaging/aur/PKGBUILD`).
- API 36 release APK is unit-tested, R8-shrunk, and lint-verified, awaiting signing and visual check on `realme RMX3868`.

## 🚀 Session 2026-12-26 (87) [22:17 IST] — Completed Tier 3 Batches 12–15 (`#42`, `#43`, `#46`, `#36`, `#41`, `#44`, `#39`, `#40`, `#90`, `#15`, `#54`)

**Current State:**
- Implemented, verified, and committed **Batches 12, 13, 14, and 15** sequentially (unpushed, on top of `73f3f3d`):
  - **Batch 12 (`6c5d227`):** `#42`, `#43`, `#46` — clipboard echo TTL (`EchoHashTracker`, 3s monotonic), `wl-copy`/`xclip`/`wl-paste --list-types` `2s` timeouts, zero-client short-circuit, bounded `clip-hook --max-bytes`, and `apps.rs` default browser via `xdg-settings` + `gtk-launch` with detached `Stdio::null()` spawns & reapers.
  - **Batch 13 (`3d600ed`):** `#36`, `#41`, `#44` — Privacy Mode redacts `title` (`""`) & `subtext` (`null`), bounded `NotificationDebounceCache` (`256` entries) & `ForwardedNotificationTracker` (`512` cap) eliminating redundant `notification_remove`, and UTF-8-safe length caps in `notifications.rs` (rejecting empty/`> 512`B keys).
  - **Batch 14 (`d3748fd`):** `#39`, `#40`, `#90` — single shared `zbus::Connection` across all notification operations, supervised listener watching `org.freedesktop.DBus.NameOwnerChanged` (`2s → 30s` backoff), and serialized atomic `Config::update_file()` persistence for desktop "Mute App" rules.
  - **Batch 15 (latest commit):** `#15`, `#54` — scoped `FLAG_KEEP_SCREEN_ON` strictly to active camera streaming, deduplicated `startForeground` vs `notificationManager.notify()` in `DeckService.kt`, switched `currentScreen`, `showNotifFilterSheet`, `selectedTab`, `showTasksSheet`, and `isBlackoutMode` to `rememberSaveable`, and added M3 adaptive + monochrome XML launcher icons under `res/mipmap-anydpi-v26/`.
  - Confirmed `#33` is already **Closed** on GitHub (fixed in Batch 9 / `ae0998f`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **146 passed, 0 failed, 1 ignored** (`2.00s`; +8 new tests across Batches 12–14).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`26.40s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service`: `ActiveState=active`, `MainPID=174615`, **`RSS=11,160 KiB` (`10.9 MiB`)**, `MemoryCurrent=11,309,056` B; shared D-Bus listener active, `wl-paste` watcher active, single OBS startup `WARN`, `realme RMX3868` auto-reconnected over WSS in **14ms**.
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 25s** (all unit tests including new `ClipboardEchoTrackerTest` & `NotificationFilterManagerTest`, R8, and `lintVitalRelease` passed).
- **Commit/push status:** **6 local commits ahead of `origin/main`** (`2e3b269`, `7666f90`, `6c5d227`, `3d600ed`, `d3748fd`, + Batch 15) — **not pushed**.

**Next Steps:**
1. Push `main` to `origin/main` when ready to auto-close `#35`, `#47`, `#89`, `#38`, `#45`, `#91`, `#42`, `#43`, `#46`, `#36`, `#41`, `#44`, `#39`, `#40`, `#90`, `#15`, and `#54`.
2. Sign and smoke-test the updated R8 release APK on `realme RMX3868` (verify adaptive launcher icon, `SystemMetricsSheet` `AlertDialog`, Privacy Mode redaction, rotation state persistence, and `FLAG_KEEP_SCREEN_ON` idle dimming).
3. Plan post-`v0.1.0` Tier 4 architectural items (`#77`, `#78`, `#79`, `#80`, `#82`).

**Known Issues & Blockers:**
- Android changes from Batches 11–15 are unit-tested and R8-built but not yet signed/installed on `realme RMX3868`.
- Live `swaync`/`dms` restart test for `NameOwnerChanged` not yet exercised manually.

## ⚙️ Session 2026-12-26 (86) [22:08 IST] — Implemented Batch 11 (`#38`, `#45`, `#91`): Process Manager Hardening, `libc::kill()`, `sysconf(_SC_PAGESIZE)` & Kill Confirmation Dialog

**Current State:**
- Implemented Batch 11 (`#38`, `#45`, `#91`) across Linux (`Cargo.toml`, `Cargo.lock`, `processes.rs`), Android (`SystemMetricsSheet.kt`), and docs (`process-manager.md`, `security.md`, `limitations.md`). Auth-gated `event_tx` half of `#91` was already completed in Batch 1 (`#37`, `server.rs:745`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml`: **138 passed, 0 failed, 1 ignored** (`2.00s`; +5 new `processes.rs` tests).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (**0 warnings in `processes.rs`**; 44 pre-existing bin warnings elsewhere).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`38.33s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service` (`ActiveState=active`, `MainPID=168695`, `RSS=11,232 KiB` / `11.0 MiB`, `MemoryCurrent=11,866,112` B).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 39s** (R8 + `lintVitalRelease` passed).
- **Commit/push status:** Batch 10 committed locally as `2e3b269` (not pushed). Batch 11 is uncommitted on top of `2e3b269`.

**Recent Changes:**
1. **`linux/mconnect/Cargo.toml` & `Cargo.lock` (`#38`, `#45`):**
   - Promoted existing `libc = "0.2"` (`0.2.190`, already in `Cargo.lock`) to a direct dependency (zero new downloads).
2. **`linux/mconnect/src/actions/processes.rs` (`#38`, `#45`, `#91`):**
   - Added `PAGE_SIZE_BYTES: LazyLock<u64>` querying `libc::sysconf(libc::_SC_PAGESIZE)` (fallback `4096`) and `resident_pages_to_mb()` using saturating arithmetic.
   - Expanded `CRITICAL_COMPONENTS` with `kwin_wayland`, `gnome-shell`, `Xorg`, `Xwayland`, `dms`, `quickshell`, and `pulseaudio`, matched case-insensitively via `is_protected_component()`.
   - Added strict `parse_target_pid()` rejecting negative values (e.g. `-1`), `0`, and `> i32::MAX` before calling `libc::kill()`.
   - Replaced blocking `std::process::Command("kill")` with direct non-blocking `libc::kill(pid, signal)` mapping `ESRCH` / `EPERM` to clear errors.
   - Added 5 unit tests: `test_resident_pages_to_mb`, `test_page_size_bytes_is_sane`, `test_is_protected_component`, `test_parse_target_pid_rejects_negative_and_overflow`, `test_kill_process_terminates_dummy_child_and_reports_esrch`.
3. **`android/app/src/main/java/dev/desx/ui/sheets/SystemMetricsSheet.kt` (`#38`, `#91`):**
   - Added `pendingKillTask` state and a Material 3 `AlertDialog` confirmation showing process name, PID, and RAM usage before dispatching `process_kill`.
4. **Docs:** Synced `docs/features/process-manager.md`, `docs/security.md`, and removed `#38`/`#45` from `docs/limitations.md`.

**Decisions & Rationales:**
- Used `libc = "0.2"` (already resolved in `Cargo.lock`) for direct `sysconf(_SC_PAGESIZE)` and `kill(2)` syscalls instead of spawning subprocesses.
- Explicitly rejected negative PIDs in `parse_target_pid()` so a malformed request like `-1` can never pass into `libc::kill(-1, sig)`.

**Next Steps:**
1. Commit Batch 11 locally (`Fixes #38`, `Fixes #45`, `Fixes #91`) when ready (keep unpushed until bulk push).
2. Plan and implement **Tier 3, Batch 12 (`#42`, `#43`, `#46`)**: clipboard echo hash TTL + `wl-copy`/`xclip` timeout, stop persisting/broadcasting clipboard with 0 clients & bound `send_clip_hook`, and fix `apps.rs` hardcoded URL / inherited stdio.
3. Optional hardware smoke test of `SystemMetricsSheet` `AlertDialog` on signed APK.

**Known Issues & Blockers:**
- Remaining 16 non-doc GitHub issues open across Batches 12–17.

## 🎥 Session 2026-12-26 (85) [22:02 IST] — Implemented Batch 10 (`#35`, `#47`, `#89`): Supervised OBS WebSocket v5 Client & Async Niri Focus

**Current State:**
- Implemented Batch 10 (`#35`, `#47`, `#89`, Linux-only, zero new dependencies, zero wire/Android changes) across `config.rs`, `obs.rs`, `metrics.rs`, `main.rs`, `docs/features/obs-studio.md`, and `docs/limitations.md`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **133 passed, 0 failed, 1 ignored** (`2.00s`; +7 net new OBS/ObsConfig tests).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (**0 clippy warnings in `obs.rs`**; 44 pre-existing bin warnings elsewhere).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`24.77s`).
  - Deployed `~/.local/bin/mconnect` and restarted `mconnect.service` (`ActiveState=active`, `MainPID=165689`, `RSS=11,348 KiB` / `11.1 MiB`, `MemoryCurrent=11,649,024` B).
  - Verified log hygiene live with OBS closed: **1 single `WARN` on startup**, repeated backoff retries demoted to `DEBUG`.
- **Commit/push status:** Uncommitted in working tree on top of `73f3f3d` (`origin/main`).

**Recent Changes:**
1. **`linux/mconnect/src/config.rs` (`#89`):**
   - Added `ObsConfig` under `[obs]` (`enabled = true`, `websocket_url = "ws://127.0.0.1:4455"`, optional `websocket_password` with `#[serde(alias = "obs_websocket_password", skip_serializing_if = "Option::is_none")]`).
   - Added custom `Debug` impl redacting `websocket_password` as `<redacted>`, `validate_url()` / `is_non_loopback_plaintext()`, and Unix `0600` file mode in `Config::save_to()` when a password is set.
   - Added `test_obs_config_backward_compat_alias_and_debug_redaction` and `test_obs_config_url_validation`.
2. **`linux/mconnect/src/actions/obs.rs` (`#35`, `#47`, `#89`):**
   - Replaced ad-hoc 3s unauthenticated WS polling with a single supervised WS v5 task (`spawn_obs_supervisor()`), bounded command queue (`32`), `watch::Sender<ObsState>`, and synchronous `get_cached_obs_state()`.
   - Enforced strict `2s` connect/handshake/request/send timeouts and `2s → 30s` exponential backoff; resets backoff after initial snapshot (`GetSceneList`); logs state transitions once and demotes repeated identical failures to `debug!`.
   - Added OBS WS v5 SHA-256 challenge-response auth (`compute_obs_auth()` reusing `sha2` + `discord::encode_base64`), `4009` close-code handling, and clear missing-password error.
   - Subscribed to `Scenes | Outputs | SceneItems` (`196`): updates `ObsState` + broadcasts `obs_state` immediately on `CurrentProgramSceneChanged`, `SceneListChanged`, `RecordStateChanged`, `VirtualcamStateChanged`, `SceneItemEnableStateChanged`, and scene item list changes, with stale-scene guard on `GetSceneItemList`.
   - Replaced `comm == "obs"` gate with WS reachability as primary liveness signal + `spawn_blocking` flexible `/proc` fallback (`matches_obs_process()` matching `obs`, `obs64`, `obs-studio`, Flatpak `com.obsproject.Studio`, and OBS AppImages while rejecting `obsidian`/`observer`/`mconnect`).
   - Replaced blocking `std::process::Command("niri")` with async `tokio::process::Command` (`2s` timeout), graceful non-Niri error messages (`NIRI_SOCKET` check + `ErrorKind::NotFound`), detached OBS launch with `flatpak run com.obsproject.Studio` fallback, and reaper tasks.
   - Added 7 hermetic unit tests (including mock WS v5 server auth/events/command round-trip, hung-TCP `2s` timeout, missing-password error, flexible matcher, Niri parser, non-Niri error).
3. **`linux/mconnect/src/actions/metrics.rs` & `main.rs` (`#35`, `#89`):**
   - Switched `metrics.rs` to zero-I/O `super::obs::get_cached_obs_state()`.
   - Spawned and aborted `obs_task` alongside `metrics_task`, `audio_router_task`, and `clipboard_task` in `main.rs`.
4. **Docs:** Updated `docs/features/obs-studio.md` and removed `#35`/`#47`/`#89` from `docs/limitations.md`.

**Decisions & Rationales:**
- Placed config under `[obs]` (`enabled`, `websocket_url`, `websocket_password`) matching existing section conventions, with `alias = "obs_websocket_password"` for compatibility with `#89`.
- Reused `sha2` and `discord::encode_base64` instead of adding a new `base64` crate.
- Always supervises the OBS WS endpoint with `2s → 30s` backoff regardless of `/proc` state so Flatpak/AppImage/wrapped OBS launches are discovered reliably.

**Next Steps:**
1. Commit Batch 10 locally (`Fixes #35`, `Fixes #47`, `Fixes #89`) when ready.
2. Start **Tier 3, Batch 11 (`#38`, `#45`, `#91`)**: `process_kill` confirmation dialog + protected process list + non-blocking kill, `sysconf(_SC_PAGESIZE)` for RSS, and close `#91`.
3. Optional live test against a real OBS instance (with and without WebSocket password auth enabled).

**Known Issues & Blockers:**
- Live end-to-end test against a real OBS Studio instance was not run in this session (OBS not listening on `4455`); verified via hermetic mock WS v5 server tests + live daemon startup/log check.
- Remaining 19 non-doc GitHub issues open across Batches 11–17.

## ✅ Session 2026-12-26 (84) [21:52 IST] — Live Smoke Test Passed + 2 Hardware Hotfixes (`OpusEncoderWrapper.kt` & `camera.rs`)

**Current State:**
- Live smoke-tested Batches 7, 8, and 9 end-to-end on the signed **`2.4M` R8 APK** (`realme RMX3868` / `LBN75TE6ZXMFDAYD`, `lastUpdateTime=2026-12-26 21:52:15`).
- **Two real-hardware bugs caught on the first pass and fixed immediately:**
  1. **`linux/mconnect/src/actions/camera.rs` (`#18`):** User's `v4l2loopback` device `/dev/video10` is labeled `"MConnect Camera"` (without `"virtual"`/`"loopback"`), causing fallback to `/dev/video11` (`"OBS Virtual Camera"`). Replaced name-only verification with canonical kernel sysfs check on `/sys/class/video4linux/<name>` resolving under `/sys/devices/virtual/video4linux` (works for any `card_label` while still rejecting physical PCI/USB webcams like `/dev/video4`). Added `test_is_virtual_v4l2_sysfs_path`.
  2. **`android/app/src/main/java/dev/desx/audio/OpusEncoderWrapper.kt` (`#83`):** `isInitialized.set(true)` ran **after** `encoder.start()`, so the initial 4 `onInputBufferAvailable(0..3)` callbacks were silently dropped, starving all 4 input slots (`Opus input queue full`). Fixed by publishing `handlerThread`/`handler`/`codec` and setting `isInitialized = true` **before** `encoder.start()`, and removing the `!isInitialized` gate inside `onInputBufferAvailable`.
- **Re-verified live after both fixes:**
  - **Launch & WSS:** `576ms`, **0 crashes** in crash buffer, auto-reconnected & authenticated over WSS.
  - **Async Opus Mic (`#20`, `#21`, `#83`):** `Async MediaCodec Opus encoder initialized at 48000 bps`, `onOutputFormatChanged` handled cleanly, 83-byte `csd-0` codec-config buffer skipped, **0 `Opus input queue full` warnings**, **0 PCM fallback frames**, continuous 50 Hz decoded Opus frames on daemon (`chunk_num=0`, `50`, `100`, `150`; `opus_bytes=105–121`, `queued_chunks=1–3`).
  - **Rapid Mic ON/OFF (`#20`):** Started at `21:52:35.637`, stopped cleanly at `21:52:35.851` with **0 crashes / 0 double-release errors**.
  - **Virtual Camera (`#18`, `#19`, `#30`, `#84`):** Picked `/dev/video10` (`"MConnect Camera"`, `1920x1080`, `30fps`, `tls=true`), `LifecycleService` bound cleanly, TLS authenticated in `19ms`, `worker_id=2` cleaned up automatically on stop (`active: false`).
  - **Daemon RSS (`PID 160096`):** **`11.4 MiB`** (`11,676 KiB` RSS after active mic + rapid toggle + camera).
  - **Cleanup:** Deleted `/tmp/mconnect-release-signed.apk`.
- **Tests/Builds:** `cargo test --locked`: **126 passed, 0 failed, 1 ignored** (`1.04s`); `cargo build --release --locked`: **0 warnings** (`30.96s`); Android `testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL** (`1m 37s`, `2.4M`).

**Next Steps:**
1. Push `main` to `origin/main` when ready to auto-close `#20`, `#21`, `#34`, `#83`, `#18`, `#19`, `#30`, `#84`, `#24`, `#25`, `#31`, `#32`, `#33`.
2. Start planning **Wave 3** (`#35`, `#36`, `#38`–`#47`, plus `#15` and remaining arch issues `#77`–`#80`, `#82`, `#89`–`#91`).

**Known Issues & Blockers:**
- Remaining 22 non-doc GitHub issues open across Wave 3 & architecture tracks.

## 📡 Session 2026-12-26 (83) [21:40 IST] — Implemented Batch 9 (`#24`, `#25`, `#31`, `#32`, `#33`): Wireless ADB & Screen Sharing Hardening

**Current State:**
- Implemented Batch 9 (`#24`, `#25`, `#31`, `#32`, `#33`, Linux-only) across `screen_share.rs`, `wireless_adb.rs`, `main.rs`, `protocol/v1.md`, and `docs/limitations.md`.
- **Verified:**
  - Confirmed `adb 37.0.1` `adb pair 127.0.0.1:1` reads pairing code from piped stdin (`Enter pairing code:`).
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **125 passed, 0 failed, 1 ignored** (`1.01s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`44` bin warnings, unchanged count).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`21.16s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service` (`active`, `MainPID=153476`, `MemoryCurrent=11,386,880` B / `10.9 MiB`); verified `mconnect screen --help` displays `keyevent 223 (sleep)`.
- **Commit/push status:** Batches 7 (`3ecd007`) and 8 (`aa704d6`) committed locally (not pushed). Batch 9 is uncommitted on top of `aa704d6`.

**Recent Changes:**
1. **`linux/mconnect/src/actions/screen_share.rs` (`#24`, `#25`, `#31`, `#33`):**
   - Added atomic `try_begin_start()` transitioning `ctrl.state` to `"connecting"` while holding `CONTROLLER.lock()`, plus `broadcast_state_snapshot()` after releasing the lock.
   - Updated `disable_wireless_adb(peer_ip, fallback_endpoint, fallback_serial)` to check `peer_ip`, then `fallback_endpoint` (`SocketAddr`), then `fallback_serial` (`SocketAddr` or `request_remote_disable_by_serial()` for mDNS `_adb-tls-connect._tcp` serials).
   - Switched `stop_and_power_off()` to `wireless_adb::send_sleep_key()` (`KEYCODE_SLEEP`, `223`) and updated docs/messages.
   - Awaited stderr reader `JoinHandle` with a `500ms` bounded timeout on unexpected exit instead of sleeping `50ms`, and aborted it on user stop.
   - Replaced `std::fs::metadata()` with `std::fs::symlink_metadata()` in `is_unix_socket()`.
   - Added `test_try_begin_start_prevents_concurrent_double_spawn` and `test_is_unix_socket_rejects_symlink`.
2. **`linux/mconnect/src/actions/wireless_adb.rs` (`#25`, `#31`, `#32`, `#33`):**
   - Added `run_adb_command_with_stdin()` and `build_pair_args()`; `pair_for_peer()` now pipes the pairing code over stdin (never in argv).
   - Added `try_begin_pair()` guarding against racing `active_remote_wait` or concurrent pairing attempts.
   - Restricted `resolve_connected_device(Some(ip))` strictly to devices matching `ip` (cached serial fallback applies only when `peer_ip` is `None`).
   - Added `request_remote_disable_by_serial()` and renamed/updated `send_power_key()` → `send_sleep_key()` (keyevent `223`).
   - Replaced `err.to_string().contains("timed out")` with typed `!receiver.is_disconnected()` check on `mdns_sd::Receiver`.
   - Added `test_build_pair_args_omits_pairing_code`, `test_try_begin_pair_blocks_during_active_remote_wait_and_pairing`, and `test_resolve_connected_device_does_not_leak_cached_serial_for_other_peer`.
3. **`linux/mconnect/src/main.rs` (`#31`):** Updated `ScreenAction::Off` help text to `keyevent 223 (sleep)`.
4. **Protocol & Docs:** Synced `protocol/v1.md` (§13.2) and `docs/limitations.md`.

**Next Steps:**
1. Commit Batch 9 locally (`Fixes #24`, `Fixes #25`, `Fixes #31`, `Fixes #32`, `Fixes #33`) when ready.
2. Start **Wave 3** (`#35`, `#36`, `#38`–`#47`, plus `#15` from Wave 1 and remaining arch issues `#77`–`#80`, `#82`, `#89`–`#91`).

**Known Issues & Blockers:**
- Remaining 22 non-doc GitHub issues open (mostly Wave 3 bugs + architecture issues).
- Android changes in Batches 7 & 8 remain unit-tested and R8-built, awaiting optional signed smoke test on `realme RMX3868`.

## 📷 Session 2026-12-26 (82) [21:36 IST] — Implemented Batch 8 (`#18`, `#19`, `#30`, `#84`): Hardened Virtual Camera, Mutex-Guarded `PhoneCameraStreamer` & `LifecycleService`

**Current State:**
- Implemented Batch 8 (`#18`, `#19`, `#30`, `#84`) across Linux (`camera.rs`, `server.rs`), Android (`PhoneCameraStreamer.kt`, `CameraStreamClient.kt`, `DeckConnectionManager.kt`, `DeckService.kt`, `DeckActionsWidgetProvider.kt`, `libs.versions.toml`, `build.gradle.kts`), `protocol/v1.md`, and docs (`docs/features/camera.md`, `docs/limitations.md`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **120 passed, 0 failed, 1 ignored** (`1.01s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`0` warnings in `camera.rs`, `44` pre-existing elsewhere).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`31.70s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service` (`active`, `MainPID=149798`, `MemoryCurrent=11,186,176` B / `10.7 MiB`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 2m 17s** (`33` tests across `10` suites passed, `0` failures, `0` errors; R8 + `lintVitalRelease` passed; `app-release-unsigned.apk` = **`2.4M`**).
- **Commit/push status:** Batch 7 is committed locally as `3ecd007` (not pushed). Batch 8 is uncommitted in working tree on top of `3ecd007`.

**Recent Changes:**
1. **`linux/mconnect/src/actions/camera.rs` & `server.rs` (`#18`, `#19`):**
   - Added `CAMERA_SERVER_CONFIG` + `set_camera_server_config(bind_address, ws_port, tls_enabled)` wired from `DeckServer::bind()` (clearing `CAMERA_TLS_ACCEPTOR` when `tls_enabled = false`).
   - Added strict validation for `preferred_device` (`^/dev/video[0-9]+$`, non-symlink, verified `v4l2loopback`/`virtual`/`dummy video` via sysfs), `fps` (`1..=60`), `port` (`>= 1024`, non-colliding with WS port), and `resolution` (`160..=3840` × `120..=2160`).
   - Enforced fail-closed TLS when `tls_enabled = true` and `CAMERA_TLS_ACCEPTOR` is `None`; bound `TcpListener` on `server.bind_address` **before** spawning `ffmpeg`.
   - Replaced single `accept()` with `run_ingest_loop()` deadline loop (`30s` accept timeout, `5s` TLS handshake timeout, `5s` auth read timeout, `1024`-byte bounded line read), continuing past untrusted/bad clients and cleaning up `ffmpeg`/state/broadcast on exit via monotonic `worker_id` guard.
   - Removed `session_token` from `CameraState` (returned solely in the direct `camera_start` command response, never broadcast or exposed via `camera_get_state`).
   - Added 9 new unit tests covering validators, fail-closed TLS, non-serialized `session_token`, bad-client-then-valid-client ingest loop, and accept timeout.
2. **`android/app/src/main/java/dev/desx/camera/PhoneCameraStreamer.kt` & `DeckConnectionManager.kt` (`#30`):**
   - Persisted `activeWidth`/`activeHeight`/`activeFps`/`activeBitrate` and reused `activeWidth`/`activeHeight` in `switchLens()`.
   - Serialized start/stop with `lifecycleMutex` + `desiredGeneration`/`activeSessionGeneration`; unbinds CameraX on `Main` and joins `encoderJob` strictly before stopping/releasing `MediaCodec` and `inputSurface`; guarded async `cameraProviderFuture` callback by generation.
   - Simplified `DeckConnectionManager.stopCamera()` / `disconnect()` to invoke non-blocking `phoneCameraStreamer.stopStreaming()` directly.
3. **`android/app/src/main/java/dev/desx/camera/CameraStreamClient.kt` (`#19`):**
   - Added handshake `soTimeout = CONNECT_TIMEOUT_MS` and reset to `0` after `OK\n`.
4. **`android/app/src/main/java/dev/desx/service/DeckService.kt`, `libs.versions.toml`, `build.gradle.kts`, `DeckActionsWidgetProvider.kt` (`#84`):**
   - Added `androidx.lifecycle:lifecycle-service:2.8.0`, migrated `DeckService` to `LifecycleService`, deleted `ServiceLifecycleOwner`, passed `this` to `startCamera(this, ...)`, and updated widget comment.
5. **Protocol & Docs:** Synced `protocol/v1.md` (§10.1–10.3), `docs/features/camera.md`, and `docs/limitations.md`.

**Decisions & Rationales:**
- Chose Option A (`LifecycleService`) per user approval — smallest clean diff keeping CameraX's zoom/torch/OEM support without a 300-line Camera2 rewrite.
- Made `resolve_tls_mode()` and `run_ingest_loop()` accept dependencies directly so unit tests never race on global statics or spawn `ffmpeg`.

**Next Steps:**
1. Commit Batch 8 locally (`Fixes #18`, `Fixes #19`, `Fixes #30`, `Fixes #84`) when ready (keep unpushed until bulk push).
2. Draft & execute **Batch 9 (`#24`, `#25`, `#31`, `#32`, `#33`)**: Wireless ADB & Screen Sharing hardening.
3. Optional live smoke test on signed APK (`realme RMX3868`): verify virtual camera, lens switch, and bad-token TCP probe resilience.

**Known Issues & Blockers:**
- Android changes in Batches 7 & 8 are unit-tested and R8-built but not yet signed/smoke-tested on `realme RMX3868` (release signing secrets are outside this shell).
- Remaining 27 non-doc GitHub issues open across Batches 9–17.

## 🎤 Session 2026-12-26 (81) [21:27 IST] — Implemented Batch 7 (`#20`, `#21`, `#34`, `#83`): Async `OpusEncoderWrapper`, Mutex-Guarded `PhoneMicStreamer` & `TileService` Cleanup

**Current State:**
- Implemented Batch 7 (`#20`, `#21`, `#34`, `#83`) across Android audio (`OpusEncoderWrapper.kt`, `PhoneMicStreamer.kt`), `DeckConnectionManager.kt`, all **6** `TileService` classes (`PhoneMicTileService`, `VirtualCameraTileService`, `ScreenShareTileService`, `MicRecordTileService`, `WirelessAdbTileService`, `ClipboardTileService`), unit tests (`OpusEncoderWrapperTest.kt`), and docs (`docs/audio.md`, `docs/limitations.md`).
- **Verified:**
  - `rg -n "CoroutineScope\(Dispatchers\.Main\.immediate\)" android/app/src/`: **CLEAN** (0 bare scopes remaining across all 6 `TileService` classes).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL in 1m 13s** (`33` tests across `10` suites passed, `0` failures, `0` errors; `minifyReleaseWithR8` + `lintVitalRelease` passed; `app-release-unsigned.apk` = **`2.4M`**).
- **Commit/push status:** Uncommitted in working tree on top of `11cbdec` (`origin/main`).

**Recent Changes:**
1. **`android/app/src/main/java/dev/desx/audio/OpusEncoderWrapper.kt` (`#21`, `#83`):**
   - Migrated from synchronous `dequeueInputBuffer`/`dequeueOutputBuffer` to asynchronous `MediaCodec.Callback` on a dedicated `HandlerThread("OpusEncoderCallback")`, serializing all `MediaCodec` calls onto that single thread.
   - Handled `onOutputFormatChanged` cleanly (log only; no PCM fallback or frame shift), skipped `BUFFER_FLAG_CODEC_CONFIG` and empty buffers via `shouldEmitOutputBuffer()`, moved `opusPacketBuffer` (`0x01` prefix) onto the callback thread, and switched `onError` cleanly to PCM fallback.
   - Added bounded `PendingPcmQueue(maxFrames = 4)` (drops oldest on overflow instead of interleaving PCM mid-stream) and deadlock-free `release()` via `CountDownLatch(1)` (2 s timeout) + `quitSafely()`.
   - Added `android/app/src/test/java/dev/desx/audio/OpusEncoderWrapperTest.kt` (3 tests covering FIFO/clear, drop-oldest, and codec-config filtering).
2. **`android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt` & `DeckConnectionManager.kt` (`#20`, `#34`):**
   - Serialized `startStreaming()`, `restartForSourceMode()`, and non-blocking `stopStreaming()` behind `lifecycleMutex = Mutex()` + `desiredGeneration`/`activeSessionGeneration` guards so queued stale stops can never cancel a newer session and `release()` always runs strictly after `AudioRecord.stop()` + `streamingJob.join()`.
   - Never acquires `lifecycleMutex` inside `streamingJob`; stall recovery invokes `onCaptureStalled` only when generation still matches.
   - Changed `PhoneMicStreamer.setSourceMode()` to update `_currentSourceMode` only (returns `Boolean`) and routed live source restarts through `DeckConnectionManager.setMicSourceMode()` under `micGeneration`.
   - Passed `{ micGeneration.get() == generation && micWanted }` into `startStreaming(...)` and double-checked generation before setting `micStartedAtMs`.
   - Removed dead code (`val activeRecord = audioRecord ?: return false`, unused `byteBuffer`, unused `java.nio.ByteBuffer`/`ByteOrder` imports, and `opusPacketBuffer`).
3. **All 6 `TileService` classes (`#34`):**
   - Upgraded `PhoneMicTileService`, `VirtualCameraTileService`, `ScreenShareTileService`, `MicRecordTileService`, `WirelessAdbTileService`, and `ClipboardTileService` to `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)` and added `listenJob = null` + `scope.cancel()` in `onDestroy()`.
4. **Docs:** Synced `docs/audio.md` and `docs/limitations.md`.

**Decisions & Rationales:**
- Kept `READ_BLOCKING` for jitter-free 20 ms AudioFlinger wakeups; `stopAndReleaseLocked()` calls `audioRecord?.stop()` before `streamingJob?.join()` and releases native handles strictly after `join()`.
- Extended `#34` scope fix to `MicRecordTileService`, `WirelessAdbTileService`, and `ClipboardTileService` (caught via repo-wide grep) so zero bare `Main.immediate` scopes remain anywhere in `android/app/src/`.
- Pure-JVM `PendingPcmQueue` and `shouldEmitOutputBuffer()` keep unit tests dependency-free (JUnit 4 only, no Robolectric).

**Next Steps:**
1. Optional hardware smoke test: sign and install the `2.4M` R8 APK on `realme RMX3868`, test rapid Mic On/Off/On + `MIC` ↔ `CAMCORDER` switching while live, and verify continuous async Opus frames with no mid-stream PCM glitches.
2. Commit and push Batch 7 (`Fixes #20`, `Fixes #21`, `Fixes #34`, `Fixes #83`) when ready.
3. Proceed to **Batch 8** next.

**Known Issues & Blockers:**
- Hardware smoke test of the new async `OpusEncoderWrapper` and `Mutex`-guarded `PhoneMicStreamer` has not yet been run on `realme RMX3868` (release signing secrets are outside this shell).
- Remaining 31 non-doc GitHub issues open across Batches 8–17.

## ✅ Session 2026-12-26 (80) [06:01 IST] — Live Smoke Test Passed (Signed R8 APK + Restarted PipeWire, Batches 5 & 6)

**Current State:**
- Built fresh **`2.4M` R8-minified release APK** (`BUILD SUCCESSFUL in 2m 25s`, including `lintVitalRelease`), user signed with `~/.config/mconnect-signing/mconnect-release.p12` and installed on `realme RMX3868` (`LBN75TE6ZXMFDAYD`, `lastUpdateTime=2026-12-26 06:00:16`).
- Restarted `pipewire`, `pipewire-pulse`, and `wireplumber`, and verified **every live Batch 5 & 6 invariant on real hardware**:
  - **Cold start & WSS:** `am force-stop` → `am start -W` in **`689ms`**, **0 crashes** in crash buffer, auto-reconnected & authenticated over WSS (`172.17.125.51`).
  - **Mono virtual mic (`#27`):** `desx_mic` and `desx_mic_sink.monitor` both report **`float32le 1ch 48000Hz`**.
  - **Phone mic toggle & PID tracking (`#22`, `#26`, `#27`):**
    - ON: `$XDG_RUNTIME_DIR/mconnect-pacat.pid` created at **`0600`** (`PID 404937`, `pacat --playback --device=desx_mic_sink --format=s16le --rate=48000 --channels=1 --latency-msec=100 --process-time-msec=40`); Opus frames decoded live (`chunk_num=50 opus_bytes=105 pcm_samples=960 queued_chunks=4`); default source switched to `desx_mic`.
    - OFF: PID file removed, `pacat` PID exited cleanly, default source restored dynamically to `alsa_input.pci-0000_00_1f.3.analog-stereo`.
  - **2-chunk VC recording & SHA-256 ack (`#23`, `#28`, `#85`):**
    - Session `vc_1798245059_4e6e3845288a41ce807ee5d667fcd14a`: both `~/.local/state/mconnect/recordings` and session dir created at mode **`700`**.
    - Chunk `0` broadcast by dispatcher (`2411` B) → SHA-256 acked in **`97ms`** & deleted.
    - Chunk `1` broadcast on stop (`853` B, `is_last=true`, zero re-broadcast of chunk `0`) → SHA-256 acked in **`21ms`** & deleted.
    - Empty desktop session dir cleaned up automatically (`~/.local/state/mconnect/recordings` empty, `drwx------`).
    - Pulled `Discord_Call_vc_1798245059_4e6e3845288a41ce807ee5d667fcd14a.opus` (`3127` B) and verified with `ffprobe`: **`format_name=ogg`, `duration=13.068042` s** (exact 13 s seamless non-chained stream). Test file deleted from phone and `/tmp`.
  - **Daemon RSS (`mconnect` PID `402427`):** **`11.5 MiB`** (`11,812 KiB` RSS after active mic + recording; cgroup current `22.3 MiB` including `wl-paste` + cache).
  - **No `audio_router` idle polling:** Zero `pactl` polling logs while disconnected before phone reconnected.
- **Commit/push status:** Batches 5 & 6 remain uncommitted in working tree on top of `f475c30`.

**Next Steps:**
1. Commit and push Batches 5 & 6 (`Fixes #23`, `#28`, `#85`, `#22`, `#26`, `#27`, `#29`) when ready.
2. Draft & execute **Batch 7 (`#20`, `#21`, `#34`, `#83`)**: async `MediaCodec.Callback` + coroutine `Mutex` in `PhoneMicStreamer.kt` / `OpusEncoderWrapper.kt`, plus `TileService` cleanup.

**Known Issues & Blockers:**
- Remaining 35 non-doc GitHub issues open across Batches 7–17.

## 🎧 Session 2026-12-26 (79) [05:55 IST] — Fixed Batch 6 (`#22`, `#26`, `#27`, `#29`): Async `discord.rs`, Dynamic ALSA Recovery, Safe `pacat` & `audio_router` Fixes

**Current State:**
- Fixed Batch 6 (`#22`, `#26`, `#27`, `#29`) across `discord.rs`, `metrics.rs`, `audio_router.rs`, `config.rs`, `main.rs`, `packaging/50-mconnect-mic.conf` (plus synced `~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf`), and docs (`audio.md`, `features/audio-routing.md`, `limitations.md`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **111 passed, 0 failed, 1 ignored** (`1.03s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`44` pre-existing bin warnings; 1 new `collapsible_if` style warning or pre-existing — check before claiming zero if unsure).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`44.73s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service` (PID `402427`, `Memory: 11.8M`, peak `13.2M`).
  - `diff -u packaging/50-mconnect-mic.conf ~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf`: identical.
- **Commit/push status:** Uncommitted in working tree alongside Batch 5 (on top of `f475c30`).

**Recent Changes:**
1. **`linux/mconnect/src/actions/discord.rs` & `metrics.rs` (`#22`):**
   - Replaced `std::process::{Command, Child, ChildStdin}` with `tokio::process::{Command, Child, ChildStdin}` and `tokio::io::AsyncWriteExt`.
   - Converted `detect_discord_state()`, `note_activity_started()`, `extract_discord_title()`, `ensure_audio_devices()`, `get_physical_microphone()`, `redirect_discord_capture()`, and `has_virtual_mic_nodes()` to `async fn` (updated `metrics.rs` callers).
   - Stopped holding `RECORD_CHILD`/`PACAT_CHILD` mutexes across waits; added `stop_ffmpeg_child()` with `1s` stdin flush timeout and `5s` wait timeout + `kill()` fallback; bounded `pacat` feeder `write_all`/`flush` with a `50ms` timeout.
2. **`linux/mconnect/src/actions/discord.rs` (`#26`):**
   - Removed hardcoded `alsa_card.pci-0000_00_1f.3` and `alsa_input.pci-0000_00_1f.3.analog-stereo`.
   - `ensure_audio_devices()` now discovers a physical mic via `get_physical_microphone()` first, then falls back to parsing `pactl list cards` with `find_duplex_alsa_card()` for an available analog duplex/input profile.
   - Added `test_find_duplex_alsa_card`.
3. **`linux/mconnect/src/actions/discord.rs` & `packaging/50-mconnect-mic.conf` (`#27`):**
   - Removed `pkill -9 -f pacat.*desx_mic`; tracked owned `pacat` PID in `$XDG_RUNTIME_DIR/mconnect-pacat.pid` (`0600`) and verified `/proc/<pid>/cmdline` with `is_owned_pacat_cmdline()` (matching `pacat` + `--device=desx_mic_sink`) before cleaning up stale processes.
   - Aligned `desx_mic` to `1ch` `[ MONO ]` (48 kHz) in `packaging/50-mconnect-mic.conf`, installed `~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf`, and `ensure_virtual_mic()`.
   - Added `test_is_owned_pacat_cmdline`.
4. **`linux/mconnect/src/actions/audio_router.rs`, `config.rs`, `main.rs` (`#29`):**
   - Added `compute_active_output()` so `is_active_output` is only `true` when both sink and port switches succeed.
   - Scoped headphone availability parsing strictly inside `Ports:` (resetting on `Sink #`, `Active Port:`, `Properties:`, `Formats:`, and shallower indentation).
   - Gated the 5 s periodic `check_and_route()` tick in `run_audio_router_worker()` on `event_tx.receiver_count() > 0` (explicit commands still run on demand).
   - Added `[audio_router].enabled` (`default = true`) and atomic `Config::save_to()` in `config.rs`, wired `audio_router::set_config_persistence()` in `main.rs`, and persisted toggles in `toggle_auto_route()`.
   - Added `test_parse_target_devices_ignores_headphone_outside_ports_section`, `test_compute_active_output_requires_port_switch_success`, and `test_audio_router_config_roundtrip_and_save_to`.
5. **Docs:** Synced `docs/audio.md`, `docs/features/audio-routing.md`, and `docs/limitations.md`.

**Decisions & Rationales:**
- Aligned virtual mic nodes to **mono (`1ch`, 48 kHz)** matching phone capture, Opus decoder, jitter buffer, and `pacat --channels=1` (PipeWire restart reloads the static node into `1ch`).
- Dynamic-only ALSA card/mic recovery without adding extra config keys.
- Gated periodic `audio_router` polling on `event_tx.receiver_count() > 0` per `#29` and `#37`.

**Next Steps:**
1. Restart PipeWire (or next login) so the updated `50-mconnect-mic.conf` reloads `desx_mic` as `1ch` mono.
2. Commit/push Batches 5 & 6 (`Fixes #23`, `#28`, `#85`, `#22`, `#26`, `#27`, `#29`) when ready.
3. Continue with **Batch 7 (`#20`, `#21`, `#34`, `#83`)**: async `MediaCodec.Callback` + coroutine `Mutex` in `PhoneMicStreamer.kt` / `OpusEncoderWrapper.kt`, plus `TileService` cleanup.

**Known Issues & Blockers:**
- Existing live PipeWire node `desx_mic` stays `2ch` until PipeWire restarts (config file on disk is updated to `1ch`).
- Android APK still needs rebuild/install before live-testing Batch 5's SHA-256 `discord_chunk_ack`.
- Remaining 35 non-doc GitHub issues open across Batches 7–17.

## 🎙️ Session 2026-12-26 (78) [05:48 IST] — Fixed Batch 5 (`#23`, `#28`, `#85`): Private Recordings Dir, Non-Rebroadcast & SHA-256 Verified Acks

**Current State:**
- Fixed Batch 5 (`#23`, `#28`, `#85`) across Linux (`discord.rs`), Android (`Protocol.kt`, `DeckConnectionManager.kt`, `OggOpusStitcher.kt`, unit tests), `protocol/v1.md`, and docs (`audio.md`, `daemon.md`, `security.md`, `operations.md`, `features/discord-recording.md`, `limitations.md`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **106 passed, 0 failed, 1 ignored** (`1.03s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`43` pre-existing bin warnings; `0` new warnings).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`48.92s`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon`: **BUILD SUCCESSFUL** (`35s`, all 30 tests passed).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service` (PID `398550`, `Memory: 11.9M`, peak `14.9M`).
- **Commit/push status:** Uncommitted in working tree (on top of `f475c30`).

**Recent Changes:**
1. **`linux/mconnect/src/actions/discord.rs` (`#23`, `#28`, `#85`):**
   - Moved recordings out of `/tmp/mconnect_recordings` to `$XDG_STATE_HOME/mconnect/recordings` (fallback: `runtime_state::resolve_secure_runtime_dir().join("recordings")`), enforcing explicit `0700` permissions and symlink rejection via `ensure_private_dir()` / `ensure_recordings_session_dir()`.
   - Switched `session_id` generation to collision-proof `vc_<unix_secs>_<uuid_v4_simple>` and tightened `validate_session_id()` to `^vc_[0-9]{1,20}_[0-9a-f]{32}$`.
   - Replaced `OWNED_RECORDING_CHUNKS` with `RECORDING_SESSIONS` (`RecordingSessionState { dir, sent_chunks, acked_chunks }`), never constructing deletion paths from raw wire `session_id` and storing `DISPATCHER_TASK` `JoinHandle` so stop waits for the dispatcher before finalizing.
   - Added `collect_unsent_chunks()` (numeric sort, skips `sent_chunks`/`acked_chunks`) and `broadcast_chunk_if_unsent()` (computes lowercase SHA-256 hex digest). When all files were already sent before stop, emits a lightweight completion marker (`is_last = true`, empty `data_b64`).
   - Updated `handle_chunk_ack_in_base()` to require a valid 64-char `sha256` matching `sent_chunks[&chunk_index]` in constant time before deleting desktop files, preventing duplicate acks and preserving desktop copies on mismatch/missing digest.
   - Updated disconnect notification to display the actual private `session_dir` path instead of hardcoded `/tmp/mconnect_recordings`.
   - Updated/added unit tests: `test_validate_session_id`, `test_generate_session_id_is_unique_and_valid`, `test_ensure_private_dir_sets_0700_and_rejects_symlink`, `test_collect_unsent_chunks_skips_sent_and_sorts_numerically`, `test_handle_chunk_ack_rejects_traversal_negative_and_unowned`, `test_handle_chunk_ack_rejects_symlinks`, `test_handle_chunk_ack_requires_sha256_and_prevents_duplicates`.
2. **`android/app/src/main/java/dev/desx/model/Protocol.kt` & `DeckConnectionManager.kt` (`#23`, `#28`, `#85`):**
   - Added optional `sha256: String? = null` to `DiscordRecordingChunkData`.
   - Updated `RECORDING_SESSION_ID_REGEX` to accept `^vc_[0-9]{1,20}(?:_[0-9a-f]{32})?$` (new UUID format + legacy `vc_<secs>` during transition).
   - Added `sha256Hex()`, verified `chunk.sha256` when present (withholding ack on mismatch), sent `sha256` in `discord_chunk_ack`, made `_syncedChunksCount` monotonic, and handled empty `is_last = true` completion markers by triggering `stitchSessionChunks()`.
   - Updated `RecordingSessionValidationTest.kt`.
3. **`android/app/src/main/java/dev/desx/audio/OggOpusStitcher.kt` (`#28`):**
   - Added pure `internal fun writeStitchedChunks(files, stagedFile, unifier)` staging unified output to a temp file in `context.cacheDir` so mid-stream unification failures cannot leave partial pages prepended before raw concatenation fallback.
   - Retained source chunk files and returned a warning suffix when raw-concat fallback ran (`usedFallback == true`).
   - Removed hardcoded `"/sdcard/Recordings/MConnect/$fileName"` from `MediaScannerConnection.scanFile` (scans only the real absolute path in the direct-file fallback; MediaStore indexes automatically when `IS_PENDING = 0`).
   - Updated stale `/sdcard/Recordings/desx/` KDoc comments to `Recordings/MConnect/`.
   - Added `writeStitchedChunksReportsFallbackWithoutDuplicatingPartialOutput` and `writeStitchedChunksReturnsFalseOnCleanUnification` to `OggOpusStitcherTest.kt`.
4. **Protocol & Docs:** Synced `protocol/v1.md` (§9), `docs/audio.md`, `docs/daemon.md`, `docs/security.md`, `docs/operations.md`, `docs/features/discord-recording.md`, and `docs/limitations.md`.

**Decisions & Rationales:**
- Per user approval, kept JSON transport with **SHA-256 verified acks** for `#85` (additive, zero new deps, avoids breaking `event_tx: broadcast::Sender<WireMessage>` and binary demuxing on Android) instead of outbound binary WS frames.
- Per user approval, Android accepts both `vc_<unix_secs>_<uuid32>` and legacy `vc_<unix_secs>` during transition while the daemon strictly generates and validates `vc_<unix_secs>_<uuid32>`.
- Left Batch 6 items (`#22`, `#26`, `#27`, `#29`) untouched to keep diffs clean.

**Next Steps:**
1. Commit/push Batch 5 (`Fixes #23`, `Fixes #28`, `Fixes #85`) when ready.
2. Live-smoke a VC record start/stop cycle with the updated Android build installed on `realme RMX3868` to verify end-to-end SHA-256 ack cleanup and `0700` `~/.local/state/mconnect/recordings/` creation.
3. Continue with **Batch 6 (`#22`, `#26`, `#27`, `#29`)**: non-blocking commands in `discord.rs`, remove hardcoded PCI card ID, fix `pkill` regex + mono/stereo mismatch, and `audio_router.rs` bugs.

**Known Issues & Blockers:**
- Android app on `realme RMX3868` has not yet been rebuilt/installed with Batch 5 changes — because the updated daemon now requires `sha256` in `discord_chunk_ack`, install the updated Android APK before live-testing VC recording cleanup.
- Remaining 39 non-doc GitHub issues open across Batches 6–17.

## 🛡️ Session 2026-12-26 (77) [05:31 IST] — R8 Signed APK Live Smoke Test & `WorkDatabase_Impl` Fix

**Current State:**
- Smoke-tested the **2.4M R8-minified, PKCS12-signed release APK** (`CN=Mohammad Afnan, OU=Mconnect`, `c70b80b5…`) on `realme RMX3868` (`LBN75TE6ZXMFDAYD`).
- **Critical catch:** First install crashed immediately on launch with `java.lang.RuntimeException: Failed to create an instance of class androidx.work.impl.WorkDatabase.canonicalName` because R8 full mode stripped `androidx.work.impl.WorkDatabase_Impl.<init>()` (`work-runtime-ktx 2.9.1`).
- Fixed in `android/app/proguard-rules.pro`, rebuilt (`BUILD SUCCESSFUL in 1m 50s`, still `2.4M`), re-signed/installed, and **verified live** (temp `/tmp/mconnect-release-signed.apk` deleted after verification).
- **Verified live on `realme RMX3868` (`LBN75TE6ZXMFDAYD`):**
  - Warm & cold start (`am force-stop` → `am start -W`): **360ms**, **0 crashes** in crash buffer.
  - `EncryptedSharedPreferences` + TLS pinning (`AtomicReference`, `#12`) survived upgrade and authenticated over WSS in **52ms** (`05:30:32.225` → `05:30:32.277`).
  - `DeckService` running foreground (`foregroundId=3557`); `DeckNotificationListenerService` bound.
  - `cmd package query-receivers -a dev.desx.widget.TOGGLE_RECORD`: `No receivers found` (`#48`/`#86`).
  - Clipboard round-trip: `last_clipboard_snippet` cleared to `None` when disconnected (`#14`), updated to `MCONNECT_R8_SMOKE_OK_12345` while connected; original desktop clipboard restored.
  - Daemon RSS: **`15.1 MiB`** (`15,831,040` bytes).
- **Push status:** Committed **locally only** (`main` now **5 commits ahead of `origin/main`**, not pushed).

**Recent Changes:**
1. **`android/app/proguard-rules.pro`:**
   - Added keep rules for `* extends androidx.room.RoomDatabase { <init>(); }`, `androidx.work.impl.WorkDatabase`, `androidx.work.impl.WorkDatabase_Impl`, and `* extends androidx.work.ListenableWorker { public <init>(Context, WorkerParameters); }`.
   - Fixed stale `dev.desx.pairing.DiscoveredDeck` typo → `dev.desx.model.DiscoveredDeck`.

**Next Steps:**
1. Continue with **Wave 2 / Batch 5 (`#23`, `#28`, `#85`)** or bulk-push the 5 local commits (`1cbf23b`, `a604d04`, `2d32159`, `6de976f`, plus this ProGuard fix) when ready to auto-close 16 issues.

**Known Issues & Blockers:**
- Remaining 42 non-doc GitHub issues open across Batches 5–17.

## 🔗 Session 2026-12-26 (76) [05:19 IST] — Fixed Batch 4 (`#2`, `#6`, `#12`, `#81`) — Wave 1 Bugs Complete!

**Current State:**
- Fixed Batch 4 (`#2`, `#6`, `#12`, `#81`) across Rust (`protocol.rs`, `clipboard.rs`, `server.rs`), Android (`Protocol.kt`, `DiscoveredDeck.kt`, `DeckConnectionManager.kt`), `protocol/v1.md`, and docs (`camera.md`, `clipboard.md`, `limitations.md`).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **103 passed, 0 failed, 1 ignored** (`1.02s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0`.
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (after marking test-only `WireMessage::command_result` `#[cfg(test)]`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon`: **BUILD SUCCESSFUL** (`55s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service`.
- **Push status:** Committed **locally only** (`main` now **4 commits ahead of `origin/main`**, not pushed).

**Recent Changes:**
1. **`linux/mconnect/src/protocol.rs`, `actions/clipboard.rs`, `server.rs` (`#2`):**
   - Added optional `data: Option<serde_json::Value>` to `CommandResultPayload` and `WireMessage::command_result_with_data(...)` (marking `command_result()` `#[cfg(test)]`).
   - Added `clipboard::get_clipboard_data()` returning structured `{ text, timestamp }` JSON (`get_clipboard()` delegates to it).
   - Routed `clipboard_get` in `server.rs` to return `message: "Clipboard retrieved"` + `data: { text, timestamp }` (and reject when clipboard sync is disabled).
   - Added `test_clipboard_get_returns_structured_data`.
2. **`android/app/src/main/java/dev/desx/model/Protocol.kt` & `DeckConnectionManager.kt` (`#2`):**
   - Added `val data: JsonElement? = null` to `CommandResultPayload` and decoded `result.data` as `ClipboardGetResult` in `clipboard_get` handler (falling back to `result.message` for older daemons).
   - Added `ProtocolSerializationTest.kt`.
3. **`android/app/src/main/java/dev/desx/model/DiscoveredDeck.kt` & `DeckConnectionManager.kt` (`#6`):**
   - Added `DiscoveredDeck.extractHost()` handling IPv4, hostnames, and bracketed IPv6 (`wss://[fd00::1]:8765/` → `fd00::1`) while rejecting scope IDs/malformed endpoints; replaced `substringBefore(":")` in `startCamera()`.
   - Extended `DiscoveredDeckTest.kt`.
4. **`android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt` (`#12`):**
   - Replaced mutable `activeDeck` + `pendingCertFingerprint` with `AtomicReference(TlsDeckState(deck, pendingFingerprint))` so OkHttp's network thread always reads a consistent pinning snapshot.
5. **Heartbeat standardization (`#81`):**
   - Updated OkHttp `pingInterval` (`10s` → `20s`) and server `WS_IDLE_TIMEOUT` (`45s` → `50s`), keeping legacy JSON `ping`/`pong` deprecated post-auth only.
   - Updated `protocol/v1.md` (§4, §6.2, §12.1), `docs/features/camera.md`, `docs/features/clipboard.md`, and `docs/limitations.md`.

**Next Steps:**
1. Continue with **Wave 2 / Batch 5 (`#23`, `#28`, `#85`)**: private `0700` recordings state dir + collision-proof `session_id`, stop re-broadcasting sent chunks & deleting after raw concat fallback.
2. Push `main` only when the user asks (will auto-close `#8`, `#3`, `#10`, `#37`, `#4`, `#9`, `#11`, `#13`, `#5`, `#14`, `#7`, `#16`, `#2`, `#6`, `#12`, `#81`).

**Known Issues & Blockers:**
- Release signing secrets are not present in this shell; Android changes were verified via `testDebugUnitTest`.
- Remaining 42 non-doc GitHub issues open across Batches 5–17.

## 🔒 Session 2026-12-26 (75) [05:13 IST] — Fixed Batch 3 (`#5`, `#14`, `#7`, `#16`)

**Current State:**
- Fixed Batch 3 (`#5`, `#14`, `#7`, `#16`) across `runtime_state.rs`, `server.rs`, `discovery.rs`, `main.rs`, and `tls.rs` — completing **all Linux Wave 1 bugs**!
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **102 passed, 0 failed, 1 ignored** (`1.03s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0`.
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`42.30s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service`.
- **Push status:** Committed **locally only** (`main` now **3 commits ahead of `origin/main`**, not pushed).

**Recent Changes:**
1. **`linux/mconnect/src/runtime_state.rs` & `linux/mconnect/src/server.rs` (`#5`, `#14`):**
   - Wrapped `DaemonRuntimeState` in `RuntimeStateStore` tracking connected clients in `HashMap<String, ConnectedClientInfo>` keyed by `session_id` (plus deterministic `client_order`) while preserving the existing serialized `mconnect-state.json` schema.
   - `set_client_disconnected(&session_id)` now returns `bool` (`was_last_client`), and `server.rs::handle_connection()` only tears down `discord`, `camera`, `notifications`, and `wireless_adb` when the last authenticated session exits.
   - `set_clipboard_snippet()` skips persisting when disconnected, and `set_client_disconnected()` (on last client) + `cleanup_runtime_state()` clear `last_clipboard_snippet = None`.
   - Expanded `test_runtime_state_transitions` to verify multi-client isolation, promotion on disconnect, snippet clearing, and offline suppression.
2. **`linux/mconnect/src/discovery.rs` & `linux/mconnect/src/main.rs` (`#7`):**
   - Added `resolve_udp_bind_addr()` and passed `server.bind_address` + `server.allow_only_private_network` into `run_udp_discovery_responder()`.
   - Disabled LAN `SO_BROADCAST`/beacons when bound to loopback or IPv6, and filtered incoming UDP probes with `is_trusted_peer_ip()` when `allow_only_private_network = true`.
   - Updated `test_udp_responder_loopback_probe` to bind `127.0.0.1` and added `test_resolve_udp_bind_addr`.
3. **`linux/mconnect/src/tls.rs` (`#16`):**
   - Set `CN=mconnect-<hostname>` and a 10-year validity window (yesterday to `+3650` days) using a zero-dependency `days_to_ymd()` helper for newly generated certificates (existing certs on disk remain untouched to avoid breaking pinned pairings).
   - Added `test_generated_cert_cn_and_validity`.
4. **Docs synced:** Updated `docs/limitations.md` (moved `#5`, `#14`, `#7`, `#16` to resolved).

**Next Steps:**
1. Continue with **Batch 4 (`#2`, `#6`, `#12`, `#81`)**: `clipboard_get` wire schema (`protocol.rs` / Android / `protocol/v1.md`), IPv6 camera endpoint parsing, `@Volatile` TLS pinning fields, and RFC 6455 Ping/Pong standardization.
2. Push `main` only when the user asks (will auto-close `#8`, `#3`, `#10`, `#37`, `#4`, `#9`, `#11`, `#13`, `#5`, `#14`, `#7`, `#16`).

**Known Issues & Blockers:**
- Remaining 46 non-doc GitHub issues open across Batches 4–17.

## 🔒 Session 2026-12-26 (74) [05:08 IST] — Fixed Batch 2 (`#4`, `#9`, `#11`, `#13`)

**Current State:**
- Fixed Batch 2 (`#4`, `#9`, `#11`, `#13`) across `config.rs`, `main.rs`, `pairing.rs`, and `server.rs`.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **100 passed, 0 failed, 1 ignored** (`1.03s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`42` pre-existing bin warnings; `0` new warnings).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`41.17s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service`; live smoke tests passed for `#4` (`--config <tmp>/custom.toml` isolated identity/paired count) and `#13` (immediate JSON error on invalid control-socket input).
- **Push status:** Committed **locally only** (`main` now **2 commits ahead of `origin/main`**, not pushed).

**Recent Changes:**
1. **`linux/mconnect/src/config.rs` & `linux/mconnect/src/main.rs` (`#4`):** Added `Config::resolve_config_dir(custom_path)` deriving the directory from `--config <FILE>` parent (`.` for bare filenames, `~/.config/deck` when unset) and switched `main.rs` to use it. Added `test_resolve_config_dir`.
2. **`linux/mconnect/src/pairing.rs` & `linux/mconnect/src/server.rs` (`#11`):** Converted `write_secure_file()` to atomic temp-file (`0600`, `create_new`, `sync_all`) + `rename()` (cleaning up on error). Updated `reload_trusted_if_modified()` to read/parse `trusted_devices.toml` directly without holding `last_trusted_mtime`, leaving cached `mtime` and in-memory trust untouched on read/parse failure and advancing `mtime` monotonically only after swap. Added `test_reload_trusted_devices_keeps_old_mtime_on_parse_failure`.
3. **`linux/mconnect/src/server.rs` (`#13`):** Extracted `handle_control_client()` with `CONTROL_SOCKET_READ_TIMEOUT = 5s`, returning `{"status":"error","message":"Invalid JSON request"}` on parse failure and `{"status":"error","message":"Read timeout"}` on timeout before closing. Added `test_control_socket_rejects_invalid_json_and_times_out`.
4. **`linux/mconnect/src/server.rs` (`#9`):** Added `WS_AUTH_TIMEOUT = 10s` (switched to `WS_IDLE_TIMEOUT = 45s` on auth), stopped resetting `idle_sleep` on unauthenticated frames, rejected unauthenticated JSON `ping` with `UNAUTHORIZED` + close, and ignored unauthenticated WS-level `Message::Ping`. Updated `test_event_rx_subscribed_only_after_auth` and added `test_unauth_ping_rejected_and_closes_socket`.
5. **Docs synced:** Updated `docs/daemon.md` (`#4`) and `docs/limitations.md` (moved `#4`, `#9`, `#11`, `#13` to resolved).

**Next Steps:**
1. Continue with **Batch 3 (`#5`, `#14`, `#7`, `#16`)**: multi-client state corruption/teardown, clear clipboard snippet on disconnect, UDP discovery `bind_address`, and TLS cert validity/CN.
2. Push `main` only when the user asks (will auto-close `#8`, `#3`, `#10`, `#37`, `#4`, `#9`, `#11`, `#13`).

**Known Issues & Blockers:**
- Pre-existing `42` bin clippy warnings unchanged.
- Remaining 50 non-doc GitHub issues open across Batches 3–17.

## 🔒 Session 2026-12-26 (73) [05:04 IST] — Closed `#86`, Fixed Batch 1 (`#8`, `#3`, `#10`, `#37`)

**Current State:**
- Closed `#86` on GitHub (already satisfied by `003af1f` / `#48`: `DeckActionsWidgetProvider` restricted to `APPWIDGET_UPDATE`, 5 privileged `TOGGLE_*` actions in unexported `WidgetActionReceiver`).
- Fixed Batch 1 (`#8`, `#3`, `#10`, `#37`) in `linux/mconnect/src/server.rs`, including rate-limiting and closing on malformed top-level JSON while unauthenticated (per user direction).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **96 passed, 0 failed, 1 ignored** (`1.02s`).
  - `cargo clippy --manifest-path linux/mconnect/Cargo.toml --all-targets --locked`: exit `0` (`42` pre-existing bin warnings; `0` new production warnings).
  - `cargo build --manifest-path linux/mconnect/Cargo.toml --release --locked`: **0 warnings** (`43.35s`).
  - Redeployed `~/.local/bin/mconnect` and restarted `mconnect.service`.
- **Push status:** Committed **locally only** (not pushed per user's bulk-push instruction).

**Recent Changes:**
1. **`linux/mconnect/src/server.rs`:**
   - **`#8`:** Added `ServerError::Tls(String)`, moved `load_or_generate_tls_identity()` before `TcpListener::bind()`, and fail closed with `Err(ServerError::Tls(...))` when `config.server.tls_enabled == true` instead of falling back to plaintext `ws://`.
   - **`#3`:** Added `reject_auth_and_close()` helper that records auth failure (with bounded `5s` backoff sleep), sends `auth_error` with a generic message (no serde leaks), and performs a clean WS close. Routed missing/malformed `pair_request` and `hello` payloads, **and** malformed top-level JSON while unauthenticated through it. Also added clean `ws.close(None)` on `TOKEN_EXPIRED` and `TOO_MANY_REQUESTS` paths.
   - **`#10`:** Routed denied/timed-out pairing (`!is_approved`) through `reject_auth_and_close(..., "PAIRING_DENIED", ..., false)` and `break;` so the socket closes immediately without penalizing rate limiting on a valid QR token.
   - **`#37`:** Deferred `state.event_tx.subscribe()` until after `*authenticated_device_id` is set (`pair_request` approval and trusted `hello`), keeping `receiver_count() == 0` for unauthenticated sockets (stopping 3s `metrics.rs` and 5s `audio_router.rs` polling), and handled `RecvError::Lagged` without killing the session.
   - Added 4 tests: `test_bind_fails_closed_when_tls_identity_is_invalid`, `test_malformed_unauth_json_and_payloads_return_auth_error_close_and_rate_limit`, `test_denied_pairing_sends_auth_error_and_closes_socket`, `test_event_rx_subscribed_only_after_auth`.
2. **Docs synced:** Updated `docs/connectivity.md` (`#8`, `#10`), `docs/security.md` (`#8`), `docs/features/telemetry.md` (`#37`, noting `#91` remains for `#38`/`#45`), and `docs/limitations.md` (moved `#8`, `#3`, `#10`, `#37`, `#86` to resolved).

**Decisions & Rationales:**
- Included malformed top-level JSON while unauthenticated in `#3` rate limiting and disconnect logic per user review comment; authenticated invalid JSON still logs and continues so a stray bad frame does not drop a live session.
- `test_bind_fails_closed_when_tls_identity_is_invalid` places directories at `cert.pem`/`key.pem` because `tls.rs` intentionally regenerates fresh certs on empty/non-PEM text files.

**Next Steps:**
1. Continue with **Batch 2 (`#9`, `#11`, `#13`, `#4`)**: unauth `ping` idle-timeout fix, revocation `mtime` update order, control socket read timeout/error reply, and `--config <file>` directory propagation.
2. Push `main` only when the user asks (will auto-close `#8`, `#3`, `#10`, `#37`).

**Known Issues & Blockers:**
- Pre-existing `42` bin clippy warnings unchanged (1 `result_large_err` test warning in `server.rs:1577`).
- Remaining 54 non-doc GitHub issues open across Batches 2–17.

## 📦 Session 2026-12-26 (72) [04:54 IST] — Remaining Documentation Sync (`#64`, `#66`–`#73`, `#76`)

**Current State:**
- Updated the remaining 9 documentation/protocol files against `8d0bfe8` and verified `#76` (`DeckActionsWidgetProvider.kt` KDoc) was already updated accurately in `003af1f` (`#48`).
- **Push status:** Committed **locally only** (not pushed per user's bulk-push policy). `main` is now **3 commits ahead of `origin/main`**.

**Recent Changes:**
1. **`protocol/v1.md` (`#64`, `#68`):** Clarified `protocol_version` string (`"1"` in discovery) vs int (`1` in WS handshake); added `adb_wireless`/`screen_share` to `welcome.capabilities`; listed missing core actions in §6.1; updated §9 phone chunk cache path to `context.cacheDir/recording_chunks/<session_id>/` and final stitched path to `Recordings/MConnect/`; updated §12.1 `clipboard_set` message and actual `clipboard_get` JSON-in-`message` format (linking `#2`).
2. **`docs/audio.md` (`#66`) & `docs/features/discord-recording.md` (`#67`):** Replaced stale `/tmp/desx_recordings` and `Recordings/desx/` paths with `/tmp/mconnect_recordings`, `context.cacheDir/recording_chunks/<sessionId>/`, and `Recordings/MConnect/`; documented `50-mconnect-mic.conf` static node preference, stereo dynamic fallback, and node preservation on `stop_phone_mic`.
3. **`docs/features/audio-routing.md` (`#69`):** Fixed card path to `ui/cards/BluetoothAudioCard.kt` and documented the dual broadcaster (`audio_router.rs` 5 s + `metrics.rs` cached 3 s).
4. **`docs/features/clipboard.md` (`#70`):** Fixed event name (`clipboard_update`), hash algorithms (`DefaultHasher` `u64` on Linux, `31 * h + ch` on Android), default cap (`1 MiB` / `1.25 MiB` WS), config keys (`filter_sensitive`), and snippet truncation (`80` chars = `77 + "..."`).
5. **`docs/features/notifications.md` (`#71`):** Accurately documented current Privacy Mode behavior (masks `body` only; `title` and `subtext` remain verbatim, tracked in `#36`).
6. **`docs/features/obs-studio.md` & `docs/features/process-manager.md` (`#72`):** Updated paths to `ui/cards/ObsStudioCard.kt` and `ui/sheets/SystemMetricsSheet.kt`.
7. **`docs/features/telemetry.md` (`#73`):** Corrected "zero work when no phone connected" caveat — `server.rs` subscribes to `event_tx` before auth, so open unauthenticated sockets still trigger 3 s polling (tracked in `#37` / `#91`).
8. **`DeckActionsWidgetProvider.kt` (`#76`):** Verified lines 27–31 already document headless `DeckService` toggles with `MainActivity` fallback only for missing permissions or refused FGS promotion (no edit needed).

**Decisions & Rationales:**
- Kept this batch strictly docs-only: rather than silently fixing `#2`, `#36`, or `#37` runtime bugs here, accurately documented actual code truth and linked those open issues.

**Next Steps:**
1. Bulk push `main` to `origin/main` when ready to auto-close `#56`–`#73` and `#76` (all `area:docs` issues cleared!).
2. Consider tackling remaining `severity:high` bugs next (e.g. `#2`, `#36`, `#37`, `#8`, `#20`, `#21`, `#23`).
3. Before cutting `v0.1.0`, sign and smoke-test the R8-minified release APK (`2.4M`) from `bb72949` on `realme RMX3868`.

**Known Issues & Blockers:**
- Open bugs `#2` (`clipboard_get` schema), `#36` (Privacy Mode title/subtext leak), and `#37` (pre-auth `event_tx` subscription) remain open and linked from the updated docs.

## 📦 Session 2026-12-26 (71) [04:50 IST] — Documentation Sync (`#59`, `#60`, `#61`, `#62`, `#63`, `#65`)

**Current State:**
- Updated 6 foundation/camera documentation files against current `main` (`bb72949`) and verified every claim directly from Rust/Kotlin source, `AndroidManifest.xml`, `packaging/mconnect.service`, live file permissions, and open GitHub issues.
- **Push status:** Committed **locally only** (not pushed yet per user's bulk-push policy to save GitHub CI cost). `main` is now **2 commits ahead of `origin/main`** (`bb72949` for `#56`–`#58`, plus this docs commit for `#59`–`#63`, `#65`).

**Recent Changes:**
1. **`docs/connectivity.md` (`#59`):** Rewrote for TLS/WSS + SHA-256 cert pinning, mDNS + UDP broadcast discovery, `MainActivity.onStop` keeping discovery alive under `DeckSession`, enforced `security.require_approval`, token persistence strictly after `pair_response("approved")`, `0600` `trusted_devices.toml` & TLS certs, `500 ms` live revocation watcher, `64 KiB` pre-auth cap, `45 s` idle timeout, and removal of stale `127.0.0.1` retry claim.
2. **`docs/security.md` (`#60`):** Replaced wrong action names with the full allowlist from `actions/mod.rs`, documented TLS/cert pinning + `CAMERA_TLS_ACCEPTOR`, `is_trusted_peer_ip()`, `64 KiB` pre-auth / `1.25 MiB` default WS / `4 KiB` binary mic frame caps, single `u64` `DefaultHasher` echo suppression, `1 MiB` clipboard cap, `discord_chunk_ack` validation, and unexported `WidgetActionReceiver`.
3. **`docs/daemon.md` (`#61`):** Added `tls.rs`, `context.rs`, `screen_share.rs`, `wireless_adb.rs`; documented `mconnect-state.json` (`0600`, `.tmp` suffix), `mconnect-control.sock` (`0600`), `cert.pem`/`key.pem` (`0600`), `graphical-session.target`, and full CLI reference (`pair --cancel`/`--approve`/`--deny`/`--list-pending`/`--qr-file`, `adb`, `screen`, `toggle`).
4. **`docs/android-app.md` (`#62`):** Updated FGS type to `connectedDevice|microphone|camera`, moved `DeckNotificationListenerService` to `dev.desx.notifications`, added `adb`, `screen`, `camera`, `widget` (`WidgetActionReceiver`), `AutoConnectCoordinator`, `TlsPinningTrustManager`, `BootReceiver`, `ReconnectWorker`, R8 release minification (`14 MB → 2.4 MB`), and 8 unit test suites.
5. **`docs/limitations.md` (`#63`):** Rebuilt from `bb72949` and current open GitHub issues (`HyperAfnan/Mconnect`), dropping resolved items (plaintext default, missing approval, `allowBackup`, zero tests, missing CI/`LICENSE`, `app-debug.apk`, etc.) and adding concise issue-linked tables.
6. **`docs/features/camera.md` (`#65`):** Updated pipeline to H.264 Annex B over TLS TCP `:8766` → FFmpeg `yuyv422` → `v4l2loopback`, hardcoded `1920x1080` @ `30fps`, actual `CameraControlCard` controls & `"LIVE (1080p30)"` badge, fixed `ffplay` verification command (`-input_format yuyv422`), and moved unimplemented selectors/MJPEG/telemetry badges to a Planned Enhancements section.

**Decisions & Rationales:**
- Docs-only change — no code edits or rebuilds needed.
- Kept `#8`, `#10`, `#18`, `#19`, `#6`, etc. transparently documented as open gaps with issue links where relevant.
- Verified relative markdown links resolve to existing files in `docs/` and `protocol/`.

**Next Steps:**
1. Continue remaining docs drift batch if desired (`#64`, `#66`, `#67`, `#68`, `#69`, `#70`, `#71`, `#72`, `#73`, `#76`).
2. When ready, bulk push `main` to `origin/main` so GitHub auto-closes `#56`–`#58`, `#59`–`#63`, and `#65`.
3. Before cutting `v0.1.0`, sign and smoke-test the R8-minified release APK (`2.4M`) from `bb72949` on `realme RMX3868`.

**Known Issues & Blockers:**
- Unchanged: `cargo clippy --all-targets --locked` has ~42–43 pre-existing warnings (`cargo build --release --locked` has 0).
- Open non-doc bugs remain tracked on GitHub (`HyperAfnan/Mconnect`).

## 📦 Session 2026-12-26 (70) [04:34 IST] — Fixed `#56`, `#57`, `#58`: R8 Minification, Packaging Scripts & Repo Hygiene

**Current State:**
- Fixed `#56`, `#57`, and `#58` locally (not committed/pushed yet). Previous Dux batch `#49`, `#51`, `#52`, `#53`, `#88` committed as `9555b25` and closed on GitHub (zero open `severity:critical` and zero open `area:dux` issues).
- **Verified:**
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleRelease --no-daemon`: **BUILD SUCCESSFUL** (`1m 56s`), including `minifyReleaseWithR8`, `lintVitalRelease`, and `OggOpusStitcherTest`. Release APK shrunk from **`14M` → `2.4M`** (83% reduction).
  - `bash -n packaging/install.sh packaging/uninstall.sh`, `--help`, and isolated temp-`HOME` `install.sh --prebuilt --with-dux-plugin` → `uninstall.sh` (preserves config) → `uninstall.sh --purge-config` all passed.
  - `./android/gradlew` works cleanly without `android/gradle/wrapper/gradle-wrapper/`.

**Recent Changes:**
1. **`android/app/build.gradle.kts` & `android/app/proguard-rules.pro` (`#56`):**
   - Enabled `isMinifyEnabled = true` and `isShrinkResources = true` on `release` (signingConfig & versioning already wired in Session 59).
   - Added keep rules for `SourceFile`/`LineNumberTable`, `kotlinx.serialization`, `dev.desx.model.**`, `PairedDeck`/`DiscoveredDeck`, and Tink/Crypto, plus `-dontwarn` for optional OkHttp/Okio/Tink `KeysDownloader` deps.
2. **`packaging/install.sh` & `packaging/uninstall.sh` (`#57`):**
   - Added non-blocking runtime dependency checks (`pactl`, `wl-paste`, `wl-copy`, `ffmpeg`, `scrcpy`, `adb`, `v4l2loopback`) + required `cargo` check when building from source, `--with-dux-plugin`, and `--help` while preserving `--prebuilt` auto-detect.
   - Added `packaging/uninstall.sh` stopping/disabling `mconnect.service`, removing binary/unit/PipeWire config and symlink-only Dux plugin, preserving `~/.config/deck/` by default (`--purge-config` removes it).
3. **Repo hygiene & tests (`#58`):**
   - Removed `agents.md` symlink, leftover `android/gradle/wrapper/gradle-wrapper/` directory, and `.agents/skills/unslop/` directory (per user request).
   - Widened pure stream helpers in `OggOpusStitcher.kt` to `internal` and added `android/app/src/test/java/dev/desx/audio/OggOpusStitcherTest.kt` (4 tests covering parsing, header detection, CRC-32, and multi-chunk unification).

**Next Steps:**
1. Commit/push with `Fixes #56`, `Fixes #57`, `Fixes #58` and verify all 3 close on GitHub.
2. Smoke-test an installed R8-minified signed release APK on `realme RMX3868` before cutting `v0.1.0` (verify pairing, EncryptedSharedPreferences persistence, WebSocket JSON, camera, and mic).

---

## 🧩 Session 2026-12-26 (69) [04:20 IST] — Fixed All Remaining Dux Issues (`#49`, `#51`, `#52`, `#53`, `#88`)

**Current State:**
- Fixed `#49`, `#51`, `#52`, `#53`, and umbrella `#88` locally; deployed `~/.local/bin/mconnect` (0 release warnings); reloaded live DMS plugin (**`PLUGIN_RELOAD_SUCCESS: mconnect` / `mconnect [loaded]`**). Not committed/pushed yet.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **92 passed, 0 failed, 1 ignored** (including `test_cleanup_pairing_artifacts_removes_regular_files_and_rejects_symlinks`).
  - `cargo clippy --all-targets --locked`: exit `0`; `cargo build --release --locked`: **0 warnings** (`42.52s`).
  - `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: **0 errors**.
  - Live Quickshell tests: `#49` passed `["adb", "pair", "--stdin"]` with `123456` on stdin only (never argv); `#51` `cancelPairing()` invoked `pair --cancel` and unset `XDG_RUNTIME_DIR` yielded empty paths + `hasError=true` (no `/run/user/1000` or `/tmp` fallback); `#52` drained rapid `revokeDevice("dev-alpha")` + `revokeDevice("dev-beta")` sequentially.
  - Live daemon test: `mconnect pair --timeout 15 --qr-file $XDG_RUNTIME_DIR/mconnect-qr.png --json` → `mconnect pair --cancel --json` printed `{"removed":["active_pairing.json","mconnect-qr.png"],"status":"ok"}` and removed both files.

**Recent Changes:**
1. **`linux/mconnect/src/main.rs` (`#51`):** Added `mconnect pair --cancel` with symlink-safe `cleanup_pairing_artifacts()` / `remove_regular_file_no_symlink()` removing `active_pairing.json` and `$XDG_RUNTIME_DIR/mconnect-qr.png` (plus unit test).
2. **`dux-plugin/services/CliProcess.qml` (`#49`, `#88`):** Added `pendingStdin`, dynamic `stdinEnabled`, and `run(args, stdinData)` writing stdin payload via `Process.write()` on start and clearing buffers/stdin on exit without logging secrets.
3. **`dux-plugin/services/MConnectService.qml` (`#49`, `#51`, `#52`, `#88`):**
   - `pairWirelessAdb()` now calls `adbPairProc.run(["mconnect", "adb", "pair", "--stdin"], sanitized + "\n")`.
   - Removed `/run/user/1000` and `/tmp` fallbacks; derives `stateFilePath`/`qrImagePath` strictly from `XDG_RUNTIME_DIR` and reports an error when unset.
   - Added `cancelPairingProc` calling `["mconnect", "pair", "--cancel"]` on cancel/close/expiry/post-pair success.
   - Added FIFO `pendingRevokeQueue` + `processNextRevoke()` so rapid `revokeDevice()` calls execute sequentially without overwriting `command`.
4. **`dux-plugin/components/HardwareStatusCard.qml` (`#53`):** Added `formatCameraBadge()` replacing hardcoded `"LIVE 1080p"`; added `opacity: enabled ? 1.0 : 0.45` and dynamic `cursorShape` on ADB Connect and Screen Share Start buttons.
5. **`dux-plugin/MConnectWidget.qml` (`#53`):** Added inline `BarToggleButton` with enlarged hit target (`max(24, barIconSize+6)`), hover tint, and `ToolTip`; made Screen Share & Wireless ADB clickable toggles on `horizontalBarPill`; brought full 5-toggle + error-dot parity to `verticalBarPill`.

**Decisions & Rationales:**
- User confirmed: (1) Rust `mconnect pair --cancel` cleanup, (2) all 5 quick toggles on both horizontal and vertical bars, (3) closing `#88` alongside `#49`/`#51`/`#52`/`#53` (keeping per-action `CliProcess` instances for concurrency).

**Next Steps:**
1. Commit/push with `Fixes #49`, `Fixes #51`, `Fixes #52`, `Fixes #53`, `Fixes #88` and verify all 5 close on GitHub.
2. Move on to next `severity:high` batch (`#3`, `#4`, `#7`–`#10`, `#18`, `#19`, `#23`, `#32`, `#36`, `#37`).

---

## 📡 Session 2026-12-26 (68) [03:54 IST] — Fixed Wireless ADB Spaced mDNS Names, Stale Port Fallback & Retry Race

**Current State:**
- Debugged live via wired ADB (`LBN75TE6ZXMFDAYD`), fixed in `linux/mconnect/src/actions/wireless_adb.rs`, rebuilt (`0` release warnings), and deployed to `~/.local/bin/mconnect` (PID `346682`). Not committed/pushed yet.
- Previous `#50` fix committed as `a3b2e7b` and closed on GitHub.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked`: **91 passed, 0 failed, 1 ignored** (all 10 `wireless_adb` tests passed).
  - `cargo clippy --all-targets --locked`: exit `0` (43 pre-existing warnings); `cargo build --release --locked`: **0 warnings** (`41.42s`).
  - **Live wired + wireless ADB (`realme RMX3868`):**
    - Recognized and disconnected spaced collision serial `adb-LBN75TE6ZXMFDAYD-j5EzQt (2)._adb-tls-connect._tcp`.
    - Two consecutive full cold `mconnect adb disconnect` → `mconnect adb connect` cycles succeeded cleanly (`38783` → `36817` → `43231`), ending `connected=true`.

**Recent Changes:**
1. **`linux/mconnect/src/actions/wireless_adb.rs`:**
   - Added tab-aware `parse_adb_device_line()` and `parse_adb_mdns_line()` and replaced all 5 `split_whitespace()` sites (`parse_adb_mdns_services_for_type`, `has_mdns_tls_device_serial`, `parse_all_adb_devices_with_mdns`, `get_state`, `resolve_connected_device`).
   - Added `find_mdns_tls_ports_for_ip()` (collision-suffixed instances like ` (2)` sorted first), `discover_mdns_service_ports()`, `discover_adb_tls_ports()`, and `is_retryable_port_error()`.
   - Updated `connect_for_peer()` to try all candidate ports and perform 1 retry pass after `800ms` (refreshing mDNS) for transient `adbd` TLS startup races.
   - Updated `validate_adb_serial()` to permit ASCII `' '` only inside `._adb-tls-connect._tcp` mDNS serials while still rejecting leading `'-'`, control chars/tabs, and spaces in non-mDNS serials.
   - Marked `find_mdns_tls_port_for_ip` `#[cfg(test)]` for 0 release warnings.
   - Added `test_parse_mdns_and_devices_with_spaced_collision_instance` and extended `test_validate_adb_serial`.

**Next Steps:**
1. Commit/push the `wireless_adb.rs` fix (optionally filing a GitHub issue if desired).
2. Continue with remaining `severity:high` issues (e.g., `#49`, `#23`, `#2`).

---

## 🧯 Session 2026-12-26 (67) [03:44 IST] — Fixed Issue #50 (`W4-B03`): Dux Plugin CLI Error Capture & Dismissible Banner

**Current State:**
- Fixed `HyperAfnan/Mconnect#50` locally (not committed/pushed yet). All 3 `severity:critical` issues (`#1`, `#17`, `#48`) are committed, pushed, and closed (`0d6d6d4`, `68daf2a`, `003af1f`).
- **Verified:**
  - `qmllint dux-plugin/*.qml dux-plugin/*/*.qml`: **0 errors**.
  - Headless Quickshell PoC against failing `mconnect`/`systemctl` stubs: confirmed **all 14/14 runners** emit `failed` with exact `exitCode` (`code=1`, camera `code=2`), capture stderr (capped at 240 chars with `…`), never leak `adb pair` 6-digit code, and clear cleanly via `clearError()`.
  - Caught & fixed property ordering bug in `reportError()` (`lastErrorAction` & `lastErrorCode` now updated **before** `lastError` so `onLastErrorChanged` observers see consistent state).
  - Restarted `dms.service` (required after adding new `.qml` files under `components/`/`services/`) and re-enabled `mconnect`: **`PLUGIN_ENABLE_SUCCESS: mconnect` / `mconnect [loaded]`**, zero QML errors.

**Recent Changes:**
1. **`dux-plugin/services/CliProcess.qml` (new):** Reusable `Process` wrapper capturing `stdout`/`stderr` via `SplitParser`, emitting `succeeded(stdout)` / `failed(actionLabel, stderr, exitCode)`, clearing buffers on exit, and never echoing raw command args.
2. **`dux-plugin/services/MConnectService.qml`:**
   - Added reactive `lastError`, `lastErrorAction`, `lastErrorCode`, `hasError`, `formatErrorMessage()` (240-char cap), `reportError()`, `clearError()`, `clearErrorIfAction()`, and `10s` auto-dismiss `Timer`.
   - Replaced all **14** `Process` blocks (`listDevicesProc`, `pairProc`, `revokeProc`, `approvePairingProc`, `denyPairingProc`, `restartProc`, `adbConnectProc`, `adbDisconnectProc`, `adbPairProc`, `screenStartProc`, `screenStopProc`, `micToggleProc`, `recordToggleProc`, `cameraToggleProc`) with `CliProcess` wired to `reportError()`.
3. **`dux-plugin/components/ErrorBanner.qml` (new):** Dismissible `Theme.error` banner displaying `lastErrorAction`, wrapped `lastError` (max 3 lines), and close button.
4. **`dux-plugin/MConnectWidget.qml`:** Added `ErrorBanner` at the top of both `ccDetailContent` and `popoutContent`, plus a `6x6` `Theme.error` indicator dot on `horizontalBarPill` while `MConnectService.hasError` is true.
5. **`dux-plugin/qmldir`:** Registered `CliProcess` and `ErrorBanner`.

**Decisions & Rationales:**
- User confirmed: (1) `10s` auto-dismiss banner, (2) `Theme.error` dot on horizontal bar pill, (3) cover all 14 runners in `MConnectService.qml`.

**Next Steps:**
1. Commit/push `#50` fix (`Fixes #50`) and verify it closes on GitHub.
2. Continue with remaining `severity:high` issues (e.g., `#49` `adb pair` `--stdin`, `#23` private `0700` recordings dir, `#2` `clipboard_get` contract).

---

## 🔐 Session 2026-12-26 (66) [03:18 IST] — Fixed Issue #48 (`W4-B01`): Unexported Widget Toggle Receiver

**Current State:**
- Fixed `HyperAfnan/Mconnect#48` locally (not committed/pushed yet; `#1` committed as `0d6d6d4` and closed; `#17` committed as `68daf2a` and closed).
- All 3 `severity:critical` issues (`#1`, `#17`, `#48`) are now resolved in code.
- **Verified:**
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest assembleDebug --no-daemon` (**BUILD SUCCESSFUL** in `2m 36s`).
  - Release-signed `android/app/build/outputs/apk/release/app-release.apk` (`CN=Mohammad Afnan, OU=Mconnect`, `c70b80b5…`) installed on `realme RMX3868` (migrated from old debug-signed `packaging/app-release-signed.apk`); `WRITE_SECURE_SETTINGS` re-granted.
  - **Live ADB (`realme RMX3868`, re-paired & connected):**
    - `#48`: `dumpsys package dev.desx` confirms `DeckActionsWidgetProvider` exposes only `APPWIDGET_UPDATE`; `cmd package query-receivers` returned `No receivers found` for all 5 `TOGGLE_*` actions; external `am broadcast` calls while connected (`WidgetActionReceiver`/`TOGGLE_RECORD`, `DeckActionsWidgetProvider`/`TOGGLE_RECORD` & `TOGGLE_CAMERA`, implicit `TOGGLE_MIC`) triggered zero daemon actions. *(No widget instance currently pinned after reinstall.)*
    - `#1` re-test on release APK: **512,000 bytes** and **1,048,576 bytes (1 MiB exact)** full desktop → phone → desktop round-trips passed (`prefix_ok=yes`, **NO ANR**, `connected: True count: 1`, RSS `22.2M` right after 1 MiB transfer). Original desktop clipboard restored.
  - Note: Re-grant `POST_NOTIFICATIONS` / `RECORD_AUDIO` / Notification Listener permissions as needed on-device (`WRITE_SECURE_SETTINGS` and `CAMERA` are already granted).

**Recent Changes:**
1. **`android/app/src/main/AndroidManifest.xml`:**
   - Removed the 5 custom `dev.desx.widget.TOGGLE_*` actions from `DeckActionsWidgetProvider`'s exported `<intent-filter>` (leaving only `android.appwidget.action.APPWIDGET_UPDATE`).
   - Registered `.widget.WidgetActionReceiver` with `android:exported="false"` and no `<intent-filter>`.
2. **`android/app/src/main/java/dev/desx/widget/WidgetActionReceiver.kt` (new):**
   - Moved all 5 privileged toggle action handlers out of `DeckActionsWidgetProvider.onReceive()`.
   - Added `internal fun isAllowedAction(action: String?): Boolean` allowlist check.
3. **`android/app/src/main/java/dev/desx/widget/DeckActionsWidgetProvider.kt`:**
   - Stripped toggle dispatch from `onReceive()` (now calls only `super.onReceive(context, intent)` so explicit intents targeting the exported provider cannot trigger toggles).
   - Rebound `broadcastPendingIntent()` explicitly to `WidgetActionReceiver::class.java` with `setPackage(context.packageName)`, `FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE`.
   - Changed `snapshotFromSession()`, `launchActivityAction()`, and `showToast()` to `internal`, removed `HANDLED_ACTIONS`, and refreshed class KDoc.
4. **`android/app/src/test/java/dev/desx/widget/WidgetActionReceiverTest.kt` (new):**
   - Verifies `isAllowedAction()` accepts only the 5 `TOGGLE_*` actions and rejects `null`, `""`, `APPWIDGET_UPDATE`, and unknown/spoofed actions.

**Decisions & Rationales:**
- Used an unexported `BroadcastReceiver` (`android:exported="false"`) instead of `PendingIntent.getService(DeckService)` to avoid Android 12+ background-service-start restrictions on non-FGS actions (Screen Share, Wireless ADB, VC Record).
- Kept `#48` focused strictly on the widget receiver exposure (`MainActivity`'s `EXTRA_WIDGET_ACTION` left unchanged).

**Next Steps:**
1. Commit/push `#48` fix (`Fixes #48`) and verify it closes cleanly on GitHub.
2. Once a release-signed APK is built via CI/keystore and installed, verify on-device that external `am broadcast` calls to both `DeckActionsWidgetProvider` and `WidgetActionReceiver` are blocked while home-screen widget taps continue working (and re-test 512 KB / 1 MiB clipboard round-trips from `#1` without ANR).
3. Move on to Batch 1 `severity:high` security/correctness issues (`#3`, `#4`, `#7`–`#10`, `#18`, `#19`, `#23`, `#32`, `#36`, `#37`, `#49`).

---

## 🔒 Session 2026-12-26 (65) [03:06 IST] — Fixed Issue #17 (`W2-B01`): Path Traversal in `discord_chunk_ack`

**Current State:**
- Fixed `HyperAfnan/Mconnect#17` locally and deployed updated release daemon to `~/.local/bin/mconnect` (not committed/pushed yet; `#1` committed as `0d6d6d4` and closed on GitHub).
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked` (**90 passed, 0 failed, 1 ignored**), `cargo clippy --all-targets --locked` (exit `0`, 46 pre-existing warnings), `cargo build --release --locked` (exit `0`).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon` (**BUILD SUCCESSFUL** in `47s`).
  - **Live end-to-end (`realme RMX3868`, wireless ADB):** 3s VC recording (`vc_1798234609`) captured `chunk_0000.opus` (30,285 bytes), synced & stitched on phone, phone sent legitimate `discord_chunk_ack`, daemon deleted file & empty session dir cleanly; 3s test `.opus` removed from phone.
  - **Live WSS exploit matrix (isolated `~/.local/bin/mconnect` on `127.0.0.1:18765`):** `..`, `vc_1/../../`, `/tmp`, negative `chunk_index: -1`, and unowned `vc_999999999` all returned `success=false` with sentinel files untouched.

**Recent Changes:**
1. **`linux/mconnect/src/actions/discord.rs`:**
   - Added `RECORDINGS_BASE_DIR` / `recordings_base_dir()` and replaced `format!("/tmp/mconnect_recordings/{}", ...)` calls with `Path::join`.
   - Added `validate_session_id()` enforcing `^vc_[0-9]{1,20}$` plus single `Component::Normal(_)`.
   - Added `OWNED_RECORDING_CHUNKS` registry (`register_owned_session`, `register_owned_chunk`, `take_owned_chunk`, `remove_owned_session_if_empty`), registering sessions in `start_vc_record()` and chunks in `send_recording_chunk()`.
   - Added `validate_contained_session_dir()` and `validate_contained_chunk_path()` rejecting symlinks/non-regular files and verifying canonical parent containment before `remove_file` / `remove_dir`.
   - Fixed negative `chunk_index` wraparound (`as_i64().map(|i| i as u64)` → `as_u64().and_then(|n| usize::try_from(n).ok())`), rejected unknown/duplicate acks with `Err`, checked `ACTIVE_SESSION_ID` instead of global `IS_RECORDING` for empty-dir cleanup, and propagated non-`NotFound` removal errors.
   - Added 4 unit tests: `test_validate_session_id`, `test_handle_chunk_ack_rejects_traversal_negative_and_unowned`, `test_handle_chunk_ack_rejects_symlinks`, `test_handle_chunk_ack_deletes_owned_chunk_and_cleans_empty_dir`.
2. **`android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`:**
   - Added `isValidRecordingSessionId()` (`^vc_[0-9]{1,20}$`) and guarded `saveRecordingChunk()` against invalid `sessionId`, negative `chunkIndex`, and canonical parent escapes before `mkdirs()` / `writeBytes()` / `OggOpusStitcher`.
   - Added `android/app/src/test/java/dev/desx/connection/RecordingSessionValidationTest.kt`.
3. **`protocol/v1.md`:** Updated §9 to document the `session_id` format, non-negative `chunk_index`, server-side ownership check, symlink/containment rejection, and `result.payload.success = false` behavior.

**Decisions & Rationales:**
- Kept `/tmp/mconnect_recordings` path unchanged in `#17` (private `0700` dir & collision-proof `session_id` remain in `#23`).
- Duplicate or unowned `discord_chunk_ack` returns `Err`.

**Next Steps:**
1. Commit/push `#17` fix (`Fixes #17`) and verify issue closes cleanly.
2. Tackle the last remaining `severity:critical` issue: **`#48` (`W4-B01`: exported `DeckActionsWidgetProvider` exposing custom `TOGGLE_*` actions without permission check)**.

---

## 🛡️ Session 2026-12-26 (64) [03:01 IST] — Fixed Issue #1 (`W1-B01`) + Live ADB Verification & ANR Fix

**Current State:**
- Fixed `HyperAfnan/Mconnect#1` and deployed updated release daemon to `~/.local/bin/mconnect` (PID `318753`, idle RSS `11.4M` → `16.6M` post-1 MiB clip). Not committed/pushed yet.
- **Bonus bug caught & fixed during live ADB test:** `ClipboardControlCard.kt` caused an Android ANR (`LineBreaker.nComputeLineBreaks` >10s on main thread) when rendering a 512 KB clipboard preview; fixed with `.take(200)` before trimming/rendering.
- **Verified:**
  - `cargo test --manifest-path linux/mconnect/Cargo.toml --locked` (**86 passed, 0 failed, 1 ignored**), `cargo clippy --all-targets --locked` (exit `0`, 46 pre-existing warnings).
  - `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon` (**BUILD SUCCESSFUL** in `24s`).
  - **Live wireless ADB (`realme RMX3868`, Android 16):**
    - Old daemon reproduced `Space limit exceeded: Message too long: 20150 > 16384` on 20 KB push.
    - New daemon completed **20 KB** (`chars=20000`) and **64 KB** (`chars=65536`) full phone→desktop round-trips with zero disconnects.
    - Live `wss://127.0.0.1:8765` pre-auth **66,560-byte** frame returned `auth_error` (`PAYLOAD_TOO_LARGE`) and closed cleanly.
    - Original desktop clipboard restored; temp backup removed; `dev.desx` recovered and reconnected.
- **Note:** On-device testing of **512 KB / 1 MiB** round-trips and the new Android UTF-8 rejection requires installing a freshly release-signed APK (current phone APK is release-signed; `ANDROID_KEYSTORE_*` secrets are not set in this shell).

**Recent Changes:**
1. **`linux/mconnect/src/server.rs`:**
   - Added `ws_limits_for_clipboard(clipboard_enabled, max_clipboard_bytes)` returning `(limit, limit)` where default `1 MiB` (`1_048_576`) maps to **1.25 MiB (`1_310_720` bytes)**, disabled/`0` maps to `64 KiB`, and misconfigured huge values clamp to a `4 MiB` ceiling.
   - Added `PRE_AUTH_MAX_TEXT_BYTES` (`64 KiB`) check before JSON parsing while unauthenticated, replying with `auth_error("PAYLOAD_TOO_LARGE", ...)` and closing.
   - Routed `"clipboard_set"` through `clipboard::set_clipboard_with_limit(params, state.config.clipboard.max_size_bytes)` (and rejected cleanly when `!state.config.clipboard.enabled`).
   - Added unit test `test_ws_limits_for_clipboard` and loopback WS test `test_ws_large_clipboard_error_keeps_session_and_preauth_is_capped`.
2. **`linux/mconnect/src/actions/clipboard.rs`:**
   - Added `DEFAULT_MAX_CLIPBOARD_BYTES = 1_048_576` and `set_clipboard_with_limit(params, max_size_bytes)` enforcing UTF-8 byte cap before mutating state or invoking `wl-copy`/`xclip` (keeping `set_clipboard()` delegating to it).
   - Added unit test `test_set_clipboard_with_limit_rejects_oversized`.
3. **`android/app/src/main/java/dev/desx/clipboard/ClipboardSyncManager.kt`:**
   - Replaced UTF-16 `MAX_CLIPBOARD_TEXT_LENGTH` silent truncation with zero-allocation `utf8ByteLength()` and `jsonEscapedUtf8ByteLength()` checks (`MAX_CLIPBOARD_TEXT_BYTES = 1_048_576`, `MAX_WS_FRAME_BYTES = 1_310_720`), rejecting oversized sends with `"Clipboard exceeds 1 MB limit"` instead of truncating or dropping the socket.
   - Switched `onDesktopClipboardReceived()` to check UTF-8 byte length consistently.
   - Added unit test `android/app/src/test/java/dev/desx/clipboard/ClipboardSyncManagerTest.kt`.
4. **`android/app/src/main/java/dev/desx/ui/cards/ClipboardControlCard.kt`:**
   - Bounded snippet preview with `.take(200).trim().replace('\n', ' ').replace('\r', ' ')` so large clips cannot stall `LineBreaker` on the main thread (keeps full `lastSyncedText.length` count label).
5. **`protocol/v1.md`:** Updated §1 and §12.3 to document the `64 KiB` pre-auth cap, `1.25 MiB` default authenticated frame limit, UTF-8 byte measurement, and app-level `result` error contract.

**Decisions & Rationales:**
- User confirmed: (1) reject oversized clips on Android instead of truncating, (2) keep the tighter **1.25 MiB** (`+ 256 KiB` headroom) WS cap rather than `2x`, and (3) include the Android UTF-8 check + Linux `set_clipboard_with_limit` in `#1`.
- Left `wl-copy`/`xclip` timeout and Android echo-hash TTL for `#42`, and RFC 6455 Ping/Pong consolidation for `#81`.

**Next Steps:**
1. Commit/push `#1` fix (`Fixes #1`), optionally rebuild/redeploy `mconnect.service` to verify live.
2. Tackle the next `severity:critical` issue: **`#17` (`W2-B01`: path traversal in `discord_chunk_ack`)**, then **`#48` (`W4-B01`: exported `DeckActionsWidgetProvider` exposing `TOGGLE_*` actions)**.

---

## 📸 Session 2026-12-26 (63) [02:13 IST] — `README.md` Overhaul, Live Screenshots & Dux Plugin Docs

**Current State:**
- Updated `.gitignore` with `!docs/assets/*.png` so README screenshots are tracked while keeping stray root PNGs ignored.
- Captured live screenshots via wireless ADB (`mconnect adb connect` → `172.17.125.51:40845`) and `grim` (DMS Control Center + expanded MConnect panel via `openWith plugin_mconnect`, tightly cropped), optimized with `magick` (`760 KB` total, metadata stripped):
  - `docs/assets/android-tools.png`, `android-macro.png`, `android-metrics.png`
  - `docs/assets/dms-control-center-dark.png` & `dms-control-center-light.png` (`<picture>`)
  - `docs/assets/dms-expanded-dark.png` & `dms-expanded-light.png` (`<picture>`, clipboard snippet line Gaussian-blurred)
- Privacy verified visually: clipboard card screenshot with sensitive text was discarded; phone `uimode night` restored to `auto` and DMS theme restored to `dark`. Note: Android `MConnectTheme` (`Theme.kt`) currently ships dark-only (`dynamicDarkColorScheme` / `M3DarkColorScheme`).
- Rewrote `README.md` (closes `#75` once pushed): centered logo, real screenshots, no badges until `v0.1.0`, Mermaid architecture diagram, full Feature Matrix, Prerequisites, AUR + prebuilt GPG-verified install + Android + DMS + source Quick Start, honest Security Model linking `#17`/`#48`/`#78`, updated repo layout, doc index, GPL-3.0-only license. No emoji headings, no em dashes.
- Updated `dux-plugin/README.md` (closes `#74` once pushed): corrected `1500ms` timer description (removed false zero-polling claim), added `<picture>` DMS screenshot and distribution section.
- Added `"screenshot"` raw GitHub URL to `dux-plugin/hyperafnan-mconnect.json`.
- **Verified:** All relative links, image references, JSON manifest, and em-dash checks passed.

**Next Steps:**
1. Commit and push `docs/dux-plugin.md` (fixes `#74`).
2. Fix Batch 1 critical/security bugs (`#1`, `#17`, `#48`) before cutting `v0.1.0` (which will also publish GitHub Release, GPG-signed tarballs, signed APK, and `mconnect-bin` on AUR).
3. Submit PR to `duxlabs-dev/dux-plugin-registry` with `dux-plugin/hyperafnan-mconnect.json`.

---

## 📦 Session 2026-12-26 (62) [01:33 IST] — AUR `mconnect-bin` Packaging & CI Publish Job

**Current State:**
- Added `packaging/aur/PKGBUILD` (`mconnect-bin`, `GPL-3.0-only`, `validpgpkeys=('48E7A7B5F7A687E326BA425307A799A546977D88')`, verified deps via `ldd` — `libopus` is statically linked) and `packaging/aur/mconnect-bin.install` (no auto-enable per AUR guidelines).
- Installs binary to `/usr/bin/mconnect`, rewrites `ExecStart=%h/.local/bin/mconnect` → `/usr/bin/mconnect` under `/usr/lib/systemd/user/mconnect.service`, PipeWire config under `/usr/share/pipewire/pipewire.conf.d/50-mconnect-mic.conf`, license, and README.
- Added `publish-aur` job to `.github/workflows/release.yml` (stable `v*` tags only: `!contains(github.ref_name, '-')`): computes tarball SHA-256, generates `.SRCINFO` via `makepkg --printsrcinfo` inside `archlinux:base-devel`, pins official `aur.archlinux.org` Ed25519 host key (`SHA256:RFzBCUItH9LZS0cKB5UE6ceAYhBD5C8GeOBip8Z11+4`), pushes to `ssh://aur@aur.archlinux.org/mconnect-bin.git` (`master`) using `AUR_SSH_PRIVATE_KEY`, and wipes temp SSH key in `if: always()`.
- Confirmed `AUR_SSH_PRIVATE_KEY` secret is present on `HyperAfnan/Mconnect` (all 8 secrets configured).

**Known Blockers / User Action Needed:**
- None! All 8 secrets configured on `HyperAfnan/Mconnect` (`ANDROID_KEYSTORE_*` x4, `GPG_*` x3, `AUR_SSH_PRIVATE_KEY`). GPG key `48E7A7B5F7A687E326BA425307A799A546977D88` is live on `hkps://keyserver.ubuntu.com`.

**Next Steps:**
1. Commit and push the AUR packaging (`packaging/aur/`) & `release.yml` changes.
2. Before cutting `v0.1.0`, fix Batch 1 critical/security bugs (`#1`, `#17`, `#48`) and finish screenshots + `README.md` overhaul (`#75`).

---

## 🔧 Session 2026-12-25 (61) [19:26 IST] — Linux Ed25519 GPG Release Signing Wired into CI

**Current State:**
- Updated `.github/workflows/release.yml` (`release` job, `v*` tags): fail-fast check for `GPG_PRIVATE_KEY_BASE64`, `GPG_KEY_FINGERPRINT`, and `GPG_PASSPHRASE`; imports into an ephemeral `mktemp -d` `GNUPGHOME` (`0700`); verifies imported key matches `GPG_KEY_FINGERPRINT`; creates detached SHA-256 ASCII-armored signatures (`*.tar.gz.asc` and `SHA256SUMS.txt.asc`, **no `.apk.asc`**) using `--passphrase-fd 0`; self-verifies every `.asc`; deletes ephemeral keyring in `if: always()`.
- Added **Installation & Release Verification** section to `README.md` with manual `gpg --import`/`--verify`/`sha256sum -c` commands, prebuilt tarball install steps, Arch AUR note, and Fedora COPR note (Debian/Ubuntu deferred).
- Previous rename commit `badabd4` is committed locally (not pushed yet).

**Known Blockers / User Action Needed:**
- None for signing! All 7 secrets (`ANDROID_KEYSTORE_*` x4 + `GPG_*` x3) are configured on `HyperAfnan/Mconnect`. Public Ed25519 key committed at `packaging/mconnect-release.asc` (`48E7A7B5F7A687E326BA425307A799A546977D88`). Back up the private key + revocation certificate offline.

**Next Steps:**
1. Verify `ci.yml` passes on `main` after pushing `badabd4` + GPG signing commit.
2. Cut first signed tag release (`v0.1.0`) when ready (after Batch 1 security fixes `#1`, `#17`, `#48` and screenshots/README overhaul `#75`).

---

## 🔧 Session 2026-12-25 (60) [19:02 IST] — Renamed `deckd` → `mconnect`

**Current State:**
- Renamed `linux/deckd/` → `linux/mconnect/` and `packaging/deckd.service` → `packaging/mconnect.service`.
- Replaced exact `deckd`/`DECKD`/`Deckd` across **48** active files (Rust crate/binary, sockets `mconnect-{control,clipboard}.sock`, state `mconnect-state.json`, thread/guard names, Dux plugin, Android CLI prompts in `DiscoveryScreen.kt` & `PairingScreen.kt`, `packaging/install.sh`, `.github/workflows/{ci,release}.yml`, `protocol/v1.md`, `README.md`, `AGENTS.md`, and active `docs/`).
- Preserved `~/.config/deck/`, `_deck._tcp.local.`, `dev.desx`, `desx_mic`, Android `DeckDiscoveryService`/`DeckDarkBg`/`DeckDanger`, and historical logs (`HANDOFF.md`, `docs/plan.md`).
- **Verified zero leftover references** (`git grep -n "deckd"` outside `HANDOFF.md`/`docs/plan.md` returned 0 hits; case-insensitive check returned only Android's `DeckDiscovery*`/`DeckDarkBg`/`DeckDanger`).
- **Tests & Checks:** `cargo test --locked` (**83 passed, 0 failed, 1 ignored**), `cargo clippy --all-targets --locked` (exit `0`), `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./gradlew testDebugUnitTest --no-daemon` (**BUILD SUCCESSFUL**), `qmllint`, `bash -n`, JSON & YAML checks all passed.
- **Local service migrated:** Stopped/removed old `deckd.service`, `~/.local/bin/deckd`, and stale `deckd-*` runtime files; installed & started `mconnect.service` (keeping `~/.config/deck/` intact, `paired_devices_count: 1`, `mconnect-{state.json,control.sock,clipboard.sock}` live at `0600`); `dms ipc call plugins reload mconnect` returned `PLUGIN_RELOAD_SUCCESS: mconnect`.

**Next Steps:**
1. Set up Linux **GPG release signing** (`SHA256SUMS.txt.asc` + tarball `.asc` in `.github/workflows/release.yml`) for Arch AUR / distro packaging repos.
2. Commit and push the `deckd` → `mconnect` rename and verify `ci.yml` + `release.yml` pass under the new names.
3. Capture Android + DMS screenshots for `README.md` (`#75`) and `dux-plugin/hyperafnan-mconnect.json`.

---

## 🔧 Session 2026-12-25 (59) [18:21 IST] — GPL-3.0 Licensing, CI/Release Workflows & Dux Registry Metadata

**Current State:**
- Added official unmodified GNU GPLv3 text at `LICENSE` (from `/usr/share/licenses/spdx/GPL-3.0-only.txt`), set `license = "GPL-3.0-only"` in `linux/deckd/Cargo.toml`, and aligned `dux-plugin/plugin.json` to `"GPL-3.0-only"`.
- Added `.github/workflows/ci.yml` (Test CI: Rust `cargo test --locked` + `cargo clippy --all-targets --locked`, Android `testDebugUnitTest` + non-blocking `lintDebug` report upload on JDK 17, Dux JSON + `qmllint`).
- Added `.github/workflows/release.yml` (`v*` tag + `workflow_dispatch`: builds `deckd-<ver>-x86_64-linux.tar.gz`, signed `mconnect-<ver>.apk`, `mconnect-dux-plugin-<ver>.tar.gz`, `SHA256SUMS.txt`, and publishes GitHub Release on tags). Fails fast if signing secrets are missing on tags (manual `allow_unsigned: true` escape hatch only for `workflow_dispatch`).
- Updated `android/app/build.gradle.kts` to read optional env vars (`VERSION_NAME`, `VERSION_CODE`, `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) while preserving local dev builds without secrets.
- Updated `packaging/install.sh` to auto-detect a sibling prebuilt `deckd` binary (or `--prebuilt`) so release tarballs install without Rust/cargo.
- Marked `test_phone_mic_lifecycle` in `linux/deckd/src/actions/discord.rs:1032` with `#[ignore = "requires live PipeWire"]` so plain `cargo test` is hermetic.
- Renamed `dux-plugin/afnan-mconnect.json` → `dux-plugin/hyperafnan-mconnect.json` and fixed `repo` URL to `https://github.com/HyperAfnan/Mconnect`.
- **Verified locally:** `cargo test --locked` (**83 passed, 0 failed, 1 ignored**), `cargo clippy --all-targets --locked` (exit `0`, 46 pre-existing warnings), `JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./gradlew testDebugUnitTest --no-daemon` (**BUILD SUCCESSFUL**), `bash -n packaging/install.sh`, JSON/YAML parse checks, and `qmllint` (0 errors).
- **Verified on GitHub Actions (`3320ffe`):** `ci.yml` **passed** (`3m28s`); `release.yml` `workflow_dispatch` run `51791353020` **passed** (`mconnect-android-apk` 12.49 MB signed, `deckd-linux-x86_64` 3.3 MB, `mconnect-dux-plugin` 0.02 MB; `Publish GitHub Release` skipped as expected on non-tag ref).

**Known Blockers / User Action Needed:**
- All 4 Android signing secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) are now configured on `HyperAfnan/Mconnect` (PKCS12 RSA-4096). Back up the keystore outside the repo.

**Next Steps:**
1. Verify Test CI (`ci.yml`) runs green on push, and run a manual `workflow_dispatch` test of `release.yml`.
2. Capture Android + DMS screenshots under `docs/assets/`, overhaul `README.md` (`#75`) and `dux-plugin/README.md` (`#74`), add `"screenshot"` URL to `dux-plugin/hyperafnan-mconnect.json`, and submit PR to `duxlabs-dev/dux-plugin-registry`.
3. Close `#55` (once pushed) and `#87` (after first CI/release run), then begin Batch 1 security/critical bug fixes (`#1`, `#17`, `#48`).

---

## 🔍 Session 2026-12-25 (58) [17:23 IST] — Filed All 91 Audit Findings as GitHub Issues (`#1`–`#91`)

**Current State:**
- Created **16 labels** (`severity:critical/high/medium/low`, `wave:1..4`, `area:linux/android/dux/protocol/docs/infra`, `security`, `architecture`) and filed all **91** review items as individual open issues on public repo `HyperAfnan/Mconnect` via `gh` CLI. **No repository source files were modified.**
- **Verified issue breakdown:**
  - **Bugs (`#1`–`#58`, `bug`):** 58 total — `severity:critical` (3: `#1` `W1-B01`, `#17` `W2-B01`, `#48` `W4-B01`), `severity:high` (21), `severity:medium` (27), `severity:low` (7).
  - **Doc Drifts (`#59`–`#76`, `documentation`):** 18 total (`W1-D01..D06`, `W2-D01..D05`, `W3-D01..D04`, `W4-D01..D03`).
  - **Architectural Proposals (`#77`–`#91`, `enhancement` + `architecture`):** 15 total (`A1`–`A15`).
  - **By wave:** `wave:1` (27), `wave:2` (27), `wave:3` (20), `wave:4` (17). `security`: 25.
- **Safety:** All issues use repo-relative file paths (no local `/home/afnan` paths or live clipboard content), and exploit PoCs for security bugs (`W2-B01`, `W4-B01`, etc.) were redacted for public issue safety.
- **Titles cleaned:** Stripped `[Wx-Bxx]`, `[Wx-Dxx]`, and `[Ax]` tags from all 91 GitHub issue titles (keeping `[Docs]` and `[Arch]` prefixes).

**Next Steps:**
1. Work through issues in batches referencing `#N` in commits/PRs — start with **Batch 1 (Critical + Security)**: `#1` (`W1-B01`), `#17` (`W2-B01`), `#48` (`W4-B01`), plus High security/correctness issues (`#3`, `#4`, `#7`–`#10`, `#18`, `#19`, `#23`, `#32`, `#36`, `#37`, `#49`).
2. Confirm `W1-B02` (`#2` `clipboard_get`) contract direction (`data` field vs JSON-in-`message`) and which `architecture` issues (`#77`–`#91`) to schedule.

---

## 🔍 Session 2026-12-25 (57) [17:06 IST] — Wave 3 Productivity & Controls Review (`M10`–`M12`) Complete (Full Audit Done)

**Current State:**
- Review-only pass completed across **M10** (clipboard sync), **M11** (notification mirroring & filtering), and **M12** (macro deck, apps, processes, metrics, OBS). **All 4 waves (`M1`–`M14`) are now complete** in `wave_reviews.md`. **No repository source files were modified.**

**Key Verified Findings (Wave 3):**
- **Bugs (13):** High `W3-B01` (no timeouts & fresh WS every 3s in `obs.rs` freezes all metrics/VC reconciliation), High `W3-B02` (Notification Privacy Mode still leaks `title` & `subtext`), High `W3-B03` (`server.rs:625` subscribes to `event_tx` before auth, triggering 3s host polling for unauthenticated peers), plus `W3-B04..B13` (no kill confirmation dialog, missing critical components, D-Bus listener doesn't reconnect, unpersisted Mute App, unbounded `debounceCache`, no TTL on Android clipboard echo hash, unbounded `send_clip_hook` / no `set_clipboard` size limit or timeout, 4 KB page-size assumption, hardcoded `google.com`, blocking `niri`/`kill` commands).
- **Stale Docs (4):** `clipboard.md`, `notifications.md`, `obs-studio.md`/`process-manager.md`, `telemetry.md`.
- **Architectural Proposals (`A13`–`A15`):** Persistent OBS v5 client with auth/timeouts/events; shared `zbus::Connection` with `NameOwnerChanged` reconnect; post-auth channel subscription + kill confirmation + `sysconf(_SC_PAGESIZE)`.

**Next Steps:**
1. User approves prioritized fix batches from `wave_reviews.md` (recommended Batch 1: **3 Critical security/stability fixes** — `W1-B01`, `W2-B01`, `W4-B01` + High security/correctness fixes).

---

## 🔍 Session 2026-12-25 (56) [17:04 IST] — Wave 4 Surfaces & Ship Readiness Review (`M13`–`M14`) Complete

**Current State:**
- Review-only pass completed across **M13** (Android shell, widget, QS tiles, Dux/DMS plugin) and **M14** (testing, docs, packaging, repo hygiene). **No repository source files were modified.**
- Appended to consolidated report `wave_reviews.md`. **Wave 3 (`M10`–`M12`)** remains unreviewed.

**Key Verified Findings:**
- **Bugs & Gaps (11):** Critical `W4-B01` (exported `DeckActionsWidgetProvider` exposes `TOGGLE_MIC`/`CAMERA`/`RECORD`/`ADB`/`SCREEN_SHARE` with no permission guard — any third-party app can trigger them), High `W4-B02` (`MConnectService.qml` passes 6-digit ADB pairing code in argv instead of `--stdin`), High `W4-B03` (Dux plugin swallows all CLI errors silently), High `W4-B08` (missing `LICENSE` despite `GPL-3.0` + no `.github/` CI), plus `W4-B04..B07`, `W4-B09..B11` (leftover QR PNG on cancel, hardcoded `/run/user/1000`, `revokeDevice` race, `"LIVE 1080p"` & disabled button dimming, `sym_def_app_icon`, `remember` vs `rememberSaveable`, `isMinifyEnabled = false`/empty ProGuard/no signingConfig, `install.sh` gaps, `agents.md` symlink, leftover `gradle-wrapper/` dir, 84 Rust vs 14 Android tests).
- **Stale Docs (3):** `docs/dux-plugin.md`, `README.md`, and `DeckActionsWidgetProvider.kt` KDoc.
- **Verification:** `qmllint dux-plugin/*.qml dux-plugin/*/*.qml` passed with **0 errors**; `packaging/app-release-signed.apk` confirmed untracked in git (`git repo size: 13.36 MiB`).
- **Architectural Proposals (`A10`–`A12`):** Unexported `WidgetActionReceiver`; GitHub Actions CI + release signing; centralized Dux subprocess/error runner with `--stdin`.

**Next Steps:**
1. Complete **Wave 3 (`M10`–`M12`: Clipboard, Notifications, Macro Deck/Apps/Processes/Metrics/OBS)**, then prioritize and batch fixes from `wave_reviews.md`.

---

## 🔍 Session 2026-12-25 (55) [17:02 IST] — Wave 2 Core Features Review (`M5`–`M9`) Complete

**Current State:**
- Review-only pass completed across **M5** (phone mic & audio pipeline), **M6** (audio auto-routing), **M7** (Discord VC & segmented recording), **M8** (virtual camera), and **M9** (wireless ADB & `scrcpy` screen share). **No repository source files were modified.**
- Consolidated Wave 1 + Wave 2 report saved to artifact `wave_reviews.md`.

**Key Verified Findings:**
- **Bugs (18):** Critical `W2-B01` (path traversal in `discord_chunk_ack` `session_id` allows deleting `chunk_*.opus` outside `/tmp/mconnect_recordings/`), plus High bugs including unvalidated `preferred_device`/`fps`/`port` in `camera_start` (`W2-B02`), single-accept/no-timeout camera listener + token broadcast (`W2-B03`), `PhoneMicStreamer.stopStreaming()` race (`W2-B04`), `OpusEncoderWrapper` ignoring `INFO_OUTPUT_FORMAT_CHANGED` (`W2-B05`), blocking `std::process::Command` & `stdin.write_all` on Tokio threads (`W2-B06`), predictable `/tmp/mconnect_recordings` without `0700` (`W2-B07`), `screen_share::start_for_peer` TOCTOU double-spawn (`W2-B08`), and `disable_wireless_adb` failing on mDNS serials (`W2-B09`). Also `W2-B10..B18` (hardcoded PCI card ID, `pkill -f`, mono/stereo mismatch, `OggOpusStitcher` fallback deletion, `audio_router` false active flag, `switchLens` resolution drop, `KEYCODE_POWER` 26 vs `KEYCODE_SLEEP` 223, argv pairing code, TileService scope leaks).
- **Stale Docs (5):** `camera.md`, `audio.md`, `discord-recording.md`, `protocol/v1.md` §9 (4 conflicting recording paths!), and `audio-routing.md`.
- **Architectural Proposals (`A6`–`A9`):** Native `pipewire-rs` / `pactl subscribe` over polling; async `MediaCodec.Callback` for Opus; `LifecycleService` or Camera2 direct surface; private `$XDG_STATE_HOME` recording dir + allowlisted session IDs.

**Next Steps:**
1. Continue review-only pass with **Wave 3 (`M10`–`M12`)**: clipboard sync, notification mirroring, and macro deck / system actions / metrics / processes / OBS.

---

## 🔍 Session 2026-12-25 (54) [16:50 IST] — Wave 1 Foundation Review (`M1`–`M4`) Complete

**Current State:**
- Review-only pass completed across **M1** (protocol & shared models), **M2** (daemon core, CLI & config), **M3** (discovery, pairing & TLS), and **M4** (transport, session & lifecycle). **No repository source files were modified**; live `deckd.service` (PID `2479`) and `~/.config/deck/` remain untouched.
- Full report with live PoC outputs, code-vs-doc comparisons, and cited architectural proposals saved to artifact `wave1_review.md`.

**Key Verified Findings:**
- **Bugs (16):** Critical `W1-B01` (20 KB single frame kills WS due to `max_frame_size = 16 KB` vs 1 MB clipboard contract — live reproduced in `journalctl`), plus High/Medium bugs including `clipboard_get` schema mismatch (`W1-B02`), malformed `hello`/`pair_request` dropping WS without `auth_error` (`W1-B03`, live reproduced), `deckd --config` ignoring custom dir for identity/devices (`W1-B04`, live reproduced), multi-client `runtime_state` overwrite & cross-session teardown (`W1-B05`), IPv6 camera host parsing bug (`W1-B06`), UDP discovery ignoring `bind_address` (`W1-B07`), silent plaintext TLS fallback (`W1-B08`), unauthenticated `ping` (`W1-B09`, live reproduced), denied pairing keeping socket open (`W1-B10`), `mtime` committed before load (`W1-B11`), non-`@Volatile` TLS pin (`W1-B12`), IPC silent invalid JSON drop (`W1-B13`, live reproduced), disconnected clipboard residue (`W1-B14`, live verified), and `FLAG_KEEP_SCREEN_ON` / redundant `promoteForeground` (`W1-B15`).
- **Stale Docs:** `docs/connectivity.md`, `docs/security.md`, `docs/daemon.md`, `docs/android-app.md`, `docs/limitations.md`, and `protocol/v1.md` have verified code mismatches.
- **Architectural Proposals (`A1`–`A5`):** Migrate deprecated `EncryptedSharedPreferences` → DataStore + Tink; evaluate mTLS (KDE Connect model); replace `500ms` polling + file pairing + single `broadcast` with IPC + `watch`/`broadcast` split + session map; upgrade `targetSdk` 34 → 35/36 & split `server.rs`/`DeckConnectionManager.kt`; standardize on RFC 6455 Ping/Pong and raise WS limits to match clipboard cap.

**Next Steps:**
1. User decides which Wave 1 fixes/architectural upgrades to apply now vs defer, or whether to proceed straight into **Wave 2 (`M5`–`M9`)** review first.

---

## 📺 Session 2026-12-25 (53) [00:25 IST] — Screen Share Display Env, stderr, ADB Dedup & Paired Count Fixed ✅

**Current State:**
- Remote screen sharing, wireless ADB deduplication, and `paired_devices_count` updates are fixed, deployed, and verified live on `deckd.service` (PID `74814`, idle RSS **10,668 KB / ~10.4 MB**).
- Signed Android APK updated at `packaging/app-release-signed.apk` and **installed** on `realme RMX3868` via Wireless ADB (`adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp`).

**Recent Changes:**
1. **Systemd ordering (`packaging/deckd.service` & `~/.config/systemd/user/deckd.service`):** Switched `After=` and `WantedBy=` to `graphical-session.target` (reenabled symlink under `graphical-session.target.wants/`). Fixes the 5-second login race where `deckd` started before Wayland/X11 vars were exported.
2. **Dynamic display env + full `stderr` logging (`linux/deckd/src/actions/screen_share.rs`):**
   - Added `parse_systemd_env()`, `detect_display_sockets()`, and `resolve_display_env()` checking live `WAYLAND_DISPLAY` / `DISPLAY` sockets, falling back to `systemctl --user show-environment` (`2s` timeout) and Unix socket scanning (`$XDG_RUNTIME_DIR/wayland-*` excluding `*.lock`, `/tmp/.X11-unix/X*`). Fails fast with a clear error if no display exists.
   - Raised `MAX_STDERR_LINES` from `6` to `12`, added `select_scrcpy_error()` (prefers first `ERROR:` line, then last `WARN:`, avoiding the SDL → `adb start-server` cascade), and logged full `stderr_tail` via `stderr = %tail.join(" | ")`.
   - Added 3 unit tests (`test_parse_systemd_env_filters_allowlisted_keys`, `test_detect_display_sockets_skips_lock_and_finds_sockets`, `test_select_scrcpy_error_prefers_first_error_line`).
3. **ADB transport deduplication (`linux/deckd/src/actions/wireless_adb.rs`):**
   - Sorted `parse_all_adb_devices_with_mdns()` to prefer `._adb-tls-connect._tcp` serials over direct `ip:port`.
   - Added `500ms` grace re-check before `adb connect` so host `adb`'s mDNS auto-connect is reused.
   - Added `select_primary_and_redundant_serials()` and disconnected redundant direct `ip:port` transports after connect when an mDNS serial exists (while `disconnect_for_peer()` still cleans up all matching serials).
   - Added unit test `test_select_primary_and_redundant_prefers_mdns_serial`.
4. **Immediate paired count (`linux/deckd/src/server.rs`):** Called `runtime_state::update_paired_count(paired_count)` right after saving an approved pairing.
5. **UDP log noise (`android/app/src/main/java/dev/desx/discovery/DeckDiscoveryService.kt`):** Skipped non-`"announce"` datagrams before JSON decoding and lowered parse-error logging from `Log.d` to `Log.v`.

**Verification & Deployment:**
- `cargo test --manifest-path linux/deckd/Cargo.toml`: **84 passed; 0 failed** (`0.30s`).
- `cargo build --release --manifest-path linux/deckd/Cargo.toml`: **0 warnings**, deployed to `~/.local/bin/deckd`, `deckd.service` reenabled under `graphical-session.target` and restarted (PID `74814`, RSS **10,668 KB / ~10.4 MB**).
- `/proc/74814/environ` verified to contain `WAYLAND_DISPLAY=wayland-1`, `DISPLAY=:0`, `NIRI_SOCKET`, `XDG_SESSION_TYPE=wayland`, `XDG_CURRENT_DESKTOP=niri`.
- Live test: `deckd screen start` connected cleanly, logged `Disconnected redundant direct wireless ADB transport serial=192.168.29.40:36465 kept=adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp`, `adb devices -l` showed **1** transport, `deckd screen status` showed `active=true` (`pid=75076`), `deckd-state.json` showed `paired_devices_count: 1`, and `deckd screen stop` cleanly stopped `scrcpy` and disabled Wireless Debugging.
- `android/gradlew -p android testDebugUnitTest assembleRelease` (Java 21): **BUILD SUCCESSFUL** (`3m 59s`), signed & verified at `packaging/app-release-signed.apk`.

**Decisions & Rationales:**
- Handled ADB dedup inside `wireless_adb.rs` instead of setting `ADB_MDNS_AUTO_CONNECT=0` so host CLI / Android Studio `adb` behavior stays intact.
- Kept `XDF_CURRENT_DESKTOP=COSMIC` in `/etc/environment:5` as an out-of-scope manual host tweak (`sudo`).

**Known Issues & Blockers:**
- Pre-existing Gradle warning: deprecated `dhcpInfo` in `DeckDiscoveryService.kt:334`.

**Next Steps:**
1. Remove the stale `/etc/environment:5` typo (`XDF_CURRENT_DESKTOP=COSMIC`) manually with `sudo` (no passwordless sudo available; do not replace it with `XDG_CURRENT_DESKTOP=niri` since Niri exports that per session).

---

## 🧹 Session 2026-12-24 (52) [18:25 IST] — Repo Cleanup (Groups 2, 3, 4) ✅

**Current State:**
- All stale/superseded docs, unreferenced screenshots, and duplicate/old APKs removed (~35.5 MB reclaimed on disk); `packaging/app-release-signed.apk` (Dec 24) and `.idsig` remain intact.
- Code, daemon, and Android app untouched; previous `30debe7` build/test state still valid.

**Recent Changes:**
- **Stale docs removed:** `issues.md`, `bugs.md` (untracked), `docs/protocol.md`, `docs/decisions/0006-plaintext-websocket-pending-tls.md`.
- **Links updated:** Repointed references in `README.md`, `docs/README.md`, `docs/architecture.md`, `docs/audio.md`, `docs/connectivity.md`, `docs/development.md`, `docs/features/*.md` to `protocol/v1.md`, and marked ADR `0006` superseded in `docs/decisions/README.md`.
- **`HANDOFF.md` trimmed:** Reduced from 2,326 lines to ~376 lines (retaining Sessions 40–51; Sessions 1–39 archived in git history).
- **Screenshots removed:** 7 root PNGs, 4 ignored `dux-plugin/*.png`, and tracked `dux-plugin/screenshot.png`.
- **Old APKs removed:** `packaging/app-debug.apk`, `android/app-release-signed.apk`, and `android/app-release-signed.apk.idsig`.

**Decisions & Rationales:**
- Kept `HANDOFF.md` (mandatory per `AGENTS.md`) and trimmed historical sessions instead of deleting it.
- Note: `docs/dux-plugin.md` still has `"screenshot": "screenshot.png"` as an example registry snippet (left intact).

**Known Issues & Blockers:**
- None.

**Next Steps:**
1. Commit this cleanup if satisfied.
2. Optionally remove Group 1 (`android/gradle/wrapper/gradle-wrapper/`, `agents.md`, `android/app/proguard-rules.pro`) or Group 5 if desired.

---

## 🔄 Session 2026-12-24 (51) [17:51 IST] — DMS Bar & Card Toggles for Mic, Record & Camera ✅

**Current State:**
- Session 50 DMS live-sync fixes are committed on `main` as `f65f862` (`fix(dms): live FileView state sync, unconditional WS cleanup, and bar badges`).
- Clickable toggle buttons for **Camera**, **Mic**, and **Recording** are implemented across `protocol/v1.md`, `linux/deckd`, `android/`, and `dux-plugin/`, built, verified, and deployed on the Linux host. Signed Android APK is ready at `packaging/app-release-signed.apk` (not yet installed on the phone).

**Recent Changes:**
1. **Protocol (`protocol/v1.md`):** Added Section 15 specifying `mic_set_enabled` and `camera_set_enabled` Daemon → Client events (`{ "enabled": bool }`).
2. **Linux Daemon (`linux/deckd/`):**
   - `src/runtime_state.rs`: Added `is_mic_active() -> bool` and `is_camera_active() -> bool`.
   - `src/server.rs`: Added control-socket IPC handlers `"mic_toggle"`, `"camera_toggle"`, and `"record_toggle"` (sending Daemon → Client events via `state_ref.event_tx` and invoking `discord::toggle_vc_record().await`).
   - `src/main.rs`: Added `Commands::Toggle { target: ToggleTarget }` (`deckd toggle mic|record|camera`).
   - `src/actions/wireless_adb.rs`: Fixed flaky `HashMap` ordering assertion in `test_parse_adb_mdns_services_and_matching_serial` to accept either matching TLS port (`46845 | 47000`).
3. **Android (`android/app/src/main/java/dev/desx/`):**
   - `model/Protocol.kt`: Added `RemoteToggleEventData(val enabled: Boolean = false)`.
   - `connection/DeckConnectionManager.kt`: Handled `mic_set_enabled` and `camera_set_enabled` events via `onMicSetEnabledListener` / `onCameraSetEnabledListener`.
   - `session/DeckSession.kt`: Wired both listeners to `DeckService.setMic(appContext, enabled)` and `DeckService.setCamera(appContext, enabled)`.
4. **Dux / DMS Plugin (`dux-plugin/`):**
   - `services/MConnectService.qml`: Added `micToggleProc`, `recordToggleProc`, `cameraToggleProc` and `toggleMic()`, `toggleRecord()`, `toggleCamera()` calling `deckd toggle mic|record|camera`.
   - `MConnectWidget.qml`: Converted horizontal bar pill **Camera**, **Mic**, and **Recording** icons into clickable `Rectangle` + `MouseArea` toggle buttons (`mouse.accepted = true` so clicks do not open Control Center), visible when `connected` or active (dimmed when off, green/red when active).
   - `components/HardwareStatusCard.qml`: Added **Start / Stop** toggle buttons on **Virtual Webcam**, **Phone Microphone**, and **Mic Recording** rows.

**Verification & Deployment:**
- `qmllint dux-plugin/services/MConnectService.qml dux-plugin/MConnectWidget.qml dux-plugin/components/HardwareStatusCard.qml`: **0 errors**.
- `cargo test --manifest-path linux/deckd/Cargo.toml`: **80 passed; 0 failed** (`0.25s`).
- `cargo build --release --manifest-path linux/deckd/Cargo.toml`: **0 warnings** (`48.00s`), deployed to `~/.local/bin/deckd`, `deckd.service` restarted (PID `711446`, idle RSS **10,128 KB / ~9.9 MB**), `deckd toggle --help` verified.
- `android/gradlew -p android testDebugUnitTest assembleRelease` (Java 21): **BUILD SUCCESSFUL** (`1m 39s`, 0 warnings), signed & verified at `packaging/app-release-signed.apk`.

**Decisions & Rationales:**
- Reused existing headless `DeckService.setMic` / `DeckService.setCamera` entry points so remote toggles from the desktop work without opening `MainActivity`.
- Set `mouse.accepted = true` on bar pill icon `MouseArea`s so toggling mic/record/camera directly from the bar does not also trigger opening the Control Center popup.
- Kept `deckd toggle record` purely host-side (`discord::toggle_vc_record()`) so it works immediately even before the updated APK is installed.

**Known Issues & Blockers:**
- Remote `mic` and `camera` toggles require installing the newly signed `packaging/app-release-signed.apk` on the phone (`adb -s "<serial>" install -r packaging/app-release-signed.apk`).

**Next Steps:**
1. Install `packaging/app-release-signed.apk` on the phone.
2. Reload DMS shell so Quickshell picks up the updated `dux-plugin` files.
3. Verify clicking the bar pill **Camera**, **Mic**, and **Recording** buttons and Control Center **Start / Stop** buttons live.
4. Commit Session 51 changes when ready.

---

## 🔄 Session 2026-12-24 (50) [17:46 IST] — DMS Live State Sync & Daemon Disconnect Cleanup Fixed ✅

**Root Causes Fixed:**
1. **Stale DMS UI (`dux-plugin/services/MConnectService.qml`):** `reloadState()` called `stateWatcher.text()` without `reload()` or `blockAllReads: true`, atomic `fs::rename()` can drop `inotify` watches, and `retryTimer` stopped permanently once `daemonRunning` became `true`.
2. **Leaked `connected_count` & skipped teardown (`linux/deckd/src/server.rs`):** Early `?`/`return Err` exits on `ws.next()` / `ws.send()` skipped `set_client_disconnected()` and all `reconcile_client_disconnect()` hooks (explaining `connected_count: 5` for 1 `ESTAB` socket).
3. **Missing runtime state tracking (`runtime_state.rs`, `discord.rs`, `audio_router.rs`):** `recording_active` wasn't tracked and `set_headphone_active()` was never called.
4. **DMS UI bugs & missing badges (`MConnectWidget.qml`, `HardwareStatusCard.qml`):** Undefined `connectedDeviceName` property, `"CONNECTING"` label during `"pairing"`, hardcoded `"Synced"` Clipboard badge, missing **Mic Recording** row, and missing **Screen Share** / **Wireless ADB** / **Recording** bar pill icons.

**Changes Implemented:**
1. **`linux/deckd/src/server.rs`:** Split `handle_connection()` / `run_ws_session()` so disconnect teardown & `set_client_disconnected()` run unconditionally on `Ok` and `Err`; added `45s` idle read timeout on `ws.next()`.
2. **`linux/deckd/src/runtime_state.rs`, `discord.rs`, `audio_router.rs`:** Added `recording_active` (cleared on `connected_count == 0`), change-guarded `set_headphone_active()` / `set_recording_active()`, wired both callers, and extended `test_runtime_state_transitions`.
3. **`dux-plugin/services/MConnectService.qml`:** Enabled `blockAllReads: true`, called `stateWatcher.reload()` before `text()`, deduplicated via `lastStateRaw`, kept lightweight `1500ms` refresh timer active, and exposed `recordingActive`.
4. **`dux-plugin/MConnectWidget.qml` & `components/HardwareStatusCard.qml`:** Fixed `connectedDeviceName` → `clientName`; added `screen_share`, `developer_mode`, and `fiber_manual_record` bar pill badges (plus red vertical-pill dot while recording); added **Mic Recording** row; added `"PAIRING"` badge; made Clipboard Sync status reactive (`Active`/`Ready`/`Offline`).

**Verification & Deployment:**
- `qmllint`: **0 errors** across all modified QML files.
- Rust tests: **80 / 80 passing** (`0.21s`).
- Release build: **0 warnings**, deployed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- Live verification: `deckd-state.json` shows `"connected_count": 1` (matches single `ESTAB` socket on `:8765`), `"headphone_active": true`, `"recording_active": false`, idle RSS **10,648 KB (~10.4 MB)**.

**Next Steps:**
- Reload DMS shell once so Quickshell loads the updated `MConnectService.qml` singleton, then verify bar icons & Control Center rows update live during Screen Share, ADB, Mic, Recording, and Camera toggles.
- Commit when ready.

---

## 🔳 Session 2026-12-24 (49) [17:13 IST] — 4 Remaining Quick Settings Tiles Added & APK Signed ✅

**Objective:**
Match the 5 home screen widget actions with Android Quick Settings tiles (alongside existing `ClipboardTileService` and `ScreenShareTileService`).

**Changes Implemented:**
1. **New `TileService` classes (reusing `ic_widget_*.xml` icons):**
   - `android/app/src/main/java/dev/desx/adb/WirelessAdbTileService.kt` (`Wireless ADB`)
   - `android/app/src/main/java/dev/desx/audio/PhoneMicTileService.kt` (`Phone Mic`, headless via `DeckService.setMic` with `MainActivity` permission fallback)
   - `android/app/src/main/java/dev/desx/audio/MicRecordTileService.kt` (`Mic Record`, `discord_record_toggle`)
   - `android/app/src/main/java/dev/desx/camera/VirtualCameraTileService.kt` (`Virtual Camera`, headless via `DeckService.setCamera` with `MainActivity` permission fallback)
2. **`AndroidManifest.xml` & `res/values/strings.xml`:**
   - Registered all 4 tile services with `BIND_QUICK_SETTINGS_TILE` and added tile labels.

**Verification & Build Status:**
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease` **BUILD SUCCESSFUL** (`29s`, **0 warnings**).
- Signed & verified APK at `packaging/app-release-signed.apk`.

**Next Steps:**
- Install `packaging/app-release-signed.apk`, add desired Quick Settings tiles in Android shade, and test headlessly alongside the home screen widget.
- Commit widget + headless `DeckService` + Quick Settings tiles when ready.

---

## 🎛️ Session 2026-12-24 (48) [17:10 IST] — Headless Widget Toggles for Mic & Camera Built & Signed ✅

**Objective:**
Allow **Mic** and **Camera** widget taps to toggle silently in the background without opening `MainActivity` (matching **Screen Share**, **ADB**, and **Record**), falling back to `MainActivity` only if runtime permission is missing or Android 14–16 refuses `startForeground` promotion.

**Changes Implemented:**
1. **`android/app/src/main/java/dev/desx/service/DeckService.kt`:**
   - Added minimal headless `ServiceLifecycleOwner` (`LifecycleRegistry`, `RESUMED` while camera active, `CREATED` when inactive, `DESTROYED` on teardown) since `PhoneCameraStreamer` renders directly to a `MediaCodec` `inputSurface` with no `PreviewView`.
   - Added `ACTION_CAMERA_ON` / `ACTION_CAMERA_OFF` and `DeckService.setCamera(context, enabled)`.
   - Preserved both `mic` and `cam` foreground-service flags across `ACTION_MIC_ON/OFF` and `ACTION_CAMERA_ON/OFF` (fixes dropping `camera` FGS type when toggling mic while streaming camera).
   - Falls back cleanly to `MainActivity` (`EXTRA_WIDGET_ACTION`) only if `promoteForeground()` is rejected by the OS.
2. **`android/app/src/main/java/dev/desx/widget/DeckActionsWidgetProvider.kt` & `AndroidManifest.xml`:**
   - Switched **Mic** (`ACTION_TOGGLE_MIC`) and **Camera** (`ACTION_TOGGLE_CAMERA`) to silent `BroadcastReceiver` intents (opening `MainActivity` only when `RECORD_AUDIO` / `CAMERA` permission is not granted).

**Verification & Build Status:**
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease` **BUILD SUCCESSFUL** (`34s`, **0 warnings**).
- Signed & verified APK at `packaging/app-release-signed.apk`.

**Next Steps:**
- Install updated APK (`adb -s <serial> install -r packaging/app-release-signed.apk`) and test all 5 widget toggles headlessly on Realme UI / Android 16 (verify whether `promoteForeground(mic/cam)` succeeds silently or triggers the `MainActivity` fallback).
- Commit when ready.

---

## 🧩 Session 2026-12-24 (47) [17:05 IST] — Android Home Screen Actions Widget Built & Signed ✅

**Objective:**
Add a native Android home screen widget (zero new dependencies, zero polling) with quick toggles for **Screen Share**, **Wireless Debugging**, **Mic**, **Mic Recording** (`discord_record_toggle`), and **Camera**.

**Changes Implemented:**
1. **Resources (`android/app/src/main/res/`):**
   - Drawables matching M3 dark theme (`Color.kt`): `bg_widget_container.xml`, `bg_widget_tile_idle.xml`, `bg_widget_tile_active.xml`, `bg_widget_tile_danger.xml`, `bg_widget_dot_online.xml`, `bg_widget_dot_offline.xml`, plus vector icons `ic_widget_adb.xml`, `ic_widget_mic.xml`, `ic_widget_record.xml`, `ic_widget_camera.xml` (reusing `ic_tile_screen_share.xml`).
   - Layout `layout/widget_mconnect_actions.xml` (header with connection dot/host + 5 equal-width tactile action tiles, `minHeight="48dp"`).
   - Metadata `xml/widget_mconnect_actions_info.xml` (`4x1` resizable, `updatePeriodMillis="0"`).
   - Strings added in `values/strings.xml`.
2. **Provider & Reactive Updater (`android/app/src/main/java/dev/desx/widget/DeckActionsWidgetProvider.kt`):**
   - Background-safe actions (**Screen Share**, **ADB**, **Record**, **Mic stop**, **Camera stop**) execute silently via broadcast without opening the app.
   - Starting **Mic** or **Camera** routes through `MainActivity` (`EXTRA_WIDGET_ACTION`) so runtime permissions, Android 14–16 FGS rules, and CameraX `LifecycleOwner` always succeed.
   - `startObserving()` combines session `StateFlow`s and short-circuits immediately when zero widgets are placed.
3. **Wiring (`AndroidManifest.xml`, `DesxApp.kt`, `MainActivity.kt`):**
   - Registered `DeckActionsWidgetProvider` receiver and set `MainActivity` `launchMode="singleTop"`.
   - Started widget observer in `DesxApp.onCreate()`.
   - Added `captureWidgetAction()` / `onNewIntent()` / `LaunchedEffect(pendingWidgetAction)` in `MainActivity.kt`.

**Verification & Build Status:**
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease` **BUILD SUCCESSFUL** (`1m 30s`, **0 warnings**).
- Signed & verified APK at `packaging/app-release-signed.apk` (not installed yet — let user install or ask to install).

**Next Steps:**
- Install `packaging/app-release-signed.apk` onto phone (`adb -s <serial> install -r packaging/app-release-signed.apk`), add the **MConnect** widget on the home screen, and verify all 5 buttons + live state sync.
- Commit when ready.

---

## 🔌 Session 2026-12-24 (46) [16:58 IST] — Auto-Disable Wireless Debugging on `screen stop` / `screen off` ✅

**Objective:**
Ensure `deckd screen stop`, `deckd screen off`, and `screen_share_stop` automatically disable wireless debugging when ending a screen-share session (leaving daemon `shutdown()` unchanged so restarting `deckd.service` does not unexpectedly turn off Wireless Debugging).

**Changes Implemented:**
1. **`linux/deckd/src/actions/screen_share.rs`:**
   - Added `disable_wireless_adb()` and `stop_and_disable_adb(peer_ip)` (stops `scrcpy`, disconnects host wireless `adb`, sends `adb_wireless_set_enabled { enabled: false }` to phone).
   - Updated `stop_and_power_off(peer_ip)` to stop `scrcpy`, send `keyevent 26` **first**, and then call `disable_wireless_adb()` (even if `keyevent 26` or device lookup fails).
2. **`linux/deckd/src/actions/mod.rs`, `src/server.rs`, `src/main.rs`:**
   - Routed `"screen_share_stop"` and `"screen_stop"` through `stop_and_disable_adb(peer_ip)`.
   - Updated `ScreenAction::Stop` and `ScreenAction::Off` CLI help text.

**Verification & Deployment:**
- Rust tests: **80 / 80 passing** (`0.20s`).
- Release build: **0 warnings**, installed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- Verified `deckd screen --help` reflects updated descriptions; idle RSS **10,140 KB (~9.9 MB)**.

**Notes:**
- Host-side `adb` disconnect always runs; toggling Android's `adb_wifi_enabled` switch off remotely still requires `WRITE_SECURE_SETTINGS` on the phone (on Realme UI / ColorOS, `persist.sys.permission.enable` must allow it).

**Next Steps:**
- Live test `deckd screen stop` and `deckd screen off` to confirm `adb` disconnects and Wireless Debugging turns off cleanly.
- Commit when ready.

---

## 🔒 Session 2026-12-24 (45) [16:54 IST] — `deckd screen off` Added & Deployed ✅

**Objective:**
Add `deckd screen off` CLI command (local daemon IPC only) to stop any active `scrcpy` screen share session and send `adb -s <serial> shell input keyevent 26` to turn off the phone screen.

**Changes Implemented:**
1. **`linux/deckd/src/actions/wireless_adb.rs`:**
   - Added `validate_adb_serial()`, `resolve_connected_device(peer_ip)`, and `send_power_key(serial)` (explicit argv `["-s", serial, "shell", "input", "keyevent", "26"]` with timeout).
   - Added unit test `test_validate_adb_serial`.
2. **`linux/deckd/src/actions/screen_share.rs`:**
   - Added `stop_and_power_off(peer_ip)`: stops `scrcpy` first (avoiding `-w`/stay-awake races), resolves connected wireless serial (works with both `ip:port` and `adb-..._adb-tls-connect._tcp`, even if screen share wasn't active), and sends `keyevent 26`.
3. **`linux/deckd/src/server.rs` & `src/main.rs`:**
   - Wired `"screen_off"` handler on `deckd-control.sock` and `ScreenAction::Off` (`deckd screen off`).
   - No wire protocol changes (`protocol/v1.md` unchanged since this is host-local CLI/IPC only).

**Verification & Deployment:**
- Rust tests: **80 / 80 passing** (`0.20s`).
- Release build: **0 warnings**, installed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- Verified `deckd screen --help` lists `off`, `deckd screen status` → `idle`, idle RSS **10,136 KB (~9.9 MB)**.

**Next Steps:**
- Live test `deckd screen off` with an active wireless screen-share session (and note: if `keyevent 26` ever wakes an already-off phone, consider switching to `keyevent 223` / `KEYCODE_SLEEP`).
- Commit when ready.

---

## ✨ Session 2026-12-23 (44) [12:56 IST] — Block 3 (`3A`–`3D`) Implemented, Deployed & APK Signed ✅

**Objective:**
Implement `block3_screen_share_polish_plan.md` covering:
- **3A:** First-time Wireless Debugging pairing-code helper (`_adb-tls-pairing._tcp`).
- **3B:** Screen-share quality presets, mode toggles, and virtual display (`scrcpy --new-display`).
- **3C:** Android Quick Settings tile (`ScreenShareTileService`).
- **3D:** `Icons.AutoMirrored.Filled.*` cleanup in `WirelessAdbCard.kt`.

**Changes Implemented:**
1. **Protocol (`protocol/v1.md`):**
   - Added `adb_wireless_pair` command (6-digit code only, never logged) and extended `screen_share_start` with optional `new_display` / `new_display_spec`.
2. **Linux Daemon (`linux/deckd`):**
   - `src/actions/wireless_adb.rs`: Added `validate_pairing_code()`, `redact_pairing_code()`, `find_mdns_pairing_port_for_ip()`, generic `discover_mdns_service_port()` (`adb mdns services` first, temporary `mdns-sd` fallback), and `pair_for_peer()` (pairs and auto-connects, redacting code from all outputs/logs). Added unit test `test_validate_and_redact_pairing_code`.
   - `src/config.rs` & `src/actions/screen_share.rs`: Added `new_display` / `new_display_spec` config fields, strict `validate_display_spec()` (`WxH` or `WxH/DPI`, dims `360..=3840`, dpi `72..=640`), and `--new-display[=<spec>]` handling in `build_scrcpy_args()`. Added unit test `test_validate_display_spec`.
   - `src/actions/mod.rs`, `src/server.rs`, `src/main.rs`: Wired `adb_wireless_pair`, IPC `"adb_pair"`, `deckd adb pair [CODE] [--stdin]`, and `--new-display` / `--display-spec` on `deckd screen start`.
3. **Android App (`android/`):**
   - Added `AdbWirelessPairPayload` & `ScreenShareStartParams` in `Protocol.kt` + unit test in `ScreenShareProtocolTest.kt`.
   - Added `ScreenSharePrefs.kt` (persists `SMOOTH`/`BALANCED`/`SHARP` preset + `Audio`, `Screen Off`, `Stay Awake`, `View Only`, `Virtual Display` flags) and `ScreenShareTileService.kt` (+ `ic_tile_screen_share.xml`, `tile_screen_share` string, manifest entry).
   - Updated `DeckConnectionManager.kt`, `DeckSession.kt`, `WirelessAdbCard.kt` (inline 6-digit pairing input, collapsible **Options** chips, `Icons.AutoMirrored.Filled.ScreenShare` / `StopScreenShare`), `ToolsAndDevicesTab.kt`, `DeckScreen.kt`, and `MainActivity.kt`.
4. **Dux Control Center (`dux-plugin/`):**
   - Added `pairWirelessAdb(code)`, preset/mode properties, and flag-building `startScreenShare()` in `services/MConnectService.qml`.
   - Added inline 6-digit pairing input (when `pair_required`) and expandable preset/toggle chips (`720p`/`1280`/`Native`, `Audio`, `Screen Off`, `Virtual`) in `components/HardwareStatusCard.qml`.

**Verification & Deployment:**
- Rust tests: **79 / 79 passing** (`0.23s`).
- Rust release build: **0 warnings**, deployed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- `deckd check` passed; `deckd adb status` → `disconnected`; `deckd screen status` → `idle`; idle RSS **10,380 KB (~10.1 MB)**.
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease` **BUILD SUCCESSFUL** (`1m 9s`, **0 Kotlin warnings**).
- Signed & verified APK at `packaging/app-release-signed.apk`.

**Next Steps:**
- Install `packaging/app-release-signed.apk` on phone (`adb install -r packaging/app-release-signed.apk`) and add the **Screen Share** Quick Settings tile in Android shade.
- Live test presets (`Smooth`/`Balanced`/`Native`), `Screen Off`, `Virtual Display` (`--new-display`), Quick Settings tile, and pairing-code helper (plus reload DMS shell if cached).
- Commit Block 3 when ready.

---

## 📺 Session 2026-12-23 (43) [12:48 IST] — Block 2 Wireless Screen Sharing (`scrcpy 5.1`) Implemented & Deployed ✅

**Objective:**
Implement `screen_share_block2_plan.md` (Building Block 2) across `protocol/v1.md`, `linux/deckd`, `dux-plugin/`, and `android/`, reusing Block 1 (`wireless_adb.rs`) with zero new crates and zero idle polling.

**Changes Implemented:**
1. **Protocol (`protocol/v1.md`):**
   - Added Section 14 (`screen_share` capability, commands `screen_share_start`, `screen_share_stop`, `screen_share_get_state`, event `screen_share_state`).
2. **Linux Daemon (`linux/deckd`):**
   - Added `ScreenShareConfig` (`#[serde(default)]`, defaults: `max_size=1280`, `max_fps=60`, `video_bit_rate_mbps=8`, `audio=true`, `stay_awake=true`, `turn_screen_off=false`, `view_only=false`) in `src/config.rs` + round-trip unit test.
   - Added `ensure_connected_serial(peer_ip, allow_remote_enable)` in `src/actions/wireless_adb.rs` and marked unused test-only wrappers `#[cfg(test)]` (eliminating all release warnings).
   - Added `src/actions/screen_share.rs`: typed range validation (`max_size` `0` or `360..=4096`, `max_fps` `1..=120`, `video_bit_rate_mbps` `1..=50`), sanitized `--window-title`, explicit-argv `scrcpy 5.1` spawn, bounded stderr tail capture, event-driven `child.wait()` watcher (no polling), clean `SIGTERM` (`2s` grace) → `SIGKILL` stop, single-session guard, and `shutdown()` hook. Added 5 unit tests.
   - Added `ScreenShareRuntimeInfo`, `set_screen_share_state()`, and `get_connected_client_name()` in `src/runtime_state.rs`.
   - Wired `screen_share_*` actions in `src/actions/mod.rs`, `"screen_share"` capability + `screen_start`/`screen_stop`/`screen_status` control-socket IPC in `src/server.rs`, and `deckd screen start|stop|status [--json]` + `init()` + `shutdown()` in `src/main.rs`.
3. **Dux Control Center (`dux-plugin/`):**
   - Bound `screenShare*` state and added `startScreenShare()` / `stopScreenShare()` in `services/MConnectService.qml`.
   - Added compact **Screen Share** row with `LIVE`/`STARTING`/`STOPPING`/`ERROR`/`OFF` badge and **Start / Stop** button in `components/HardwareStatusCard.qml`.
4. **Android App (`android/`):**
   - Added `ScreenShareStateData` in `Protocol.kt` + `ScreenShareProtocolTest.kt`.
   - Wired `_screenShareState`, event handler, and `startScreenShare`/`stopScreenShare`/`queryScreenShareState` in `DeckConnectionManager.kt` and `DeckSession.kt`.
   - Added compact **Screen Share (scrcpy)** row inside `WirelessAdbCard.kt` and wired through `ToolsAndDevicesTab.kt`, `DeckScreen.kt`, and `MainActivity.kt` (`onResume()` refresh).

**Verification & Deployment:**
- Rust tests: **77 / 77 passing** (`0.21s`).
- Rust release build: **0 warnings**, installed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- `deckd check` passed, `deckd screen status` → `idle (active=false, serial=none, pid=none)`, idle RSS **10,056 KB (~9.8 MB)**.
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, `assembleRelease` **BUILD SUCCESSFUL** (`1m 44s`).
- Signed & verified APK at `packaging/app-release-signed.apk`.
- Minor deprecation note: `WirelessAdbCard.kt` uses `Icons.Filled.ScreenShare` / `StopScreenShare` (can switch to `Icons.AutoMirrored.Filled.*` on next Android touch).

**Next Steps:**
- Install updated APK (`adb install -r packaging/app-release-signed.apk`) and run live smoke test with Wireless Debugging ON: `deckd screen start`, `deckd screen status`, manual window close, `deckd screen stop`, Dux Control Center, and phone **Share Screen** button.
- Reload DMS shell if Dux Control Center plugin is cached.
- Building Block 3: first-time pairing-code helper (`_adb-tls-pairing._tcp`) and optional quality preset/screen-off toggles in UI.

---

## 📺 Session 2026-12-23 (42) [12:43 IST] — Block 2 Wireless Screen Sharing (`scrcpy`) Plan 📋

**Objective:**
Draft the implementation plan for Building Block 2: managed wireless `scrcpy` screen sharing launcher across `protocol/v1.md`, `linux/deckd`, `dux-plugin/`, and `android/`, building directly on Block 1 (`d0b3809`).

**Verified Host Facts:**
- `scrcpy 5.1` (SDL `3.4.22`, libavcodec `63.24.100`) installed; flags verified (`-s`, `--window-title`, `-m`, `--max-fps`, `-b`, `--no-audio`, `-S`, `-w`, `-n`).
- `deckd.service` inherits `WAYLAND_DISPLAY=wayland-1`, `DISPLAY=:0`, `XDG_RUNTIME_DIR=/run/user/1000`, `NIRI_SOCKET`, `DBUS_SESSION_BUS_ADDRESS`.
- Plan published to artifact `screen_share_block2_plan.md`. No source files modified yet.

**Next Steps:**
- Get user approval on `screen_share_block2_plan.md`, then implement and verify.

---

## 📶 Session 2026-12-23 (41) [12:38 IST] — Wireless ADB mDNS Serial Matching Fixed & Deployed ✅

**Root Cause:**
- When `adb` auto-connects over mDNS, `adb devices` prints `<instance>._adb-tls-connect._tcp` (e.g., `adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp`) instead of `ip:port`.
- `wireless_adb.rs` only matched `serial.parse::<SocketAddr>()`, causing false `disconnected` reports, potential duplicate `adb connect` transports, and skipped disconnects for mDNS-auto-connected sessions.
- Also noted during live hardware inspection on `realme RMX3868` (Android 16): `persist.sys.permission.enable=true` blocks `adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS` until **Disable permission monitoring** (or **Disable system optimization**) is enabled in Developer Options (+ reboot if needed). Direct connect/disconnect already succeeded live (`192.168.29.40:37183`, `192.168.29.40:46247`).

**Changes Implemented:**
1. **`linux/deckd/src/actions/wireless_adb.rs`:**
   - Added `MatchedAdbDevice { serial, endpoint }`, `parse_adb_mdns_services()` (ignoring `_adb-tls-pairing._tcp`), `has_mdns_tls_device_serial()`, `parse_all_adb_devices_with_mdns()`, and `find_mdns_tls_port_for_ip()`.
   - Updated `discover_adb_tls_port()` to check `adb mdns services` **first** (instant, zero extra mDNS socket) before falling back to the temporary `mdns-sd` browser.
   - Tracked internal `connected_serial` in `WirelessAdbController` so `get_state()`, `connect_for_peer()`, and `disconnect_for_peer()` handle both `ip:port` and `adb-..._adb-tls-connect._tcp` serials cleanly without duplicate transports or broken disconnects.
   - Added `test_parse_adb_mdns_services_and_matching_serial` unit test.
2. **`linux/deckd/src/actions/mod.rs`:**
   - Marked legacy `execute_action()` wrapper `#[cfg(test)]` to silence its `dead_code` warning.

**Verification & Deployment:**
- Rust tests: **71 / 71 passing** (`cargo test --manifest-path linux/deckd/Cargo.toml`).
- Release binary built, installed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- `deckd check` passed, `deckd adb status` -> `disconnected (connected=false, endpoint=none)`.
- Idle RSS measured at **9,956 KB (~9.7 MB)**.
- Minor warning note: `parse_all_adb_devices_for_ip` / `parse_adb_devices_for_ip` in `wireless_adb.rs` emit `dead_code` warnings in non-test builds (can be marked `#[cfg(test)]` on next edit).

**Next Steps:**
- Move to Building Block 2/3 (`scrcpy` wireless screen sharing launcher using connected `serial`, and optional first-time pairing-code helper for `_adb-tls-pairing._tcp`).
- Optionally re-test `pm grant` on `RMX3868` after toggling **Disable permission monitoring** / **Disable system optimization** and rebooting.

---

## 📶 Session 2026-12-22 (40) [18:27 IST] — Core Wireless Debugging Implemented & Daemon Deployed ✅

**Objective:**
Implement `wireless_adb_core_plan.md` (Building Block 1 toward wireless screen sharing via `/usr/bin/scrcpy`). Per user request, **live Android hardware checks were deferred** because the phone is busy — APK is built, signed, and ready to install without touching the device.

**Changes Implemented:**
1. **Protocol (`protocol/v1.md`):**
   - Added Section 13 (`adb_wireless` capability, commands `adb_wireless_connect`, `adb_wireless_disconnect`, `adb_wireless_get_state`, `adb_wireless_report`, events `adb_wireless_set_enabled`, `adb_wireless_state`).
2. **Linux Daemon (`linux/deckd`):**
   - Added `src/actions/wireless_adb.rs`: on-demand short-lived `mdns-sd` browser for `_adb-tls-connect._tcp.local.` (zero idle polling/RAM), strict peer-IP binding + IPv4-mapped IPv6 normalization, explicit-argv `adb` execution with `10s` timeouts, error classification (`pair_required`, connection refused, etc.), fail-fast `handle_report()` notification, and transient-only `reconcile_client_disconnect()`. Added 5 unit tests.
   - Wired `execute_action_for_peer()` in `src/actions/mod.rs` (rejects peer-scoped ADB actions when `peer_ip` is `None`).
   - Added `WirelessAdbRuntimeInfo`, `set_wireless_adb_state()`, and `get_connected_client_ip()` in `src/runtime_state.rs`.
   - Wired `"adb_wireless"` capability, `peer_addr.ip()` forwarding, `reconcile_client_disconnect()`, and control-socket IPC actions (`adb_connect`, `adb_disconnect`, `adb_status`) in `src/server.rs`.
   - Added `actions::wireless_adb::init(...)` and `deckd adb connect|disconnect|status [--json]` CLI subcommand in `src/main.rs`.
3. **Android App (`android/`):**
   - Declared `WRITE_SECURE_SETTINGS` (`tools:ignore="ProtectedPermissions"`) in `AndroidManifest.xml`.
   - Added `AdbWirelessStateData`, `AdbWirelessSetEnabledEventData`, and `AdbWirelessReportPayload` in `Protocol.kt` plus `WirelessAdbProtocolTest.kt`.
   - Added `WirelessAdbManager.kt` (permission check, `Settings.Global.adb_wifi_enabled` read/write, Developer Options launcher, copyable grant command constant).
   - Wired `adbWirelessState`, event handlers, and command helpers in `DeckConnectionManager.kt`, and background-safe remote toggle + local enable/connect orchestration in `DeckSession.kt`.
   - Added `WirelessAdbCard.kt` (status badge, endpoint/message, Enable & Connect / Disconnect buttons, copyable one-time USB grant hint + Dev Options button) and wired into `ToolsAndDevicesTab.kt`, `DeckScreen.kt`, and `MainActivity.kt` (`onResume()` refresh).
4. **Dux Control Center (`dux-plugin/`):**
   - Bound `wireless_adb` runtime state and added `connectWirelessAdb()` / `disconnectWirelessAdb()` in `services/MConnectService.qml`.
   - Added compact **Wireless ADB** status + Connect/Disconnect row in `components/HardwareStatusCard.qml`.

**Verification & Build Status:**
- Rust unit tests: **70 / 70 passing** (`cargo test --manifest-path linux/deckd/Cargo.toml`).
- Rust release build: succeeded (`1` minor `dead_code` warning on legacy wrapper `execute_action`), deployed to `~/.local/bin/deckd`, `deckd.service` restarted cleanly.
- Daemon check & idle RSS: `deckd check` passed, `deckd adb status` -> `disconnected (connected=false, endpoint=none)`, idle RSS **10,384 KB (~10.1 MB)**.
- Android tests & build: `testDebugUnitTest`, `lintVitalRelease`, and `assembleRelease` **BUILD SUCCESSFUL** in `1m 27s`.
- Signed APK verified at `packaging/app-release-signed.apk` (**not installed yet** — device untouched per user note).

**Known Note / Minor Cleanup:**
- `execute_action()` in `linux/deckd/src/actions/mod.rs` emits a `dead_code` warning in non-test builds (kept for unit tests; can add `#[cfg(test)]` or `#[allow(dead_code)]` next edit).

**Next Steps (when phone is free):**
1. Install APK: `adb install -r packaging/app-release-signed.apk`.
2. Test missing-permission fallback (card shows grant command + Dev Options; `deckd adb connect` returns `permission_required` quickly).
3. Grant once: `adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS`.
4. Verify Realme UI / Android 16 allows `Settings.Global.putInt("adb_wifi_enabled", 1)` and test phone-side + remote (`deckd adb connect` / Dux Control Center) connect & disconnect with USB unplugged.
5. Reload DMS shell if Dux Control Center plugin is cached.
6. Building Block 2/3: first-time pairing code helper (`_adb-tls-pairing._tcp.local.`) and `scrcpy` wireless screen sharing launcher.

---

---

_Earlier sessions (1–39) were trimmed during cleanup and remain accessible via `git log -p HANDOFF.md`._
