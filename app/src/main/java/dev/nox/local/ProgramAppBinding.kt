package dev.nox.local

/** App scope is independently bound to an explicit reference in the original
 * user request. This is not a task workflow or a model-selected package. */
internal object ProgramAppBinding {
    private val prefix = Regex("(?iu)(?<![\\p{L}\\p{N}_])(?:open|launch|start|using|открой|запусти|через|в приложении|в|на)\\s+(?:the\\s+)?")
    private val token = Regex("[\\p{L}\\p{N}_.+-]+")
    fun select(request: String, inventory: Map<String, String>): String? {
        val found = linkedSetOf<String>()
        for (m in prefix.findAll(request)) {
            val tail = request.substring(m.range.last + 1)
            val parts = token.findAll(tail).take(6).toList()
            // Exact installed name/package or preexisting calculator/Telegram
            // alias. Longest contiguous name wins at each explicit reference.
            val candidates = mutableListOf<Pair<Int, String>>()
            for ((pkg, label) in inventory) {
                for (part in parts) {
                    val phrase = tail.substring(0, part.range.last + 1).trim()
                    if (phrase.length > 100 || phrase.contains(Regex("[,;:!?]"))) break
                    if (SearchNavigation.matchesApp(phrase, label, pkg))
                        candidates.add(phrase.length to pkg)
                }
                // A distinctive literal package component can resolve a
                // localized label only for an explicit open/launch/start.
                // The existing application authorization still applies.
                val verb = m.value.trim().lowercase(java.util.Locale.ROOT)
                val first = parts.firstOrNull()?.takeIf { it.range.first == 0 }?.value.orEmpty()
                if (verb in setOf("open", "launch", "start", "открой", "запусти") &&
                    first.length >= 5 && first.lowercase(java.util.Locale.ROOT) !in
                    setOf("android", "google", "samsung", "mobile", "application") &&
                    pkg.split('.').any { it.equals(first, true) })
                    candidates.add(first.length to pkg)
            }
            val max = candidates.maxOfOrNull { it.first } ?: continue
            found.addAll(candidates.filter { it.first == max }.map { it.second })
        }
        return found.singleOrNull()
    }
}
