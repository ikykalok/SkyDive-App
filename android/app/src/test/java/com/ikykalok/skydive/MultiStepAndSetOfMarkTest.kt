package com.ikykalok.skydive

import com.ikykalok.skydive.core.agent.AgentController
import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.commands.InstantCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiStepAndSetOfMarkTest {

    @Test
    fun compoundEnglishHindiHinglishPromptsAlwaysBypassInstantCommands() {
        val instant = InstantCommands()

        // Trivial atomic opens still run instantaneously
        assertEquals("YouTube", (instant.match("Open YouTube")!!.first() as AgentCommand.OpenTarget).target)
        assertEquals("YouTube", (instant.match("यूट्यूब खोलो")!!.first() as AgentCommand.OpenTarget).target)

        // Multi-step prompts MUST return null -> routed to Full AI Multi-Step Planner!
        assertNull(instant.match("Open YouTube and search Total Gaming"))
        assertNull(instant.match("YouTube kholo aur Total Gaming search karo"))
        assertNull(instant.match("Chrome open karo, naya tab kholo aur weather search karo"))
        assertNull(instant.match("यूट्यूब खोलो और टोटल गेमिंग सर्च करो"))
        assertNull(instant.match("Settings kholo aur display brightness check karo"))
    }

    @Test
    fun prematureDoneOnTurn1AfterOpenAppIsBlockedForCompoundTasks() {
        assertTrue(
            AgentController.shouldPreventPrematureDone(
                turnIdx = 1,
                originalPrompt = "YouTube kholo aur Total Gaming search karo",
                completedStepsThisTurn = listOf("open \"YouTube\"")
            )
        )
        assertFalse(
            AgentController.shouldPreventPrematureDone(
                turnIdx = 1,
                originalPrompt = "Open YouTube",
                completedStepsThisTurn = listOf("open \"YouTube\"")
            )
        )
        assertFalse(
            AgentController.shouldPreventPrematureDone(
                turnIdx = 2,
                originalPrompt = "YouTube kholo aur Total Gaming search karo",
                completedStepsThisTurn = listOf("open \"YouTube\"")
            )
        )
    }

    @Test
    fun parserSupportsTypeAndSearchAndNorm1000AndJsonObjects() {
        val ts = CommandParser.parseLine("type_and_search #14 \"Total Gaming\"") as AgentCommand.TypeAndSearch
        assertEquals(14, ts.id)
        assertEquals("Total Gaming", ts.text)

        val noId = CommandParser.parseLine("type_and_search \"jaipur weather\"") as AgentCommand.TypeAndSearch
        assertNull(noId.id)
        assertEquals("jaipur weather", noId.text)

        val norm = CommandParser.parseLine("tap 500 250", 1080, 2400, norm1000 = true) as AgentCommand.Tap
        assertEquals(540f, norm.x, 1f)
        assertEquals(600f, norm.y, 1f)

        val jsonTap = CommandParser.parseLine("""{"action":"search","target":"#8","text":"lofi"}""") as AgentCommand.TypeAndSearch
        assertEquals(8, jsonTap.id)
        assertEquals("lofi", jsonTap.text)
        assertNotNull(CommandParser.parseLine("press search"))
    }
}
