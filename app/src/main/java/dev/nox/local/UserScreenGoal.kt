package dev.nox.local

/** The entire request, not a planner-selected fragment, binds the final predicates.
 * Navigation is still chosen by the model; no application-specific steps are encoded. */
internal data class UserScreenGoal(val app: String, val texts: List<String>) {
    fun criteria(): List<ScreenCriterion> = texts.map { ScreenCriterion.VisibleText(it) }

    companion object {
        private val whole = Regex(
            """^(?:нокс[,!: ]+)?(?:открой|запусти)\s+([\p{L}\p{N}][\p{L}\p{N} ._-]{0,79}?)\s+и\s+покажи\s+экран\s+с\s+текстом\s+(«[^»«\r\n]{1,120}»(?:\s+и\s+«[^»«\r\n]{1,120}»){0,2})[.!]?$""",
            RegexOption.IGNORE_CASE)
        private val literal = Regex("«([^»«]+)»")

        fun parse(request: String): UserScreenGoal? {
            val m = whole.matchEntire(request.trim()) ?: return null
            val app = m.groupValues[1].trim()
            if (Regex("""(?i)\s+(?:и|или|потом|затем|and|or|then)\s+""").containsMatchIn(app)) return null
            val values = literal.findAll(m.groupValues[2]).map { it.groupValues[1] }.toList()
            if (values.distinct().size != values.size || values.any { it.isBlank() || it.any(Char::isISOControl) }) return null
            return UserScreenGoal(app, values)
        }
    }
}
