# SkyDive v1.0.1

**Release Date:** 2026-12-27  
**Tag:** `v1.0.1`  
**Package:** `com.ikykalok.SkyDive` (Android-Only Release — installs directly over `v1.0.0`, no uninstall!)

## ✨ Highlights
- **100% Pure Android Architecture:** Removed all desktop (macOS, Windows, Linux) code and CI jobs so the repository and build pipeline are laser-focused, clean, and fast.
- **Zero-Crash `Start` Flow (Android 8–15):** Permanently fixed `MediaProjection`, Foreground Service, Overlay, and Keystore/R8 crash vectors.
- **1-Box Universal API Connect:** Paste **ANY** API key (Google Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq, Mistral, Together, Moonshot, Qwen, Cohere, Cerebras, Fireworks, SambaNova, DeepInfra, SiliconFlow, Zhipu, Hugging Face, etc.) and tap **`Connect`** — zero Base URL clutter!
- **Animated Floating Navigation Arrow + Real Multi-Step Autonomous Loop:** Watch the Deep Forest Teal arrow glide smoothly across your phone, tap/type/scroll step-by-step, and complete multi-step voice tasks end-to-end.

## 🐛 Critical Fixes (v1.0.0 → v1.0.1)
- **Fixed `Start` button crash (Android 14/15):** Separated `TopHudOverlayService` into `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` (100% native Android Views — zero Compose-in-Service crashes!) and enforced strict `RESULT_OK` + `startForeground(MEDIA_PROJECTION)` + `MediaProjection.Callback` ordering in `ScreenCaptureService`.
- **Fixed Keystore & R8 release crashes:** Added `EncryptedSharedPreferences` recovery (`AEADBadTagException` / `KeyStoreException`), bulletproof Kotlinx Serialization / Tink / OkHttp ProGuard rules, and a global scrubbed `CrashLogger` (`filesDir/last_crash.txt` viewer in Settings).
- **Fixed non-executing tasks:** Replaced single-shot LLM call with a true multi-step autonomous loop (`Observe → Plan → Safety → Animate Arrow → Act → Verify → Repeat`), plus automatic `dispatchGesture` fallback when apps (YouTube, Chrome, WhatsApp, WebViews) ignore `ACTION_CLICK`.
- **Fixed broken/cluttered API setup:** Added parallel concurrent multi-provider probing for ambiguous `sk-*` keys, live `/models` best-model picker, real completion ping, thinking-off fast grounding, and automatic text-only Accessibility fallback on HTTP 400 image rejection.

## 🚀 Features Ported from `OpenSky` & `DeskDive`
- **Numbered Screen Controls Overlay (`OpenSky`):** Say `"show numbers"` (or tap `#` on HUD) → `"tap 4"` to target unlabeled buttons accurately.
- **Close-Up Inspection (`OpenSky`):** `inspect X Y W H` high-res crop before small taps.
- **Saved Multi-Step Workflows with `expect` Guards (`OpenSky`):** Verify screen text between routine steps.
- **15-Language Instant Commands & Danger-Button Safety Gate (`OpenSky`):** Recognizes payments, orders, `"Don't Save"`, deletes, sends, and stops across 15+ languages.
- **Privacy Auto-Mute in Settings & Clean Output Guard (`OpenSky`):** Auto-pauses mic in Settings and strips `<think>` / `</tool_call>` / raw JSON from the HUD.
- **HUD & Arrow Capture Self-Exclusion (`DeskDive`):** Hides overlay during screen capture so the AI never clicks its own arrow.
- **Repeat-Action Loop Guard (`DeskDive`):** Detects stuck loops on unchanged screens and breaks out cleanly.
- **Watch Mode & Control Pacing (`DeskDive`):** Passively monitors screen conditions (`Fast 350ms` / `Balanced 600ms` / `Careful 900ms`) and alerts when ready.

## 🔒 Signing & Seamless Update Guarantee
- Signed with the **exact same permanent release keystore** (`SHA-256: eec48dc429c0e356ca28e11d4f13d3b0e0a85589691da768cc5239b3f614fe15`).
- Strictly higher `versionCode` than `v1.0.0` (`1000005`) — installs straight over `v1.0.0` with **zero uninstalling**!
