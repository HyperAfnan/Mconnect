# 0006 — Plaintext WebSocket transport, TLS pending

| | |
|---|---|
| **Status** | Accepted (tracked risk) |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

The project plan specifies TLS with certificate pinning, and `protocol/v1.md` describes WSS with a certificate
fingerprint in the QR payload. The shipped implementation uses a plaintext `ws://` WebSocket on both sides:
`tokio_tungstenite::accept_async` on the daemon and an `OkHttp` WebSocket on the phone, with
`usesCleartextTraffic="true"` in the manifest.

Shipping a plaintext control channel for a desktop that also accepts microphone and recording commands is a material
risk, not a cosmetic gap.

## Decision

Accept plaintext transport **temporarily**, document it explicitly, and treat TLS as the next security milestone. The
following constraints apply until TLS ships:

- The documentation must state the gap on every relevant page ([`security.md`](../security.md),
  [`limitations.md`](../limitations.md), [`connectivity.md`](../connectivity.md)).
- Operators are told to use a trusted LAN and to firewall port 8765.
- No feature may assume transport confidentiality.
- The planned TLS design is: daemon self-signed identity, fingerprint in the QR payload, pinned by the phone,
  `wss://` on the client.

## Consequences

**Positive**

- No half-built TLS layer in the tree; pairing and transport stay simple while the feature set stabilizes.
- The risk is visible and testable rather than implied by documentation that claims security.

**Negative**

- Tokens, commands, telemetry, and audio are readable on the LAN.
- A same-LAN attacker who obtains a token (sniffing or a leaked QR) gains persistent desktop control until revoked.
- The protocol document currently describes a transport the code does not implement.

## Alternatives considered

- **Ad-hoc AES of the payload:** key distribution would still need pairing, and it reimplements a solved problem.
  Rejected.
- **SSH tunnel / WireGuard requirement:** pushes an external dependency onto users and still leaves the app-level
  token. Rejected as the primary mechanism.
- **TLS with a self-signed certificate and pinning:** the intended solution; deferred, not rejected.
