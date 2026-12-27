package com.ikykalok.skydive.core.commands

import com.ikykalok.skydive.core.config.ExecutionMode

sealed class AgentCommand(val raw: String, val isMutating: Boolean, val isGuideAllowed: Boolean) {
    // Element (#N) actions
    data class PressElement(val id: Int, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class LongPressElement(val id: Int, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class TypeElement(val id: Int, val text: String, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class FocusElement(val id: Int, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class ScrollElement(val id: Int, val forward: Boolean, val rawLine: String) : AgentCommand(rawLine, true, false)

    // Gesture / Coordinate actions
    data class Tap(val x: Float, val y: Float, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class DoubleTap(val x: Float, val y: Float, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class LongPress(val x: Float, val y: Float, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class Drag(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class Scroll(val x: Float, val y: Float, val dx: Float, val dy: Float, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class Pinch(val cx: Float, val cy: Float, val zoomIn: Boolean, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class TypeText(val text: String, val rawLine: String) : AgentCommand(rawLine, true, false)

    // System & App actions
    data class OpenTarget(val target: String, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class SystemAction(val action: String, val rawLine: String) : AgentCommand(rawLine, true, false)

    // Valen/OpenSky Numbered Controls, Recursive 3x3 Aiming Grid & Close-Up Inspection
    data class ShowNumbers(val rawLine: String) : AgentCommand(rawLine, false, true)
    data class HideNumbers(val rawLine: String) : AgentCommand(rawLine, false, true)
    data class ShowGrid(val digits: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class GridClick(val rawLine: String) : AgentCommand(rawLine, true, false)
    data class HideGrid(val rawLine: String) : AgentCommand(rawLine, false, true)
    data class InspectRegion(val x: Float, val y: Float, val w: Float, val h: Float, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class CalendarDraft(val title: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class SlashCommand(val name: String, val arg: String, val rawLine: String) : AgentCommand(rawLine, false, true)

    // Guide / Visual annotations
    data class PointElement(val id: Int, val label: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class PointAt(val x: Float, val y: Float, val label: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Circle(val x: Float, val y: Float, val r: Float, val label: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Arrow(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val label: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Highlight(val x: Float, val y: Float, val w: Float, val h: Float, val label: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class ClearOverlay(val rawLine: String) : AgentCommand(rawLine, false, true)

    // Flow / User Feedback
    data class Say(val text: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Done(val summary: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class WaitMs(val millis: Long, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Stop(val rawLine: String) : AgentCommand(rawLine, false, true)
}

object CommandParser {
    private val elementIdRegex = Regex("""#(\d+)""")
    private val quotedRegex = Regex("\"([^\"]*)\"|'([^']*)'|“([^”]*)”")
    private val bulletPrefix = Regex("""^(?:[-*•]|\d+[.)])\s+""")
    private val thinkBlockRegex = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val toolTagRegex = Regex("""</?(?:tool_call|function_call|xml)[^>]*>""", RegexOption.IGNORE_CASE)
    private val gridDigitsRegex = Regex("""^(?:show\s+grid|grid)\s*([1-9]*)$""", RegexOption.IGNORE_CASE)

    /** OpenSky clean output guard: never show raw JSON/XML tool tags on HUD. */
    fun cleanDisplayText(raw: String): String {
        val noThink = thinkBlockRegex.replace(raw, "")
        val noTags = toolTagRegex.replace(noThink, "")
        val trimmed = noTags.trim()
        if (trimmed.startsWith("{\"steps\"") || trimmed.startsWith("{\"action\"")) return ""
        return trimmed
    }

    fun parseLine(rawLine: String): AgentCommand? {
        var line = toolTagRegex.replace(rawLine, "").trim()
        if (line.isEmpty() || line.startsWith("```") || line.startsWith("<think") || line.startsWith("</think")) return null
        line = bulletPrefix.replace(line, "").trim().trim('`').trim()
        if (line.isEmpty()) return null

        // Local slash commands
        if (line.startsWith("/")) {
            val parts = line.removePrefix("/").trim().split(" ", limit = 2)
            val name = parts[0].lowercase()
            val arg = parts.getOrNull(1)?.trim().orEmpty()
            return AgentCommand.SlashCommand(name, arg, line)
        }

        val lower = line.lowercase()
        val quoted = quotedRegex.find(line)?.let { m ->
            m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
        }
        val elId = elementIdRegex.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val numbers = Regex("""-?\d+(?:\.\d+)?""").findAll(
            quotedRegex.replace(elementIdRegex.replace(line, ""), "")
        ).mapNotNull { it.value.toFloatOrNull() }.toList()

        return when {
            lower == "stop" || lower == "cancel" -> AgentCommand.Stop(line)
            lower == "clear" -> AgentCommand.ClearOverlay(line)
            lower == "show numbers" || lower == "numbers on" -> AgentCommand.ShowNumbers(line)
            lower == "hide numbers" || lower == "numbers off" -> AgentCommand.HideNumbers(line)
            lower == "hide grid" || lower == "grid off" -> AgentCommand.HideGrid(line)
            lower == "grid click" || lower == "click grid" -> AgentCommand.GridClick(line)
            gridDigitsRegex.matches(lower) -> {
                val digits = gridDigitsRegex.matchEntire(lower)?.groupValues?.getOrNull(1).orEmpty()
                AgentCommand.ShowGrid(digits, line)
            }
            lower.startsWith("calendar ") -> AgentCommand.CalendarDraft(quoted ?: line.substring(9).trim(), line)
            lower.startsWith("inspect ") && numbers.size >= 4 -> AgentCommand.InspectRegion(numbers[0], numbers[1], numbers[2], numbers[3], line)
            lower.startsWith("say ") -> AgentCommand.Say(cleanDisplayText(quoted ?: line.substring(4).trim()), line)
            lower.startsWith("done") -> AgentCommand.Done(cleanDisplayText(quoted ?: line.removePrefix("done").trim()), line)
            lower.startsWith("wait ") -> AgentCommand.WaitMs((numbers.firstOrNull()?.toLong() ?: 350L).coerceIn(50L, 10_000L), line)
            lower.startsWith("open ") -> AgentCommand.OpenTarget(quoted ?: line.substring(5).trim(), line)
            lower in setOf("back", "go back") -> AgentCommand.SystemAction("back", line)
            lower in setOf("home", "go home") -> AgentCommand.SystemAction("home", line)
            lower in setOf("recents", "recent apps") -> AgentCommand.SystemAction("recents", line)
            lower in setOf("notifications", "open notifications") -> AgentCommand.SystemAction("notifications", line)
            lower in setOf("quick settings", "quick_settings") -> AgentCommand.SystemAction("quick_settings", line)

            // Guide drawings
            lower.startsWith("point ") && elId != null -> AgentCommand.PointElement(elId, quoted.orEmpty(), line)
            lower.startsWith("point ") && numbers.size >= 2 -> AgentCommand.PointAt(numbers[0], numbers[1], quoted.orEmpty(), line)
            lower.startsWith("circle ") && numbers.size >= 3 -> AgentCommand.Circle(numbers[0], numbers[1], numbers[2], quoted.orEmpty(), line)
            lower.startsWith("arrow ") && numbers.size >= 4 -> AgentCommand.Arrow(numbers[0], numbers[1], numbers[2], numbers[3], quoted.orEmpty(), line)
            (lower.startsWith("highlight ") || lower.startsWith("box ")) && numbers.size >= 4 -> AgentCommand.Highlight(numbers[0], numbers[1], numbers[2], numbers[3], quoted.orEmpty(), line)

            // Element (#N) actions
            (lower.startsWith("press ") || lower.startsWith("click ") || lower.startsWith("tap ")) && elId != null -> AgentCommand.PressElement(elId, line)
            (lower.startsWith("longpress ") || lower.startsWith("long_press ")) && elId != null -> AgentCommand.LongPressElement(elId, line)
            lower.startsWith("focus ") && elId != null -> AgentCommand.FocusElement(elId, line)
            lower.startsWith("type ") && elId != null -> AgentCommand.TypeElement(elId, quoted ?: "", line)
            lower.startsWith("scroll ") && elId != null -> AgentCommand.ScrollElement(elId, !lower.contains("up") && !lower.contains("back"), line)

            // Gestures
            lower.startsWith("double") && numbers.size >= 2 -> AgentCommand.DoubleTap(numbers[0], numbers[1], line)
            (lower.startsWith("longpress") || lower.startsWith("long_press")) && numbers.size >= 2 -> AgentCommand.LongPress(numbers[0], numbers[1], line)
            (lower.startsWith("click ") || lower.startsWith("tap ")) && numbers.size >= 2 -> AgentCommand.Tap(numbers[0], numbers[1], line)
            lower.startsWith("drag ") && numbers.size >= 4 -> AgentCommand.Drag(numbers[0], numbers[1], numbers[2], numbers[3], line)
            lower.startsWith("scroll ") && numbers.size >= 4 -> AgentCommand.Scroll(numbers[0], numbers[1], numbers[2], numbers[3], line)
            lower.startsWith("pinch ") && numbers.size >= 2 -> AgentCommand.Pinch(numbers[0], numbers[1], !lower.contains("out"), line)
            lower.startsWith("type ") -> AgentCommand.TypeText(quoted ?: line.substring(5).trim(), line)
            else -> null
        }
    }

    fun isAllowedInMode(cmd: AgentCommand, mode: ExecutionMode): Boolean = when (mode) {
        ExecutionMode.GUIDE -> cmd.isGuideAllowed
        ExecutionMode.WATCH -> cmd.isGuideAllowed
        ExecutionMode.DRY_RUN -> true // Dry-run previews arrow safely without mutating the phone!
        ExecutionMode.AUTO, ExecutionMode.DRIVE -> true
    }
}

class IncrementalLineBuffer {
    private val buffer = StringBuilder()
    private var insideThink = false

    fun append(delta: String): List<AgentCommand> {
        buffer.append(delta)
        val emitted = mutableListOf<AgentCommand>()
        while (true) {
            val nl = buffer.indexOf('\n')
            if (nl < 0) break
            val line = buffer.substring(0, nl)
            buffer.delete(0, nl + 1)
            processLine(line)?.let(emitted::add)
        }
        return emitted
    }

    fun flush(): List<AgentCommand> {
        if (buffer.isEmpty()) return emptyList()
        val tail = buffer.toString()
        buffer.setLength(0)
        return listOfNotNull(processLine(tail))
    }

    private fun processLine(raw: String): AgentCommand? {
        val lower = raw.lowercase()
        if ("<think>" in lower) insideThink = true
        if (insideThink) {
            if ("</think>" in lower) insideThink = false
            return null
        }
        return CommandParser.parseLine(raw)
    }
}
