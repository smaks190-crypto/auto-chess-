package dev.nox.local

/** Diagnostic only: private labels, resources, paths and bounds never leave memory. */
internal data class StabilityNode(val id: String, val path: List<Int>, val label: String,
    val hint: String, val identity: NodeIdentity, val semanticState: NodeSemanticState? = null) {
    fun sameShape(other: StabilityNode): Boolean = id == other.id && path == other.path &&
        identity.copy(text = null, description = null) == other.identity.copy(text = null, description = null)
}

/** Additional state is compared in memory, never logged or exported. */
internal data class NodeSemanticState(val checkable: Boolean, val checked: Boolean,
    val selected: Boolean, val focused: Boolean, val stateDescription: String?)

internal data class WindowGeometry(val rootBounds: String, val windowBounds: String,
    val displayId: Int, val active: Boolean, val focused: Boolean, val application: Boolean)

private val boundsPattern = Regex("""\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")

private fun translation(before: String, after: String): Pair<Long, Long>? {
    fun coordinates(value: String): List<Long>? {
        val match = boundsPattern.matchEntire(value) ?: return null
        return match.groupValues.drop(1).map { (it.toIntOrNull() ?: return null).toLong() }
    }
    val a = coordinates(before) ?: return null
    val b = coordinates(after) ?: return null
    if (a[2] <= a[0] || a[3] <= a[1] || b[2] <= b[0] || b[3] <= b[1]) return null
    val dx = b[0] - a[0]
    val dy = b[1] - a[1]
    return (dx to dy).takeIf { b[2] - a[2] == dx && b[3] - a[3] == dy }
}

/** Positive proof of a common rigid translation, not arbitrary geometry changes.
 * All other properties of every captured node, including private content, agree.
 * Offsets are used only in memory and never logged. */
internal fun rigidScreenTranslation(before: List<StabilityNode>, after: List<StabilityNode>): Boolean {
    if (before.isEmpty() || before.size != after.size) return false
    val offset = translation(before.first().identity.bounds, after.first().identity.bounds) ?: return false
    if (offset == (0L to 0L)) return false
    return before.zip(after).all { (a, b) ->
        a == b.copy(identity = b.identity.copy(bounds = a.identity.bounds)) &&
            translation(a.identity.bounds, b.identity.bounds) == offset
    }
}

/** Distinguish a window-explained translation from cache disagreement or a resize.
 * No raw positions, labels or deltas are emitted. */
internal data class WindowShiftEvidence(val geometryAvailable: Boolean, val focusedApplication: Boolean,
    val rootMoved: Boolean, val windowMoved: Boolean, val rootMatchesWindow: Boolean,
    val explained: Boolean)

internal fun windowShiftEvidence(before: List<StabilityNode>, after: List<StabilityNode>,
    oldGeometry: WindowGeometry?, newGeometry: WindowGeometry?, sameScope: Boolean): WindowShiftEvidence {
    val available = oldGeometry != null && newGeometry != null
    val focused = oldGeometry != null && newGeometry != null && sameScope &&
        oldGeometry.displayId == 0 && newGeometry.displayId == 0 &&
        oldGeometry.active && oldGeometry.focused && oldGeometry.application &&
        newGeometry.active && newGeometry.focused && newGeometry.application
    val rootShift = if (available) translation(oldGeometry!!.rootBounds, newGeometry!!.rootBounds) else null
    val windowShift = if (available) translation(oldGeometry!!.windowBounds, newGeometry!!.windowBounds) else null
    val zero = 0L to 0L
    val rootMoved = rootShift != null && rootShift != zero
    val windowMoved = windowShift != null && windowShift != zero
    val agrees = rootMoved && windowMoved && rootShift == windowShift
    val nodeShift = if (before.isNotEmpty() && after.isNotEmpty())
        translation(before.first().identity.bounds, after.first().identity.bounds) else null
    val explained = focused && agrees && nodeShift == windowShift &&
        before.all { it.semanticState != null } && after.all { it.semanticState != null } &&
        rigidScreenTranslation(before, after)
    return WindowShiftEvidence(available, focused, rootMoved, windowMoved, agrees, explained)
}

internal data class StabilityDelta(val beforeCount: Int, val afterCount: Int,
    val shapeChanges: Int, val contentChanges: Int, val textChanges: Int,
    val descriptionChanges: Int, val labelChanges: Int, val hintChanges: Int,
    val idChanges: Int, val pathChanges: Int, val boundsChanges: Int,
    val viewIdChanges: Int, val classChanges: Int, val capabilityChanges: Int,
    val sameScope: Boolean, val targetUnchanged: Boolean, val rigidTranslation: Boolean) {
    val sameShape: Boolean get() = sameScope && beforeCount == afterCount && shapeChanges == 0
}

internal fun stabilityDelta(before: List<StabilityNode>, after: List<StabilityNode>,
    sameScope: Boolean, target: StabilityNode): StabilityDelta {
    fun sameNode(a: StabilityNode, b: StabilityNode) = a.id == b.id && a.path == b.path &&
        a.identity.pkg == b.identity.pkg && a.identity.resource == b.identity.resource && a.identity.cls == b.identity.cls
    val paired = before.zip(after)
    return StabilityDelta(before.size, after.size,
        paired.count { (a, b) -> !a.sameShape(b) },
        paired.count { (a, b) -> sameNode(a, b) && (a.identity.text != b.identity.text ||
            a.identity.description != b.identity.description || a.label != b.label ||
            a.hint != b.hint || a.semanticState != b.semanticState) },
        paired.count { (a, b) -> sameNode(a, b) && a.identity.text != b.identity.text },
        paired.count { (a, b) -> sameNode(a, b) && a.identity.description != b.identity.description },
        paired.count { (a, b) -> sameNode(a, b) && a.label != b.label },
        paired.count { (a, b) -> sameNode(a, b) && a.hint != b.hint },
        paired.count { (a, b) -> a.id != b.id },
        paired.count { (a, b) -> a.path != b.path },
        paired.count { (a, b) -> a.identity.bounds != b.identity.bounds },
        paired.count { (a, b) -> a.identity.resource != b.identity.resource },
        paired.count { (a, b) -> a.identity.cls != b.identity.cls },
        paired.count { (a, b) ->
            a.identity.copy(pkg = "", resource = "", cls = "", text = null, description = null, bounds = "") !=
                b.identity.copy(pkg = "", resource = "", cls = "", text = null, description = null, bounds = "")
        },
        sameScope, after.singleOrNull { it.identity.resource == target.identity.resource } == target,
        sameScope && rigidScreenTranslation(before, after))
}

/** A read-only recovery, never a dispatch retry. Every observation must preserve
 * the admitted goal and target. Two consecutive full-screen equal reads are
 * needed, within one bounded recovery window. */
internal fun <T : Any> stableArithmeticRead(now: () -> Long, pause: (Long) -> Unit,
    read: (Long) -> T, eligible: (T) -> Boolean,
    skip: (T) -> Boolean = { false }, same: (T, T) -> Boolean = { a, b -> a == b }): T? {
    val deadline = now() + 600L
    var previous: T? = null
    repeat(4) { index ->
        val remaining = deadline - now()
        if (remaining <= 0L) return null
        val fresh = read(remaining)
        if (now() >= deadline) return null
        if (skip(fresh)) previous = null
        else {
            if (!eligible(fresh) || now() >= deadline) return null
            if (previous?.let { same(it, fresh) } == true) return fresh
            previous = fresh
        }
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
internal class StablePublication<T : Any>(private val same: (T, T) -> Boolean = { a, b -> a == b }) {
    private var previous: T? = null
    fun accept(sample: T?, verify: (T) -> Boolean): Boolean {
        val identical = sample != null && previous?.let { same(it, sample) } == true
        previous = sample
        return identical && sample != null && verify(sample)
    }
}
