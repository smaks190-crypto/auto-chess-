package dev.nox.local

/** Strict structural identity; volatile telemetry is deliberately not a member. */
internal data class ScreenIdentity<T>(val pkg: String, val window: Int, val nodes: List<T>)

internal enum class GeometryReadCode {
    NOT_REQUESTED, API_UNAVAILABLE, FLAG_DISABLED, NO_WINDOW_MATCH, DUPLICATE_WINDOW,
    ROOT_CHANGED, SAMPLES_DIFFER, OK
}

internal data class GeometryReading(val code: GeometryReadCode, val value: WindowGeometry? = null,
    val rootBounds: String? = value?.rootBounds) {
    init {
        require((code == GeometryReadCode.OK) == (value != null))
        require(value == null || rootBounds == value.rootBounds)
    }
    val unstable: Boolean get() = when (code) {
        GeometryReadCode.ROOT_CHANGED, GeometryReadCode.SAMPLES_DIFFER, GeometryReadCode.DUPLICATE_WINDOW -> true
        else -> false
    }
    override fun toString(): String = "GeometryReading(code=$code, rootAvailable=" + (rootBounds != null) + ")"
}

internal fun rootsComparable(before: GeometryReading, after: GeometryReading): Boolean =
    before.rootBounds != null && after.rootBounds != null

internal fun rootBoundsChanged(before: GeometryReading, after: GeometryReading): Boolean =
    rootsComparable(before, after) && before.rootBounds != after.rootBounds

internal fun combineGeometry(start: GeometryReading, end: GeometryReading): GeometryReading = when {
    start == end -> start
    start.code == GeometryReadCode.ROOT_CHANGED || end.code == GeometryReadCode.ROOT_CHANGED ->
        GeometryReading(GeometryReadCode.ROOT_CHANGED)
    else -> GeometryReading(GeometryReadCode.SAMPLES_DIFFER,
        rootBounds = start.rootBounds?.takeIf { it == end.rootBounds })
}

/** Missing optional data does not override an exact scoped node match.
 * Observed instability or two conflicting concrete readings do block it.
 * This rule never admits a relocated node. */
internal fun compatibleGeometry(before: GeometryReading, after: GeometryReading): Boolean =
    !before.unstable && !after.unstable && !rootBoundsChanged(before, after) &&
        (before.value == null || after.value == null || before.value == after.value)

internal enum class ScreenDiffCause {
    SAME, SCOPE_CHANGED, GEOMETRY_UNSTABLE, GEOMETRY_ONLY, NODES_CHANGED
}

internal fun screenDiffCause(sameScope: Boolean, sameNodes: Boolean,
    before: GeometryReading, after: GeometryReading): ScreenDiffCause = when {
    !sameScope -> ScreenDiffCause.SCOPE_CHANGED
    !sameNodes -> ScreenDiffCause.NODES_CHANGED
    before.unstable || after.unstable -> ScreenDiffCause.GEOMETRY_UNSTABLE
    before != after -> ScreenDiffCause.GEOMETRY_ONLY
    else -> ScreenDiffCause.SAME
}

/** Explicit, exact command; not a model tool, never a request to monitor in background. */
internal fun screenProbePackage(command: String): String? =
    Regex("""(?i)^(?:diagnose screen|диагностика экрана) ([a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+)$""")
        .matchEntire(command.trim())?.groupValues?.get(1)

internal enum class ProbeEnd { COMPLETE, READ_FAILED, DEADLINE, CANCELLED }
internal data class ProbeSample(val elapsedMs: Long, val readMs: Long, val nodeCount: Int,
    val geometry: GeometryReadCode, val change: ScreenDiffCause, val baselineChange: ScreenDiffCause,
    val boundsChanges: Int, val contentChanges: Int,
    val rootCompared: Boolean = false, val rootChanged: Boolean = false)
internal data class ScreenProbeReport(val samples: List<ProbeSample>, val end: ProbeEnd) {
    val complete: Boolean get() = end == ProbeEnd.COMPLETE && samples.size == 20
}

/** Pure bounded sampler. No actions, inference, or per-sample disk I/O. */
internal fun <T : Any> runScreenProbe(now: () -> Long, pause: (Long) -> Unit, stopped: () -> Boolean,
    read: (Long) -> T?, describe: (T?, T?, T, Long, Long) -> ProbeSample): ScreenProbeReport {
    val started = now()
    val deadline = started + 3500L
    val samples = mutableListOf<ProbeSample>()
    var baseline: T? = null
    var previous: T? = null
    fun finish(end: ProbeEnd) = ScreenProbeReport(samples.toList(), end)
    repeat(20) { index ->
        if (stopped()) return finish(ProbeEnd.CANCELLED)
        val due = started + index * 100L
        val wait = due - now()
        if (wait > 0) pause(wait)
        if (stopped()) return finish(ProbeEnd.CANCELLED)
        val begin = now()
        if (begin >= deadline) return finish(ProbeEnd.DEADLINE)
        val sample = read(deadline - begin)
        val end = now()
        if (stopped()) return finish(ProbeEnd.CANCELLED)
        if (end >= deadline) return finish(ProbeEnd.DEADLINE)
        if (sample == null) return finish(ProbeEnd.READ_FAILED)
        samples.add(describe(baseline, previous, sample, end - started, end - begin))
        if (baseline == null) baseline = sample
        previous = sample
    }
    return finish(ProbeEnd.COMPLETE)
}
