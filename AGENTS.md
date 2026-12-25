# Guidelines for AI Agents (AGENTS.md)

Welcome to **MConnect**. All AI coding agents working on this codebase must adhere to the rules and conventions established in this document.

---

## 📌 1. Mandatory Handoff Protocol (`HANDOFF.md`)

Whenever you work on this codebase, **you must maintain and update [`HANDOFF.md`](HANDOFF.md)** before completing your session or handing off work.

### Handoff Requirements:
1. **Always read [`HANDOFF.md`](HANDOFF.md) first** at the beginning of a session to understand the current state, active tasks, and context.
2. **Always update [`HANDOFF.md`](HANDOFF.md) before finishing** any task or conversation.
3. Every handoff update must clearly document:
   - **Current State:** What is working right now? What builds and passes tests?
   - **Recent Changes:** What files were modified, added, or removed, and why?
   - **Next Steps:** Specific, prioritized list of what the next agent or developer should implement.
   - **Decisions & Rationales:** Any architectural or design choices made during the session.
   - **Known Issues & Blockers:** Any failures, missing dependencies, or open questions.

---

## 🏗️ 2. Project Architecture & Standards

- **Project Name:** `MConnect`
- **Linux Daemon (`linux/mconnect`):**
  - Language: Rust (Tokio runtime)
  - Focus: Minimal footprint (< 20MB idle RSS), zero unneeded polling, safe resource cleanup.
  - Configuration: TOML (`~/.config/deck/config.toml`).
  - Target Platform: Arch Linux (systemd user service, PipeWire, D-Bus).
- **Android App (`android/`):**
  - Language: Kotlin + Jetpack Compose.
  - Concurrency: Kotlin Coroutines & Flow.
  - Design: Responsive tile grid, clean state hoisting, offline/reconnection resiliency.
- **Protocol (`protocol/v1.md`):**
  - Both Android and Linux sides MUST adhere strictly to the shared protocol specification.
  - Do not introduce new message types or payload formats without documenting them in `protocol/v1.md`.

---

## 🔒 3. Security Guidelines

- **No Arbitrary Remote Code Execution:** Never expose raw shell commands over the wire. Actions must be strictly allowlisted.
- **Explicit Pairing:** Connection requires mDNS discovery + QR token verification + user approval on the desktop.
- **Mutual Authentication:** Transport is TLS + WebSockets with securely stored keys (Android Keystore on phone, restricted file permissions on Linux).
- **Restricted Interface Binding:** Bind the daemon to local network interfaces, not unrestricted public endpoints.

---

## 🔄 4. Workflow Checklist for Every Agent

1. [ ] Check [`HANDOFF.md`](HANDOFF.md) and [`docs/plan.md`](docs/plan.md).
2. [ ] Verify compilation and tests before and after making changes.
3. [ ] Keep diffs clean and well-documented.
4. [ ] Update [`HANDOFF.md`](HANDOFF.md) with an accurate summary of work completed and clear next steps.
