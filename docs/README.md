# MConnect Documentation

| | |
|---|---|
| **Audience** | Everyone |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | This directory, `README.md`, `protocol/v2.md`, `dux-plugin/` |

MConnect turns an Android phone into an interactive control deck, low-latency microphone, virtual webcam, and notification mirror for an Arch Linux desktop. It is comprised of three unified tiers:
1. **Android Application (`android/`):** Kotlin / Jetpack Compose with Material 3 design system (Lavender/Ocean/Forest presets or Material You wallpaper colors), foreground service anchor, low-latency audio/video pipelines, and a GitHub Releases in-app updater.
2. **Linux Daemon (`linux/mconnect`):** Rust / Tokio daemon interfacing with PipeWire, V4L2loopback, D-Bus, and atomic runtime state.
3. **Dux Shell Plugin (`dux-plugin/`):** Native QML / Quickshell extension for Dux Modular Shell (DMS 2.2.0+), providing DankBar widgets and Control Center quick settings.

This page serves as the master index for all project documentation.

---

## Documentation Map

| Document | Audience | Scope & Purpose |
|---|---|---|
| [`architecture.md`](./architecture.md) | Contributors, architects | Three-tier architecture, system context, runtime concurrency, end-to-end data flows |
| [`daemon.md`](./daemon.md) | Contributors, operators | `mconnect` internals, CLI subcommands (`--json`), config, workers, atomic state publishing |
| [`android-app.md`](./android-app.md) | Android developers | Compose M3 architecture, theme presets, `DeckService` FGS, audio pipeline, in-app updater, permissions |
| [`dux-plugin.md`](./dux-plugin.md) | Desktop users, shell developers | Dux Modular Shell plugin, zero-polling inotify integration, DankBar pills, Control Center |
| [`../protocol/v2.md`](../protocol/v2.md) | Integrators | Normative wire protocol v2 (mTLS), commands, events, binary frames, error codes (`v1.md` is legacy) |
| [`connectivity.md`](./connectivity.md) | Contributors, operators | mDNS discovery, UDP beacons, cryptographic pairing session, authentication |
| [`audio.md`](./audio.md) | Contributors, operators | 48kHz Opus capture, adaptive jitter buffer, PipeWire sink/source remap, call recording |
| [`features/`](./features/README.md) | Users, contributors | Detailed guides for Camera, Clipboard, Audio Routing, Discord, Macro Tiles, Telemetry, etc. |
| [`operations.md`](./operations.md) | Operators | Installation, systemd service management, lingering, backup, health checks |
| [`security.md`](./security.md) | Operators, auditors | Threat model, mutual TLS client-certificate pinning, allowlisting, sandbox boundaries |
| [`troubleshooting.md`](./troubleshooting.md) | Operators | Comprehensive symptom → diagnostic → resolution playbook |
| [`development.md`](./development.md) | Contributors | Toolchains (Rust, Android Studio, Qt6/QML), build steps, tests, code formatting |
| [`testing.md`](./testing.md) | Contributors | Unit test suites (Rust + Gradle), manual verification matrix, hardware QA |
| [`limitations.md`](./limitations.md) | Everyone | Known constraints, unsupported desktop environments, hardware requirements |
| [`decisions/`](./decisions/README.md) | Contributors | Architecture Decision Records (ADRs) |
| [`plan.md`](./plan.md) | — | Historical roadmap and engineering milestones |

> **Normative Note:** [`protocol/v2.md`](../protocol/v2.md) at the repository root is the single normative authority for wire message formats. [`protocol/v1.md`](../protocol/v1.md) is kept as the legacy protocol reference.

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
  [`../protocol/v2.md`](../protocol/v2.md) → [`connectivity.md`](./connectivity.md)

---

## Documentation Standards & Maintenance

Every document in this directory adheres to the following production standards:
1. **Frontmatter Table:** Header specifies Audience, Status, Verified Against commit/date, and Source of Truth paths.
2. **Visual Data Flows:** Uses Mermaid diagrams (`flowchart TD`, `sequenceDiagram`, `stateDiagram-v2`) for complex interactions.
3. **Traceability:** Every claimed behavior references the implementing file in `linux/mconnect/`, `android/app/`, or `dux-plugin/`.
4. **Maintenance Contract:** When any code behavior changes, its corresponding documentation and the **Verified against** row must be updated in the same commit.
