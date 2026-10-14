# desx Issue Tracker & Technical Debt Log (`issues.md`)

This document catalogs architectural bottlenecks, concurrency traps, memory leaks, and technical debt identified during the system audit of the `desx` Android client (`dev.desx.*`) and shared protocol layers.

---

## 📌 Issue Summary Matrix

| ID | Category | File | Symbol / Method | Severity | Status |
|---|---|---|---|---|---|
| **ISSUE-01** | Complexity Hotspot | `dev.desx.ui.DeckScreen.kt` | `DeckScreen` | **CRITICAL** | RESOLVED |
| **ISSUE-02** | Concurrency / Leak | `dev.desx.ui.PairingScreen.kt` | `CameraPreview` | **HIGH** | RESOLVED |
| **ISSUE-03** | Concurrency / Disk I/O | `dev.desx.connection.DeckConnectionManager.kt` | `saveRecordingChunk` | **HIGH** | RESOLVED |
| **ISSUE-04** | Memory Leak | `dev.desx.connection.DeckConnectionManager.kt` | `pendingCommandCallbacks` | **HIGH** | RESOLVED |
| **ISSUE-05** | Performance / GC | `dev.desx.audio.PhoneMicStreamer.kt` | `startStreaming` (loop) | **HIGH** | RESOLVED |
| **ISSUE-06** | Architectural Coupling | `dev.desx.ui.DiscoveryScreen.kt` | `DeckItemCard` | **HIGH** | RESOLVED |
| **ISSUE-07** | State / Architecture | `dev.desx.MainActivity.kt` | `setContent` | **MEDIUM** | RESOLVED |
| **ISSUE-08** | Security / Storage | `dev.desx.pairing.PairingManager.kt` | `savePairing` | **MEDIUM** | OPEN |
| **ISSUE-09** | Resource Trap | `dev.desx.discovery.DeckDiscoveryService.kt` | `multicastLock` | **MEDIUM** | OPEN |
| **ISSUE-10** | Dead Code | `dev.desx.model.DeckTile.kt` | `saveTiles` | **LOW** | RESOLVED |
| **ISSUE-11** | Dead Code (Resources) | `res/values/strings.xml` | Strings 3–8 | **LOW** | RESOLVED |
| **ISSUE-12** | Dead Code (Imports) | `PairingManager.kt`, `PairingScreen.kt` | Imports | **LOW** | RESOLVED |
| **ISSUE-13** | Protocol Alignment | `protocol/v1.md` | Section 7.1 & 8 | **LOW** | RESOLVED |

---

## 🔍 Detailed Issue Breakdown

### ISSUE-01: Monolithic 948-Line Composable God Function
- **File:** `android/app/src/main/java/dev/desx/ui/DeckScreen.kt:50-998`
- **Severity:** CRITICAL
- **Problem:**
  `DeckScreen` is a single Composable spanning 948 lines with 29 parameter arguments. It embeds the full header bar, modal RAM bottom sheet, task killer list, Discord voice chat panel, Phone Mic VU meter and slider, collapsible DSP tuning panel, OBS Studio scenes/sources list, and the 6-macro tile grid.
- **Impact:**
  Because high-frequency state updates like `micLevel` emit 25 times per second, the entire monolithic Composable scope is evaluated repeatedly without sub-composable isolation.
- **Remediation:**
  Decompose `DeckScreen` into isolated `@Composable` subcomponents: `DeckHeader`, `DiscordVcCard`, `AudioTuningSection`, `MicLevelMeter`, `ObsStudioCard`, `DeckTileGrid`, and `SystemMetricsSheet`.
- **Resolution:**
  Decomposed into 7 subcomponents. `MicLevelMeter` uses Compose Phase Deferral (`micLevelProvider: () -> Float`) stopping 25Hz recomposition storms across the screen. Accordion states and OBS pending scene states are localized. Core `DeckScreen` function reduced to ~85 lines of declarative layout.


---

### ISSUE-02: Thread Executor Leak in Camera QR Scanner
- **File:** `android/app/src/main/java/dev/desx/ui/PairingScreen.kt:215-254`
- **Severity:** HIGH
- **Problem:**
  `CameraPreview` initializes a thread executor inside the `AndroidView` factory:
  ```kotlin
  val cameraExecutor = Executors.newSingleThreadExecutor()
  ```
  `cameraExecutor.shutdown()` is never called, and `cameraProvider.unbindAll()` is not called when leaving composition.
- **Impact:**
  Each time the user enters and exits the QR scanner, a thread is permanently leaked in the Android process.
