package dev.nox.local

internal inline fun <T> resolvePreDispatchDenial(resolve: (AgentPreDispatchDenied) -> Unit, block: () -> T): T =
    try { block() } catch (e: AgentPreDispatchDenied) {
        resolve(e)
        throw e
    }

internal fun traceBatchDispatch(emit: (AgentTraceEvent) -> Unit, execute: () -> ToolOutcome): ToolOutcome {
    fun report(event: AgentTraceEvent.Result) { runCatching { emit(event) } }
    return try {
        execute().also { report(AgentTraceEvent.result("click", it, typed = true)) }
    } catch (e: Exception) {
        val outcome = when (e) {
            is AgentPreDispatchDenied -> TraceOutcome.FORBIDDEN_BEFORE_DISPATCH
            is AgentPostDispatchDenied -> TraceOutcome.POST_DISPATCH_OK_REPORTED
            is AgentUiTimeout, is AgentAccessibilityDisabledDuringObservation -> TraceOutcome.UNKNOWN
            is AgentDenied -> TraceOutcome.DENIAL_PHASE_UNKNOWN
            else -> TraceOutcome.UNKNOWN
        }
        report(AgentTraceEvent.Result(TraceTool.CLICK, outcome))
        throw e
    }
}
