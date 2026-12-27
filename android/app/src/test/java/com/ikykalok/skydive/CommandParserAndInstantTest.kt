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
        assertEquals(
            listOf(ExecutionMode.DRIVE, ExecutionMode.AUTO, ExecutionMode.GUIDE, ExecutionMode.DRY_RUN),
            ExecutionMode.primaryModes
        )
    }

    @Test
    fun cleanOutputGuardStripsToolTagsAndRawJson() {
        assertEquals("Opening YouTube", CommandParser.cleanDisplayText("<think>hmm</think></tool_call>Opening YouTube"))
        assertEquals("", CommandParser.cleanDisplayText("{\"steps\":[{\"action\":\"click\"}]}"))
    }

    @Test
    fun incrementalBufferSkipsThinkBlocksAndParsesInspectNumbersGridAndSlash() {
        val buf = IncrementalLineBuffer()
        val first = buf.append("<think>\npress #1\n</think>\nshow numbers\nshow grid 2\ngrid click\n/budget\ninspect 10 20 300 400\nsay \"Hello\"\n")
        assertEquals(6, first.size)
        assertTrue(first[0] is AgentCommand.ShowNumbers)
        assertTrue(first[1] is AgentCommand.ShowGrid)
        assertEquals("2", (first[1] as AgentCommand.ShowGrid).digits)
        assertTrue(first[2] is AgentCommand.GridClick)
        assertTrue(first[3] is AgentCommand.SlashCommand)
        assertTrue(first[4] is AgentCommand.InspectRegion)
        assertTrue(first[5] is AgentCommand.Say)
    }

    @Test
    fun recursiveGridSubdividesAccurately() {
        val root = GridMath.compute("")
        assertEquals(9, root.cells.size)
        assertEquals(500f, root.centerX, 0.5f)
        assertEquals(500f, root.centerY, 0.5f)

        val cell1 = GridMath.compute("1")
        assertEquals(166.7f, cell1.centerX, 1.0f)
        assertEquals(166.7f, cell1.centerY, 1.0f)

        val (px, py) = GridMath.toScreenPoint(GridMath.compute("5"), 1080, 2400)
        assertEquals(540f, px, 2f)
        assertEquals(1200f, py, 2f)
    }

    @Test
    fun localMathEvaluatesArithmeticOffline() {
        assertEquals("45 * 8 + 27 = 387", LocalTools.tryEvalMath("45 * 8 + 27"))
        assertEquals("10 + 5 = 15", LocalTools.tryEvalMath("what is 10 + 5?"))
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
    fun instantCommandsHandleScrollRepeatMultilingualNumbersGridSlashAndUrls() {
        val instant = InstantCommands()
        val now = 10_000L

        assertNotNull(instant.match("scroll down 2", nowMs = now))
        val repeat = instant.match("a little more", nowMs = now + 4_000L)
        assertEquals(240f, (repeat!!.first() as AgentCommand.Scroll).dy, 0.1f)
        assertNull(instant.match("again", nowMs = now + 25_000L))

        // Numbered Controls & Grid
        assertTrue(instant.match("show numbers")!!.first() is AgentCommand.ShowNumbers)
        assertTrue(instant.match("hide numbers")!!.first() is AgentCommand.HideNumbers)
        assertTrue(instant.match("show grid")!!.first() is AgentCommand.ShowGrid)
        assertTrue(instant.match("5", gridActive = true)!!.first() is AgentCommand.ShowGrid)
        assertTrue(instant.match("grid click", gridActive = true)!!.first() is AgentCommand.GridClick)
        assertTrue(instant.match("hide grid")!!.first() is AgentCommand.HideGrid)
        assertTrue(instant.match("/numbers")!!.first() is AgentCommand.SlashCommand)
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
