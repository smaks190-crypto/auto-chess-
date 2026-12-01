package dev.nox.local

/** Stable diagnostic codes; never infer a goal's success from an answer string. */
internal enum class AgentStop {
    TG_SEND_UNSUPPORTED,
    CANCELLED,
    BATCH_DENIED,
    BATCH_ERROR,
    BATCH_RETURN,
    DEAD_END_CLICK,
    DEAD_END_SEARCH,
    DEAD_END_OPEN,
    DEAD_END_TG_OPEN,
    DEAD_END_TG_DRAFT,
    PLANNER_DENIED,
    PLANNER_ERROR,
    PLANNER_FORMAT_EXHAUSTED,
    LEGACY_FINISH,
    FAILED_TOOL_FINISH,
    FINISH_DENIED,
    TOOL_UNAVAILABLE,
    GOAL_VERIFIED,
    GOAL_ALREADY_SATISFIED,
    GOAL_MISMATCH_FINISH,
    UNVERIFIED_FINISH,
    LAUNCH_REPEAT_NO_PROGRESS,
    OBSERVATION_DENIED,
    OBSERVATION_ERROR,
    LAUNCH_SCREEN_CHANGED,
    ACTION_DENIED_UNCLASSIFIED,
    MUTATION_UNKNOWN,
    OBSERVE_REJECTED,
    GOAL_MISMATCH_ACTION,
    REJECT_REFRESH_FAILED,
    INTERRUPTED,
    TG_DRAFT_TOOL_FAILED,
    TOOL_FAILURE_REPEAT,
    READ_ONLY_CYCLE,
    NAVIGATION_CYCLE,
    STEP_LIMIT,
    UNSUPPORTED_GOAL,
    LAUNCH_NEEDS_TAP,
    ACTION_UNVERIFIED,
    LAUNCH_UNVERIFIED_SCREEN,
    PLANNER_UNAVAILABLE,
    UNEXPECTED_EXIT,
    POST_DISPATCH_PLAN_REVOKED,
    UI_TIMEOUT,
    ACCESSIBILITY_DISABLED,
    PRE_DISPATCH_DENIED,
    PRE_CORE_EXIT,
    PROBE_COMPLETE,
    PROGRAM_PARTIAL,
    PROGRAM_RECONCILE,
    PROGRAM_DENIED,
    PROGRAM_MODEL_ERROR,
    PROGRAM_SCOPE_UNRESOLVED
}

internal enum class TraceTool {
    APPS, LAUNCH, OBSERVE, CLICK, TYPE, SCROLL, BACK, HOME, VOLUME, OTHER;
    companion object {
        fun from(name: String): TraceTool = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OTHER
    }
}

/** Report only what the typed executor actually returned, not guessed dispatch/effect state. */
internal enum class TraceOutcome {
    READ_COMPLETED, OK_REPORTED, LEGACY_OK, REJECTED_BEFORE_DISPATCH,
    FAILURE_REPORTED, UNKNOWN, LAUNCH_RECHECK, NEEDS_USER_TAP, POST_DISPATCH_OK_REPORTED,
    FORBIDDEN_BEFORE_DISPATCH, DENIAL_PHASE_UNKNOWN, READ_ERROR
}

internal enum class RecoveryEvent { READ_STAGNATION, BLOCKED_PREVIOUS_LAUNCH, NAVIGATION_CYCLE, NAVIGATION_EXHAUSTED }

internal enum class ApprovalPromptKind { APP_ACCESS, NODE_ACTION, MEDIA_VOLUME, TASK_NAVIGATION }

internal enum class PlannerCallOutcome { RETURNED, FORMAT_REJECTED, DENIED, UNAVAILABLE, ERROR }

/** LiteRT benchmark TTFT may belong to the first turn of a reused conversation.
 * Never report it as the current turn's measurement in that case. The callback
 * firstChunkMs is independently measured for each generation. */
internal fun traceNativeTtftMs(seconds: Double?, elapsedMs: Long, warm: Boolean, hasTokens: Boolean): Long? {
    if (warm || !hasTokens || seconds == null || !seconds.isFinite() || seconds < 0 || elapsedMs < 0) return null
    val millis = seconds * 1000.0
    return millis.takeIf { it.isFinite() && it <= elapsedMs.toDouble() }?.toLong()
}

internal enum class NativeInferenceRole { ROUTER, TACTICAL, VISUAL, PROGRAM }
internal enum class NativeInferenceOutcome { RETURNED, CANCELLED, TIMEOUT, CALLBACK_ERROR, INTERRUPTED, ERROR }

