# 0003 — Single-mutex jitter buffer

| | |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

`JitterBuffer` originally stored its state in three independent `std::sync::Mutex` fields: `byte_accumulator`,
`ready_chunks`, and `is_prebuffering`. The producer and consumer took them in opposite orders:

- `push()`: accumulator → ready → prebuffering
- `pop_frame()`: prebuffering → ready

That is a classic ABBA deadlock. The producer is the WebSocket task (which also holds the Opus decoder lock); the
consumer is the 20 ms feeder. A deadlock froze the entire connection: no audio, no telemetry, no ping/pong. Only a
daemon restart recovered, and nothing could log the deadlock.

## Decision

Collapse all mutable state into one `Mutex<Inner>`:

```rust
struct Inner {
    byte_accumulator: Vec<u8>,
    ready_chunks: VecDeque<Vec<u8>>,
    is_prebuffering: bool,
}
```

Every operation takes exactly one lock. Also:

- Recover from poisoning with `into_inner()` instead of panicking on every later call.
- Reject `chunk_size == 0` in the constructor, which would spin the frame-splitting loop forever.
- Guard against reintroduction with a concurrent producer/consumer stress test that fails on a 10-second deadline.

## Consequences

**Positive**

- One lock means no ordering invariant to remember; future accessors cannot invert it.
- No measurable cost: producer and consumer each take the lock once per 20 ms.
- A single panic no longer poisons audio forever.

**Negative**

- A single mutex means push and pop serialize; irrelevant at this cadence and message size.
- Lock recovery deliberately continues with possibly reset state rather than failing loudly.

## Alternatives considered

- **Standardize the lock order** (always prebuffer → ready → accumulator): fixes today's interleaving but leaves three
  locks for a future edit to break again. Rejected.
- **Lock-free ring buffer / atomics:** more code and harder to verify for a 20 ms audio path. Rejected.
- **`tokio::sync::Mutex`:** unnecessary; the critical sections are microseconds and never await. Rejected.
