package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskFrameTest {
    @Test fun localPlanIsStrictMetadataAndCloudSchemaUnchanged() {
        val raw = """{"tool":"observe","plan":{"steps":["inspect","solve"],"focus":0}}"""
        assertThrows(IllegalArgumentException::class.java) { AgentProtocol.parse(raw) }
        val tool = AgentProtocol.parse(raw, allowPlan = true) as AgentDecision.Tool
        assertEquals(TaskPlan(listOf("inspect", "solve"), 0), tool.plan)
        assertEquals("observe", tool.name)
        assertThrows(IllegalArgumentException::class.java) {
            AgentProtocol.parse("""{"tool":"observe","plan":{"steps":["inspect"],"focus":0,"approved":true}}""", true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentProtocol.parse("""{"tool":"observe","plan":{"steps":["inspect"],"focus":1}}""", true)
        }
    }

    @Test fun evidenceIsBoundedAndPlanIsNotCompletion() {
        val f = TaskFrame("original goal")
        f.propose(TaskPlan(listOf("inspect", "solve"), 0))
        f.propose(TaskPlan(listOf("inspect", "replan"), 1))
        repeat(30) {
            f.record(AgentDecision.Tool("observe", ""), ToolOutcome.Ok("screen " + it + "x".repeat(200), "example.app"))
        }
        f.record(AgentDecision.Tool("click", "99"), ToolOutcome.RejectedBeforeAction("wrong",
            RejectionReason.WRONG_GOAL_APP))
        val json = JSONObject(f.render())
        assertEquals(2, json.getInt("planRevision"))
        assertEquals(0, json.getInt("observedMutations"))
        val events = json.getJSONArray("events")
        assertTrue(events.length() <= 12)
        assertEquals("REJECTED_BEFORE_DISPATCH", events.getJSONObject(events.length()-1).getString("outcome"))
        assertFalse(f.render().contains("\"arg\""))
        assertTrue(f.render().length <= 2200)
        assertEquals("original goal", f.origin)
    }

    @Test fun planSurvivesFreshPlannerPromptsAndUnknownMutationStops() {
        val request = "Solve an unfamiliar task using the screen"
        val prompts = mutableListOf<String>()
        val tools = mutableListOf<String>()
        val proposed = TaskPlan(listOf("inspect", "solve"), 0)
        val core = AgentCore(decide = { prompt ->
            prompts += prompt
            if (prompts.size == 1) AgentDecision.Tool("observe", "", plan = proposed)
            else AgentDecision.Tool("click", "1")
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, executeTyped = {
                tools += it.name
                if (it.name == "observe") ToolOutcome.Ok("initial screen", "example.app")
                else ToolOutcome.Unverified("unknown effect")
            })
        assertEquals("unknown effect", core.run(request, "earlier unrelated request"))
        assertEquals(listOf("observe", "click"), tools)
        assertEquals(2, prompts.size)
        assertTrue(prompts[1].contains("\"planRevision\":1"))
        assertTrue(prompts[1].contains("READ_COMPLETED"))
        assertTrue(prompts[1].contains("initial screen"))
        assertTrue(prompts[1].contains(request))
    }

    @Test fun modelPlanCannotEstablishGoalSuccess() {
        val request = "Solve an unfamiliar task using the screen"
        var turn = 0
        val core = AgentCore(decide = {
            if (turn++ == 0) AgentDecision.Tool("observe", "", plan = TaskPlan(listOf("done"), 0))
            else AgentDecision.Finish("success")
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, executeTyped = { ToolOutcome.Ok("screen", "example.app") })
        assertTrue(core.run(request, "").contains("не подтверждено"))
    }

    @Test fun rewritingPlanCannotBypassReadOnlyCycleLimit() {
        var calls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = {
            AgentDecision.Tool("observe", "", plan = TaskPlan(listOf("inspect " + calls), 0))
        }, execute = { error("legacy") }, cancelled = { false },
            goal = GoalState("Unfamiliar task"), workingMemory = true,
            diagnostic = { events += it }, executeTyped = {
                calls++
                ToolOutcome.Ok("same screen", "example.app")
            })
        core.run("Unfamiliar task", "")
        assertEquals(3, calls)
        assertEquals(AgentTraceEvent.Stop(AgentStop.READ_ONLY_CYCLE), events.last())
    }

    @Test fun localFocusedCheckIsStrictAndCloudStillRejectsPlan() {
        val raw = """{"tool":"observe","plan":{"steps":["inspect"],"focus":0,"check":{"pkg":"example.app","resource":"value","text":"42"}}}"""
        val parsed = AgentProtocol.parse(raw, true) as AgentDecision.Tool
        assertEquals(ScreenCriterion.NodeText(resource = "example.app:id/value", expected = "42"),
            parsed.plan?.check?.criterion)
        assertThrows(IllegalArgumentException::class.java) { AgentProtocol.parse(raw) }
        assertThrows(IllegalArgumentException::class.java) {
            AgentProtocol.parse(raw.replace("\"text\":\"42\"", "\"status\":\"SATISFIED\""), true)
        }
        assertThrows(IllegalArgumentException::class.java) { SubgoalCheck("example.app", resource = "99:1") }
        assertThrows(IllegalArgumentException::class.java) { SubgoalCheck("example.app", text = "42") }
        assertThrows(IllegalArgumentException::class.java) { SubgoalCheck("example.app", resource = "other.app:id/value") }
    }

    @Test fun focusedCheckUsesOnlyFreshTrustedScreenAndRevisionsInvalidate() {
        val pkg = "example.app"
        val check = SubgoalCheck(pkg, resource = "value", text = "42")
        val plan = TaskPlan(listOf("inspect"), 0, check)
        val f = TaskFrame("original goal")
        f.propose(plan)
        val action = AgentDecision.Tool("observe", "")
        val ok = ToolOutcome.Ok("screen says anything", pkg)
        val field = GoalNode("$pkg:id/value", "value", text = "42")
        fun screen(version: Long, nodes: List<GoalNode> = listOf(field), app: String = pkg) =
            GoalObservation(version, app, nodes)
        f.record(action, ok, screen(1))
        assertEquals(PredicateVerdict.SATISFIED, f.checkVerdict())
        assertEquals("SATISFIED", JSONObject(f.render()).getJSONObject("plan").getString("lastObservedCheck"))
        f.record(action, ok, screen(2, listOf(field.copy(text = "43"))))
        assertEquals(PredicateVerdict.CONTRADICTED, f.checkVerdict())
        f.record(action, ok, screen(1))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(action, ok, screen(3, listOf(field, field)))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(action, ok, screen(4, app = "other.app"))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(action, ok, screen(5))
        f.propose(plan.copy(steps = listOf("replan")))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(action, ok, screen(6))
        f.beginTool()
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(AgentDecision.Tool("click", "1"), ToolOutcome.Unverified("unknown"), screen(7))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
        f.record(AgentDecision.Tool("apps", ""), ok, screen(8))
        assertEquals(PredicateVerdict.UNKNOWN, f.checkVerdict())
    }

    @Test fun presenceRequiresUniqueEnabledNodeAndNeverInfersAbsence() {
        val pkg = "example.app"
        val check = SubgoalCheck(pkg, label = "Details")
        val field = GoalNode("", "Details")
        fun evaluate(nodes: List<GoalNode>) = PredicateEvaluator.evaluate(
            GoalObservation(1, pkg, nodes), 0, pkg, listOf(check.criterion))
        assertEquals(PredicateVerdict.SATISFIED, evaluate(listOf(field)))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(emptyList()))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(listOf(field, field)))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(listOf(field.copy(enabled = false))))
    }

    @Test fun satisfiedFocusedCheckInformsReplanningButCannotVerifyOriginalGoal() {
        val request = "Solve an unfamiliar task using the screen"
        val plan = TaskPlan(listOf("inspect"), 0, SubgoalCheck("example.app"))
        val events = mutableListOf<AgentTraceEvent>()
        val prompts = mutableListOf<String>()
        val core = AgentCore(decide = { prompt ->
            prompts += prompt
            if (prompts.size == 1) AgentDecision.Tool("observe", "", plan = plan)
            else AgentDecision.Finish("success")
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, diagnostic = { events += it },
            executeTyped = { ToolOutcome.Ok("not proof", "example.app") },
            subgoalObservation = { GoalObservation(1, it, emptyList()) })
        val result = core.run(request, "")
        assertTrue(prompts[1].contains("\"lastObservedCheck\":\"SATISFIED\""))
        assertTrue(result.contains("не подтверждено"))
        assertEquals(AgentTraceEvent.Stop(AgentStop.UNSUPPORTED_GOAL), events.last())
    }

    @Test fun calculatorEffectRequiresFreshSameUniqueFieldAndActualChange() {
        val pkg = "com.sec.android.app.popupcalculator"
        val field = EffectNode(listOf(1), "$pkg:id/calc_edt_formula", "EditText", "56", "", null, true, true)
        val a = EffectFrame(1, pkg, 7, listOf(field))
        val b = a.copy(seq = 3, nodes = listOf(field.copy(text = "56+")))
        assertTrue(EffectCheck.calculatorFieldChanged(a, 2, b))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, b.copy(seq = 2)))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, b.copy(window = 8)))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, a.copy(seq = 3)))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, b.copy(nodes = b.nodes + field)))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, b.copy(pkg = "other")))
        assertFalse(EffectCheck.calculatorFieldChanged(a, 2, b.copy(nodes = listOf(field.copy(path = listOf(2), text = "56+")))))
    }
}
