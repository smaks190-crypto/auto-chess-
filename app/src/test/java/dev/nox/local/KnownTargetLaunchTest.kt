package dev.nox.local

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class KnownTargetLaunchTest {
    private val calc = "com.sec.android.app.popupcalculator"
    private val request = "Open Calculator and calculate 47+26"
    private val goal = GoalState(request)

    @Test fun exactTargetsAreResolvedFromGoalNotHistory() {
        assertEquals(calc, goal.knownInitialPackage)
        assertEquals(calc, GoalState("Открой калькулятор и посчитай 42+19").knownInitialPackage)
        assertNull(GoalState("Open Calculator and calculate 47+26 and send it").knownInitialPackage)
        assertNull(GoalState("Открой Telegram").knownInitialPackage)
    }

    @Test fun discoveryThenLaunchThenVerifiedBatchWithoutModel() {
        val actions = mutableListOf<AgentDecision.Tool>()
        var discovered = false
        var batchCalls = 0
        val core = AgentCore(decide = { error("Package guessing is not needed") },
            execute = { error("Legacy disabled") }, cancelled = { false }, goal = goal,
            discoveredApp = { discovered && it == calc },
            executeTyped = {
                actions += it
                when (it.name) {
                    "apps" -> { assertEquals(calc, it.arg); discovered = true; ToolOutcome.Ok("inventory") }
                    "launch" -> { assertEquals(calc, it.arg); ToolOutcome.Ok("fresh", calc) }
                    else -> error("unexpected")
                }
            },
            runVerifiedGoal = { batchCalls++; assertEquals(2, actions.size); "verified result" })
        assertEquals("verified result", core.run(request, "Earlier task: open another app"))
        assertEquals(listOf("apps", "launch"), actions.map { it.name })
        assertEquals(1, batchCalls)
    }

    @Test fun missingOrFilteredTargetDoesNotGuessOrDispatch() {
        val actions = mutableListOf<String>()
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { error("no guess") }, execute = { error("legacy") },
            cancelled = { false }, goal = goal, discoveredApp = { false },
            executeTyped = { actions += it.name; ToolOutcome.Ok("not found") },
            diagnostic = { events += it })
        core.run(request, "")
        assertEquals(listOf("apps"), actions)
        assertEquals(AgentTraceEvent.Stop(AgentStop.DEAD_END_OPEN), events.last())
    }

    @Test fun rejectedLaunchAndUncertainLaunchAreNeverRepeated() {
        val cases = listOf(
            ToolOutcome.RejectedBeforeAction("blocked", RejectionReason.APP_POLICY_BLOCKED),
            ToolOutcome.Unverified("unknown"), ToolOutcome.Failed("missing"))
        for (outcome in cases) {
            val actions = mutableListOf<String>()
            val events = mutableListOf<AgentTraceEvent>()
            val core = AgentCore(decide = { error("no guess") }, execute = { error("legacy") },
                cancelled = { false }, goal = GoalState(request), discoveredApp = { it == calc },
                executeTyped = { actions += it.name; if (it.name == "apps") ToolOutcome.Ok("inventory") else outcome },
                diagnostic = { events += it })
            core.run(request, "")
            assertEquals(listOf("apps", "launch"), actions)
            assertEquals(AgentTraceEvent.Stop(if (outcome is ToolOutcome.Unverified)
                AgentStop.ACTION_UNVERIFIED else AgentStop.DEAD_END_OPEN), events.last())
        }
    }

    @Test fun explicitUserVetoStillStopsLaunch() {
        val actions = mutableListOf<String>()
        val core = AgentCore(decide = { error("no guess") }, execute = { error("legacy") },
            cancelled = { false }, goal = goal, discoveredApp = { true },
            executeTyped = { actions += it.name
                if (it.name == "launch") throw AgentPreDispatchDenied()
                ToolOutcome.Ok("inventory")
            })
        assertTrue(core.run(request, "").contains("отменено"))
        assertEquals(listOf("apps", "launch"), actions)
    }

    @Test fun rejectionTraceContainsOnlyClosedReasonNotText() {
        val event = AgentTraceEvent.result("launch",
            ToolOutcome.RejectedBeforeAction("private data", RejectionReason.WRONG_GOAL_APP), true)
        val json = JSONObject(event.json())
        assertEquals("WRONG_GOAL_APP", json.getString("reason"))
        assertEquals("REJECTED_BEFORE_DISPATCH", json.getString("outcome"))
        assertFalse(event.json().contains("private data"))
    }
}
