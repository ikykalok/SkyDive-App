# SkyDive (`com.ikykalok.SkyDive`)

**SkyDive** is a standalone, hands-free voice-and-screen AI assistant for **Android** (API 26+ / Android 8.0–15) powered by the **`freefall-main`** multi-step autonomous planner brain, a sleek warm stationery Light Theme (`DESIGN.md`), 1-Box Universal API Connect, a full-screen gliding navigation arrow cursor, and an unbreakable safety floor.

## Latest Release
Download **`SkyDive-v1.0.3.apk`** directly from [GitHub Releases](https://github.com/ikykalok/SkyDive-App/releases/latest).

Every release is signed with our **permanent release keystore** (SHA-256 `eec48dc429c0e356ca28e11d4f13d3b0e0a85589691da768cc5239b3f614fe15`) and uses a strictly increasing `versionCode`, so updates install cleanly over `v1.0.0` / `v1.0.1` / `v1.0.2` with **zero uninstalling** (including via the built-in In-App Auto-Updater).

## What's New in v1.0.3
- **Full `freefall-main` Multi-Step Autonomous Brain:** Understands long, complex English, Hindi, and Hinglish tasks (*"YouTube kholo aur Total Gaming search karo"*, *"Chrome open karo, naya tab kholo aur weather search karo"*), decomposes work with internal `task add/activate/done` checklists, waits for apps to come forward, automatically submits searches via IME Enter/Search, and verifies steps end-to-end.
- **Real Full-Screen Gliding Navigation Arrow:** Smooth curved Bézier cursor (`MATCH_PARENT × MATCH_PARENT` transparent click-through overlay) that glides naturally across the whole screen on every tap, type, swipe, and scroll with zero clipping or lag.
- **Hands-Free Continuous Listening + Universal Live Mode:** Tap **Start SkyDive** once and speak naturally — waits patiently for long sentences (`2.5s` pause window), runs every step, and automatically resumes listening afterward without repeated Mic taps!
- **Decluttered Minimal Top Floating Pill:** Moved all 4 Mode cards (`Drive`, `Auto`, `Guide`, `Dry-run`) and `Live Mode` toggle cleanly inside the Main App (`HomeScreen`), leaving only a crisp floating pill with waveform/dot, live status, Mic mute, and Red Stop (`■`).
- **Home Screen Arrows Fixed & Wired:** Working Submit Arrow (`→`), Interactive Pointer Glide preview (`NearMe`), Quick Multi-Step example runners, and Recent Task replay arrows.
- **Universal Provider Resilience:** Native Gemini thinking headroom (+2048 tokens) + `0..1000` normalized coordinate scaling, Anthropic/OpenAI/NVIDIA/DeepSeek/Groq/OpenRouter/xAI schema recovery, and dedicated **Custom AI Provider** manager (`FreeLLMAPI` with strict `fusion` exclusion, Ollama, LM Studio, custom URLs).
