package com.ikykalok.skydive

import android.graphics.Rect
import com.ikykalok.skydive.core.agent.AgentController
import com.ikykalok.skydive.core.commands.DeepLinkAction
import com.ikykalok.skydive.core.commands.DeepLinkRouter
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.config.SpeedProfile
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkAndSpeedOptimizationTest {

    @Test
    fun matchesHinglishAndEnglishYouTubeSearchesInstantly() {
        val m1 = DeepLinkRouter.match("YouTube kholo aur Total Gaming search karo")
        assertTrue(m1 is DeepLinkAction.YouTubeSearch)
        assertEquals("Total Gaming", (m1 as DeepLinkAction.YouTubeSearch).query)
        assertNull(m1.remainingPrompt)
        assertTrue(m1.searchUri().contains("Total+Gaming"))

        val m2 = DeepLinkRouter.match("search lofi beats on YouTube")
        assertTrue(m2 is DeepLinkAction.YouTubeSearch)
        assertEquals("lofi beats", (m2 as DeepLinkAction.YouTubeSearch).query)
    }

    @Test
    fun splitsFollowUpActionAfterSearchSoPlannerTakesOverAtResultsScreen() {
        val m = DeepLinkRouter.match("YouTube kholo aur Total Gaming search karo aur pehla video play karo")
        assertTrue(m is DeepLinkAction.YouTubeSearch)
        val yt = m as DeepLinkAction.YouTubeSearch
        assertEquals("Total Gaming", yt.query)
        assertEquals("pehla video play karo", yt.remainingPrompt)
    }

    @Test
    fun leavesMultiTabChromeTasksToFullAiPlanner() {
        val complex = DeepLinkRouter.match("Chrome open karo, naya tab kholo aur weather search karo")
        assertNull(complex)

        val simple = DeepLinkRouter.match("Chrome kholo aur Jaipur weather search karo")
        assertTrue(simple is DeepLinkAction.WebSearch)
        assertEquals("Jaipur weather", (simple as DeepLinkAction.WebSearch).query)
    }

    @Test
    fun matchesSafeAndroidSettingsDeepLinks() {
        val wifi = DeepLinkRouter.match("Wi-Fi settings kholo")
        assertTrue(wifi is DeepLinkAction.SystemSettings)
        assertEquals(DeepLinkRouter.ACTION_WIFI_SETTINGS, (wifi as DeepLinkAction.SystemSettings).settingsAction)
    }

    @Test
    fun smartOcrGatingSkipsOcrWhenAccessibilityHasEnoughLabeledControls() {
        val richNodes = (1..8).map { idx ->
            UiElementNode(
                id = idx,
                role = "Button",
                label = "Action $idx",
                bounds = Rect(),
                isPassword = false,
                isClickable = true,
                isEditable = idx == 1,
                packageName = "com.google.android.youtube"
            )
        }
        assertFalse(AgentController.shouldRunOcr(richNodes, threshold = 6, loopRetry = false, prompt = "Open Total Gaming"))
        assertTrue(AgentController.shouldRunOcr(richNodes, threshold = 6, loopRetry = true, prompt = "Open Total Gaming"))
        assertTrue(AgentController.shouldRunOcr(richNodes, threshold = 6, loopRetry = false, prompt = "Read text on screen"))
        assertTrue(AgentController.shouldRunOcr(richNodes.take(3), threshold = 6, loopRetry = false, prompt = "Tap button"))
    }

    @Test
    fun v105SpeedAndCalmFloatingMicDefaultsMatchSpec() {
        val defaults = SkyDiveSettings()
        assertFalse(defaults.handsFreeContinuous)
        assertEquals(55, defaults.jpegQuality)
        assertEquals(190L, defaults.arrowGlideMs)
        assertEquals(SpeedProfile.BALANCED, defaults.speedProfile)
        assertTrue(defaults.deepLinksEnabled)
        assertTrue(defaults.minimizeOnStart)
    }
}
