package dev.nox.local

/** Closed diagnostic vocabulary. Never record the user's app names or inventory. */
internal enum class ProgramBindingCode {
    BOUND, NO_REFERENCE, UNRESOLVED, AMBIGUOUS, UNSAFE_REFERENCE, INVENTORY_LIMIT, DISCOVERY_FAILED
}
internal data class ProgramAppResolution(val code: ProgramBindingCode, val pkg: String? = null) {
    init { require((code == ProgramBindingCode.BOUND) == (pkg != null)) }
}

/** Match original user references against the full eligible installed inventory.
 * Binding selects a scope; it neither grants app access nor permits mutations.
 * This conservative lexical pilot is not a general natural-language parser. */
internal object ProgramAppBinding {
    const val INVENTORY_LIMIT = 512
    private val prefix = Regex("(?iu)(?<![\\p{L}\\p{N}_])(?:open|launch|start|using|открой|запусти|через|в приложении|в|на)\\s+(?:the\\s+)?")
    private val strong = setOf("open", "launch", "start", "using", "открой", "запусти", "через", "в приложении")
    private val token = Regex("[\\p{L}\\p{N}_.+-]+")
    // Refuse ambiguous quoted, hypothetical and explicitly negated app references.
    // Negations about other actions (e.g. "do not buy") are NOT app negations.
    private val unsafePrefix = Regex("(?iu)(?:\\b(?:do not|don't|never|not|without|if|how to|whether to|instead of)\\s+|(?<![\\p{L}\\p{N}])(?:не|никогда не|без|если|как|вместо того чтобы)\\s+)$")
    private fun normalized(s: String) = s.trim().lowercase(java.util.Locale.ROOT)

    fun resolve(request: String, inventory: Map<String, String>): ProgramAppResolution {
        fun end(code: ProgramBindingCode) = ProgramAppResolution(code)
        if (inventory.size > INVENTORY_LIMIT) return end(ProgramBindingCode.INVENTORY_LIMIT)
        val found = linkedSetOf<String>()
        var unresolvedStrong = false
        var sawReference = false
        for (m in prefix.findAll(request)) {
            val verb = normalized(m.value).removeSuffix(" the")
            val tail = request.substring(m.range.last + 1)
            val preceding = request.substring(0, m.range.first)
            val parts = token.findAll(tail).take(6).toList()
            val candidates = mutableListOf<Pair<Int, String>>()
            for ((pkg, label) in inventory) {
                for (part in parts) {
                    val phrase = tail.substring(0, part.range.last + 1).trim()
                    if (phrase.length > 100 || phrase.contains(Regex("[,;:!?]"))) break
                    if (SearchNavigation.matchesApp(phrase, label, pkg))
                        candidates.add(phrase.length to pkg)
                }
                // Retain the existing exact package-component match for an
                // explicit launch verb. Not a fuzzy package guess.
                val first = parts.firstOrNull()?.takeIf { it.range.first == 0 }?.value.orEmpty()
                if (verb in setOf("open", "launch", "start", "открой", "запусти") &&
                    first.length >= 5 && normalized(first) !in
                    setOf("android", "google", "samsung", "mobile", "application") &&
                    pkg.split('.').any { it.equals(first, true) })
                    candidates.add(first.length to pkg)
            }
            val max = candidates.maxOfOrNull { it.first }
            if (max == null) {
                if (verb in strong) {
                    sawReference = true
                    unresolvedStrong = true
                }
                continue
            }
            sawReference = true
            val quoted = preceding.count { it == '"' } % 2 != 0 ||
                preceding.count { it == '«' } > preceding.count { it == '»' }
            if (quoted || unsafePrefix.containsMatchIn(preceding))
                return end(ProgramBindingCode.UNSAFE_REFERENCE)
            val matches = candidates.filter { it.first == max }.map { it.second }.toSet()
            if (matches.size != 1) return end(ProgramBindingCode.AMBIGUOUS)
            found.addAll(matches)
        }
        if (found.size > 1) return end(ProgramBindingCode.AMBIGUOUS)
        if (unresolvedStrong) return end(ProgramBindingCode.UNRESOLVED)
        val pkg = found.singleOrNull()
        return if (pkg != null) ProgramAppResolution(ProgramBindingCode.BOUND, pkg)
        else end(if (sawReference) ProgramBindingCode.UNRESOLVED else ProgramBindingCode.NO_REFERENCE)
    }
    fun select(request: String, inventory: Map<String, String>): String? = resolve(request, inventory).pkg
}
