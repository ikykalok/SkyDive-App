# Changelog

## [1.0.5] - 2026-12-28
- Official **SkyDive v1.0.5** release signed with our permanent release keystore for seamless **in-place updates (no uninstall required)**.
- feat(android): SkyDive v1.0.5 — 5x speed engine, 120fps SpringAnimation cursor & single Floating Mic ON/OFF orb
- Signed with SkyDive's permanent release keystore (SHA-256 verified).
- Monotonic `versionCode` guarantees `SkyDive-v1.0.5.apk` installs straight over previous releases without uninstalling.
- **Android APK:** `SkyDive-v1.0.5.apk` (API 26+)
- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)

## [1.0.4] - 2026-12-27
- Official **SkyDive v1.0.4** release signed with our permanent release keystore for seamless **in-place updates (no uninstall required)**.
- feat: SkyDive v1.0.4 permanent 401 fix, Set-of-Mark vision, Verify AI Brain, UtteranceStitcher & VAD
- Signed with SkyDive's permanent release keystore (SHA-256 verified).
- Monotonic `versionCode` guarantees `SkyDive-v1.0.4.apk` installs straight over previous releases without uninstalling.
- **Android APK:** `SkyDive-v1.0.4.apk` (API 26+)
- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)

## [1.0.3] - 2026-12-27
- Official **SkyDive v1.0.3** release signed with our permanent release keystore for seamless **in-place updates (no uninstall required)**.
- feat: SkyDive v1.0.3 freefall-main multi-step planner, gliding pointer, hands-free voice, Live Mode & clean Top HUD
- Signed with SkyDive's permanent release keystore (SHA-256 verified).
- Monotonic `versionCode` guarantees `SkyDive-v1.0.3.apk` installs straight over previous releases without uninstalling.
- **Android APK:** `SkyDive-v1.0.3.apk` (API 26+)
- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)

## [1.0.2] - 2026-12-27
- Official **SkyDive v1.0.2** release signed with our permanent release keystore for seamless **in-place updates (no uninstall required)**.
- feat: SkyDive v1.0.2 final production Android release (1-tap 4 modes, Skywing HUD, 3x3 grid, ML Kit OCR, custom AI providers, bulletproof STT, 3 approval tiers & check_steps)
- Signed with SkyDive's permanent release keystore (SHA-256 verified).
- Monotonic `versionCode` guarantees `SkyDive-v1.0.2.apk` installs straight over previous releases without uninstalling.
- **Android APK:** `SkyDive-v1.0.2.apk` (API 26+)
- **Checksums:** `SHA256SUMS.txt` (verify with `sha256sum -c SHA256SUMS.txt`)

All notable changes to **SkyDive** (`com.ikykalok.SkyDive`) are documented here automatically on every release.

## [1.0.1] - 2026-12-27
- Converted repository to **100% pure Android-only** architecture (removed desktop macOS/Windows/Linux code and CI jobs).
- Permanently fixed Android 14/15 `Start` button crashes (`FOREGROUND_SERVICE_TYPE_SPECIAL_USE` native HUD, strict `MediaProjection.Callback`, `EncryptedSharedPreferences` recovery, hardened R8 rules, global `CrashLogger`).
- Rebuilt **1-Box Universal API Connect** (prefix + parallel concurrent probing across 16+ providers, live best-model auto-selection, thinking-off fast grounding, automatic Accessibility-Tree fallback).
- Added **Animated Floating Navigation Arrow Cursor** and **true multi-step autonomous execution loop** with automatic `dispatchGesture` fallback.
- Ported best features from **OpenSky** & **DeskDive**: Numbered Controls (`#`), Close-Up `inspect`, Saved Workflows with `expect`, 15-language commands & danger-button guard, Privacy Auto-Mute, Clean Output Guard, HUD/Arrow Self-Exclusion, Loop Guard, Watch Mode, and Control Pacing.

## [1.0.0] - 2026-12-27
- Initial public release with standalone Android app (`SkyDive`), Warm Stationery Light Theme (`DESIGN.md`), Universal Provider Engine, In-App Auto-Updater, and permanent release signing.
