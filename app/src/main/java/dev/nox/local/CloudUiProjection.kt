package dev.nox.local

internal const val CLOUD_AVITO_PACKAGE = "com.avito.android"
internal const val CLOUD_CALCULATOR_PACKAGE = "com.sec.android.app.popupcalculator"
private val temporaryNodeId = Regex("[1-9][0-9]{0,2}")
private val calculatorKeys = (0..9).map { "0$it" }.toSet() + setOf("add", "sub", "equal", "clear")
private val publicSearchLabels = setOf("поиск", "search", "найти…", "найти...")

/** The caller supplies only visible nodes from the current authorized window. */
internal fun cloudSearchTypeRole(nodes: List<GoalNode>): Pair<String, String>? =
    SearchNavigation.inputField(nodes)?.id?.takeIf(temporaryNodeId::matches)
        ?.let { it to "ввести поисковый запрос" }

/** Cloud input can copy a whole fragment of the original request, without normalization. */
internal fun cloudSearchTextAllowed(request: String, text: String): Boolean {
    if (text.length !in 1..80 || text.isBlank() || text != text.trim() || text.any(Char::isISOControl))
        return false
    val word = "[\\p{L}\\p{M}\\p{N}_]"
    return Regex("(?<!$word)${Regex.escape(text)}(?!$word)").containsMatchIn(request)
}

/** Only fixed control roles leave the phone. IDs are valid for this projection only. */
internal fun cloudClickRoles(pkg: String, nodes: List<GoalNode>): Map<String, String> {
    if (pkg != CLOUD_AVITO_PACKAGE && pkg != CLOUD_CALCULATOR_PACKAGE) return emptyMap()
    val candidates = nodes.filter { it.enabled && it.clickable && !it.editable && temporaryNodeId.matches(it.id) }
    if (pkg == CLOUD_AVITO_PACKAGE) {
        val search = candidates.singleOrNull { node ->
            node.kind in setOf("Button", "ImageButton", "ImageView", "TextView", "View") &&
                listOf(node.description, node.text.orEmpty(), node.hint, node.label).any {
                    it.trim().lowercase(java.util.Locale.ROOT) in publicSearchLabels
                }
        } ?: return emptyMap()
        return mapOf(search.id to "открыть поиск")
    }
    val prefix = "$CLOUD_CALCULATOR_PACKAGE:id/calc_keypad_btn_"
    return candidates.mapNotNull { node ->
        if (!node.resource.startsWith(prefix)) return@mapNotNull null
        val key = node.resource.removePrefix(prefix)
        if (key in calculatorKeys) node.id to key else null
    }.toMap()
}
