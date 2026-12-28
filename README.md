# SkyDive (`com.ikykalok.SkyDive`)

**SkyDive** is a standalone, voice-and-screen AI assistant for **Android** (API 26+ / Android 8.0–15) built around a warm stationery Light Theme (`DESIGN.md`), 1-tap Universal API Connect, a single draggable Floating Mic ON/OFF button, and a 120fps hardware-accelerated cursor arrow.

## Latest Release
Download **`SkyDive-v1.0.5.apk`** directly from [GitHub Releases](https://github.com/ikykalok/SkyDive-App/releases/latest).

Every release is signed with our **permanent release keystore** (SHA-256 `eec48dc429c0e356ca28e11d4f13d3b0e0a85589691da768cc5239b3f614fe15`) and uses a strictly increasing `versionCode`, so updates install cleanly over earlier versions with **zero uninstalling**.

## What's Upgraded in v1.0.5
- **5× Faster Task Execution:** Added `DeepLinkRouter` fast paths for common YouTube/Chrome/Settings searches (with seamless continuation to the AI planner when follow-up actions remain), replaced blind sleeps with event-driven `AccessibilityEvent` UI settling (`awaitUiSettle`), gated on-device OCR to run only when Accessibility needs help (`< 6` labeled controls), downscaled frames to `540px` @ JPEG 55 (~25 KB), and tuned action turns to `280` tokens.
- **120fps Hardware-Accelerated Floating Arrow (`SpringAnimation`):** Replaced full-screen software `onDraw()` cursor invalidation with a `setWillNotDraw(true)` container and GPU-cached `ImageView` driven exclusively via `TRANSLATION_X`/`TRANSLATION_Y` springs, auto-hiding cleanly when idle.
- **Single Minimal Floating Mic ON/OFF Button:** Removed the bulky permanent top bar — Start now places one sleek draggable `56dp` edge-snapping Floating Mic orb on screen with crisp Tap-ON / Tap-OFF instant speech flushing (`lastPartialSegment` preservation), long-press menu (`Open App` | `Exit`), and auto-dismissing top status toasts.
