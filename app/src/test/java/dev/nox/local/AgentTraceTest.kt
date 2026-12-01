package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class AgentTraceTest {
    @Test fun cancellationEmitsExactlyOneStop() {
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { error("not called") }, execute = { error("not called") },
            cancelled = { true }, diagnostic = { if (it !is AgentTraceEvent.PlannerCall) events.add(it) })
        assertEquals("Задача отменена.", core.run("private", ""))
        assertEquals(listOf(AgentTraceEvent.Stop(AgentStop.CANCELLED)), events)
    }

    @Test fun unknownMutationStopsWithoutReplay() {
        val events = mutableListOf<AgentTraceEvent>()
        var calls = 0
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("legacy") }, cancelled = { false },
            executeTyped = { calls++; ToolOutcome.Unverified("private screen") },
            diagnostic = { if (it !is AgentTraceEvent.PlannerCall) events.add(it) })
        assertEquals("private screen", core.run("private", ""))
        assertEquals(1, calls)
        assertEquals(listOf(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.UNKNOWN),
            AgentTraceEvent.Stop(AgentStop.ACTION_UNVERIFIED)), events)
    }

    @Test fun stepLimitIsNotSuccess() {
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Tool("observe", "") },
            execute = { error("legacy") }, cancelled = { false }, maxSteps = 1,
            executeTyped = { ToolOutcome.Ok("private screen") }, diagnostic = { if (it !is AgentTraceEvent.PlannerCall) events.add(it) })
        assertTrue(core.run("private", "").contains("лимит шагов"))
        assertEquals(listOf(AgentTraceEvent.Result(TraceTool.OBSERVE, TraceOutcome.READ_COMPLETED),
            AgentTraceEvent.Stop(AgentStop.STEP_LIMIT)), events)
    }

    @Test fun unsupportedGoalCannotBecomeSuccess() {
        val request = "Открой браузер и найди настройки, затем покажи историю"
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Finish("secret") }, execute = { error("legacy") },
            cancelled = { false }, goal = GoalState(request),
            executeTyped = { error("not called") }, diagnostic = { if (it !is AgentTraceEvent.PlannerCall) events.add(it) })
        assertTrue(core.run(request, "").contains("не подтверждено"))
        assertEquals(listOf(AgentTraceEvent.Stop(AgentStop.UNSUPPORTED_GOAL)), events)
    }

    @Test fun loggerFailureDoesNotChangeAnswer() {
        val core = AgentCore(decide = { AgentDecision.Finish("answer") },
            execute = { error("not called") }, cancelled = { false },
            diagnostic = { error("disk failure") })
        assertEquals("answer", core.run("private", ""))
    }

    @Test fun exportVocabularyCannotIncludePrivatePayload() {
        val event = AgentTraceEvent.result("private user text", ToolOutcome.Ok("secret", "private.app"), true)
        assertEquals("""{"ev":"outcome","tool":"OTHER","outcome":"OK_REPORTED"}""", event.json())
        assertEquals("""{"ev":"stop","code":"GOAL_VERIFIED"}""",
            AgentTraceEvent.Stop(AgentStop.GOAL_VERIFIED).json())
    }

    @Test fun preDispatchStopSurfaceFailureHasSpecificRedactedReason() {
        val event = AgentTraceEvent.PreDispatchBlocked(TraceTool.CLICK, PreDispatchReason.STOP_SURFACE_MISSING)
        assertEquals("""{"ev":"pre_dispatch_blocked","tool":"CLICK","code":"STOP_SURFACE_MISSING"}""", event.json())
    }

    @Test fun navigationTraceContainsOnlyClosedCandidateCode() {
        assertEquals("""{"ev":"navigation_authorized","candidate":"INDEXED_ENTRY"}""",
            AgentTraceEvent.NavigationAuthorized(NavigationCandidate.INDEXED_ENTRY).json())
    }

    @Test fun typedAndLegacyReadAreDistinguished() {
        assertEquals(TraceOutcome.READ_COMPLETED, AgentTraceEvent.result("apps", ToolOutcome.Ok("x"), true).outcome)
        assertEquals(TraceOutcome.LEGACY_OK, AgentTraceEvent.result("apps", ToolOutcome.Ok("x"), false).outcome)
        assertEquals(TraceOutcome.REJECTED_BEFORE_DISPATCH,
            AgentTraceEvent.result("click", ToolOutcome.RejectedBeforeAction("x"), true).outcome)
        assertEquals(TraceOutcome.NEEDS_USER_TAP,
            AgentTraceEvent.result("launch", ToolOutcome.NeedsUserTap("x"), true).outcome)
        assertEquals(TraceOutcome.LAUNCH_RECHECK,
            AgentTraceEvent.result("launch", ToolOutcome.LaunchRecheck("x"), true).outcome)
    }
    @Test fun plannerCallsRecordLatencyAndNoPayload() {
        val events = mutableListOf<AgentTraceEvent>()
        var attempts = 0
        val core = AgentCore(decide = {
            if (++attempts == 1) throw AgentFormatException("secret")
            AgentDecision.Finish("answer")
        }, execute = { error("unused") }, cancelled = { false }, diagnostic = { events.add(it) })
        assertEquals("answer", core.run("private", ""))
        val calls = events.filterIsInstance<AgentTraceEvent.PlannerCall>()
        assertEquals(listOf(PlannerCallOutcome.FORMAT_REJECTED, PlannerCallOutcome.RETURNED), calls.map { it.outcome })
        assertTrue(calls.all { it.elapsedMs >= 0 && !it.json().contains("secret") })
        assertEquals(1, events.filterIsInstance<AgentTraceEvent.Stop>().size)
    }

    @Test fun postDispatchRevocationIsNotPreDispatchDenial() {
        val events = mutableListOf<AgentTraceEvent>()
        var calls = 0
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("unused") }, cancelled = { false },
            executeTyped = { calls++; throw AgentPostDispatchDenied("revoked") },
            diagnostic = { events.add(it) })
        assertEquals("revoked", core.run("private", ""))
        assertEquals(1, calls)
        assertTrue(events.contains(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.POST_DISPATCH_OK_REPORTED)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.POST_DISPATCH_PLAN_REVOKED), events.last())
    }
}
