package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class UserScreenGoalTest {
    private val request = "Открой Example и покажи экран с текстом «Details» и «Ready»"
    private val pkg = "example.app"
    private val nodes = listOf(GoalNode("", "Details", text = "Details"),
        GoalNode("", "Ready", text = "Ready"))
    private fun screen(g: GoalState, ns: List<GoalNode> = nodes, app: String = pkg) =
        GoalObservation(g.sequence(), app, ns)

    @Test fun wholeRequestBindsImmutableMultipleCriteria() {
        val goal = GoalState(request, SearchNavigation.Request("Example", "Ready"))
        assertTrue(goal.supported)
        assertFalse(goal.requiresNoModel)
        assertFalse(goal.searchNavigation)
        assertEquals("Example", goal.screenTarget)
        assertEquals(listOf("Details", "Ready"), goal.screenGoal?.texts)
        assertNull(UserScreenGoal.parse(request + " и отправь сообщение"))
        assertNull(UserScreenGoal.parse("Не " + request))
        assertNull(UserScreenGoal.parse("Открой Example и покажи экран с текстом «Ready» и «Ready»"))
        assertNull(UserScreenGoal.parse("Открой Example и Telegram и покажи экран с текстом «Ready»"))
    }

    @Test fun targetResolvedUniquelyFromActualInventory() {
        val g = GoalState(request)
        assertEquals(pkg, g.screenLaunchPackage(mapOf(pkg to "Example", "other.app" to "Other")))
        assertNull(g.screenLaunchPackage(mapOf(pkg to "Example", "other.app" to "Example")))
        assertNull(g.finish(screen(g)))
        g.launched(pkg, "Example")
        assertTrue(g.screenScopeAllows(pkg))
        assertFalse(g.screenScopeAllows("other.app"))
        assertNull(g.finish(screen(g, app = "other.app")))
        assertNotNull(g.finish(screen(g)))
    }

    @Test fun allLiteralsRequiredAndInputOrLabelAloneCannotSatisfy() {
        val g = GoalState(request)
        g.launched(pkg, "Example")
        assertNull(g.finish(screen(g, nodes.take(1))))
        assertNull(g.finish(screen(g, listOf(nodes[0], nodes[1].copy(editable = true)))))
        assertNull(g.finish(screen(g, listOf(nodes[0], nodes[1].copy(text = null)))))
        assertNull(g.finish(screen(g, listOf(nodes[0], nodes[1].copy(text = "Not Ready")))))
        assertNull(g.finish(screen(g, nodes + nodes[1])))
        assertNotNull(g.finish(screen(g)))
    }

    @Test fun staleResultInvalidatedAndAlreadySatisfiedSeparate() {
        val g = GoalState(request)
        g.launched(pkg, "Example")
        val initial = screen(g)
        assertTrue(g.finish(initial)!!.contains("уже открыт"))
        assertTrue(g.screenAlreadySatisfied)
        g.mutation()
        assertNull(g.finish(initial))
        assertFalse(g.screenAlreadySatisfied)
        assertNotNull(g.finish(screen(g)))
    }

    @Test fun noModelClaimCanReplaceFinalIndependentEvidence() {
        val g = GoalState(request)
        var calls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { calls++; AgentDecision.Finish("I did everything") },
            execute = { error("legacy") }, cancelled = { false }, goal = g,
            executeTyped = { ToolOutcome.Ok("inventory") },
            fastDecision = { if (!g.hasLaunched) {
                g.launched(pkg, "Example")
                AgentDecision.Tool("launch", pkg)
            } else null },
            verifyFinish = { null }, diagnostic = { events += it })
        assertTrue(core.run(request, "").contains("не подтверждён"))
        assertEquals(2, calls)
        assertEquals(AgentTraceEvent.Stop(AgentStop.UNVERIFIED_FINISH), events.last())
    }

    @Test fun alreadySatisfiedHasItsOwnTerminalCode() {
        val g = GoalState(request)
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { AgentDecision.Finish("untrusted") },
            execute = { error("legacy") }, cancelled = { false }, goal = g,
            executeTyped = { ToolOutcome.Ok("screen", pkg) },
            fastDecision = {
                if (!g.hasLaunched) {
                    g.launched(pkg, "Example")
                    AgentDecision.Tool("launch", pkg)
                } else AgentDecision.Finish("")
            },
            verifyFinish = { g.finish(screen(g)) }, diagnostic = { events += it })
        assertTrue(core.run(request, "").contains("уже открыт"))
        assertEquals(AgentTraceEvent.Stop(AgentStop.GOAL_ALREADY_SATISFIED), events.last())
    }
}
