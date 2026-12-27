package com.ikykalok.skydive.core.commands

import com.ikykalok.skydive.core.config.ExecutionMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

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

    // Keyboard / IME & System actions
    data class PressKey(val key: String, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class TypeAndSearch(val id: Int?, val text: String, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class OpenTarget(val target: String, val rawLine: String) : AgentCommand(rawLine, true, false)
    data class SystemAction(val action: String, val rawLine: String) : AgentCommand(rawLine, true, false)

    // freefall-main Task Checklist & Notes!
    data class TaskAdd(val title: String, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class TaskActivate(val id: Int, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class TaskDone(val id: Int, val rawLine: String) : AgentCommand(rawLine, false, true)
    data class Note(val text: String, val rawLine: String) : AgentCommand(rawLine, false, true)

    // Numbered Controls, Recursive 3x3 Aiming Grid & Close-Up Inspection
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

/**
 * Resilient CommandParser modeled directly after `freefall-main/src/freefall/commands.py`:
 * - Strips markdown bullets, numbering, backticks, smart quotes, `<think>...</think>`, and `click(x, y)`.
 * - Supports BOTH pixel coordinates AND `0..1000` normalized grid coordinates (`scaleNorm1000`)!
 * - Supports `task add`, `task activate`, `task done`, `note`, `press enter|search|back|home`, and JSON action objects!
 */
object CommandParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val elementIdRegex = Regex("""#(\d+)""")
    private val quotedRegex = Regex("\"([^\"]*)\"|'([^']*)'|“([^”]*)”")
    private val bulletPrefix = Regex("""^\s*(?:[-*•>]+|\d+[.)]+)\s+""")
    private val fnCallRegex = Regex("""^([A-Za-z_]+)\((.*)\)\s*;?$""")
    private val thinkBlockRegex = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val toolTagRegex = Regex("""</?(?:tool_call|function_call|xml)[^>]*>""", RegexOption.IGNORE_CASE)
    private val gridDigitsRegex = Regex("""^(?:show\s+grid|grid)\s*([1-9]*)$""", RegexOption.IGNORE_CASE)

    /** Clean output guard: never show raw JSON/XML tool tags on HUD. */
    fun cleanDisplayText(raw: String): String {
        val noThink = thinkBlockRegex.replace(raw, "")
        val noTags = toolTagRegex.replace(noThink, "")
        val trimmed = noTags.trim()
        if (trimmed.startsWith("{\"steps\"") || trimmed.startsWith("{\"action\"")) return ""
        return trimmed
    }

    /** Converts a coordinate from 0..1000 normalized model space into screen pixels if needed. */
    fun scaleX(x: Float, screenWidth: Int, norm1000: Boolean): Float =
        if (norm1000) ((x / 1000f) * screenWidth).coerceIn(1f, (screenWidth - 1).toFloat().coerceAtLeast(1f))
        else x.coerceIn(1f, (screenWidth - 1).toFloat().coerceAtLeast(1f))

    fun scaleY(y: Float, screenHeight: Int, norm1000: Boolean): Float =
        if (norm1000) ((y / 1000f) * screenHeight).coerceIn(1f, (screenHeight - 1).toFloat().coerceAtLeast(1f))
        else y.coerceIn(1f, (screenHeight - 1).toFloat().coerceAtLeast(1f))

    fun parseLine(
        rawLine: String,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        norm1000: Boolean = false
    ): AgentCommand? {
        var line = toolTagRegex.replace(rawLine, "")
            .replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
            .trim()
        if (line.isEmpty() || line.startsWith("```") || line.startsWith("<think") || line.startsWith("</think")) return null
        line = bulletPrefix.replace(line, "").trim().trim('`').trim()
        if (line.isEmpty()) return null

        // JSON action object fallback (some models emit {"action":"tap","target":5} or {"command":"..."})
        if (line.startsWith("{") && line.endsWith("}")) {
            parseJsonLine(line, screenWidth, screenHeight, norm1000)?.let { return it }
        }

        // Convert function-style `click(500, 300)` or `type(#2, "hi")` -> `click 500 300`
        fnCallRegex.matchEntire(line)?.let { m ->
            line = "${m.groupValues[1]} ${m.groupValues[2].trim()}"
        }

        // Slash commands
        if (line.startsWith("/")) {
            val parts = line.removePrefix("/").trim().split(" ", limit = 2)
            return AgentCommand.SlashCommand(parts[0].lowercase(), parts.getOrNull(1)?.trim().orEmpty(), line)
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

            // freefall-main Task Checklist & Notes!
            lower.startsWith("task add ") -> AgentCommand.TaskAdd(quoted ?: line.substring(9).trim(), line)
            lower.startsWith("task activate ") && numbers.isNotEmpty() -> AgentCommand.TaskActivate(numbers[0].toInt(), line)
            lower.startsWith("task done ") && numbers.isNotEmpty() -> AgentCommand.TaskDone(numbers[0].toInt(), line)
            lower.startsWith("note ") -> AgentCommand.Note(quoted ?: line.substring(5).trim(), line)

            lower.startsWith("calendar ") -> AgentCommand.CalendarDraft(quoted ?: line.substring(9).trim(), line)
            lower.startsWith("inspect ") && numbers.size >= 4 -> AgentCommand.InspectRegion(
                scaleX(numbers[0], screenWidth, norm1000),
                scaleY(numbers[1], screenHeight, norm1000),
                if (norm1000) (numbers[2] / 1000f) * screenWidth else numbers[2],
                if (norm1000) (numbers[3] / 1000f) * screenHeight else numbers[3],
                line
            )
            lower.startsWith("say ") -> AgentCommand.Say(cleanDisplayText(quoted ?: line.substring(4).trim()), line)
            lower.startsWith("done") || lower.startsWith("finish") -> {
                val body = quoted ?: line.substringAfter(' ', "").trim()
                AgentCommand.Done(cleanDisplayText(body), line)
            }
            lower.startsWith("wait ") || lower.startsWith("sleep ") -> {
                val ms = numbers.firstOrNull()?.toLong() ?: 500L
                AgentCommand.WaitMs(ms.coerceIn(50L, 10_000L), line)
            }
            lower.startsWith("open ") -> AgentCommand.OpenTarget(quoted ?: line.substring(5).trim(), line)
            lower in setOf("back", "go back", "press back", "press escape", "press esc") -> AgentCommand.SystemAction("back", line)
            lower in setOf("home", "go home", "press home") -> AgentCommand.SystemAction("home", line)
            lower in setOf("recents", "recent apps", "press recents") -> AgentCommand.SystemAction("recents", line)
            lower in setOf("notifications", "open notifications") -> AgentCommand.SystemAction("notifications", line)
            lower in setOf("quick settings", "quick_settings") -> AgentCommand.SystemAction("quick_settings", line)

            // Scroll shortcuts (`scroll down`, `scroll up`, `scroll left`, `scroll right`)
            lower == "scroll down" -> AgentCommand.Scroll(screenWidth / 2f, screenHeight * 0.65f, 0f, 520f, line)
            lower == "scroll up" -> AgentCommand.Scroll(screenWidth / 2f, screenHeight * 0.35f, 0f, -520f, line)
            lower == "scroll left" -> AgentCommand.Drag(screenWidth * 0.8f, screenHeight * 0.5f, screenWidth * 0.2f, screenHeight * 0.5f, line)
            lower == "scroll right" -> AgentCommand.Drag(screenWidth * 0.2f, screenHeight * 0.5f, screenWidth * 0.8f, screenHeight * 0.5f, line)

            // Keyboard / IME submit (`press enter`, `press return`, `press search`, `press clear`)
            lower in setOf("press enter", "press return", "press search", "press go", "press submit", "enter", "return", "key enter", "key return") ->
                AgentCommand.PressKey("search", line)
            lower in setOf("press clear", "press backspace", "clear text") ->
                AgentCommand.PressKey("clear", line)

            // Guide drawings
            lower.startsWith("point ") && elId != null -> AgentCommand.PointElement(elId, quoted.orEmpty(), line)
            lower.startsWith("point ") && numbers.size >= 2 -> AgentCommand.PointAt(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), quoted.orEmpty(), line)
            lower.startsWith("circle ") && numbers.size >= 3 -> AgentCommand.Circle(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), numbers[2], quoted.orEmpty(), line)
            lower.startsWith("arrow ") && numbers.size >= 4 -> AgentCommand.Arrow(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), scaleX(numbers[2], screenWidth, norm1000), scaleY(numbers[3], screenHeight, norm1000), quoted.orEmpty(), line)
            (lower.startsWith("highlight ") || lower.startsWith("box ")) && numbers.size >= 4 -> {
                val x = scaleX(numbers[0], screenWidth, norm1000)
                val y = scaleY(numbers[1], screenHeight, norm1000)
                val w = if (norm1000) (numbers[2] / 1000f) * screenWidth else numbers[2]
                val h = if (norm1000) (numbers[3] / 1000f) * screenHeight else numbers[3]
                AgentCommand.Highlight(x, y, w, h, quoted.orEmpty(), line)
            }

            // Combined search helper: `type_and_search #N "query"` or `type_and_search "query"`
            lower.startsWith("type_and_search ") || lower.startsWith("search ") -> {
                val q = quoted ?: line.substringAfter(' ', "").replace(elementIdRegex, "").trim()
                if (q.isEmpty()) null else AgentCommand.TypeAndSearch(elId, q, line)
            }

            // Element (#N) actions
            (lower.startsWith("press ") || lower.startsWith("click ") || lower.startsWith("tap ")) && elId != null -> AgentCommand.PressElement(elId, line)
            (lower.startsWith("longpress ") || lower.startsWith("long_press ")) && elId != null -> AgentCommand.LongPressElement(elId, line)
            lower.startsWith("focus ") && elId != null -> AgentCommand.FocusElement(elId, line)
            (lower.startsWith("type ") || lower.startsWith("write ")) && elId != null -> AgentCommand.TypeElement(elId, quoted ?: "", line)
            lower.startsWith("scroll ") && elId != null -> AgentCommand.ScrollElement(elId, !lower.contains("up") && !lower.contains("back"), line)

            // Gestures (handles click, tap, double, doubleclick, longpress, drag, swipe, scroll, pinch, type)
            (lower.startsWith("double") || lower.startsWith("dblclick")) && numbers.size >= 2 ->
                AgentCommand.DoubleTap(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), line)
            (lower.startsWith("longpress") || lower.startsWith("long_press")) && numbers.size >= 2 ->
                AgentCommand.LongPress(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), line)
            (lower.startsWith("click ") || lower.startsWith("tap ") || lower.startsWith("move ")) && numbers.size >= 2 ->
                AgentCommand.Tap(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), line)
            (lower.startsWith("drag ") || lower.startsWith("swipe ")) && numbers.size >= 4 ->
                AgentCommand.Drag(
                    scaleX(numbers[0], screenWidth, norm1000),
                    scaleY(numbers[1], screenHeight, norm1000),
                    scaleX(numbers[2], screenWidth, norm1000),
                    scaleY(numbers[3], screenHeight, norm1000),
                    line
                )
            lower.startsWith("scroll ") && numbers.size >= 4 ->
                AgentCommand.Scroll(
                    scaleX(numbers[0], screenWidth, norm1000),
                    scaleY(numbers[1], screenHeight, norm1000),
                    numbers[2],
                    if (norm1000) (numbers[3] / 1000f) * screenHeight else numbers[3],
                    line
                )
            lower.startsWith("pinch ") && numbers.size >= 2 ->
                AgentCommand.Pinch(scaleX(numbers[0], screenWidth, norm1000), scaleY(numbers[1], screenHeight, norm1000), !lower.contains("out"), line)
            lower.startsWith("type ") || lower.startsWith("write ") -> {
                val txt = quoted ?: line.substringAfter(' ', "").trim()
                if (txt.isEmpty()) null else AgentCommand.TypeText(txt, line)
            }
            else -> null
        }
    }

    private fun parseJsonLine(
        rawJson: String,
        w: Int,
        h: Int,
        norm1000: Boolean
    ): AgentCommand? {
        val obj = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
        val directCmd = obj["command"]?.jsonPrimitive?.content?.trim()
        if (!directCmd.isNullOrBlank()) return parseLine(directCmd, w, h, norm1000)
        val act = obj["action"]?.jsonPrimitive?.content?.lowercase()?.trim() ?: return null
        val target = obj["target"]?.jsonPrimitive?.content?.trim().orEmpty()
        val text = obj["text"]?.jsonPrimitive?.content.orEmpty()
        val x = obj["x"]?.jsonPrimitive?.content?.toFloatOrNull()
        val y = obj["y"]?.jsonPrimitive?.content?.toFloatOrNull()
        return when (act) {
            "open" -> if (target.isNotBlank()) AgentCommand.OpenTarget(target, "open \"$target\"") else null
            "tap", "click", "press" -> when {
                target.startsWith("#") -> target.drop(1).toIntOrNull()?.let { AgentCommand.PressElement(it, "press #$it") }
                x != null && y != null -> AgentCommand.Tap(scaleX(x, w, norm1000), scaleY(y, h, norm1000), "tap $x $y")
                else -> null
            }
            "type" -> when {
                target.startsWith("#") -> target.drop(1).toIntOrNull()?.let { AgentCommand.TypeElement(it, text, "type #$it \"$text\"") }
                text.isNotBlank() -> AgentCommand.TypeText(text, "type \"$text\"")
                else -> null
            }
            "search", "type_and_search" -> if (text.isNotBlank()) {
                val id = if (target.startsWith("#")) target.drop(1).toIntOrNull() else null
                AgentCommand.TypeAndSearch(id, text, "type_and_search \"$text\"")
            } else null
            "done", "finish" -> AgentCommand.Done(text.ifBlank { target }, "done \"$text\"")
            "say" -> AgentCommand.Say(text, "say \"$text\"")
            else -> null
        }
    }

    fun isAllowedInMode(cmd: AgentCommand, mode: ExecutionMode): Boolean = when (mode) {
        ExecutionMode.GUIDE -> cmd.isGuideAllowed
        ExecutionMode.WATCH -> cmd.isGuideAllowed
        ExecutionMode.DRY_RUN -> true
        ExecutionMode.AUTO, ExecutionMode.DRIVE -> true
    }
}

class IncrementalLineBuffer(
    private val screenWidth: Int = 1080,
    private val screenHeight: Int = 2400,
    private val norm1000: Boolean = false
) {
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
        return CommandParser.parseLine(raw, screenWidth, screenHeight, norm1000)
    }
}
