package com.ikykalok.skydive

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
    fun guideModeStrictlyRefusesActingCommands() {
        val tap = CommandParser.parseLine("press #4")!!
        val type = CommandParser.parseLine("type #2 \"hello\"")!!
        val point = CommandParser.parseLine("point #4 \"Tap here\"")!!
        val say = CommandParser.parseLine("say \"Tap the blue button\"")!!

        assertFalse(CommandParser.isAllowedInMode(tap, ExecutionMode.GUIDE))
        assertFalse(CommandParser.isAllowedInMode(type, ExecutionMode.GUIDE))
        assertTrue(CommandParser.isAllowedInMode(point, ExecutionMode.GUIDE))
        assertTrue(CommandParser.isAllowedInMode(say, ExecutionMode.GUIDE))
    }

    @Test
    fun incrementalBufferSkipsThinkBlocks() {
        val buf = IncrementalLineBuffer()
        val first = buf.append("<think>\npress #1\n</think>\nsay \"Hello\"\n")
        assertEquals(1, first.size)
        assertTrue(first[0] is AgentCommand.Say)
    }

    @Test
    fun instantCommandsHandleScrollRepeatHindiAndUrls() {
        val instant = InstantCommands()
        val now = 10_000L

        val scroll = instant.match("scroll down 2", nowMs = now)
        assertNotNull(scroll)
        assertTrue(scroll!!.first() is AgentCommand.Scroll)

        // Repeat within 15s
        val repeat = instant.match("a little more", nowMs = now + 4_000L)
        assertNotNull(repeat)
        val rScroll = repeat!!.first() as AgentCommand.Scroll
        assertEquals(240f, rScroll.dy, 0.1f)

        // Repeat expired after 15s
        assertNull(instant.match("again", nowMs = now + 25_000L))

        // Hindi / Hinglish phrases
        assertTrue(instant.match("neeche scroll")!!.first() is AgentCommand.Scroll)
        assertTrue(instant.match("piche jao")!!.first() is AgentCommand.SystemAction)
        assertTrue(instant.match("ruko")!!.first() is AgentCommand.Stop)

        // Domain auto-https with trailing spoken period stripped
        val openUrl = instant.match("open example.com.")!!.first() as AgentCommand.OpenTarget
        assertEquals("https://example.com", openUrl.target)

        // mailto: preserved
        val mail = instant.match("open mailto:hi@example.com")!!.first() as AgentCommand.OpenTarget
        assertEquals("mailto:hi@example.com", mail.target)

        // Multi-clause task goes to LLM
        assertNull(instant.match("open WhatsApp and message mom"))
    }
}