internal sealed interface AgentTraceEvent {
    data object Start : AgentTraceEvent
    data class Route(val mode: RequestMode, val source: RouteSource) : AgentTraceEvent
    data class ProgramRoute(val enabled: Boolean) : AgentTraceEvent
    data class ProgramBinding(val code: ProgramBindingCode) : AgentTraceEvent
    data class ProgramCompile(val report: dev.nox.program.ProgramCompileReport) : AgentTraceEvent
    data class ProgramSegment(val status: dev.nox.program.RunStatus, val fuel: Int,
        val attempts: Int, val reads: Int, val fault: dev.nox.program.FaultCode?,
        val rejection: dev.nox.program.DispatchRejection?) : AgentTraceEvent
    data class Stop(val code: AgentStop) : AgentTraceEvent
    data class Batch(val status: LoopStatus, val confirmed: Int, val speculativeHits: Int, val elapsedMs: Long,
        val abort: PreDispatchReason? = null) : AgentTraceEvent
    data class Result(val tool: TraceTool, val outcome: TraceOutcome, val reason: RejectionReason? = null) : AgentTraceEvent
    data class ApprovalPrompt(val kind: ApprovalPromptKind) : AgentTraceEvent
    data class NavigationAuthorized(val candidate: NavigationCandidate) : AgentTraceEvent
    data class PreDispatchBlocked(val tool: TraceTool, val code: PreDispatchReason) : AgentTraceEvent
    data class Recovery(val code: RecoveryEvent) : AgentTraceEvent
    /** Evidence only: no node identifiers, coordinates, state strings or hashes. */
    data class GeometryMismatch(val delta: StabilityDelta, val evidence: WindowShiftEvidence,
        val revalidated: Boolean, val beforeGeometry: GeometryReadCode = GeometryReadCode.NOT_REQUESTED,
        val afterGeometry: GeometryReadCode = GeometryReadCode.NOT_REQUESTED,
        val cause: ScreenDiffCause = ScreenDiffCause.NODES_CHANGED,
        val rootCompared: Boolean = false, val rootChanged: Boolean = false,
        val snapshotCompatible: Boolean = false) : AgentTraceEvent
    data class ScreenProbe(val report: ScreenProbeReport) : AgentTraceEvent
    data class PlannerCall(val elapsedMs: Long, val outcome: PlannerCallOutcome) : AgentTraceEvent
    /** One actual local generation, distinct from a planner decision (which can retry). */
    data class NativeInference(
        val role: NativeInferenceRole,
        val outcome: NativeInferenceOutcome,
        val elapsedMs: Long,
        val firstChunkMs: Long?,
        val ttftMs: Long?,
        val outputTokens: Int?,
        val decodeTokensPerSecond: Double?,
        val outputLimit: Int,
        val thinkingBudget: Int
    ) : AgentTraceEvent

