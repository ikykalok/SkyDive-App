# Freefall / SkyDive — Unified Light-Theme Design System

> **Canonical Source of Truth** for **Freefall** (macOS, Windows, Linux) and **SkyDive** (Android standalone app, `com.ikykalok.SkyDive`).
> Derived from the warm analog stationery aesthetic and paired with calm, accessible, zero-clutter voice-and-screen control.
> **Theme Mandate:** **Light Theme ONLY** across all platforms. Every surface, card, button, overlay, and diagnostic screen uses one unified warm paper-and-ink palette.

---

## 1. Product Vision, Brand Personality & Principles

- **Core Aesthetic:** Tactile analog stationery warmth (warm cream paper `#ECE7DC` / `#EFEADF` / `#FAF8F0`, editorial ink `#2A2825`, deep forest teal `#034F46`) combined with effortless native speed (instant local commands, continuous changed-frame vision, crisp top floating response HUD).
- **Beginner-Friendly UX:** Paste any API key (or tap `FreeLLMAPI` / `Ollama` / `Demo`) → auto-detect & verify → grant permissions via 1-tap cards → tap **Start** → speak and watch it act.
- **Plainspoken Privacy:** Never use dark patterns, jargon, or hidden telemetry. Clearly state what leaves the device (`screen`, `app controls`, `voice`) and to which provider before the first frame is sent.
- **Non-Intrusive Top HUD:** On Android (`SkyDive`) and Desktop (`Freefall`), the active status pill stays neatly at the top, shows animated listening waveforms, streams readable text responses directly, surfaces `Cancel` / `Now` safety confirmations inline, and provides an instant one-tap **Stop** button.

---

## 2. Complete Visual Design Tokens (WCAG 2.1 AA Verified)

### 2.1 Core Light-Theme Palette

| Token | Value | Contrast Note | Usage |
|---|---|---|---|
| **Paper Canvas (Primary)** | `#ECE7DC` | `11.92:1` with Ink | App canvas, onboarding & screen backgrounds |
| **Paper Soft (Warm Cream)** | `#EFEADF` | `12.25:1` with Ink | Card backgrounds, subtle bands, marketing paper |
| **Paper Elevated (Card / HUD)** | `#FAF8F0` | `13.82:1` with Ink | Elevated cards, top floating HUD, input fields |
| **Sidebar / Secondary Panel** | `#E2DCCF` | `10.76:1` with Ink | Setup checklist sidebar, settings rail |
| **Secondary Surface Band** | `#DED6C5` | — | Grouped section bands, recessed tracks |
| **Primary Ink** | `#2A2825` | Base text ink | Primary headings, labels, icons, body text |
| **Muted / Soft Ink** | `#6B6458` | `4.75:1` on `#ECE7DC`, `5.50:1` on `#FAF8F0` | Subtitles, helper copy, metadata |
| **Soft Ink (on `#EFEADF` / Active)** | `#5B5449` | `6.23:1` on `#EFEADF`, `6.19:1` on `#E2ECE8` | Secondary text inside cards |
| **Hairline Border / Divider** | `rgba(42, 40, 37, 0.14)` (`1dp`/`1pt`) | — | Card borders, dividers, input strokes |
| **Card Fill (Subtle)** | `rgba(42, 40, 37, 0.04)` | — | Inset option cards & checklist items |
| **Card Fill (Active)** | `#E2ECE8` / `rgba(42, 40, 37, 0.08)` | `12.18:1` with Ink | Selected mode card, active row |
| **Primary Brand Accent (Deep Forest Teal)** | `#034F46` | `9.50:1` with `#FFFFFF`, `8.93:1` on `#FAF8F0` | Primary CTA capsule buttons, active switches, active border, waveform bars |
| **Primary Accent Hover / Active** | `#0B6B5E` | — | Hover/pressed state, secondary teal emphasis |
| **Secondary Accent — Plum** | `#5E224A` | — | Editorial badges & highlights |
| **Secondary Accent — Amber** | `#F0AE39` | — | Processing dot, warm warning highlight |
| **Secondary Accent — Cream** | `#FFFFEB` | — | Bright cream highlights |
| **Secondary Accent — Blush** | `#F4DCE2` | — | Soft blush badge surface |
| **Error / Stop / Destructive** | `#9C241E` (solid), `#E26A65` (dot/border) | `7.82:1` with `#FFFFFF`, `7.36:1` on `#FAF8F0` | Stop button, validation errors, Cancel confirmation |

