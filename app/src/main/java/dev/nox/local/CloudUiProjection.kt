package dev.nox.local

internal const val CLOUD_AVITO_PACKAGE = "com.avito.android"
internal const val CLOUD_CALCULATOR_PACKAGE = "com.sec.android.app.popupcalculator"
private val temporaryNodeId = Regex("[1-9][0-9]{0,2}")
private val calculatorKeys = (0..9).map { "0$it" }.toSet() + setOf("add", "sub", "equal", "clear")
private val publicSearchLabels = setOf("поиск", "search", "найти…", "найти...")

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
