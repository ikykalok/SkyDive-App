# SkyDive v1.0.0

**Release Date:** 2026-12-27  
**Tag:** `v1.0.0`

## ✨ Highlights
- First official cross-platform release of **SkyDive** (`com.ikykalok.SkyDive`), featuring a full standalone Android app alongside macOS, Windows, and Linux clients.
- Unified **Warm Stationery Light Theme** (`DESIGN.md`) across every screen, card, button, and overlay — calm, high-contrast (WCAG 2.1 AA), and clutter-free.
- **Universal AI Provider Engine** with 1-field Smart Auto-Detection and first-class **`FreeLLMAPI`** support (`auto`, `auto:fast`, `auto:smart`, `auto:reliable`, `auto:balanced`, `auto:cheap`, with `fusion` permanently excluded).

## 🚀 New Features
- **Standalone Android App (`SkyDive` / `com.ikykalok.SkyDive`):** Full 4-mode execution (`Background`, `Dry-run`, `Drive`, `Guide`), `MediaProjection` changed-frame capture, `#N` accessibility node grounding, voice input (Android on-device + Cloud STT + multi-language including Hindi/Hinglish), Quick Settings Tile, and optional Remote Brain WebSocket mode.
- **Top Floating Dynamic Status & Text-Response HUD:** Live listening waveform (`#034F46`), streaming text responses directly over any app, inline `Cancel`/`Now` safety confirmation pill, click-through Guide drawings, and instant Stop button.
- **Built-In In-App Auto-Updater:** Checks GitHub Releases, verifies SHA-256 against `SHA256SUMS.txt`, and installs updates **in-place with no uninstall required**.
- **Voice Macros & Custom Routines:** Save custom 1-phrase shortcuts mapped to multi-step instructions or instant commands.
- **1-Tap History Replay & Latency Pill:** Replay recent voice/text commands right from the Home dashboard with millisecond timing feedback.
- **2-Step Beginner Onboarding & 9-Section Settings:** Paste any API key → auto-detect & test → grant permissions → Start.

## ⚡ Performance & Speed Improvements
- **Shared HTTP/2 Connection Pool + Background Pre-Warming** for ultra-low time-to-first-token.
- **Sub-25ms Instant Local Command Grammar** (`scroll`, `back`, `home`, `open <app>`, `tap`, `type`, `again`, Hindi/Hinglish commands) with zero LLM round-trip.
- **Changed-Frame Grid Diffing & Screen-Off Battery Guard** so unchanged or screen-off frames are never encoded or uploaded.
- **Thread-Safe `O(1)` Accessibility Node Map** and line-by-line streaming command dispatch.
- **R8 Minification & Resource Shrinking** enabled with hardened ProGuard rules for a fast, compact release APK.

## 🛠️ Fixes & Platform Stability
- Fixed Android 14/15 (`targetSdk 35`) foreground service typing, `RECEIVER_NOT_EXPORTED` receiver registration, and `FileProvider` APK installer flow.
- Guaranteed strict password redaction (`isPassword == true` fields never read; major password managers blacked out before JPEG encoding).
- Added strict RFC1918 LAN HTTP policy (`SkyDiveNetworkPolicy`): allows local `FreeLLMAPI` / Ollama LAN IPs while hard-blocking cleartext HTTP to public hosts.

## 🔒 Security & Seamless Updates
- Signed with **SkyDive's permanent release keystore** stored strictly in encrypted GitHub Actions Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`).
- Every future APK ships with a strictly increasing `versionCode` and the **exact same signing certificate** — install updates straight over your existing app without ever uninstalling!
- Zero API keys, passwords, or typed sensitive credentials are ever written to logs or Git history.

## 📦 Downloads & Checksums
- **Android APK:** `SkyDive-v1.0.0.apk` (permanent signed release, API 26+)
- **macOS / Windows / Linux:** Attached automatically when platform build jobs succeed
- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)
