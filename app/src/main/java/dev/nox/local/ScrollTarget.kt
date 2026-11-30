package dev.nox.local

/** Local-only scroll selection. Never choose the first of multiple containers. */
internal data class ScrollRequest(val down: Boolean, val id: String?) {
    companion object {
        private val syntax = Regex("(up|down)(?::([1-9][0-9]{0,2}))?")
        fun parse(arg: String): ScrollRequest? = syntax.matchEntire(arg)?.let {
            ScrollRequest(it.groupValues[1] == "down", it.groupValues[2].ifEmpty { null })
        }
    }

    fun <T> select(nodes: List<T>, idOf: (T) -> String, eligible: (T) -> Boolean): T? =
        nodes.filter { eligible(it) && (id == null || idOf(it) == id) }.singleOrNull()
}

/** Path is scoped to the same window and container. Unrelated changes do not prove scroll. */
internal data class ScrollObservation(val path: List<Int>, val identity: NodeIdentity)

internal fun scrollContentChanged(
    target: ScrollObservation, before: List<ScrollObservation>, after: List<ScrollObservation>
): Boolean {
    val current = after.singleOrNull { it.path == target.path } ?: return false
    val old = target.identity
    val fresh = current.identity
    if (old.pkg != fresh.pkg || old.resource != fresh.resource || old.cls != fresh.cls ||
        old.bounds != fresh.bounds || !fresh.visible || !fresh.enabled || fresh.password || !fresh.scrollable)
        return false
    fun children(nodes: List<ScrollObservation>) = nodes.filter {
        it.path.size > target.path.size && it.path.take(target.path.size) == target.path
    }
    val previous = children(before)
    val next = children(after)
    return previous.isNotEmpty() && next.isNotEmpty() && previous != next
}
