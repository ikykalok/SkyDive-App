package com.ikykalok.skydive

import com.ikykalok.skydive.core.agent.LoopGuard
import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.commands.IncrementalLineBuffer
import com.ikykalok.skydive.core.commands.InstantCommands
import com.ikykalok.skydive.core.config.ExecutionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserAndInstantTest {

    @Test
    fun guideAndWatchModesStrictlyRefuseActingCommands() {
        val tap = CommandParser.parseLine("press #4")!!
        val type = CommandParser.parseLine("type #2 \"hello\"")!!
        val point = CommandParser.parseLine("point #4 \"Tap here\"")!!
        val say = CommandParser.parseLine("say \"Tap the blue button\"")!!

        assertFalse(CommandParser.isAllowedInMode(tap, ExecutionMode.GUIDE))
        assertFalse(CommandParser.isAllowedInMode(type, ExecutionMode.GUIDE))
        assertFalse(CommandParser.isAllowedInMode(tap, ExecutionMode.WATCH))
        assertTrue(CommandParser.isAllowedInMode(point, ExecutionMode.GUIDE))
        assertTrue(CommandParser.isAllowedInMode(say, ExecutionMode.GUIDE))
    }

    @Test
    fun cleanOutputGuardStripsToolTagsAndRawJson() {
        assertEquals("Opening YouTube", CommandParser.cleanDisplayText("<think>hmm</think></tool_call>Opening YouTube"))
        assertEquals("", CommandParser.cleanDisplayText("{\"steps\":[{\"action\":\"click\"}]}"))
    }

    @Test
    fun incrementalBufferSkipsThinkBlocksAndParsesInspectAndNumbers() {
        val buf = IncrementalLineBuffer()
        val first = buf.append("<think>\npress #1\n</think>\nshow numbers\ninspect 10 20 300 400\nsay \"Hello\"\n")
        assertEquals(3, first.size)
        assertTrue(first[0] is AgentCommand.ShowNumbers)
        assertTrue(first[1] is AgentCommand.InspectRegion)
        assertTrue(first[2] is AgentCommand.Say)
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

        // OpenSky Numbered Controls Overlay commands
        assertTrue(instant.match("show numbers")!!.first() is AgentCommand.ShowNumbers)
        assertTrue(instant.match("hide numbers")!!.first() is AgentCommand.HideNumbers)
        val pick = instant.match("tap 4")!!.first() as AgentCommand.PressElement
        assertEquals(4, pick.id)

        // Hindi / Hinglish & Multilingual
        assertTrue(instant.match("neeche scroll")!!.first() is AgentCommand.Scroll)
        assertTrue(instant.match("piche jao")!!.first() is AgentCommand.SystemAction)
        assertTrue(instant.match("ruko")!!.first() is AgentCommand.Stop)
        assertTrue(instant.match("مرر للأسفل")!!.first() is AgentCommand.Scroll)
        assertTrue(instant.match("向下滚动")!!.first() is AgentCommand.Scroll)

        // Domain auto-https & mailto
        assertEquals("https://example.com", (instant.match("open example.com.")!!.first() as AgentCommand.OpenTarget).target)
        assertEquals("mailto:hi@example.com", (instant.match("open mailto:hi@example.com")!!.first() as AgentCommand.OpenTarget).target)
        assertNull(instant.match("open WhatsApp and message mom"))
    }
}
