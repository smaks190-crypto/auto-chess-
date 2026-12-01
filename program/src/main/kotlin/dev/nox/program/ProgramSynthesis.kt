package dev.nox.program

/** Per-task budgets, not per-program budgets. No automatic replay or new World
 * on a hole/fault. All model output is untrusted until compiled. */
enum class SynthesisEnd { FINISH_REQUESTED, PARTIAL, RECONCILE, DENIED, CANCELLED, MODEL_ERROR }
enum class SynthesisFeedbackCode { INITIAL, HOLE, COMPILE_ERROR, SEGMENT_SHAPE, FAULT, EXHAUSTED_SEGMENT }
data class SynthesisFeedback(
    val code: SynthesisFeedbackCode, val compileCode: CompileCode? = null,
    val offset: Int? = null, val fault: ProgramFault? = null, val question: String? = null,
    val sourceFormat: ProgramSourceFormat? = null,
    val syntax: SyntaxIssue? = null, val operator: SyntaxOperator? = null
)
data class SegmentEffect(val segment: Int, val operation: Capability, val target: String,
    val state: AttemptState)
data class SynthesisInput(val request: String, val app: String, val call: Int, val fuelLeft: Int,
    val snapshot: Snapshot?, val feedback: SynthesisFeedback, val effects: List<SegmentEffect>,
    val evidence: List<ReadEvidence>)
data class SynthesisResult(val end: SynthesisEnd, val calls: Int, val segments: Int, val fuelUsed: Int,
    val evidence: List<ReadEvidence>, val effects: List<SegmentEffect>, val feedback: SynthesisFeedback)

