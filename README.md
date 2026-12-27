# SkyDive (`com.ikykalok.SkyDive`)

**SkyDive** is a standalone, voice-and-screen AI assistant for **Android** (API 26+ / Android 8.0–15) featuring a warm stationery Light Theme (`DESIGN.md`), 1-Box Universal API Connect, an animated floating navigation arrow cursor, and strong on-device safety & privacy guarantees.

## Latest Release
Download **`SkyDive-v1.0.1.apk`** directly from [GitHub Releases](https://github.com/ikykalok/SkyDive-App/releases/latest).

Every release is signed with our **permanent release keystore** and uses a strictly increasing `versionCode`, so updates install directly over previous versions with **zero uninstalling** (including via the built-in In-App Auto-Updater).

## Key Features
- **1-Box Universal API Connect:** Paste any API key (Google Gemini, NVIDIA NIM, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq, Mistral, Together, Moonshot, Qwen, Cohere, Cerebras, Fireworks, SambaNova, DeepInfra, SiliconFlow, Zhipu, Hugging Face, and more) and tap **Connect** — zero Base URL setup required. *(Optional local servers like `FreeLLMAPI` / Ollama are tucked cleanly inside Advanced Settings.)*
- **Animated Floating Navigation Arrow:** Glides smoothly across apps with a teal tap-ripple ring and micro-status pill before every tap, type, or scroll.
- **4 Execution Modes:** `Auto` (Accessibility + gesture fallback), `Drive` (visible arrow touch gestures), `Guide` (draw/point only, never clicks), `Watch` (passive screen monitor & alert).
- **Ported Best-of-Breed Controls (`OpenSky` + `DeskDive`):** Numbered Controls overlay (`"show numbers"` → `"tap 4"`), Close-Up `inspect`, Saved Workflows with `expect` guards, 15-language instant commands & danger-button confirmations, Repeat-Action Loop Guard, HUD/Arrow capture self-exclusion, fast thinking-off grounding, and privacy auto-mute in Settings.
- **Strong Safety & Privacy:** Passwords and password managers are never read and are blacked out before capture. Payments, logins, OTPs, and signatures **always** require manual confirmation on the Top HUD.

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
