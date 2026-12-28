package com.ikykalok.skydive

import com.ikykalok.skydive.core.voice.UtteranceStitcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStitcherTest {

    @Test
    fun stitchesPausedHindiHinglishSegmentsIntoSingleFullPrompt() {
        val stitcher = UtteranceStitcher(stitchWindowMs = 1600L)

        val d1 = stitcher.pushSegment("Chrome open karo", nowMs = 1_000L)
        assertTrue(d1 is UtteranceStitcher.PushDecision.WaitForMore)
        assertFalse(stitcher.shouldFlushAt(2_100L)) // only 1100ms elapsed!

        val d2 = stitcher.pushSegment("naya tab kholo aur weather search karo", nowMs = 2_100L)
        assertTrue(d2 is UtteranceStitcher.PushDecision.WaitForMore)
        assertEquals(
            "Chrome open karo naya tab kholo aur weather search karo",
            (d2 as UtteranceStitcher.PushDecision.WaitForMore).partialCombined
        )

        assertTrue(stitcher.shouldFlushAt(3_800L)) // 1700ms after segment 2!
        assertEquals("Chrome open karo naya tab kholo aur weather search karo", stitcher.flush())
        assertFalse(stitcher.hasPending())
    }

    @Test
    fun stopWordFlushesImmediatelyWithZeroDelay() {
        val stitcher = UtteranceStitcher(stitchWindowMs = 1600L)
        val decision = stitcher.pushSegment("ruko", nowMs = 1_000L)
        assertTrue(decision is UtteranceStitcher.PushDecision.FlushImmediately)
        assertEquals("ruko", (decision as UtteranceStitcher.PushDecision.FlushImmediately).combined)
    }

    @Test
    fun preservesBufferedSegmentsForManualMicTapOffFlush() {
        val stitcher = UtteranceStitcher(stitchWindowMs = 1600L)
        stitcher.pushSegment("YouTube kholo", nowMs = 1_000L)
        assertTrue(stitcher.hasPending())
        assertEquals("YouTube kholo", stitcher.currentCombined())
        val extraPartial = "aur Total Gaming search karo"
        val combined = listOf(stitcher.flush(), extraPartial).filter { it.isNotBlank() }.joinToString(" ").trim()
        assertEquals("YouTube kholo aur Total Gaming search karo", combined)
        assertFalse(stitcher.hasPending())
    }
}