### 2.2 Typography System

| Role | Font Family | Bundled Assets | Usage |
|---|---|---|---|
| **Brand Wordmark** | `EB Garamond` (Medium/Italic) | `EBGaramond.ttf`, `EBGaramond-Italic.ttf` | `SkyDive` / `Freefall` wordmarks |
| **Editorial Headings** | `Special Elite` | `SpecialElite-Regular.ttf` | Onboarding titles, hero headings, section titles |
| **UI Controls & Body** | `Figtree` | `Figtree.ttf` | Buttons, settings, cards, body copy, top HUD text |
| **Monospace / Timers / Shortcuts** | `Courier Prime` / `Courier New` | System / bundled | Elapsed timers (`M:SS`), keycaps, diagnostics, model IDs |

### 2.3 Spacing, Radii & Elevation

- **Buttons:** `Capsule` (`50%` corner radius), press scale `0.97`, minimum height `40dp` (Android) / `30–38pt` (macOS).
- **Cards (`StationeryCard` / `SettingsCard`):** `10–14dp/pt` corner radius, `1dp/pt` hairline border (`rgba(42,40,37,0.14)`), `16dp/pt` padding, `12dp/pt` internal spacing.
- **Top Floating HUD Pill / Minimal Orb:** On Android (`v1.0.5`), replaces bulky permanent bars with ONE sleek `56dp` draggable Floating Mic ON/OFF circle (`#FAF8F0` Ivory standby, `#034F46` Deep Forest Teal active + RMS ring, `#9C241E` Stop `■` working) plus a contextual auto-hiding top whisper/status toast (`#F5FAF8F0`, `20dp` radius) and hardware-layered `40dp` cursor arrow (`SpringAnimation`).
- **Spacing Scale:** `4 / 6 / 8 / 12 / 16 / 20 / 24 / 32`.

---

## 3. Motion, Waveforms & Sound Cues

- **Springs:** Smooth, calm transitions:
  - Onboarding / card transitions: `response: 0.50`, `dampingFraction: 0.85`
  - Top HUD phase resize: `response: 0.28`, `dampingFraction: 1.0`
  - Button press feedback: scale `0.97` with `120ms` ease-out
- **5-Bar Animated Waveform (Top HUD Listening State):**
  - Bar rest ratios: `[0.5, 0.75, 1.0, 0.75, 0.5]`
  - Color: Deep Forest Teal `#034F46` (active speech), muted `#6B6458` (quiet)
  - 30 fps animation driven by normalized microphone RMS energy + gentle traveling wave (`sin(t * 6.2 - i * 0.78)`)
- **Processing Indicator:** Amber `#F0AE39` pulse dot + subtle carriage indicator bar (60 fps).
- **Synthesized Tactile Sound Cues (Optional, Off by Default / Adjustable Volume):**
  - `key`, `backspace`, `space`, `return`, `bell`, `feed`, `page` (44.1 kHz mono synthesized cues with volume slider in Settings > HUD & Experience).
- **Reduced Motion:** Honors OS accessibility setting and an explicit toggle in Settings; collapses springs into quick opacity/fade transitions.

---

## 4. Information Architecture & Cross-Platform Surfaces

### 4.1 2-Step Beginner Onboarding (All Platforms)
1. **Step 1 — Connect Any AI API:** Smart 1-field **"Paste your API Key"** box with 1-tap quick chips (`FreeLLMAPI`, `Ollama`, `LM Studio`, `Custom URL`, `Demo`). Instant auto-detection, live connection verification, and green confirmation badge showing selected Planner + Fast Decider + latency.
2. **Step 2 — Permissions & Ready:** Plain-English disclosure of what is sent and to whom, 1-tap permission buttons (Screen Capture, Accessibility, Overlay, Microphone) with live green checkmarks, and a safe **Dry-run** test (`"Scroll down"`).