- **Remediation:**
  Wrap camera binding and executor lifecycle within a `DisposableEffect(Unit)` with `onDispose { cameraExecutor.shutdown(); cameraProvider.unbindAll() }`.
- **Resolution:**
  Encapsulated `cameraExecutor` in `remember { Executors.newSingleThreadExecutor() }`, tracked `cameraProvider` in Compose state, and registered a `DisposableEffect(lifecycleOwner)` that invokes `cameraProvider?.unbindAll()` and `cameraExecutor.shutdown()` on disposal.


---

### ISSUE-03: Blocking Disk I/O & Base64 Decoding on OkHttp Dispatch Thread
- **File:** `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt:280-292`
- **Severity:** HIGH
- **Problem:**
  In `handleIncomingMessage`, when a `discord_recording_chunk` event arrives, `saveRecordingChunk` executes `Base64.decode` and `chunkFile.writeBytes(decoded)` synchronously on OkHttp's reader thread.
- **Impact:**
  Synchronous file writes to flash storage block all incoming WebSocket traffic, stalling keepalive pings and telemetry metrics during chunk downloads.
- **Remediation:**
  Offload decoding and file writing to `scope.launch(Dispatchers.IO)`.
- **Resolution:**
  Offloaded chunk decoding and disk write to `scope.launch(Dispatchers.IO)` guarded by a sequential `Mutex` (`chunkSaveMutex`). This eliminates blocking stalls on OkHttp's reader thread while guaranteeing in-order disk persistence and safe final-chunk audio stitching.


---

### ISSUE-04: Unbounded Callback Retention in `pendingCommandCallbacks`
- **File:** `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt:111, 366`
- **Severity:** HIGH
- **Problem:**
  `pendingCommandCallbacks[cmdId] = onResult` holds lambdas. If the daemon drops the connection, crashes, or fails to respond, callbacks are never evicted. Furthermore, `disconnect()` and `handleDisconnect()` never invoke `pendingCommandCallbacks.clear()`.
- **Impact:**
  Memory leak of captured UI/Activity closures over prolonged connection lifecycles.
- **Remediation:**
  Clear callbacks on disconnect and add an expiration coroutine (5-10s timeout) returning a timeout result.
- **Resolution:**
  Encapsulated pending commands into `PendingCommand(action, callback, timeoutJob)` stored in a thread-safe `ConcurrentHashMap`. Configured a 10s timeout coroutine per command that automatically evicts and notifies stale requests. Added `failPendingCallbacks()` called on `disconnect()`, `handleDisconnect()`, and `auth_error` to cancel jobs and fail-fast with zero closure memory retention.


---

### ISSUE-05: Real-time Buffer Allocation GC Thrashing at 50 Hz
- **File:** `android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt:289-302` and `OpusEncoderWrapper.kt:53`
- **Severity:** HIGH
- **Problem:**
  Every 20ms frame, `PhoneMicStreamer` allocates `ByteArray(1 + opusBytes.size)` and `DeckConnectionManager` copies it again via `bytes.toByteString()`. In `OpusEncoderWrapper`, `val bufferInfo = MediaCodec.BufferInfo()` is allocated every 20ms.
- **Impact:**
  100+ buffer allocations per second create continuous GC pressure and frame jitter in real-time voice streaming.
- **Remediation:**
  Cache `BufferInfo` as a private property and avoid redundant intermediate byte array copying.
- **Resolution:**
  Cached `MediaCodec.BufferInfo` inside `OpusEncoderWrapper` and implemented direct-to-buffer encoding `encode(pcmSamples, dest, destOffset)`. Pre-allocated 2KB `opusPacketBuffer` and `pcmPacketBuffer` in `PhoneMicStreamer`, completely eliminating all intermediate `ByteArray` allocations in the 50 Hz audio capture loop. Forwarded buffer slice directly to OkHttp.


---

### ISSUE-06: UI-Thread SharedPreferences & JSON Parsing in `LazyColumn`
- **File:** `android/app/src/main/java/dev/desx/ui/DiscoveryScreen.kt:35, 111`
- **Severity:** HIGH
- **Problem:**
  `DiscoveryScreen` takes raw `pairingManager: PairingManager`. Inside `items(decks)`:
  `pairingManager.isPaired(deck.daemonId)` reads `SharedPreferences` and runs `json.decodeFromString` synchronously on the Main thread.
- **Impact:**
  Scrolling stutter and UI jank in discovery list.
- **Remediation:**
  Compute `pairedDaemonIds: Set<String>` in a ViewModel/state holder and pass it as an immutable Set to `DiscoveryScreen`.