class ProgramSynthesis(private val request: String, private val app: String, private val world: World,
    private val synthesize: (SynthesisInput) -> String,
    private val cancelled: () -> Boolean = { false },
    private val callLimit: Int = 8, private val fuelLimit: Int = 256,
    private val onSegment: (RunResult) -> Unit = {},
    private val onCompile: (ProgramCompileReport) -> Unit = {}) {
    init { require(request.isNotBlank() && request.length <= 2000 && app.isNotBlank() && app.length <= 200)
        require(callLimit in 1..12 && fuelLimit in 1..512) }
    // App scope is independently bound by the host. The model starts from the observed screen.
    private val contract = ProgramContract(request, emptyMap(), Capability.entries.toSet() - Capability.LAUNCH)
    private var started = false
    private var launched = false
    private var calls = 0
    private var segments = 0
    private var fuel = 0
    private var latest: Snapshot? = null
    private var version = 0L
    private val evidence = mutableListOf<ReadEvidence>()
    private val effects = mutableListOf<SegmentEffect>()

    // Version is deliberately absent. Same action in the same observed state
    // must not be replayed by a newly generated suffix. Legitimate new states
    // (e.g. changed calculator expression) remain eligible for normal gates.
    private data class State(val scope: String, val nodes: List<WorldNode>)
    private data class EffectKey(val operation: Capability, val target: String, val value: String, val state: State)
    private val completed = linkedMapOf<EffectKey, Int>()
    private var uncertain = false
    private var denied = false
    private val guarded = object : World {
        override fun observe(): Snapshot {
            check(launched && !denied && !uncertain && !cancelled())
            latest = null
            val s = world.observe()
            check(s.scope.startsWith(app + "/") && s.scope.length > app.length + 1 &&
                s.version > version && s.nodes.size <= 128 &&
                s.nodes.all { it.key.isNotBlank() && it.role.isNotBlank() &&
                    it.key.length <= 256 && it.role.length <= 40 && it.text.length <= 4096 } &&
                s.nodes.map { it.key }.distinct().size == s.nodes.size)
            version = s.version
            return s.copy(nodes = s.nodes.toList()).also { latest = it }
        }
        override fun dispatch(action: WorldAction): DispatchOutcome {
            if (uncertain) return DispatchOutcome.Unknown
            if (denied || cancelled()) return DispatchOutcome.Rejected(DispatchRejection.PERMISSION)
            val snapshot = latest
            val target = when (action) {
                is WorldAction.Launch -> null
                is WorldAction.Tap -> action.target
                is WorldAction.Type -> action.target
                is WorldAction.Scroll -> action.target
            }
            if (action is WorldAction.Launch) {
                if (launched || action.app != app) return DispatchOutcome.Rejected(DispatchRejection.CONSTRAINT)
            } else if (!launched || snapshot == null || target == null ||
                target.version != snapshot.version || target.scope != snapshot.scope ||
                target.node !in snapshot.nodes) return DispatchOutcome.Rejected(DispatchRejection.TARGET_CHANGED)
            val key = if (target != null && snapshot != null) EffectKey(action.capability,
                target.node.key, when (action) {
                    is WorldAction.Type -> action.text
                    is WorldAction.Scroll -> action.direction.name
                    else -> ""
                }, State(snapshot.scope, snapshot.nodes)) else null
            if (key != null && completed[key]?.let { it < segments } == true)
                return DispatchOutcome.Rejected(DispatchRejection.REPLAY_BLOCKED)
            latest = null
            val outcome = try { world.dispatch(action) } catch (_: Exception) { DispatchOutcome.Unknown }
            val state = when (outcome) {
                DispatchOutcome.ObservedEffect -> {
                    if (action is WorldAction.Launch) launched = true
                    if (key != null) completed[key] = segments
                    AttemptState.OBSERVED_EFFECT
                }
                is DispatchOutcome.Rejected -> {
                    if (outcome.reason == DispatchRejection.PERMISSION) denied = true
                    AttemptState.REJECTED_BEFORE_DISPATCH
                }
                DispatchOutcome.Unknown -> { uncertain = true; AttemptState.UNKNOWN }
            }
            // No typed input value, coordinates or node key in the feedback.
            effects.add(SegmentEffect(segments, action.capability,
                target?.node?.text?.take(100) ?: "app", state))
            return outcome
        }
    }

    private fun result(end: SynthesisEnd, feedback: SynthesisFeedback) =
        SynthesisResult(end, calls, segments, fuel, evidence.toList(), effects.toList(), feedback)

    /** A well-typed nonempty segment may end naturally. Exhaustion is a
     * request for another observation, never a request to finish the goal.
     * The app scope and launch prohibition remain independent of model output. */
    private fun shape(p: CompiledProgram): Boolean =
        launched && Capability.LAUNCH !in p.requiredCapabilities && p.statements.isNotEmpty()

    private fun bootstrap(): SynthesisResult? {
        fun fault(code: FaultCode, rejection: DispatchRejection? = null) =
            SynthesisFeedback(SynthesisFeedbackCode.FAULT, fault = ProgramFault(0, code, rejection))
        if (cancelled()) return result(SynthesisEnd.CANCELLED, fault(FaultCode.CANCELLED))
        if (fuelLimit < 2) return result(SynthesisEnd.PARTIAL, fault(FaultCode.FUEL))
        // Exactly one host-bound launch, through the same guarded journaled World.
        // Segment zero is not a model-authored program.
        fuel++
        when (val outcome = guarded.dispatch(WorldAction.Launch(app))) {
            DispatchOutcome.Unknown -> return result(SynthesisEnd.RECONCILE, fault(FaultCode.DISPATCH_UNKNOWN))
            is DispatchOutcome.Rejected -> return result(
                if (cancelled()) SynthesisEnd.CANCELLED
                else if (outcome.reason == DispatchRejection.PERMISSION) SynthesisEnd.DENIED
                else SynthesisEnd.PARTIAL,
                fault(FaultCode.DISPATCH_REJECTED, outcome.reason))
            DispatchOutcome.ObservedEffect -> Unit
        }
        if (cancelled()) return result(SynthesisEnd.CANCELLED, fault(FaultCode.CANCELLED))
        fuel++
        try { guarded.observe() } catch (_: Exception) {
            return result(if (cancelled()) SynthesisEnd.CANCELLED else SynthesisEnd.PARTIAL,
                fault(FaultCode.OBSERVATION_FAILED))
        }
        return null
    }

    @Synchronized fun run(): SynthesisResult {
        check(!started) { "A synthesis task is single-use" }
        started = true
        bootstrap()?.let { return it }
        var feedback = SynthesisFeedback(SynthesisFeedbackCode.INITIAL)
        var repairs = 0
        while (calls < callLimit && fuel < fuelLimit) {
            if (cancelled()) return result(SynthesisEnd.CANCELLED, feedback)
            val source = try {
                synthesize(SynthesisInput(request, app, ++calls, fuelLimit - fuel, latest,
                    feedback, effects.takeLast(16), evidence.takeLast(12)))
            } catch (_: Exception) {
                return result(if (cancelled()) SynthesisEnd.CANCELLED else SynthesisEnd.MODEL_ERROR, feedback)
            }
            if (cancelled()) return result(SynthesisEnd.CANCELLED, feedback)
            val decoded = ProgramEnvelope.decode(source)
            val compiled = decoded.source?.let { ProgramCompiler.compile(it, contract) }
                ?: CompileResult.Rejected(decoded.code ?: CompileCode.SYNTAX, 0)
            if (compiled is CompileResult.Rejected) {
                onCompile(ProgramCompileReport(calls, decoded.format, ProgramCompileStatus.REJECTED,
                    source.length, compiled.code, compiled.offset, compiled.syntax, compiled.operator))
                feedback = SynthesisFeedback(SynthesisFeedbackCode.COMPILE_ERROR, compiled.code, compiled.offset,
                    sourceFormat = decoded.format, syntax = compiled.syntax, operator = compiled.operator)
                if (++repairs >= 3) return result(SynthesisEnd.PARTIAL, feedback)
                continue
            }
            val p = (compiled as CompileResult.Ready).program
            if (!shape(p)) {
                onCompile(ProgramCompileReport(calls, decoded.format, ProgramCompileStatus.SHAPE_REJECTED, source.length))
                feedback = SynthesisFeedback(SynthesisFeedbackCode.SEGMENT_SHAPE, sourceFormat = decoded.format)
                if (++repairs >= 3) return result(SynthesisEnd.PARTIAL, feedback)
                continue
            }
            onCompile(ProgramCompileReport(calls, decoded.format, ProgramCompileStatus.ACCEPTED, source.length))
            segments++
            val r = ProgramRuntime(p, guarded, fuelLimit - fuel, cancelled).execute()
            fuel += r.fuelUsed
            val base = evidence.size
            evidence.addAll(r.evidence.map { it.copy(id = base + it.id) })
            onSegment(r)
            feedback = if (r.fault != null) SynthesisFeedback(SynthesisFeedbackCode.FAULT, fault = r.fault)
                else SynthesisFeedback(if (r.status == RunStatus.NEEDS_SYNTHESIS) SynthesisFeedbackCode.HOLE
                    else SynthesisFeedbackCode.EXHAUSTED_SEGMENT, question = r.question)
            when {
                uncertain || r.status == RunStatus.SUSPEND_RECONCILE -> return result(SynthesisEnd.RECONCILE, feedback)
                denied || r.fault?.rejection == DispatchRejection.PERMISSION -> return result(SynthesisEnd.DENIED, feedback)
                cancelled() || r.status == RunStatus.CANCELLED -> return result(SynthesisEnd.CANCELLED, feedback)
                r.status == RunStatus.PARTIAL -> return result(SynthesisEnd.PARTIAL, feedback)
                r.finishRequested -> return result(SynthesisEnd.FINISH_REQUESTED, feedback)
                r.status == RunStatus.REJECTED -> {
                    // Unknown observation/authorization is not a reason to try
                    // another mutation. Only typed pre-action faults may repair.
                    if (!launched || r.fault?.code in setOf(FaultCode.OBSERVATION_FAILED, FaultCode.OBSERVATION_INVALID))
                        return result(SynthesisEnd.PARTIAL, feedback)
                    // A confirmed effect is a new execution epoch even if a
                    // later statement in this same segment fails. Do not spend
                    // the new state's repair allowance on pre-effect errors.
                    // Denial, uncertainty, invalid observation, cancellation,
                    // global call/fuel limits and replay gates remain terminal.
                    if (r.attempts.any { it.state == AttemptState.OBSERVED_EFFECT }) repairs = 0
                    if (++repairs >= 3) return result(SynthesisEnd.PARTIAL, feedback)
                    if (latest == null) {
                        if (fuel >= fuelLimit) return result(SynthesisEnd.PARTIAL, feedback)
                        fuel++
                        try { guarded.observe() } catch (_: Exception) {
                            return result(if (cancelled()) SynthesisEnd.CANCELLED else SynthesisEnd.PARTIAL, feedback)
                        }
                    }
                }
                r.status == RunStatus.NEEDS_SYNTHESIS -> repairs = 0
                r.status == RunStatus.SEGMENT_COMPLETE -> {
                    // Only a normally exhausted, fully validated segment can
                    // yield implicitly. Do not append a model operation or infer
                    // success. Observe through the same scoped World, with the
                    // same total fuel, cancellation and replay restrictions.
                    repairs = 0
                    if (calls >= callLimit || fuel >= fuelLimit)
                        return result(SynthesisEnd.PARTIAL, feedback)
                    fuel++
                    try { guarded.observe() } catch (_: Exception) {
                        val failed = SynthesisFeedback(SynthesisFeedbackCode.FAULT,
                            fault = ProgramFault(0, FaultCode.OBSERVATION_FAILED))
                        return result(if (cancelled()) SynthesisEnd.CANCELLED else SynthesisEnd.PARTIAL, failed)
                    }
                }
                else -> return result(SynthesisEnd.PARTIAL, feedback)
            }
        }
        return result(if (cancelled()) SynthesisEnd.CANCELLED else SynthesisEnd.PARTIAL, feedback)
    }
}
