package dev.nox.program

import org.junit.Assert.*
import org.junit.Test

class ProgramSynthesisTest {
    private fun src(s: String) = s.replace('@', '$')
    private class Fixture : World {
        var version = 0L
        var nodes = listOf(WorldNode("open", "button", "Open", clickable = true))
        var scope = "fixture/window"
        val actions = mutableListOf<WorldAction>()
        var changeOnTap = true
        var tapOutcome: DispatchOutcome = DispatchOutcome.ObservedEffect
        override fun observe() = Snapshot(++version, scope, nodes)
        override fun dispatch(action: WorldAction): DispatchOutcome {
            actions.add(action)
            if (action is WorldAction.Tap) {
                if (changeOnTap && tapOutcome == DispatchOutcome.ObservedEffect)
                    nodes = listOf(WorldNode("body", "text", "actual record"))
                return tapOutcome
            }
            return DispatchOutcome.ObservedEffect
        }
    }
    private val initial = "(program 1 (launch @app) (hole \"inspect\"))"
    private val tap = """(program 1 (find b "button" "Open") (tap b) (hole "inspect"))"""

    @Test fun modelSuppliedSegmentsObserveUnknownScreenAndReadActualValue() {
        val w = Fixture()
        val inputs = mutableListOf<SynthesisInput>()
        val run = ProgramSynthesis("Find record in fixture", "fixture", w, { i ->
            inputs.add(i)
            src(when (i.call) {
                1 -> initial
                2 -> { assertEquals("Open", i.snapshot!!.nodes.single().text); tap }
                else -> {
                    assertEquals("actual record", i.snapshot!!.nodes.single().text)
                    """(program 1 (find n "text") (read n v) (finish @v))"""
                }
            })
        })
        val result = run.run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(3, result.segments)
        assertEquals(listOf("actual record"), result.evidence.map { it.text })
        assertEquals(2, w.actions.size)
        assertEquals(SynthesisFeedbackCode.HOLE, inputs[2].feedback.code)
        assertTrue(inputs[2].fuelLeft < inputs[1].fuelLeft)
        try { run.run(); fail("Task replayed") } catch (_: IllegalStateException) {}
    }

    @Test fun compilerAndPredispatchFaultFeedbackCanRepairWithoutReplayingLaunch() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { i ->
            src(when (i.call) {
                1 -> initial
                2 -> "(program 1 (tap missing) (finish))"
                3 -> {
                    assertEquals(CompileCode.TYPE, i.feedback.compileCode)
                    """(program 1 (find b "button" "Wrong") (tap b) (hole "inspect"))"""
                }
                4 -> {
                    assertEquals(FaultCode.ABSENT, i.feedback.fault!!.code)
                    tap
                }
                else -> """(program 1 (find n "text") (read n v) (finish @v))"""
            })
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(5, result.calls)
        assertEquals(1, w.actions.count { it is WorldAction.Launch })
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
    }

    @Test fun uncertainActionStopsBeforeAnotherInferenceOrDispatch() {
        val w = Fixture().also { it.tapOutcome = DispatchOutcome.Unknown }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(if (it.call == 1) initial else tap) }).run()
        assertEquals(SynthesisEnd.RECONCILE, result.end)
        assertEquals(2, result.calls)
        assertEquals(2, w.actions.size)
    }

    @Test fun deniedActionCannotBeRepairedIntoAnotherClick() {
        val w = Fixture().also { it.tapOutcome = DispatchOutcome.Rejected(DispatchRejection.PERMISSION) }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(if (it.call == 1) initial else tap) }).run()
        assertEquals(SynthesisEnd.DENIED, result.end)
        assertEquals(2, result.calls)
        assertEquals(2, w.actions.size)
    }

    @Test fun sameObservedStateCannotReplayCommittedActionAcrossSegments() {
        val w = Fixture().also { it.changeOnTap = false }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(if (it.call == 1) initial else tap) }, callLimit = 5).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
        assertEquals(DispatchRejection.REPLAY_BLOCKED, result.feedback.fault!!.rejection)
    }

    @Test fun newSegmentCannotRelaunchOrEscapeAppScope() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(initial) }, callLimit = 4).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(1, w.actions.size)
        assertEquals(SynthesisFeedbackCode.SEGMENT_SHAPE, result.feedback.code)
        val foreign = Fixture().also { it.scope = "other/window" }
        val other = ProgramSynthesis("Find record in fixture", "fixture", foreign, { src(initial) }).run()
        assertEquals(SynthesisEnd.PARTIAL, other.end)
        assertEquals(1, other.calls)
        assertEquals(1, foreign.actions.size)
    }

    @Test fun fuelAndCallBudgetsCannotBeResetByHoles() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, {
            src(if (it.call == 1) initial else "(program 1 (hole \"again\"))")
        }, callLimit = 12, fuelLimit = 9).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(9, result.fuelUsed)
        assertTrue(result.calls < 12)
        assertEquals(1, w.actions.size)
    }

    @Test fun explicitFinishIsNotGoalSuccessAndEvidenceIdsSpanSegments() {
        val w = Fixture().also { it.changeOnTap = false }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, {
            src(when (it.call) {
                1 -> initial
                2 -> """(program 1 (find n "button") (read n v) (hole "continue"))"""
                else -> """(program 1 (find n "button") (read n v) (finish @v))"""
            })
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(listOf(1, 2), result.evidence.map { it.id })
        assertEquals(1, w.actions.size)
    }
}
