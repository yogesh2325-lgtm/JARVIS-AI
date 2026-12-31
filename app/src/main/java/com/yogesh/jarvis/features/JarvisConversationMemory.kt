package com.yogesh.jarvis.features

object JarvisConversationMemory {
    private const val MAX_TURNS = 8
    private const val EXPIRE_MS = 15 * 60 * 1000L

    private data class Turn(
        val userText: String,
        val jarvisText: String,
        val timeMs: Long
    )

    private val turns = ArrayDeque<Turn>()

    @Synchronized
    fun recordTurn(userText: String, jarvisText: String) {
        val u = userText.trim()
        val j = jarvisText.trim()
        if (u.isEmpty() || j.isEmpty()) return
        pruneExpired()
        // Avoid duplicating consecutive replies from the same command (e.g. "Opening..." + "Done!")
        val last = turns.lastOrNull()
        if (last != null && last.userText.equals(u, ignoreCase = true) && (System.currentTimeMillis() - last.timeMs) < 15_000L) {
            turns.removeLast()
            val merged = (last.jarvisText + " | " + j).take(260)
            turns.addLast(Turn(u.take(180), merged, System.currentTimeMillis()))
            return
        }
        turns.addLast(Turn(u.take(180), j.take(220), System.currentTimeMillis()))
        while (turns.size > MAX_TURNS) turns.removeFirst()
    }

    @Synchronized
    fun buildPromptBlock(): String {
        pruneExpired()
        if (turns.isEmpty()) return ""
        val sb = StringBuilder()
        for (t in turns) {
            sb.appendLine("User: ${t.userText}")
            sb.appendLine("JARVIS: ${t.jarvisText}")
        }
        return sb.toString().trim()
    }

    @Synchronized
    fun clear() {
        turns.clear()
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        while (turns.isNotEmpty() && (now - turns.first().timeMs) > EXPIRE_MS) {
            turns.removeFirst()
        }
    }
}