    /** Closed vocabulary. No request, answer, arguments, package, or screen contents. */
    fun json(): String = when (this) {
        Start -> """{"ev":"start"}"""
        is Route -> """{"ev":"request_route","mode":"${mode.name}","source":"${source.name}"}"""
        is ProgramRoute -> """{"ev":"program_route","enabled":$enabled}"""
        is ProgramBinding -> """{"ev":"program_binding","code":"${code.name}"}"""
        is ProgramCompile -> """{"ev":"program_compile","call":${report.call},"format":"${report.format.name}","status":"${report.status.name}","chars":${report.chars}""" +
            (report.code?.let { ",\"code\":\"${it.name}\"" } ?: "") +
            (report.offset?.let { ",\"offset\":$it" } ?: "") +
            (report.syntax?.let { ",\"syntax\":\"${it.name}\"" } ?: "") +
            (report.operator?.let { ",\"operator\":\"${it.name}\"" } ?: "") + "}"
        is ProgramSegment -> """{"ev":"program_segment","status":"${status.name}","fuel":$fuel,"attempts":$attempts,"reads":$reads""" +
            (fault?.let { ",\"fault\":\"${it.name}\"" } ?: "") +
            (rejection?.let { ",\"rejection\":\"${it.name}\"" } ?: "") + "}"
        is Batch -> """{"ev":"verified_batch","status":"${status.name}","confirmed":${confirmed.coerceAtLeast(0)},"speculativeHits":${speculativeHits.coerceAtLeast(0)},"latencyMs":${elapsedMs.coerceAtLeast(0)}""" +
            (abort?.let { ",\"abort\":\"${it.name}\"" } ?: "") + "}"
        is Stop -> """{"ev":"stop","code":"${code.name}"}"""
        is GeometryMismatch -> """{"ev":"${if (snapshotCompatible) "geometry_compatible_change" else "geometry_mismatch"}","beforeCount":${delta.beforeCount},"afterCount":${delta.afterCount},"shapeChanges":${delta.shapeChanges},"contentChanges":${delta.contentChanges},"textChanges":${delta.textChanges},"descriptionChanges":${delta.descriptionChanges},"labelChanges":${delta.labelChanges},"hintChanges":${delta.hintChanges},"idChanges":${delta.idChanges},"pathChanges":${delta.pathChanges},"boundsChanges":${delta.boundsChanges},"viewIdChanges":${delta.viewIdChanges},"classChanges":${delta.classChanges},"capabilityChanges":${delta.capabilityChanges},"sameScope":${delta.sameScope},"targetUnchanged":${delta.targetUnchanged},"rigidTranslation":${delta.rigidTranslation},"geometryAvailable":${evidence.geometryAvailable},"focusedApplication":${evidence.focusedApplication},"rootMoved":${evidence.rootMoved},"windowMoved":${evidence.windowMoved},"rootMatchesWindow":${evidence.rootMatchesWindow},"explained":${evidence.explained},"revalidated":$revalidated,"beforeGeometry":"${beforeGeometry.name}","afterGeometry":"${afterGeometry.name}","cause":"${cause.name}","rootCompared":$rootCompared,"rootChanged":$rootChanged,"snapshotCompatible":$snapshotCompatible}"""
        is ScreenProbe -> """{"ev":"screen_probe","end":"${report.end.name}","complete":${report.complete},"samples":[""" +
            report.samples.take(20).joinToString(",") { """{"elapsedMs":${it.elapsedMs},"readMs":${it.readMs},"nodeCount":${it.nodeCount},"geometry":"${it.geometry.name}","change":"${it.change.name}","baselineChange":"${it.baselineChange.name}","boundsChanges":${it.boundsChanges},"contentChanges":${it.contentChanges},"rootCompared":${it.rootCompared},"rootChanged":${it.rootChanged},"geometryChangeMask":${it.geometryChangeMask},"rigidTranslation":${it.rigidTranslation},"windowExplained":${it.windowExplained}}""" } + "]}"
        is ApprovalPrompt -> """{"ev":"approval_prompt","kind":"${kind.name}"}"""
        is NavigationAuthorized -> """{"ev":"navigation_authorized","candidate":"${candidate.name}"}"""
        is PreDispatchBlocked -> """{"ev":"pre_dispatch_blocked","tool":"${tool.name}","code":"${code.name}"}"""
        is Recovery -> """{"ev":"recovery","code":"${code.name}"}"""
        is Result -> """{"ev":"outcome","tool":"${tool.name}","outcome":"${outcome.name}"""" +
            (reason?.let { ",\"reason\":\"${it.name}\"" } ?: "") + "}"
        is PlannerCall -> """{"ev":"inference","modelRole":"TACTICAL","latencyMs":${elapsedMs.coerceAtLeast(0)},"outcome":"${outcome.name}","ttftMs":null,"inputTokens":null,"outputTokens":null}"""
        is NativeInference -> """{"ev":"native_inference","modelRole":"${role.name}","outcome":"${outcome.name}","latencyMs":${elapsedMs.coerceAtLeast(0)},"firstChunkMs":${firstChunkMs?.takeIf { it >= 0 }},"ttftMs":${ttftMs?.takeIf { it >= 0 }},"inputTokens":null,"outputTokens":${outputTokens?.takeIf { it > 0 }},"decodeTokensPerSecond":${decodeTokensPerSecond?.takeIf { it.isFinite() && it > 0 }},"outputLimit":$outputLimit,"thinkingBudget":$thinkingBudget}"""
    }

    companion object {
        fun result(name: String, outcome: ToolOutcome, typed: Boolean): Result {
            val tool = TraceTool.from(name)
            val status = when (outcome) {
                is ToolOutcome.Ok -> when {
                    !typed -> TraceOutcome.LEGACY_OK
                    tool == TraceTool.APPS || tool == TraceTool.OBSERVE -> TraceOutcome.READ_COMPLETED
                    else -> TraceOutcome.OK_REPORTED
                }
                is ToolOutcome.RejectedBeforeAction -> TraceOutcome.REJECTED_BEFORE_DISPATCH
                is ToolOutcome.Failed -> TraceOutcome.FAILURE_REPORTED
                is ToolOutcome.Unverified -> TraceOutcome.UNKNOWN
                is ToolOutcome.LaunchRecheck -> TraceOutcome.LAUNCH_RECHECK
                is ToolOutcome.NeedsUserTap -> TraceOutcome.NEEDS_USER_TAP
            }
            return Result(tool, status, (outcome as? ToolOutcome.RejectedBeforeAction)?.reason)
        }
    }
}
