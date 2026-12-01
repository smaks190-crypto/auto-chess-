package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class RecoveryLadderTest {
    private val pkg = "example.app"
    private val observe = AgentDecision.Tool("observe", "")
    private val click = AgentDecision.Tool("click", "1")
    private fun screen(seq: Long, text: String = "Details", id: String = "1") =
        GoalObservation(seq, pkg, listOf(GoalNode("", text, id = id, text = text)))
    private fun ok(version: Long, text: String = "Details") =
        ToolOutcome.Ok("Версия наблюдения: " + version + "\n" + text, pkg)

    @Test fun changingVersionAndTemporaryIdAreNotProgress() {
        val ladder = RecoveryLadder()
        ladder.record(observe, ok(1), screen(1))
        ladder.record(observe.copy(plan = TaskPlan(listOf("try again"), 0)), ok(2), screen(2, id = "17"))
        assertEquals(2, ladder.readCount)
        assertTrue(ladder.hint!!.contains("не дало новых данных"))
        ladder.record(observe, ok(3), screen(3))
        assertEquals(3, ladder.readCount)
    }

    @Test fun versionHeaderFallbackIgnoresOnlyGeneratedLeadingHeader() {
        val ladder = RecoveryLadder()
        ladder.record(observe, ok(1), null)
        ladder.record(observe, ok(2), null)
        assertEquals(2, ladder.readCount)
        assertEquals("Details\nВерсия наблюдения: 7",
            RecoveryLadder.stableReadText("Версия наблюдения: 1\nDetails\nВерсия наблюдения: 7"))
        assertEquals("Details", RecoveryLadder.stableReadText("Details"))
    }

    @Test fun onlyObservedChangedScreenAfterActionResetsReadCounts() {
        val ladder = RecoveryLadder()
        ladder.record(observe, ok(1), screen(1))
        ladder.record(observe, ok(2), screen(2))
        ladder.record(click, ok(3), screen(3))
        ladder.record(observe, ok(4), screen(4))
        assertEquals(3, ladder.readCount)
        ladder.record(click, ToolOutcome.Ok("effect reported"), null)
        ladder.record(observe, ok(5), screen(5))
        assertEquals(4, ladder.readCount)
        ladder.record(click, ok(6, "Other"), screen(6, "Other"))
        ladder.record(observe, ok(7, "Other"), screen(7, "Other"))
        assertEquals(1, ladder.readCount)
        assertNull(ladder.hint)
    }

    @Test fun alternatingReadsAndReplansDoNotErasePreviousRead() {
        val ladder = RecoveryLadder()
        ladder.record(observe, ok(1), screen(1))
        ladder.record(observe, ok(2, "Other"), screen(2, "Other"))
        ladder.record(observe, ok(3), screen(3))
        assertEquals(2, ladder.readCount)
    }

    @Test fun onlyPositiveTaskStableRejectionBlocksLaunch() {
        val ladder = RecoveryLadder()
        val launch = AgentDecision.Tool("launch", pkg)
        for (outcome in listOf(
            ToolOutcome.RejectedBeforeAction("missing", RejectionReason.APP_NOT_DISCOVERED),
            ToolOutcome.RejectedBeforeAction("label", RejectionReason.APP_LABEL_MISMATCH),
            ToolOutcome.RejectedBeforeAction("unclassified"),
            ToolOutcome.Failed("error"),
            ToolOutcome.Unverified("unknown"))) {
            ladder.record(launch, outcome, null)
            assertNull(ladder.blockedLaunch(launch))
        }
        ladder.record(launch, ToolOutcome.RejectedBeforeAction("wrong", RejectionReason.WRONG_GOAL_APP), null)
        assertEquals(RejectionReason.WRONG_GOAL_APP, ladder.blockedLaunch(launch.copy(plan = TaskPlan(listOf("new"), 0))))
        assertNull(ladder.blockedLaunch(launch.copy(arg = "other.app")))
        assertNull(ladder.blockedLaunch(click))
    }

    @Test fun productionLikeVersionedReadCycleStopsAndOffersAlternative() {
        val events = mutableListOf<AgentTraceEvent>()
        val prompts = mutableListOf<String>()
        var calls = 0
        val request = "Unfamiliar task"
        val core = AgentCore(decide = { prompt ->
            prompts += prompt
            observe.copy(plan = TaskPlan(listOf("inspect " + calls), 0))
        }, execute = { error("legacy") }, cancelled = { false },
            goal = GoalState(request), workingMemory = true, diagnostic = { events += it },
            executeTyped = { calls++; ok(calls.toLong()) },
            subgoalObservation = { screen(calls.toLong()) })
        core.run(request, "")
        assertEquals(3, calls)
        assertTrue(prompts[2].contains("Повторное наблюдение не дало новых данных"))
        assertTrue(events.contains(AgentTraceEvent.Recovery(RecoveryEvent.READ_STAGNATION)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.READ_ONLY_CYCLE), events.last())
    }

    @Test fun blockedLaunchNeverReachesExecutorAndAlternativeCanBeChosen() {
        val events = mutableListOf<AgentTraceEvent>()
        val attempted = mutableListOf<String>()
        var decisions = 0
        val request = "Unfamiliar task"
        val core = AgentCore(decide = { prompt ->
            decisions++
            when (decisions) {
                1, 2 -> AgentDecision.Tool("launch", pkg)
                else -> {
                    assertTrue(prompt.contains("Повтор запрещён"))
                    AgentDecision.Tool("launch", "other.app")
                }
            }
        }, execute = { error("legacy") }, cancelled = { false }, goal = GoalState(request),
            workingMemory = true, diagnostic = { events += it }, executeTyped = {
                attempted += it.arg
                if (it.arg == pkg) ToolOutcome.RejectedBeforeAction("wrong", RejectionReason.WRONG_GOAL_APP)
                else ToolOutcome.Unverified("unknown")
            })
        assertEquals("unknown", core.run(request, ""))
        assertEquals(listOf(pkg, "other.app"), attempted)
        assertTrue(events.contains(AgentTraceEvent.Recovery(RecoveryEvent.BLOCKED_PREVIOUS_LAUNCH)))
        assertEquals(AgentTraceEvent.Stop(AgentStop.ACTION_UNVERIFIED), events.last())
    }

    @Test fun unknownMutationStillStopsWithoutRecoveryOrReplay() {
        var calls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(decide = { click }, execute = { error("legacy") },
            cancelled = { false }, goal = GoalState("Unfamiliar task"), workingMemory = true,
            diagnostic = { events += it }, executeTyped = { calls++; ToolOutcome.Unverified("unknown") })
        assertEquals("unknown", core.run("Unfamiliar task", ""))
        assertEquals(1, calls)
        assertFalse(events.any { it is AgentTraceEvent.Recovery })
        assertEquals(AgentTraceEvent.Stop(AgentStop.ACTION_UNVERIFIED), events.last())
    }

    @Test fun recoveryTraceHasNoScreenOrArgumentData() {
        assertEquals("""{"ev":"recovery","code":"READ_STAGNATION"}""",
            AgentTraceEvent.Recovery(RecoveryEvent.READ_STAGNATION).json())
    }
}
