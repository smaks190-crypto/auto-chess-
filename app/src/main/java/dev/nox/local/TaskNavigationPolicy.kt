package dev.nox.local

/** Candidate classifier for an explicitly authorized, task-local navigation scope.
 * Accessibility exposes affordances, not the actual side effects of arbitrary clicks.
 * This intentionally narrow heuristic is NOT proof that an external app is read-only.
 * Unknown, sensitive and ambiguous controls stay individually confirmed.
 * Never use model-generated safety labels or a package allowlist here. */
internal enum class NavigationCandidate { INDEXED_ENTRY, RETURN_CONTROL }

internal object TaskNavigationPolicy {
    private val camel = Regex("([a-z0-9])([A-Z])")
    private val split = Regex("[^\\p{L}\\p{N}]+")
    private val indexed = Regex("(entry|item|row)_([0-9]{1,6})")
    private val returnIds = setOf("back", "navigate_up", "return_to_list", "back_to_list")
    private val riskPrefixes = listOf(
        "pay", "payment", "purchase", "checkout", "buy", "order", "transfer", "send",
        "delete", "remove", "erase", "wipe", "reset", "confirm", "submit", "sign", "accept",
        "password", "passcode", "pin", "otp", "credential", "permission", "allow", "install",
        "security", "account", "bank", "wallet", "subscribe", "publish", "share", "logout",
        "оплат", "платеж", "платёж", "покуп", "куп", "заказ", "перевод", "отправ",
        "удал", "стер", "сброс", "подтверд", "соглас", "парол", "пин", "разреш",
        "установ", "безопас", "подпис", "кошел", "банк", "аккаунт", "публик", "подел",
        "выход", "авториз", "войти", "вход", "кредит", "счёт", "счет", "продат"
    )
    private fun words(s: String) = split.split(camel.replace(s, "$1 $2")
        .lowercase(java.util.Locale.ROOT)).filter { it.isNotBlank() }
    private fun risky(s: String?) = s != null && words(s).any { w -> riskPrefixes.any(w::startsWith) }
    private fun shortResource(node: ContextNode, pkg: String): String? =
        node.identity.resource.takeIf { it.startsWith("$pkg:id/") }?.substringAfter(":id/")
    private fun List<Int>.within(parent: List<Int>) =
        size >= parent.size && take(parent.size) == parent
    private fun label(n: ContextNode) = n.identity.text?.trim().orEmpty()

    private fun nativeLeaf(n: ContextNode): Boolean {
        val i = n.identity
        return i.cls == "android.widget.Button" && i.enabled && i.visible && i.clickable &&
            !i.editable && !i.scrollable && !i.password && n.childCount == 0 &&
            !n.state.checkable && !n.state.checked && !n.state.selected &&
            label(n).isNotBlank() && label(n).length <= 120
    }

    fun candidate(frame: ProgramTargetContext?, complete: Boolean,
        targetPath: List<Int>): NavigationCandidate? {
        if (!complete || frame == null || !frame.valid() ||
            frame.geometry.code != GeometryReadCode.OK) return null
        val g = frame.geometry.value ?: return null
        if (!g.active || !g.focused || !g.application || g.displayId != 0) return null
        // Sensitive screens and editors are not part of this navigation scope.
        // Screen-wide veto intentionally prefers an extra prompt over guessing.
        if (risky(frame.pkg) || frame.nodes.any { n ->
                val i = n.identity
                i.password || i.editable || n.state.checkable ||
                    listOf(i.resource.substringAfter(":id/"), i.text, i.description,
                        n.hint, n.state.stateDescription).any(::risky)
            }) return null
        val target = frame.nodes.singleOrNull { it.path == targetPath } ?: return null
        if (!nativeLeaf(target) || targetPath.isEmpty()) return null
        val resource = shortResource(target, frame.pkg) ?: return null
        if (frame.nodes.count { it.identity.resource == target.identity.resource } != 1) return null
        val ancestors = frame.nodes.filter { it.path != targetPath && targetPath.within(it.path) }
        if (ancestors.any { it.identity.clickable || it.identity.editable || it.state.checkable }) return null

        // Two independent affordances: a native leaf with a navigation resource
        // and a matching visible human-readable back label.
        val normalized = label(target).lowercase(java.util.Locale.ROOT)
        if (resource in returnIds && (normalized == "back" || normalized == "назад" ||
                normalized.startsWith("back to ") || normalized.startsWith("назад к ")))
            return NavigationCandidate.RETURN_CONTROL

        // Generic catalogue shape, not an app-specific path: unique indexed
        // siblings with distinct visible labels in a real scroll container.
        val stem = indexed.matchEntire(resource)?.groupValues?.get(1) ?: return null
        if (ancestors.none { it.identity.scrollable &&
                it.identity.cls in setOf("android.widget.ScrollView", "android.widget.ListView") }) return null
        val parent = targetPath.dropLast(1)
        val siblings = frame.nodes.filter { it.path.size == targetPath.size && it.path.dropLast(1) == parent }
        val entries = siblings.filter {
            shortResource(it, frame.pkg)?.let(indexed::matchEntire)?.groupValues?.get(1) == stem
        }
        if (entries.size < 2 || entries.any { !nativeLeaf(it) } ||
            entries.map { it.identity.resource }.distinct().size != entries.size ||
            entries.map(::label).distinct().size != entries.size) return null
        return NavigationCandidate.INDEXED_ENTRY
    }
}
