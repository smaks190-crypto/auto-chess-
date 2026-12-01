package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class NavigationCycleTest {
    private val none = NavigationCycleVerdict.NONE
    private val repeated = NavigationCycleVerdict.REPEATED
    private val exhausted = NavigationCycleVerdict.EXHAUSTED

    @Test fun oneReturnIsNotAProblemAndRepeatedRouteHasABudget() {
        val c = NavigationCycle<String>()
        c.observe("A")
        listOf("B", "A", "B").forEach { c.transition(it); assertEquals(none, c.verdict) }
        c.transition("A")
        assertEquals(repeated, c.verdict)
        c.observe("A")
        assertEquals(repeated, c.verdict)
        c.transition("B")
        c.transition("A")
        assertEquals(exhausted, c.verdict)
    }

    @Test fun longerClosedRoutesAndAlternative() {
        for (route in listOf(listOf("B", "C", "A"), listOf("B", "C", "D", "A"))) {
            val c = NavigationCycle<String>()
            c.observe("A")
            repeat(2) { route.forEach(c::transition) }
            assertEquals(repeated, c.verdict)
            route.forEach(c::transition)
            assertEquals(exhausted, c.verdict)
            c.transition("New")
            assertEquals(none, c.verdict)
        }
    }

    @Test fun unchangedMissingAndExternallyChangedObservationsBreakChain() {
        val c = NavigationCycle<String>()
        c.observe("A")
        listOf("B", "A", "B", "A").forEach(c::transition)
        assertEquals(repeated, c.verdict)
        c.observe("External")
        assertEquals(none, c.verdict)
        repeat(10) { c.transition("External"); assertEquals(none, c.verdict) }
        c.transition(null)
        c.transition("B")
        c.transition("A")
        c.transition("B")
        assertEquals(none, c.verdict)
        c.observe(null)
        assertEquals(none, c.verdict)
    }

    private val pkg = "example.app"
    private val observe = AgentDecision.Tool("observe", "")
    private val click = AgentDecision.Tool("click", "1")
    private fun screen(seq: Long, name: String, app: String = pkg) =
        GoalObservation(seq, app, listOf(GoalNode("", name, text = name)))
    private fun ok(app: String = pkg) = ToolOutcome.Ok("screen", app)

    @Test fun typedEvidenceOnlyAndInputOrAppSwitchBreaksRoute() {
        val l = RecoveryLadder()
        l.record(observe, ok(), screen(1, "A"))
        listOf("B", "A", "B", "A").forEachIndexed { i, name ->
            l.record(click, ok(), screen(i + 2L, name))
        }
        assertEquals(repeated, l.navigationVerdict)
        assertEquals(RecoveryEvent.NAVIGATION_CYCLE, l.navigationSignal)
        l.record(observe, ok(), screen(6, "A"))
        assertEquals(repeated, l.navigationVerdict)
        assertNull(l.navigationSignal)
        l.record(AgentDecision.Tool("type", "1", "value"), ok(), screen(7, "B"))
        assertEquals(none, l.navigationVerdict)
        l.record(click, ok(), screen(8, "A"))
        l.record(click, ok("other.app"), screen(9, "B", "other.app"))
        assertEquals(none, l.navigationVerdict)
    }

    @Test fun staleOrFailedActionDoesNotCreateEdge() {
        val l = RecoveryLadder()
        l.record(observe, ok(), screen(1, "A"))
        l.record(click, ok(), screen(2, "B"))
        l.record(click, ok(), screen(2, "A"))
        l.record(click, ok(), screen(3, "B"))
        l.record(click, ToolOutcome.Failed("error"), null)
        l.record(click, ok(), screen(4, "A"))
        l.record(click, ok(), screen(5, "B"))
        assertEquals(none, l.navigationVerdict)
    }

    @Test fun coreStopsAfterThirdObservedRouteWithoutAnotherAction() {
        var calls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val prompts = mutableListOf<String>()
        val request = "Unfamiliar task"
        val core = AgentCore(decide = { prompt ->
            prompts += prompt
            if (calls == 0) observe else if (calls % 2 == 1) click
            else AgentDecision.Tool("back", "")
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, diagnostic = { events += it },
            executeTyped = { calls++; ok() },
            subgoalObservation = { screen(calls.toLong(), if (calls % 2 == 1) "A" else "B") })
        core.run(request, "")
        assertEquals(7, calls)
        assertTrue(prompts[5].contains("маршрут между экранами повторён дважды"))
        assertEquals(1, events.count { it == AgentTraceEvent.Recovery(RecoveryEvent.NAVIGATION_CYCLE) })
        assertTrue(events.contains(AgentTraceEvent.Recovery(RecoveryEvent.NAVIGATION_EXHAUSTED)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.NAVIGATION_CYCLE), events.last())
    }

    @Test fun coreCanChooseNewRouteAfterWarning() {
        var calls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val request = "Unfamiliar task"
        val core = AgentCore(decide = {
            when {
                calls == 0 -> observe
                calls < 5 -> click
                calls == 5 -> { assertTrue(it.contains("маршрут между экранами повторён дважды")); click }
                else -> AgentDecision.Finish("done")
            }
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, diagnostic = { events += it }, executeTyped = { calls++; ok() },
            subgoalObservation = { screen(calls.toLong(), if (calls == 6) "New" else if (calls % 2 == 1) "A" else "B") })
        core.run(request, "")
        assertEquals(6, calls)
        assertFalse(events.contains(AgentTraceEvent.Recovery(RecoveryEvent.NAVIGATION_EXHAUSTED)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.UNSUPPORTED_GOAL), events.last())
    }
}
