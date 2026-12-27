# SkyDive (`com.ikykalok.SkyDive`)

**SkyDive** is a standalone, hands-free voice-and-screen AI assistant for **Android** (API 26+ / Android 8.0–15) featuring Set-of-Mark (`[N]`) Visual Grounding, the **`freefall-main`** multi-step autonomous planner, true live-verified 1-Box Universal API Connect, a warm stationery Light Theme (`DESIGN.md`), full-screen gliding cursor arrow, and Smart Utterance Stitcher + Adaptive VAD voice listening.

## Latest Release
Download **`SkyDive-v1.0.4.apk`** directly from [GitHub Releases](https://github.com/ikykalok/SkyDive-App/releases/latest).

Every release is signed with our **permanent release keystore** (SHA-256 `eec48dc429c0e356ca28e11d4f13d3b0e0a85589691da768cc5239b3f614fe15`) and uses a strictly increasing `versionCode`, so updates install cleanly over `v1.0.0` / `v1.0.1` / `v1.0.2` / `v1.0.3` with **zero uninstalling**.

## What's Fixed & Upgraded in v1.0.4
- **Permanent Fix for `Invalid openrouter API key (HTTP 401)`:** Eliminated fake `/models` passes on OpenRouter by verifying keys via `GET /auth/key` PLUS a mandatory real completion test through `LlmClient.verifyCompletion()`, added `sanitizeApiKey()` (strips spaces, newlines, zero-width chars, quotes, and `"Bearer "`), synchronous `.commit()` key persistence, accurate `401` / `402` / `403` / `404` / `429` reporting, and a 1-tap **Verify AI Brain** test card on Home.
- **OpenAI-Skydive-Grade Set-of-Mark (SoM) Vision + Multi-Step Engine:** Draws clean numbered `[N]` boxes directly on vision copies sent to the AI (`SetOfMarkRenderer`), adds `type_and_search #N "query"`, blocks premature Turn-1 `done` after `open "App"`, supports Hindi app aliases (`यूट्यूब`, `क्रोम`, etc.), and handles compound Hindi/Hinglish/English tasks seamlessly.
- **Upgraded Speech-to-Text (`UtteranceStitcher` + Adaptive `AudioRecord` VAD):** Buffers paused voice chunks across a 1.6s grace window so long prompts never split mid-sentence, plus adaptive noise-floor 16kHz VAD recording transcribed via Gemini / Whisper / Groq.