- **Resolution:**
  Added in-memory caching and exposed `pairedDaemonIds: StateFlow<Set<String>>` in `PairingManager`. Decoupled `DiscoveryScreen` by replacing raw `PairingManager` parameter with immutable `pairedDaemonIds: Set<String>`. Checking pairing status per list item is now an O(1) in-memory hash set lookup, eliminating Main-thread disk reads and JSON decoding during scroll.


---

### ISSUE-07: Root Monolithic State Flow Collection
- **File:** `android/app/src/main/java/dev/desx/MainActivity.kt:58-73`
- **Severity:** MEDIUM
- **Problem:**
  15 `StateFlow`s are collected in `MainActivity.setContent` using `collectAsState()` instead of `collectAsStateWithLifecycle()`.
- **Impact:**
  Root recomposition churn and background resource consumption when the app is minimized.
- **Remediation:**
  Migrate to `collectAsStateWithLifecycle()` and pass high-frequency states (`micLevel`) directly to the leaves that need them.
- **Resolution:**
  Migrated all 16 `StateFlow` collections in `MainActivity.kt` to `collectAsStateWithLifecycle()`. Flows now automatically pause collection when the Activity enters `ON_STOP` (app backgrounded or screen locked), stopping unnecessary background recompositions and battery consumption.


---

### ISSUE-08: Unencrypted Plaintext Auth Token Storage
- **File:** `android/app/src/main/java/dev/desx/pairing/PairingManager.kt:61-62`
- **Severity:** MEDIUM
- **Problem:**
  Permanent tokens are saved in unencrypted `SharedPreferences` as raw JSON strings, violating the Android Keystore requirement from `docs/plan.md`.
- **Remediation:**
  Migrate token storage to `EncryptedSharedPreferences` (Jetpack Security).
- **Resolution:**
  Integrated `androidx.security:security-crypto:1.1.0-alpha06`. Initialized `EncryptedSharedPreferences` backed by Android Keystore `MasterKey` with `AES256_GCM` scheme for values and `AES256_SIV` for keys. Included automatic migration of legacy plaintext tokens from `desx_pairing_prefs` to `desx_secure_pairing_prefs` followed by clearing legacy prefs, with graceful fallback if hardware Keystore is unavailable.

---

### ISSUE-09: Wi-Fi MulticastLock Reference Counting Battery Drain
- **File:** `android/app/src/main/java/dev/desx/discovery/DeckDiscoveryService.kt:39-43`
- **Severity:** MEDIUM
- **Problem:**
  `multicastLock` is configured with `setReferenceCounted(true)`. If discovery is restarted multiple times, a single `release()` fails to release the lock.
- **Remediation:**
  Change to `setReferenceCounted(false)` so a single `release()` unconditionally releases the hardware lock.
- **Resolution:**
  Changed `multicastLock` configuration to `setReferenceCounted(false)` and guarded `acquire()` with `if (multicastLock?.isHeld != true)`. A single call to `stopDiscovery()` unconditionally and safely releases the hardware multicast filter lock, preventing Wi-Fi chip battery drain across multiple discovery sessions.

---

### ISSUE-10: Dead Layout Persistence Method
- **File:** `android/app/src/main/java/dev/desx/model/DeckTile.kt:89-92`
- **Severity:** LOW
- **Problem:**
  `saveTiles(tiles: List<DeckTile>)` is never referenced anywhere in the app.
- **Remediation:**
  Remove dead function and simplify `DeckLayoutManager`.

---

### ISSUE-11: Unused String Resources in `strings.xml`
- **File:** `android/app/src/main/res/values/strings.xml:3-8`
- **Severity:** LOW
- **Problem:**
  Strings `discovery_title`, `searching_hosts`, `no_hosts_found`, `scan_qr_prompt`, `pair_button`, and `connect_button` are unused dead resources.
- **Remediation:**
  Clean up unused strings.

---

### ISSUE-12: Unused Class Imports
- **File:** `dev/desx/pairing/PairingManager.kt:5`, `dev/desx/ui/PairingScreen.kt:21`
- **Severity:** LOW
- **Problem:**
  Unreferenced imports `DiscoveredDeck` and `Icons.Filled.CheckCircle`.
- **Remediation:**
  Remove unused imports.

---

### ISSUE-13: Outdated Protocol Documentation
- **File:** `protocol/v1.md:259-264, Section 8`
- **Severity:** LOW
- **Problem:**
  `v1.md` lists legacy keys `is_in_vc`, `channel_name`, `is_phone_mic_active` instead of current canonical keys `in_vc`, `channel_title`, `is_recording`, `is_mic_active`, and lacks documentation for `0x01` Opus binary frame prefix.
- **Remediation:**
  Update `protocol/v1.md` to reflect canonical wire payloads.
