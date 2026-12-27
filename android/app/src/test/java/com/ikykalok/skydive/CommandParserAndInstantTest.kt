package com.ikykalok.skydive

import com.ikykalok.skydive.core.agent.LoopGuard
import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.commands.GridMath
import com.ikykalok.skydive.core.commands.IncrementalLineBuffer
import com.ikykalok.skydive.core.commands.InstantCommands
import com.ikykalok.skydive.core.commands.LocalTools
import com.ikykalok.skydive.core.config.ExecutionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserAndInstantTest {

    @Test
    fun guideAndWatchModesStrictlyRefuseActingCommandsWhileDryRunPreviews() {
        val tap = CommandParser.parseLine("press #4")!!
        val type = CommandParser.parseLine("type #2 \"hello\"")!!
        val point = CommandParser.parseLine("point #4 \"Tap here\"")!!
        val say = CommandParser.parseLine("say \"Tap the blue button\"")!!

        assertFalse(CommandParser.isAllowedInMode(tap, ExecutionMode.GUIDE))
        assertFalse(CommandParser.isAllowedInMode(type, ExecutionMode.GUIDE))
        assertFalse(CommandParser.isAllowedInMode(tap, ExecutionMode.WATCH))
        assertTrue(CommandParser.isAllowedInMode(tap, ExecutionMode.DRY_RUN))
        assertTrue(CommandParser.isAllowedInMode(point, ExecutionMode.GUIDE))
        assertTrue(CommandParser.isAllowedInMode(say, ExecutionMode.GUIDE))
        assertEquals(4, ExecutionMode.primaryModes.size)
    }

    @Test
    fun compoundAndHinglishPromptsNeverGetHijackedByInstantCommands() {
        val instant = InstantCommands()

        // Pure single-intent open works instantaneously
        val yt = instant.match("Open YouTube")
        assertNotNull(yt)
        assertEquals("YouTube", (yt!!.first() as AgentCommand.OpenTarget).target)

        val ytHi = instant.match("YouTube kholo")
        assertNotNull(ytHi)
        assertEquals("YouTube", (ytHi!!.first() as AgentCommand.OpenTarget).target)

        // Multi-step English & Hindi/Hinglish MUST return null -> Full Multi-Step Planner!
        assertNull(instant.match("Open YouTube and search Total Gaming"))
        assertNull(instant.match("YouTube kholo aur Total Gaming search karo"))
        assertNull(instant.match("Chrome kholo, naya tab kholo, weather search karo"))
        assertNull(instant.match("YouTube par Total Gaming search karo"))
        assertNull(instant.match("Open Instagram and like first post"))
    }

    @Test
    fun parserHandlesNorm1000TaskListPressSearchJsonAndFunctions() {
        // Norm 1000 scaling (Gemini/Qwen coordinate space -> pixels)
        val scaledTap = CommandParser.parseLine("tap 500 500", screenWidth = 1080, screenHeight = 2400, norm1000 = true) as AgentCommand.Tap
        assertEquals(540f, scaledTap.x, 1f)
        assertEquals(1200f, scaledTap.y, 1f)

        // Function syntax & JSON fallback
        assertTrue(CommandParser.parseLine("click(250, 400)") is AgentCommand.Tap)
        assertTrue(CommandParser.parseLine("""{"action":"tap","target":"#5"}""") is AgentCommand.PressElement)
        assertTrue(CommandParser.parseLine("""{"action":"done","text":"Complete"}""") is AgentCommand.Done)

        // freefall-main Task tracking & IME Search
        val add = CommandParser.parseLine("task add \"Search Total Gaming\"") as AgentCommand.TaskAdd
        assertEquals("Search Total Gaming", add.title)
        assertEquals(1, (CommandParser.parseLine("task activate 1") as AgentCommand.TaskActivate).id)
        assertEquals(1, (CommandParser.parseLine("task done 1") as AgentCommand.TaskDone).id)
        assertTrue(CommandParser.parseLine("press search") is AgentCommand.PressKey)
        assertTrue(CommandParser.parseLine("press enter") is AgentCommand.PressKey)
    }

    @Test
    fun cleanOutputGuardAndIncrementalBufferWorkAcrossThinkAndFences() {
        assertEquals("Opening YouTube", CommandParser.cleanDisplayText("<think>hmm</think></tool_call>Opening YouTube"))
        assertEquals("", CommandParser.cleanDisplayText("{\"steps\":[{\"action\":\"click\"}]}"))

        val buf = IncrementalLineBuffer()
        val first = buf.append("<think>\npress #1\n</think>\n```\n1. open \"YouTube\"\n2. press search\n```\nsay \"Hello\"\n")
        assertEquals(3, first.size)
        assertTrue(first[0] is AgentCommand.OpenTarget)
        assertTrue(first[1] is AgentCommand.PressKey)
        assertTrue(first[2] is AgentCommand.Say)
    }

    @Test
    fun recursiveGridAndOfflineMathWorkProperly() {
        val (px, py) = GridMath.toScreenPoint(GridMath.compute("5"), 1080, 2400)
        assertEquals(540f, px, 2f)
        assertEquals(1200f, py, 2f)
        assertEquals("45 * 8 + 27 = 387", LocalTools.tryEvalMath("45 * 8 + 27"))
        assertNull(LocalTools.tryEvalMath("open WhatsApp"))
    }

    @Test
    fun loopGuardTripsOnRepeatedUnchangedScreenAction() {
        val guard = LoopGuard(maxRepeats = 2)
        assertFalse(guard.recordAndCheckStuck("press #5", 12345))
        assertFalse(guard.recordAndCheckStuck("press #5", 12345))
        assertTrue(guard.recordAndCheckStuck("press #5", 12345))
        assertFalse(guard.recordAndCheckStuck("press #5", 99999))
    }

    @Test
    fun instantCommandsHandleScrollRepeatMultilingualNumbersAndUrls() {
        val instant = InstantCommands()
        val now = 10_000L

        assertNotNull(instant.match("scroll down 2", nowMs = now))
        val repeat = instant.match("a little more", nowMs = now + 4_000L)
        assertEquals(240f, (repeat!!.first() as AgentCommand.Scroll).dy, 0.1f)
        assertNull(instant.match("again", nowMs = now + 25_000L))

        assertTrue(instant.match("show numbers")!!.first() is AgentCommand.ShowNumbers)
        assertTrue(instant.match("show grid")!!.first() is AgentCommand.ShowGrid)
        assertTrue(instant.match("neeche scroll")!!.first() is AgentCommand.Scroll)
        assertTrue(instant.match("piche jao")!!.first() is AgentCommand.SystemAction)
        assertTrue(instant.match("ruko")!!.first() is AgentCommand.Stop)
        assertEquals("https://example.com", (instant.match("open example.com.")!!.first() as AgentCommand.OpenTarget).target)
    }
}
