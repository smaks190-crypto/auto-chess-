package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BatchDenialPhaseTest {
    private val initial = ResourceSequence.of(listOf("1", "2")).observation("task", "calc", 1, 1)
    private val denial = AgentPreDispatchDenied("Нет панели", PreDispatchReason.STOP_SURFACE_MISSING)

    @Test fun preDispatchDenialRetainsReasonAndDoesNotRetry() {
        var attempts = 0
        val result = runVerifiedResources(initial, { 0L }, { false }, 100, 4) { _, _ ->
            attempts++
            throw denial
        }
        assertEquals(LoopStatus.PRE_DISPATCH_DENIED, result.status)
        assertSame(denial, result.denial)
        assertEquals(0, result.confirmed)
        assertEquals(1, attempts)
    }

    @Test fun laterDenialRetainsConfirmedCount() {
        val result = runVerifiedResources(initial, { 0L }, { false }, 100, 4) { state, _ ->
            if (state.key.sequence > 1) throw denial
            VerifiedDispatch.Observed(ResourceSequence.of(listOf("2")).observation("task", "calc", 1, 2))
        }
        assertEquals(LoopStatus.PRE_DISPATCH_DENIED, result.status)
        assertEquals(1, result.confirmed)
    }

    @Test fun untypedAndPostDispatchExceptionsStayUncertain() {
        for (error in listOf(AgentDenied("unknown"), AgentPostDispatchDenied("post"), IllegalStateException("unknown"))) {
            var attempts = 0
            val result = runVerifiedResources(initial, { 0L }, { false }, 100, 4) { _, _ ->
                attempts++
                throw error
            }
            assertEquals(LoopStatus.UNCERTAIN, result.status)
            assertNull(result.denial)
            assertEquals(0, result.confirmed)
            assertEquals(1, attempts)
        }
    }

    @Test fun traceRecordsOneResultPerAttemptAndNeverPrivateMessage() {
        val events = mutableListOf<AgentTraceEvent>()
        assertThrows(AgentPreDispatchDenied::class.java) {
            traceBatchDispatch({ events.add(it) }) { throw denial }
        }
        traceBatchDispatch({ events.add(it) }) { ToolOutcome.Ok("private") }
        traceBatchDispatch({ events.add(it) }) { ToolOutcome.Unverified("private") }
        assertEquals(listOf(TraceOutcome.FORBIDDEN_BEFORE_DISPATCH, TraceOutcome.OK_REPORTED, TraceOutcome.UNKNOWN),
            events.filterIsInstance<AgentTraceEvent.Result>().map { it.outcome })
        assertTrue(events.all { (it as AgentTraceEvent.Result).tool == TraceTool.CLICK })
        assertFalse(events.any { it.json().contains("private") || it.json().contains("Нет панели") })
    }

    @Test fun batchAbortIsClosedEnum() {
        val json = JSONObject(AgentTraceEvent.Batch(LoopStatus.PRE_DISPATCH_DENIED, 0, 0, 98, denial.reason).json())
        assertEquals("STOP_SURFACE_MISSING", json.getString("abort"))
        assertEquals(0, json.getInt("confirmed"))
        assertFalse(json.toString().contains(denial.message!!))
    }

    @Test fun onlyTypedPreDispatchDenialResolvesPending() {
        var pending = true
        assertThrows(AgentPreDispatchDenied::class.java) {
            resolvePreDispatchDenial({ pending = false }) { throw denial }
        }
        assertFalse(pending)
        pending = true
        assertThrows(AgentPostDispatchDenied::class.java) {
            resolvePreDispatchDenial({ pending = false }) { throw AgentPostDispatchDenied("post") }
        }
        assertTrue(pending)
        resolvePreDispatchDenial({ pending = false }) { ToolOutcome.Unverified("unknown") }
        assertTrue(pending)
    }

    @Test fun gateCancellationIsTypedAndDoesNotDispatch() {
        var calls = 0
        val gate = AgentActionGate({ true }, { calls++ })
        val error = assertThrows(AgentPreDispatchDenied::class.java) { gate.before("click") }
        assertEquals(PreDispatchReason.CANCELLED, error.reason)
        assertEquals(0, calls)
    }

    @Test fun coreReturnsOriginalReasonAndTerminalCode() {
        val events = mutableListOf<AgentTraceEvent>()
        var toolCalls = 0
        var batchAttempts = 0
        val request = "Open Calculator and calculate 2+2"
        val core = AgentCore(
            decide = { AgentDecision.Tool("click", "1") },
            execute = { error("legacy") },
            cancelled = { false },
            goal = GoalState(request),
            executeTyped = {
                toolCalls++
                ToolOutcome.Ok("synthetic observation")
            },
            runVerifiedGoal = {
                val result = runVerifiedResources(initial, { 0L }, { false }, 100, 4) { _, _ ->
                    batchAttempts++
                    traceBatchDispatch({ events.add(it) }) { throw denial }
                    error("unreachable")
                }
                events.add(AgentTraceEvent.Batch(result.status, result.confirmed, 0, 98, result.denial?.reason))
                result.denial?.let { throw it }
                error("expected denial")
            },
            diagnostic = { events.add(it) }
        )
        assertEquals(denial.message, core.run(request, ""))
        assertEquals(1, toolCalls)
        assertEquals(1, batchAttempts)
        assertTrue(events.contains(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.FORBIDDEN_BEFORE_DISPATCH)))
        assertEquals(listOf(AgentTraceEvent.Stop(AgentStop.PRE_DISPATCH_DENIED)),
            events.filterIsInstance<AgentTraceEvent.Stop>())
    }

    @Test fun surfaceDenialMessageSurvivesGate() {
        val gate = AgentActionGate({ false }, { throw denial })
        assertSame(denial, assertThrows(AgentPreDispatchDenied::class.java) { gate.before("click") })
    }
}
