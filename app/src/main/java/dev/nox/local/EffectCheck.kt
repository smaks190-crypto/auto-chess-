package dev.nox.local

internal data class ExpectedNode(val field: String, val value: String) {
    init {
        require(field in setOf("text", "hint", "description")) { "Недопустимое поле expect" }
        require(value.isNotBlank() && value.length <= 180 && value.none { it.isISOControl() }) { "Недопустимое значение expect" }
    }
}
internal data class EffectNode(val path: List<Int>, val resource: String, val kind: String,
    val text: String?, val hint: String, val description: String?, val editable: Boolean, val enabled: Boolean)
internal data class EffectFrame(val seq: Long, val pkg: String, val window: Int, val nodes: List<EffectNode>)

internal object EffectCheck {
    private fun count(frame: EffectFrame, expect: ExpectedNode): Int = frame.nodes.count {
        when (expect.field) {
            "text" -> it.text
            "hint" -> it.hint
            else -> it.description
        } == expect.value
    }
    fun clickRejection(before: EffectFrame, expect: ExpectedNode?): String? = when {
        expect == null -> null
        count(before, expect) != 0 -> "Ожидаемый элемент уже есть на экране; выбери другое проверяемое изменение."
        else -> null
    }
    private fun fresh(before: EffectFrame, mutation: Long, after: EffectFrame): Boolean =
        before.seq < mutation && mutation < after.seq && before.pkg == after.pkg
    // Only observational progress: a new window or changed semantic structure, not a claim
    // that the user's overall goal succeeded. Text-only churn is insufficient.
    private fun structure(frame: EffectFrame) = frame.nodes.map { it.copy(text = null) }
    fun clicked(before: EffectFrame, mutation: Long, after: EffectFrame, expect: ExpectedNode?): Boolean =
        fresh(before, mutation, after) && if (expect != null)
            count(before, expect) == 0 && count(after, expect) == 1
        else after.nodes.isNotEmpty() && (before.window != after.window || structure(before) != structure(after))
    /** Only for an independently allowlisted calculator key. A change to the
     * unique formula field is an observed effect, not proof of correct arithmetic. */
    fun calculatorFieldChanged(before: EffectFrame, mutation: Long, after: EffectFrame): Boolean {
        val pkg = "com.sec.android.app.popupcalculator"
        val resource = "$pkg:id/calc_edt_formula"
        if (!fresh(before, mutation, after) || before.pkg != pkg || before.window != after.window) return false
        val old = before.nodes.singleOrNull { it.resource == resource } ?: return false
        val current = after.nodes.singleOrNull { it.resource == resource } ?: return false
        return old.kind == current.kind && old.path == current.path && old.enabled && current.enabled &&
            (old.text != null || old.description != null) && (current.text != null || current.description != null) &&
            (old.text != current.text || old.description != current.description)
    }
    fun typeRejection(target: EffectNode, text: String): String? = when {
        !target.editable || !target.enabled -> "Поле недоступно для ввода."
        target.text == text -> "В поле уже находится этот текст."
        else -> null
    }
    /** Only used for a semantic search field independently selected by GoalState
     * on both frames. Results may rebuild the tree; identity is not its old path. */
    fun searchTyped(before: EffectFrame, mutation: Long, after: EffectFrame,
                    target: EffectNode, current: EffectNode, text: String): Boolean {
        return searchMismatch(before, mutation, after, target, current, text) == null
    }
    fun searchMismatch(before: EffectFrame, mutation: Long, after: EffectFrame,
                       target: EffectNode, current: EffectNode, text: String): String? {
        if (!fresh(before, mutation, after)) return "STALE_OR_PACKAGE"
        if (before.window != after.window) return "WINDOW"
        if (current.text != text) return "TEXT_MISMATCH"
        if (typeRejection(target, text) != null) return "INVALID_INPUT"
        fun uniqueField(frame: EffectFrame, node: EffectNode) =
            frame.nodes.singleOrNull { it.editable && it.enabled } == node
        if (!uniqueField(before, target) || !uniqueField(after, current)) return "AMBIGUOUS_FIELD"
        if (target.resource != current.resource || target.kind != current.kind ||
            target.hint != current.hint || target.description != current.description ||
            (target.hint.isBlank() && target.description.isNullOrBlank())) return "SEMANTIC_IDENTITY"
        return null
    }
    fun typed(before: EffectFrame, mutation: Long, after: EffectFrame, target: EffectNode, text: String): Boolean {
        if (!fresh(before, mutation, after) || before.window != after.window || typeRejection(target, text) != null) return false
        if (before.nodes.singleOrNull { it.path == target.path } != target) return false
        val current = after.nodes.singleOrNull { it.path == target.path && it.resource == target.resource && it.kind == target.kind }
        return current != null && current.editable && current.enabled && current.text == text
    }
}
