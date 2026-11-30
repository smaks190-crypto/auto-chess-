package dev.nox.local

/** Diagnostic only: private labels, resources, paths and bounds never leave memory. */
internal data class StabilityNode(val id: String, val path: List<Int>, val label: String,
    val hint: String, val identity: NodeIdentity) {
    fun sameShape(other: StabilityNode): Boolean = id == other.id && path == other.path &&
        identity.copy(text = null, description = null) == other.identity.copy(text = null, description = null)
}

internal data class StabilityDelta(val beforeCount: Int, val afterCount: Int,
    val shapeChanges: Int, val contentChanges: Int, val textChanges: Int,
    val descriptionChanges: Int, val labelChanges: Int, val hintChanges: Int,
    val idChanges: Int, val pathChanges: Int, val boundsChanges: Int,
    val resourceChanges: Int, val classChanges: Int, val capabilityChanges: Int,
    val sameScope: Boolean, val targetUnchanged: Boolean) {
    val sameShape: Boolean get() = sameScope && beforeCount == afterCount && shapeChanges == 0
}

internal fun stabilityDelta(before: List<StabilityNode>, after: List<StabilityNode>,
    sameScope: Boolean, target: StabilityNode): StabilityDelta {
    val paired = before.zip(after)
    return StabilityDelta(before.size, after.size,
        paired.count { (a, b) -> !a.sameShape(b) },
        paired.count { (a, b) -> a.sameShape(b) && a != b },
        paired.count { (a, b) -> a.sameShape(b) && a.identity.text != b.identity.text },
        paired.count { (a, b) -> a.sameShape(b) && a.identity.description != b.identity.description },
        paired.count { (a, b) -> a.sameShape(b) && a.label != b.label },
        paired.count { (a, b) -> a.sameShape(b) && a.hint != b.hint },
        paired.count { (a, b) -> a.id != b.id },
        paired.count { (a, b) -> a.path != b.path },
        paired.count { (a, b) -> a.identity.bounds != b.identity.bounds },
        paired.count { (a, b) -> a.identity.resource != b.identity.resource },
        paired.count { (a, b) -> a.identity.cls != b.identity.cls },
        paired.count { (a, b) ->
            a.identity.copy(pkg = "", resource = "", cls = "", text = null, description = null, bounds = "") !=
                b.identity.copy(pkg = "", resource = "", cls = "", text = null, description = null, bounds = "")
        },
        sameScope, after.singleOrNull { it.identity.resource == target.identity.resource } == target)
}

/** A read-only recovery, never a dispatch retry. Every observation must preserve
 * the admitted goal and target. Two consecutive full-screen equal reads are
 * needed, within one bounded recovery window. */
internal fun <T : Any> stableArithmeticRead(now: () -> Long, pause: (Long) -> Unit,
    read: (Long) -> T, eligible: (T) -> Boolean): T? {
    val deadline = now() + 600L
    var previous: T? = null
    repeat(4) { index ->
        val remaining = deadline - now()
        if (remaining <= 0L) return null
        val fresh = read(remaining)
        if (now() >= deadline || !eligible(fresh) || now() >= deadline) return null
        if (fresh == previous) return fresh
        previous = fresh
        if (index < 3) {
            val wait = minOf(50L, deadline - now())
            if (wait <= 0L) return null
            pause(wait)
        }
    }
    return null
}


/** NodeChanged is a proven pre-platform-dispatch refusal. A second attempt at
 * the guard is permitted exactly once; a platform mutation is never repeated. */
internal fun <S : Any, R> dispatchWithSingleRebaseline(initial: S, canRecover: Boolean,
    rebaseline: () -> S?, beforeRevalidatedDispatch: () -> Unit,
    dispatch: (S, Boolean) -> R): R = try {
    dispatch(initial, false)
} catch (e: NodeChanged) {
    if (!canRecover || e.reason != "SCREEN") throw e
    val fresh = rebaseline() ?: throw e
    beforeRevalidatedDispatch()
    dispatch(fresh, true)
}


/** Require consecutive matching samples before publishing an arithmetic screen.
 * A missing capture breaks continuity. Evaluate the semantic effect only on
 * a stable frame: the verifier may record a successful equals operation. */
internal class StablePublication<T : Any> {
    private var previous: T? = null
    fun accept(sample: T?, verify: (T) -> Boolean): Boolean {
        val identical = sample != null && sample == previous
        previous = sample
        return identical && sample != null && verify(sample)
    }
}