### 4.2 Main Home Screen (Dashboard)
- Header: `SkyDive` (Android) / `Freefall` (Desktop) wordmark in `EB Garamond`, tappable active Provider + Model pill, Settings gear.
- Center Hero: Large `Start` (`#034F46`) / `Stop` (`#9C241E`) capsule button + quick task input bar (`"Or type a task..."`).
- 4-Mode Selector Cards: `Background` (default), `Dry-run`, `Drive` (opt-in), `Guide` (show & explain only).
- Live Readiness Strip: Green/amber pills for Permissions & API Health (tap any amber pill to fix in one tap).
- Recent / Quick Commands Strip: `"Open Calculator"`, `"Scroll down"`, `"What's on my screen?"`.

### 4.3 Unified 7-Category Settings
1. **API & Models** — Smart Auto-Detect, `FreeLLMAPI` quick config (`127.0.0.1:31415/v1` / LAN IP), Universal Provider Picker, Test Connection, Planner / Fast Decision / Live Model dropdowns, collapsible Base URL & Custom Headers.
2. **Modes & Agent Behavior** — Default mode, Allow Drive Mode opt-in, Instant Commands toggle, Streaming Action Dispatch & Speed, Advanced Remote Brain WebSocket (`ws://` / `wss://`).
3. **Voice & Language** — Push-to-Talk trigger & shortcut, Live Full-Duplex Voice toggle, Spoken Replies (off by default) + voice picker, STT backend (`On-Device` / `OpenAI` / `Groq` / `DeepSeek` / `Gemini` / `Whisper Local`), Language (`Auto`, `English`, `Hindi`, `Hinglish`, etc.).
4. **Top HUD & Experience** — Top Floating Response Pill toggle & placement, Streaming Text Responses toggle, Elapsed Timer toggle, Tactile Sound Cues & Volume, Reduced Motion.
5. **Safety & Privacy** — Whole Screen vs Private Mode (single app), Confirmation rules (Send, Delete, Close/Quit — clearly noting Logins, Signatures & Payments **always** ask), Password & Password Manager auto-redaction, Per-App Notes, Data Disclosure summary.
6. **Permissions & Diagnostics** — Live permission rows with 1-tap Open Settings buttons + **Run Doctor** plain-English diagnostic check.
7. **Activity & Run Log** — Searchable recent run history with actions taken, 6-clock latency breakdown, and one-tap clear (strictly redacted; never stores passwords or API keys).

### 4.4 Platform Mapping

| Surface | macOS (`app/`) | Windows & Linux (`clients/`) | Android (`android/` — `SkyDive`) |
|---|---|---|---|
| **Framework** | SwiftUI + AppKit | Rust Core (`clients/core/src/theme.rs`) + Native Backends | Kotlin + Jetpack Compose + Material 3 |
| **Theme** | Warm Light Theme (`Theme.swift`, `OnboardingStyle.swift`) | Shared Light Theme tokens (`clients/core/src/theme.rs`) | Warm Light Theme (`SkyDiveTheme.kt`) |
| **Top HUD** | Winged / Drop-down `NSPanel` overlay | Console / desktop status hooks | `SYSTEM_ALERT_WINDOW` Top Floating Dynamic Pill + click-through `GuideOverlayView` |
| **Voice** | Push-to-Talk + Live + Local Speech | Brain voice pipeline | On-device `SpeechRecognizer` + Cloud STT + Local Whisper + `TileService` |
| **Execution** | Accessibility + CGEvent / ScreenCaptureKit | UIA / AT-SPI + WGC / X11 / PipeWire | `AccessibilityService` (`#N` + `dispatchGesture`) + `MediaProjection` |

---

## 5. Accessibility & Safety Safeguards

- **Contrast:** Every text pair meets or exceeds WCAG 2.1 AA (`4.5:1`), and non-text UI controls/borders exceed `3.0:1`.
- **Never Color Alone:** Selected states use both `#034F46` border thickness (`2dp`/`2pt`) and an explicit `"Selected"` / checkmark indicator; confirmations show plain words + `Cancel` / `Now` capsules.
- **Password & Secret Protection:** Password fields (`isPassword == true` / secure text fields) and major password manager windows are never read and are blacked out before encoding; API keys stay strictly in OS Keystore / Keychain / env vars and are scrubbed from every log and error.
- **Instant Kill Switch:** Stop button on Top HUD, Volume Down double-press (Android) / Esc twice (Desktop), persistent notification Stop action, and manual touch interruption in Drive mode.
