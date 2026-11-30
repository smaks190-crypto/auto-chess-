package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class AgentTraceTest {
    @Test fun cancellationEmitsExactlyOneStop() {
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { error("not called") }, execute = { error("not called") },
            cancelled = { true }, diagnostic = { events.add(it) })
        assertEquals("Задача отменена.", core.run("private", ""))
        assertEquals(listOf(AgentTraceEvent.Stop(AgentStop.CANCELLED)), events)
    }

    @Test fun unknownMutationStopsWithoutReplay() {
        val events = mutableListOf<AgentTraceEvent>()
        var calls = 0
        val core = AgentCore(decide = { AgentDecision.Tool("click", "1") },
            execute = { error("legacy") }, cancelled = { false },
            executeTyped = { calls++; ToolOutcome.Unverified("private screen") },
            diagnostic = { events.add(it) })
        assertEquals("private screen", core.run("private", ""))
        assertEquals(1, calls)
        assertEquals(listOf(AgentTraceEvent.Result(TraceTool.CLICK, TraceOutcome.UNKNOWN),
            AgentTraceEvent.Stop(AgentStop.ACTION_UNVERIFIED)), events)
    }

    @Test fun stepLimitIsNotSuccess() {
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Tool("observe", "") },
            execute = { error("legacy") }, cancelled = { false }, maxSteps = 1,
            executeTyped = { ToolOutcome.Ok("private screen") }, diagnostic = { events.add(it) })
        assertTrue(core.run("private", "").contains("лимит шагов"))
        assertEquals(listOf(AgentTraceEvent.Result(TraceTool.OBSERVE, TraceOutcome.READ_COMPLETED),
            AgentTraceEvent.Stop(AgentStop.STEP_LIMIT)), events)
    }

    @Test fun unsupportedGoalCannotBecomeSuccess() {
        val request = "Открой браузер и найди настройки, затем покажи историю"
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Finish("secret") }, execute = { error("legacy") },
            cancelled = { false }, goal = GoalState(request),
            executeTyped = { error("not called") }, diagnostic = { events.add(it) })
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
}
