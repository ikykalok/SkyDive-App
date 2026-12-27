package com.ikykalok.skydive.core.agent

/**
 * DeskDive-inspired Repeat-Action Loop Guard.
 * Tracks recent (actionSignature, screenStateHash) pairs and trips when the AI
 * repeats the exact same action on an unchanged screen so runs never get stuck.
 */
class LoopGuard(private val maxRepeats: Int = 2) {
    private val recent = ArrayDeque<Pair<String, Int>>()

    fun reset() {
        recent.clear()
    }

    /** Records an attempt and returns true if a loop break hint / pause is needed. */
    fun recordAndCheckStuck(actionRaw: String, screenHash: Int): Boolean {
        val sig = actionRaw.trim().lowercase().replace(Regex("\\s+"), " ")
        val entry = sig to screenHash
        val count = recent.count { it == entry }
        recent.addLast(entry)
        while (recent.size > 10) recent.removeFirst()
        return count >= maxRepeats
    }
}
