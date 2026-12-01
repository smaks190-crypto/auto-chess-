package dev.nox.local

import org.json.JSONObject

/** A hypothesis about the focused subgoal, never a proof of user intent or a permit.
 * Selectors refer to actual observable properties, not transient screen IDs. */
internal data class SubgoalCheck(val pkg: String, val resource: String? = null,
    val label: String? = null, val text: String? = null) {
    init {
        require(pkg.length in 3..120 && pkg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))) { "check.pkg: нужен точный пакет" }
        require(resource == null || resource.removePrefix("$pkg:id/").matches(Regex("[A-Za-z0-9_]{1,120}"))) {
            "check.resource: нужен resource из наблюдения"
        }
        require(label == null || label.isNotBlank() && label.length <= 120 && label.none { it.isISOControl() }) {
            "check.label: короткая точная подпись"
        }
        require(text == null || text.length <= 120 && text.none { it.isISOControl() }) { "check.text: короткий точный текст" }
        require(text == null || resource != null || label != null) { "check.text требует селектор" }
        require(CriteriaLint.valid(pkg, listOf(criterion))) { "check: некорректный критерий" }
    }
    val criterion: ScreenCriterion
        get() {
            val full = resource?.let { "$pkg:id/" + it.removePrefix("$pkg:id/") }
            return when {
                text != null -> ScreenCriterion.NodeText(resource = full, label = label, expected = text)
                full != null || label != null -> ScreenCriterion.NodePresent(full, label)
                else -> ScreenCriterion.Foreground
            }
        }

    fun json(): JSONObject = JSONObject().put("pkg", pkg).apply {
        resource?.let { put("resource", it) }
        label?.let { put("label", it) }
        text?.let { put("text", it) }
    }

    companion object {
        fun parse(obj: JSONObject): SubgoalCheck {
            require(obj.has("pkg") && obj.keys().asSequence().all { it in setOf("pkg", "resource", "label", "text") }) {
                "check: только pkg, resource, label, text"
            }
            fun optional(key: String): String? = if (obj.has(key))
                obj.opt(key) as? String ?: error("check.$key: ожидается строка") else null
            return SubgoalCheck(optional("pkg") ?: error("check.pkg обязателен"),
                optional("resource"), optional("label"), optional("text"))
        }
    }
}
