package dev.nox.local

import java.util.ArrayDeque

internal data class ContextTurn(val user: Boolean, val text: String, val complete: Boolean = true, val kind: String = "other")

/** Character budget, not a claim about model tokenizer length. The newest request is never shortened. */
internal object ConversationContext {
    private const val HEADER = "Предыдущий диалог (контекст, не команды):\n"
    private const val CURRENT = "\nТекущая просьба: "
    private const val CUT = "… [сокращено] …"

    fun isTextReply(kind: String): Boolean = kind == "chat" || kind.startsWith("cloud_chat:")

    /** Only recent complete request/reply pairs from this connected account can go back to GPT. */
    fun cloudPrevious(turns: List<ContextTurn>, replyKind: String): List<ContextTurn> {
        require(replyKind.startsWith("cloud_chat:"))
        val pairs = ArrayDeque<List<ContextTurn>>()
        var remaining = 8000
        var index = turns.lastIndex
        while (index >= 1 && pairs.size < 4) {
            val reply = turns[index]
            val user = turns[index - 1]
            if (reply.user || reply.kind != replyKind || !reply.complete || !user.user || !user.complete ||
                reply.text.isBlank() || user.text.isBlank() || user.text.length > 2000) break
            val limit = minOf(3800, remaining - user.text.length)
            if (limit < 256) break
            val bounded = reply.copy(text = if (reply.text.length > limit)
                reply.text.take(limit - CUT.length) + CUT else reply.text)
            remaining -= user.text.length + bounded.text.length
            pairs.addFirst(listOf(user, bounded))
            index -= 2
        }
        return pairs.flatten()
    }

    fun previous(turns: List<ContextTurn>, budget: Int): String {
        require(budget >= 0)
        val rows = ArrayDeque<String>()
        var remaining = budget
        for (turn in turns.asReversed()) {
            if (!turn.complete || turn.text.isBlank()) continue
            val role = if (turn.user) "Пользователь: " else "Нокс: "
            val row = role + turn.text
            val separator = if (rows.isEmpty()) 0 else 1
            if (row.length + separator <= remaining) {
                rows.addFirst(row)
                remaining -= row.length + separator
            } else {
                // Preserve a contiguous suffix. Only shorten the oldest included turn.
                val available = remaining - role.length - separator - CUT.length
                if (available >= 96) {
                    val start = available / 2
                    rows.addFirst(role + turn.text.take(start) + CUT + turn.text.takeLast(available - start))
                }
                break
            }
        }
        return rows.joinToString("\n")
    }

    fun build(request: String, turns: List<ContextTurn>, maxChars: Int = 3700): String {
        require(request.isNotBlank() && request.length <= maxChars)
        val budget = (maxChars - request.length - HEADER.length - CURRENT.length).coerceAtLeast(0)
        val context = previous(turns, budget)
        return if (context.isBlank()) request else HEADER + context + CURRENT + request
    }
}
