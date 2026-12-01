package dev.nox.program

/** Single-use, RAM-only interpreter. It cannot grant permissions or certify a goal. */
class ProgramRuntime(private val program: CompiledProgram, private val world: World,
    private val fuel: Int = 128, private val cancelled: () -> Boolean = { false }) {
    init { require(fuel in 1..512) }

    private sealed interface Value {
        data class Text(val text: String) : Value
        data class App(val app: String) : Value
        data class Handle(val role: String, val text: String?, val scope: String, val node: WorldNode) : Value
        data class Observed(val evidence: ReadEvidence) : Value
    }

    private class Halt(val status: RunStatus, val fault: ProgramFault? = null,
        val question: String? = null, val ids: List<Int> = emptyList(),
        val finishRequested: Boolean = false) : RuntimeException()

    private val vars = linkedMapOf<String, Value>()
    private val evidence = mutableListOf<ReadEvidence>()
    private val attempts = mutableListOf<Attempt>()
    private var latest: Snapshot? = null
    private var lastVersion = 0L
    private var used = 0
    private var started = false

    @Synchronized fun execute(): RunResult {
        check(!started) { "A program execution is single-use" }
        started = true
        for ((key, value) in program.contract.parameters) vars[key] = when (value) {
            is Parameter.App -> Value.App(value.value)
            is Parameter.Text -> Value.Text(value.value)
        }
        val end = try {
            block(program.statements, scoped = false)
            Halt(RunStatus.SEGMENT_COMPLETE)
        } catch (h: Halt) { h }
        return RunResult(end.status, end.fault, end.question, evidence.toList(),
            end.ids.toList(), attempts.toList(), used, latest?.let { it.copy(nodes = it.nodes.toList()) }, end.finishRequested)
    }

    private fun halt(id: Int, code: FaultCode, status: RunStatus = RunStatus.REJECTED,
        rejection: DispatchRejection? = null): Nothing = throw Halt(status, ProgramFault(id, code, rejection))

    private fun charge(id: Int) {
        if (cancelled()) halt(id, FaultCode.CANCELLED, RunStatus.CANCELLED)
        if (used >= fuel) halt(id, FaultCode.FUEL, RunStatus.PARTIAL)
        used++
    }
    private fun text(expr: Expr): String = when (expr) {
        is Expr.Literal -> expr.value
        is Expr.Ref -> (vars.getValue(expr.name) as Value.Text).text
    }
    private fun predicate(p: Predicate): Boolean {
        // Explicit historical value: no claim this text is still on the screen.
        val value = (vars.getValue(p.observed) as Value.Observed).evidence.text
        return when (p.comparison) {
            Comparison.EQ -> value == text(p.expected)
            Comparison.CONTAINS -> value.contains(text(p.expected))
        }
    }
    private fun observe(id: Int): Snapshot {
        charge(id)
        latest = null
        val s = try { world.observe() } catch (_: Exception) {
            halt(id, FaultCode.OBSERVATION_FAILED)
        }
        if (cancelled()) halt(id, FaultCode.CANCELLED, RunStatus.CANCELLED)
        if (s.version <= lastVersion || s.scope.isBlank() || s.scope.length > 256 || s.nodes.size > 128)
            halt(id, FaultCode.OBSERVATION_INVALID)
        val nodes = s.nodes.toList()
        if (nodes.any { it.key.isBlank() || it.key.length > 256 || it.role.isBlank() ||
                it.role.length > 40 || it.text.length > 4096 } || nodes.map { it.key }.toSet().size != nodes.size)
            halt(id, FaultCode.OBSERVATION_INVALID)
        lastVersion = s.version
        return s.copy(nodes = nodes).also { latest = it }
    }

    private fun unique(s: Snapshot, role: String, text: String?, id: Int): WorldNode {
        val matches = s.nodes.filter { it.role == role && (text == null || it.text == text) }
        if (matches.isEmpty()) halt(id, FaultCode.ABSENT)
        if (matches.size != 1) halt(id, FaultCode.AMBIGUOUS)
        return matches.single()
    }
    private fun target(name: String, id: Int): BoundTarget {
        val handle = vars.getValue(name) as Value.Handle
        val s = observe(id)
        if (s.scope != handle.scope) halt(id, FaultCode.CONTEXT_CHANGED)
        val n = unique(s, handle.role, handle.text, id)
        // P0 synthetic identity check; production adapter must revalidate at dispatch.
        if (n != handle.node) halt(id, FaultCode.TARGET_CHANGED)
        return BoundTarget(s.version, s.scope, n)
    }

    private fun dispatch(action: WorldAction, id: Int) {
        charge(id)
        if (action.capability !in program.contract.capabilities)
            halt(id, FaultCode.DISPATCH_REJECTED, rejection = DispatchRejection.PERMISSION)
        val index = attempts.size
        attempts.add(Attempt(id, action.capability, AttemptState.PENDING))
        latest = null
        val result = try { world.dispatch(action) } catch (_: Exception) { DispatchOutcome.Unknown }
        when (result) {
            DispatchOutcome.ObservedEffect -> attempts[index] = Attempt(id, action.capability, AttemptState.OBSERVED_EFFECT)
            is DispatchOutcome.Rejected -> {
                attempts[index] = Attempt(id, action.capability, AttemptState.REJECTED_BEFORE_DISPATCH)
                halt(id, FaultCode.DISPATCH_REJECTED, rejection = result.reason)
            }
            DispatchOutcome.Unknown -> {
                attempts[index] = Attempt(id, action.capability, AttemptState.UNKNOWN)
                halt(id, FaultCode.DISPATCH_UNKNOWN, RunStatus.SUSPEND_RECONCILE)
            }
        }
        if (cancelled()) halt(id, FaultCode.CANCELLED, RunStatus.CANCELLED)
    }

    private fun block(statements: List<Statement>, scoped: Boolean = true) {
        val existing = if (scoped) vars.keys.toSet() else emptySet()
        try {
            for ((id, op) in statements) {
                charge(id)
                when (op) {
                    is Op.Launch -> dispatch(WorldAction.Launch((vars.getValue(op.app.name) as Value.App).app), id)
                    Op.Observe -> observe(id)
                    is Op.Find -> {
                        val query = op.text?.let(::text)
                        val s = observe(id)
                        vars[op.name] = Value.Handle(op.role, query, s.scope, unique(s, op.role, query, id))
                    }
                    is Op.Read -> {
                        val bound = target(op.handle, id)
                        val e = ReadEvidence(evidence.size + 1, id, bound.version, bound.scope, bound.node.key, bound.node.text)
                        evidence.add(e)
                        // A read without a destination still produces evidence.
                        // It creates no implicit variable or mutation capability.
                        op.name?.let { vars[it] = Value.Observed(e) }
                    }
                    is Op.Let -> vars[op.name] = Value.Text(text(op.value))
                    is Op.Tap -> {
                        val bound = target(op.handle, id)
                        if (!bound.node.clickable) halt(id, FaultCode.UNSUPPORTED_ACTION)
                        dispatch(WorldAction.Tap(bound), id)
                    }
                    is Op.Type -> {
                        val bound = target(op.handle, id)
                        if (!bound.node.editable) halt(id, FaultCode.UNSUPPORTED_ACTION)
                        dispatch(WorldAction.Type(bound, text(op.value)), id)
                    }
                    is Op.Scroll -> {
                        val bound = target(op.handle, id)
                        if (!bound.node.scrollable) halt(id, FaultCode.UNSUPPORTED_ACTION)
                        dispatch(WorldAction.Scroll(bound, op.direction), id)
                    }
                    is Op.Assert -> if (!predicate(op.predicate)) halt(id, FaultCode.ASSERTION_FAILED)
                    is Op.If -> block(if (predicate(op.predicate)) op.yes else op.no)
                    is Op.For -> {
                        val values = op.values.map(::text)
                        try {
                            for (v in values) {
                                charge(id)
                                vars[op.name] = Value.Text(v)
                                block(op.body)
                            }
                        } finally { vars.remove(op.name) }
                    }
                    is Op.Until -> {
                        var iterations = 0
                        while (!predicate(op.predicate)) {
                            if (iterations++ >= op.max) halt(id, FaultCode.LOOP_LIMIT, RunStatus.PARTIAL)
                            charge(id)
                            block(op.body)
                        }
                    }
                    is Op.Hole -> {
                        observe(id)
                        throw Halt(RunStatus.NEEDS_SYNTHESIS, question = op.question)
                    }
                    is Op.Finish -> throw Halt(RunStatus.SEGMENT_COMPLETE,
                        ids = op.evidence.map { (vars.getValue(it) as Value.Observed).evidence.id }.distinct(),
                        finishRequested = true)
                }
            }
        } finally {
            // New local bindings cannot escape; existing same-typed bindings may update.
            if (scoped) vars.keys.retainAll(existing)
        }
    }
}
