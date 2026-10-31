# Architecture Decision Records

| | |
|---|---|
| **Audience** | Contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | This page |

An ADR captures a decision that is expensive to reverse, why it was made, and what it costs. They are append-only:
if a decision changes, add a new ADR that supersedes the old one rather than editing history.

## Format

```markdown
# NNNN — Title

| | |
|---|---|
| **Status** | Accepted \| Superseded by NNNN \| Pending |
| **Date** | YYYY-MM-DD |
| **Deciders** | ... |

## Context
## Decision
## Consequences
## Alternatives considered
```

## Index

| ADR | Title | Status |
|---|---|---|
| [0001](./0001-app-scoped-session-and-foreground-service.md) | App-scoped session owned by a thin foreground service | Accepted |
| [0002](./0002-command-before-capture.md) | Command-before-capture for microphone start | Accepted |
| [0003](./0003-single-mutex-jitter-buffer.md) | Single-mutex jitter buffer | Accepted |
| [0004](./0004-vc-state-reconciliation.md) | Daemon-owned Discord VC reconciliation with a grace period | Accepted |
| [0005](./0005-chunked-recording-sync.md) | Chunked call recording synced to the phone for stitching | Accepted |
| [0006](./0006-plaintext-websocket-pending-tls.md) | Plaintext WebSocket transport, TLS pending | Accepted (tracked risk) |

## Related

- [`../architecture.md`](../architecture.md)
- [`../limitations.md`](../limitations.md)
