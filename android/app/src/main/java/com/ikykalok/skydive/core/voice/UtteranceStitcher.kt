package com.ikykalok.skydive.core.voice

/**
 * Pure Kotlin Smart Utterance Stitcher (`SkyDive v1.0.4`):
 * OEM Android SpeechRecognizers (Xiaomi/Samsung/Pixel) frequently fire `onResults`
 * after just a 1-second pause mid-sentence. UtteranceStitcher buffers spoken segments
 * across a configurable grace window (default 1600ms) so multi-part prompts like:
 *   "Chrome open karo ... [pause] ... naya tab kholo aur weather search karo"
 * combine cleanly into ONE complete prompt!
 * Immediate-flush keywords ("stop", "ruko", "cancel") bypass the window with zero lag.
 */
class UtteranceStitcher(
    private val stitchWindowMs: Long = 1600L
) {
    private val segments = mutableListOf<String>()
    private var lastSegmentAtMs: Long = 0L

    companion object {
        private val immediateStopWords = setOf(
            "stop", "cancel", "ruko", "ruk jao", "band karo",
            "parar", "arrête", "stopp", "ferma"
        )
        private val atomicInstantWords = setOf(
            "go back", "back", "go home", "home", "scroll down", "scroll up"
        )
    }

    @Synchronized
    fun pushSegment(rawSegment: String, nowMs: Long = System.currentTimeMillis()): PushDecision {
        val clean = rawSegment.trim()
        if (clean.isEmpty()) return PushDecision.Empty
        val lower = clean.lowercase()

        if (segments.isEmpty() && lower in immediateStopWords) {
            return PushDecision.FlushImmediately(clean)
        }
        if (segments.isEmpty() && lower in atomicInstantWords) {
            return PushDecision.FlushImmediately(clean)
        }

        segments.add(clean)
        lastSegmentAtMs = nowMs
        return PushDecision.WaitForMore(currentCombined(), stitchWindowMs)
    }

    @Synchronized
    fun currentCombined(): String = segments.joinToString(" ").trim()

    @Synchronized
    fun hasPending(): Boolean = segments.isNotEmpty()

    @Synchronized
    fun shouldFlushAt(nowMs: Long): Boolean =
        segments.isNotEmpty() && (nowMs - lastSegmentAtMs) >= stitchWindowMs

    @Synchronized
    fun flush(): String {
        val out = currentCombined()
        segments.clear()
        lastSegmentAtMs = 0L
        return out
    }

    @Synchronized
    fun clear() {
        segments.clear()
        lastSegmentAtMs = 0L
    }

    sealed class PushDecision {
        data object Empty : PushDecision()
        data class FlushImmediately(val combined: String) : PushDecision()
        data class WaitForMore(val partialCombined: String, val waitMs: Long) : PushDecision()
    }
}
