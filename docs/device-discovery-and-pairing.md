# Device Discovery & Secure Pairing

## 📌 Overview
The **Device Discovery & Secure Pairing** subsystem enables zero-configuration connection between an Android phone and an Arch Linux machine running `deckd`. Users do not need to manually enter IP addresses or ports:
1. The app finds the Linux host automatically on the local Wi-Fi via **mDNS**.
2. New devices pair once using a **QR code** containing a time-limited ephemeral pairing secret.
3. Once approved, the phone receives a permanent authentication token stored securely in the **Android Keystore**, enabling instant auto-reconnection thereafter.

---

## 🔒 Security Architecture

- **No Public Endpoints:** The daemon binds strictly to local network interfaces (`0.0.0.0:8765` or specific LAN interface).
- **Ephemeral Pairing Secret:** The pairing QR code encodes a single-use, 5-minute UUID token. The daemon rejects pairing requests with expired or reused tokens.
- **Permanent Mutual Authentication:** Paired devices are issued a cryptographic 256-bit authentication token saved in `~/.config/deck/paired_devices.json` with `0600` Linux file permissions.
- **Android Keystore:** The Android app encrypts tokens using Android Keystore-backed AES/GCM keys before saving to `EncryptedSharedPreferences`.

---

## 🔄 Pairing & Connection Flow

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant Android as Android App
    participant mDNS as mDNS / Avahi
    participant Daemon as Linux Daemon (deckd)

    Daemon->>mDNS: Register service "_deck._tcp" (port 8765, device_id, hostname)
    Android->>mDNS: NsdManager discovers "_deck._tcp"
    mDNS-->>Android: Resolved IP & Port (e.g. 192.168.1.50:8765)
    
    Note over Android,Daemon: If Not Yet Paired
    Daemon->>Daemon: Generate Ephemeral Token (5-minute TTL)
    Daemon->>User: Display Pairing QR Code on Desktop (CLI / Tray)
    User->>Android: Scan QR Code with CameraX
    Android->>Daemon: WebSocket connect ws://192.168.1.50:8765
    Android->>Daemon: Send "pair_request" { device_id, device_name, pairing_token }
    Daemon->>Daemon: Validate token against active pairing session
    Daemon-->>Android: Send "pair_response" { status: "approved", permanent_token }
    Android->>Android: Save permanent_token in Encrypted Storage

    Note over Android,Daemon: Subsequent / Auto Reconnections
    Android->>Daemon: WebSocket connect ws://192.168.1.50:8765
    Android->>Daemon: Send "auth" { device_id, token: permanent_token }
    Daemon->>Daemon: Lookup device_id in paired_devices.json
    Daemon-->>Android: Send "welcome" { hostname, capabilities, protocol_version }
    Note over Android,Daemon: Connection Established (Streaming metrics & events)
```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/`)
- **`src/discovery.rs`:**
  - Uses `mdns-sd` to register service `_deck._tcp.local.` on startup.
  - Publishes TXT records: `protocol=1`, `device_id=<uuid>`, `hostname=<system-hostname>`.
  - Cleans up and unregisters mDNS upon graceful termination (`SIGINT` / `SIGTERM`).
- **`src/pairing.rs`:**
  - Manages active pairing sessions with expiration timers (`Instant`).
  - Generates QR payloads formatted as: `deck://pair?host=<ip>&port=<port>&token=<uuid>&name=<hostname>`.
  - Persists paired clients in `~/.config/deck/paired_devices.json` with fields: `device_id`, `device_name`, `permanent_token`, `paired_at`.
- **`src/server.rs`:**
  - Handles WebSocket upgrade on `/ws`.
  - Enforces authentication timeout: clients must authenticate within 5 seconds of connecting or the connection is terminated.
  - Sends 10-second ping/pong keepalive frames.

### Android Client (`android/app/`)
- **`dev.desx.discovery.DeckDiscoveryService.kt`:**
  - Implements `android.net.nsd.NsdManager.DiscoveryListener` and `ResolveListener`.
  - Discovers services of type `_deck._tcp.` and resolves socket addresses into `DiscoveredDeck` models.
- **`dev.desx.pairing.PairingManager.kt`:**
  - Parses QR URIs matching `deck://pair` into `QrPayload`.
  - Manages encrypted persistence via `androidx.security.crypto.EncryptedSharedPreferences`.
  - Handles multi-device tracking and unpairing.
- **`dev.desx.connection.DeckConnectionManager.kt`:**
  - Manages OkHttp `WebSocket` lifecycle with exponential reconnection backoff.
  - Automatically sends `pair_request` for new sessions or `auth` for existing paired devices.

---

## 📡 Wire Protocol Messages

### 1. `pair_request` (Client -> Server)
```json
{
  "type": "pair_request",
  "id": "req-1",
  "payload": {
    "device_id": "86ca9255-a23e-4e58-b661-6ec058ae5c13",
    "device_name": "realme RMX3868",
    "pairing_token": "3a7b9c1d-..."
  }
}
```

### 2. `pair_response` (Server -> Client)
```json
{
  "type": "pair_response",
  "id": "req-1",
  "payload": {
    "status": "approved",
    "permanent_token": "d7e9f1a2-..."
  }
}
```

### 3. `auth` (Client -> Server)
```json
{
  "type": "auth",
  "id": "auth-1",
  "payload": {
    "device_id": "86ca9255-a23e-4e58-b661-6ec058ae5c13",
    "token": "d7e9f1a2-..."
  }
}
```

### 4. `welcome` (Server -> Client)
```json
{
  "type": "welcome",
  "id": "auth-1",
  "payload": {
    "hostname": "archlinux",
    "protocol_version": 1,
    "capabilities": ["system_metrics", "obs_control", "discord_vc", "phone_mic"]
  }
}
```

---

## ✅ Current Status
- **Status:** Complete & E2E Verified.
- Auto-discovery and reconnection work reliably across local Wi-Fi networks.
