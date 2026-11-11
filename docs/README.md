# MConnect Documentation

| | |
|---|---|
| **Audience** | Everyone |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + working tree, 2026-11-11 |
| **Source of truth** | This directory, `README.md`, `protocol/v1.md`, `dux-plugin/` |

MConnect turns an Android phone into an interactive control deck, low-latency microphone, virtual webcam, and notification mirror for an Arch Linux desktop. It is comprised of three unified tiers:
1. **Android Application (`android/`):** Kotlin / Jetpack Compose with Material 3 design system, foreground service anchor, and low-latency audio/video pipelines.
2. **Linux Daemon (`linux/deckd`):** Rust / Tokio daemon interfacing with PipeWire, V4L2loopback, D-Bus, and atomic runtime state.
3. **Dux Shell Plugin (`dux-plugin/`):** Native QML / Quickshell extension for Dux Modular Shell (DMS 2.1.0+), providing DankBar widgets and Control Center quick settings.

This page serves as the master index for all project documentation.

---

## Documentation Map

| Document | Audience | Scope & Purpose |
|---|---|---|
| [`architecture.md`](./architecture.md) | Contributors, architects | Three-tier architecture, system context, runtime concurrency, end-to-end data flows |
| [`daemon.md`](./daemon.md) | Contributors, operators | `deckd` internals, CLI subcommands (`--json`), config, workers, atomic state publishing |
| [`android-app.md`](./android-app.md) | Android developers | Compose M3 architecture, dynamic theming, `DeckService` FGS, audio pipeline, permissions |
| [`dux-plugin.md`](./dux-plugin.md) | Desktop users, shell developers | Dux Modular Shell plugin, zero-polling inotify integration, DankBar pills, Control Center |
| [`protocol.md`](./protocol.md) | Integrators | Command & event catalogue, JSON RPC envelopes, binary audio frames, error codes |
| [`connectivity.md`](./connectivity.md) | Contributors, operators | mDNS discovery, UDP beacons, cryptographic pairing session, authentication |
| [`audio.md`](./audio.md) | Contributors, operators | 48kHz Opus capture, adaptive jitter buffer, PipeWire sink/source remap, call recording |
| [`features/`](./features/README.md) | Users, contributors | Detailed guides for Camera, Clipboard, Audio Routing, Discord, Macro Tiles, Telemetry, etc. |
| [`operations.md`](./operations.md) | Operators | Installation, systemd service management, lingering, backup, health checks |
| [`security.md`](./security.md) | Operators, auditors | Threat model, cryptographic bearer tokens, allowlisting, sandbox boundaries |
| [`troubleshooting.md`](./troubleshooting.md) | Operators | Comprehensive symptom → diagnostic → resolution playbook |
| [`development.md`](./development.md) | Contributors | Toolchains (Rust, Android Studio, Qt6/QML), build steps, tests, code formatting |
| [`testing.md`](./testing.md) | Contributors | Unit test suites (Rust + Gradle), manual verification matrix, hardware QA |
| [`limitations.md`](./limitations.md) | Everyone | Known constraints, unsupported desktop environments, hardware requirements |
| [`decisions/`](./decisions/README.md) | Contributors | Architecture Decision Records (ADRs) |
| [`plan.md`](./plan.md) | — | Historical roadmap and engineering milestones |

> **Normative Note:** `protocol/v1.md` at the repository root is the normative authority for wire message formats. `docs/protocol.md` provides explanatory catalogues; in any conflict, `protocol/v1.md` governs.

---

## Recommended Reading Paths

- **Desktop Operators & Users:**
  [`operations.md`](./operations.md) → [`dux-plugin.md`](./dux-plugin.md) → [`troubleshooting.md`](./troubleshooting.md) → [`security.md`](./security.md)

- **Linux & Daemon Contributors:**
  [`architecture.md`](./architecture.md) → [`daemon.md`](./daemon.md) → [`development.md`](./development.md) → [`testing.md`](./testing.md) *(Read [`AGENTS.md`](../AGENTS.md) first)*

- **Android App Contributors:**
  [`android-app.md`](./android-app.md) → [`architecture.md`](./architecture.md) → [`audio.md`](./audio.md) → [`features/README.md`](./features/README.md)

- **Shell & Plugin Contributors:**
  [`dux-plugin.md`](./dux-plugin.md) → [`daemon.md`](./daemon.md) → [`../dux-plugin/README.md`](../dux-plugin/README.md)

- **External Integrators & Third-Party Clients:**
  [`protocol.md`](./protocol.md) → [`../protocol/v1.md`](../protocol/v1.md) → [`connectivity.md`](./connectivity.md)

---

## Documentation Standards & Maintenance

Every document in this directory adheres to the following production standards:
1. **Frontmatter Table:** Header specifies Audience, Status, Verified Against commit/date, and Source of Truth paths.
2. **Visual Data Flows:** Uses Mermaid diagrams (`flowchart TD`, `sequenceDiagram`, `stateDiagram-v2`) for complex interactions.
3. **Traceability:** Every claimed behavior references the implementing file in `linux/deckd/`, `android/app/`, or `dux-plugin/`.
4. **Maintenance Contract:** When any code behavior changes, its corresponding documentation and the **Verified against** row must be updated in the same commit.
