# SkyDive (`com.ikykalok.SkyDive`)

**SkyDive** is a standalone, voice-and-screen AI assistant for **Android** (API 26+ / Android 8.0–15) featuring a warm stationery Light Theme (`DESIGN.md`), 1-tap unlocked execution modes, 1-Box Universal API Connect, Custom AI Providers (`FreeLLMAPI` / Ollama / OpenAI / Anthropic-compatible), on-device ML Kit OCR, a floating capsule HUD with animated navigation arrow & **Skywing** companion, and an unbreakable safety floor.

## Latest Release
Download **`SkyDive-v1.0.2.apk`** directly from [GitHub Releases](https://github.com/ikykalok/SkyDive-App/releases/latest).

Every release is signed with our **permanent release keystore** (SHA-256 `eec48dc429c0e356ca28e11d4f13d3b0e0a85589691da768cc5239b3f614fe15`) and uses a strictly increasing `versionCode`, so updates install directly over `v1.0.0` / `v1.0.1` with **zero uninstalling** (including via the built-in In-App Auto-Updater).

## What's New in v1.0.2
- **All 4 Primary Modes Unlocked Everywhere (1-Tap Instant Switch):** `Drive`, `Auto`, `Guide`, and `Dry-run` (+ quick `Watch` pill) directly selectable on both the Home Screen AND the Floating Capsule HUD with zero Settings lockouts.
- **Floating Capsule HUD + Skywing Companion + Step History Drawer:** Native Android View overlay (`specialUse` FGS, zero Compose-in-Service crashes) with Compact/Standard/Expanded sizing, collapsible step history, 1-tap `#` Numbers and `⊞` Grid buttons, and animated Skywing companion badge.
- **3×3 Recursive Aiming Grid & On-Device ML Kit OCR (Latin + Devanagari):** Precision grid subdivision (`show grid`, `grid 1..9`, `grid click`) plus offline ML Kit OCR merging unlabeled text boxes from WebViews, canvas apps, and games.
- **1-Box Universal API Connect + Dedicated Custom AI Provider Manager:** Paste any worldwide API key (Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq, etc.) and tap **Connect** with live fallback model pinging. Dedicated **Custom AI Provider** drawer inside Settings supports `FreeLLMAPI` (strict `fusion` exclusion, short keys allowed), Ollama, LM Studio, vLLM, and OpenAI/Anthropic-compatible servers.
- **Bulletproof Speech-to-Text (STT):** Main-looper enforced `SpeechRecognizer`, wide endpointing silence (`2.2s`), `ERROR_RECOGNIZER_BUSY` recovery, 16kHz PCM/WAV `AudioRecord` Cloud STT fallback (OpenAI, Groq Whisper, Gemini audio, Custom), mid-task steering, queued voice follow-ups, and interruptible spoken replies.
- **3 Approval Tiers + Unbreakable Hard Safety Floor:** `Ask every time`, `Smart` (default), and session-only `Turbo` (auto-resets to `Smart` on Stop/restart). Payments/UPI, logins/OTPs, passwords, signatures, sending, deleting (excluding plain text edits), and system permissions always ask.
- **Per-App Privacy Rules, App Memory & Diagnostics:** `Allow` / `Observe Only` / `Exclude` rules, per-app memory notes (injected strictly for the matching foreground app), clipboard+`ACTION_PASTE` text fallback, `check_steps` verification with gesture auto-retry, `/slash` commands + offline math + Calendar draft helper, `readiness.json`, redacted JSONL run traces, scrubbed crash log viewer, and key-free JSON backup/restore.

## Repository Structure
```text
SkyDive-App/
├── .github/workflows/release.yml      # Android-only CI + permanent signing + auto-release
├── android/                           # Complete Kotlin + Jetpack Compose app (com.ikykalok.SkyDive)
├── scripts/update_release_notes.py    # Automated RELEASE_NOTES.md & CHANGELOG.md generator
├── DESIGN.md                          # Warm Stationery Light-Theme Design System
├── VERSION                            # Single source of truth semantic version
├── RELEASE_NOTES.md                   # Structured notes for current GitHub Release
├── CHANGELOG.md                       # Cumulative version history
└── SECURITY.md                        # Privacy, safety gate & signing guarantees
```
