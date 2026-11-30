package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentDiagnosticBoundaryTest {
    @Test fun confirmedDenialIsNotUnknownMutation() {
        val events = mutableListOf<AgentTraceEvent>()
        var calls = 0
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("unused") }, cancelled = { false },
            executeTyped = { calls++; throw AgentPreDispatchDenied("denied") },
            diagnostic = { events.add(it) })
        assertEquals("denied", core.run("private", ""))
        assertEquals(1, calls)
        assertTrue(events.contains(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.FORBIDDEN_BEFORE_DISPATCH)))
        assertEquals(listOf(AgentTraceEvent.Stop(AgentStop.PRE_DISPATCH_DENIED)),
            events.filterIsInstance<AgentTraceEvent.Stop>())
    }

    @Test fun ambiguousDenialDoesNotInventDispatchPhase() {
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("unused") }, cancelled = { false },
            executeTyped = { throw AgentDenied("denied") }, diagnostic = { events.add(it) })
        assertEquals("denied", core.run("private", ""))
        assertTrue(events.contains(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.DENIAL_PHASE_UNKNOWN)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.ACTION_DENIED_UNCLASSIFIED), events.last())
    }

    @Test fun thrownMutationErrorIsUnknownAndNotRetried() {
        val events = mutableListOf<AgentTraceEvent>()
        var calls = 0
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("unused") }, cancelled = { false },
            executeTyped = { calls++; error("private exception") }, diagnostic = { events.add(it) })
        assertTrue(core.run("private", "").contains("Результат действия неизвестен"))
        assertEquals(1, calls)
        assertTrue(events.contains(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.UNKNOWN)))
        assertFalse(events.any { it.json().contains("private") })
        assertEquals(AgentTraceEvent.Stop(AgentStop.MUTATION_UNKNOWN), events.last())
    }

    @Test fun batchStatusIsNotAClaimOfOverallSuccess() {
        val event = AgentTraceEvent.Batch(LoopStatus.UNCERTAIN, 2, 0, 120)
        val json = JSONObject(event.json())
        assertEquals("verified_batch", json.getString("ev"))
        assertEquals("UNCERTAIN", json.getString("status"))
        assertEquals(2, json.getInt("confirmed"))
        assertEquals(120L, json.getLong("latencyMs"))
    }
}
