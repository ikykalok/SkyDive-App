package com.ikykalok.skydive.core.commands

/**
 * Pure Kotlin 3x3 recursive aiming grid (ported from Valen-Team/open-skydive/desktop/grid.mjs).
 * Allows pixel-precise aiming over unlabeled canvas, WebView, or game UI areas up to 4 levels deep!
 * Coordinates are normalized 0..1000 so they map cleanly to any phone screen size.
 */
data class GridCell(
    val number: Int,
    val left: Float,
    val top: Float,
    val size: Float
) {
    val centerX: Float get() = left + size / 2f
    val centerY: Float get() = top + size / 2f
}

data class GridState(
    val active: Boolean = false,
    val path: String = "",
    val cells: List<GridCell> = emptyList(),
    val centerX: Float = 500f,
    val centerY: Float = 500f
)

object GridMath {
    const val MAX_DEPTH = 4

    fun compute(path: String = ""): GridState {
        val clean = path.filter { it in '1'..'9' }.take(MAX_DEPTH)
        var left = 0f
        var top = 0f
        var size = 1000f
        for (ch in clean) {
            val idx = ch - '1'
            size /= 3f
            left += (idx % 3) * size
            top += (idx / 3) * size
        }
        val cellSize = size / 3f
        val cells = (0 until 9).map { i ->
            GridCell(
                number = i + 1,
                left = left + (i % 3) * cellSize,
                top = top + (i / 3) * cellSize,
                size = cellSize
            )
        }
        return GridState(
            active = true,
            path = clean,
            cells = cells,
            centerX = left + size / 2f,
            centerY = top + size / 2f
        )
    }

    /** Maps normalized 0..1000 grid center to screen pixel coordinates. */
    fun toScreenPoint(state: GridState, screenWidth: Int, screenHeight: Int): Pair<Float, Float> {
        val x = (state.centerX / 1000f) * screenWidth
        val y = (state.centerY / 1000f) * screenHeight
        return x to y
    }

    /** Returns true if a new grid path digit can be appended. */
    fun appendPath(currentPath: String, digits: String): String {
        val valid = digits.filter { it in '1'..'9' }
        return (currentPath + valid).take(MAX_DEPTH)
    }
}
