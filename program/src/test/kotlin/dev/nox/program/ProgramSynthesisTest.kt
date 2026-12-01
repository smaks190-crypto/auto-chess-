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
        var launchOutcome: DispatchOutcome = DispatchOutcome.ObservedEffect
        var failObserve = false
        override fun observe(): Snapshot {
            if (failObserve) error("observation unavailable")
            return Snapshot(++version, scope, nodes)
        }
        override fun dispatch(action: WorldAction): DispatchOutcome {
            actions.add(action)
            if (action is WorldAction.Launch) return launchOutcome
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
                1 -> { assertEquals("Open", i.snapshot!!.nodes.single().text)
                    assertEquals(0, i.effects.single().segment)
                    tap }
                else -> {
                    assertEquals("actual record", i.snapshot!!.nodes.single().text)
                    """(program 1 (find n "text") (read n v) (finish @v))"""
                }
            })
        })
        val result = run.run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(2, result.segments)
        assertEquals(listOf("actual record"), result.evidence.map { it.text })
        assertEquals(2, w.actions.size)
        assertEquals(SynthesisFeedbackCode.HOLE, inputs[1].feedback.code)
        assertTrue(inputs[1].fuelLeft < inputs[0].fuelLeft)
        try { run.run(); fail("Task replayed") } catch (_: IllegalStateException) {}
    }

    @Test fun compilerAndPredispatchFaultFeedbackCanRepairWithoutReplayingLaunch() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { i ->
            src(when (i.call) {
                1 -> "(program 1 (tap missing) (finish))"
                2 -> {
                    assertEquals(CompileCode.TYPE, i.feedback.compileCode)
                    """(program 1 (find b "button" "Wrong") (tap b) (hole "inspect"))"""
                }
                3 -> {
                    assertEquals(FaultCode.ABSENT, i.feedback.fault!!.code)
                    tap
                }
                else -> """(program 1 (find n "text") (read n v) (finish @v))"""
            })
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(4, result.calls)
        assertEquals(1, w.actions.count { it is WorldAction.Launch })
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
    }

    @Test fun uncertainActionStopsBeforeAnotherInferenceOrDispatch() {
        val w = Fixture().also { it.tapOutcome = DispatchOutcome.Unknown }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(tap) }).run()
        assertEquals(SynthesisEnd.RECONCILE, result.end)
        assertEquals(1, result.calls)
        assertEquals(2, w.actions.size)
    }

    @Test fun deniedActionCannotBeRepairedIntoAnotherClick() {
        val w = Fixture().also { it.tapOutcome = DispatchOutcome.Rejected(DispatchRejection.PERMISSION) }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(tap) }).run()
        assertEquals(SynthesisEnd.DENIED, result.end)
        assertEquals(1, result.calls)
        assertEquals(2, w.actions.size)
    }

    @Test fun sameObservedStateCannotReplayCommittedActionAcrossSegments() {
        val w = Fixture().also { it.changeOnTap = false }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { src(tap) }, callLimit = 5).run()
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
        assertEquals(SynthesisFeedbackCode.COMPILE_ERROR, result.feedback.code)
        val foreign = Fixture().also { it.scope = "other/window" }
        val other = ProgramSynthesis("Find record in fixture", "fixture", foreign, { src(initial) }).run()
        assertEquals(SynthesisEnd.PARTIAL, other.end)
        assertEquals(0, other.calls)
        assertEquals(1, foreign.actions.size)
    }

    @Test fun fuelAndCallBudgetsCannotBeResetByHoles() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, {
            src("(program 1 (hole \"again\"))")
        }, callLimit = 12, fuelLimit = 9).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(9, result.fuelUsed)
        assertTrue(result.calls < 12)
        assertEquals(1, w.actions.size)
    }

    @Test fun hostBootstrapUnknownOrDeniedNeverInvokesModelOrRetries() {
        for ((outcome, end) in listOf(
            DispatchOutcome.Unknown to SynthesisEnd.RECONCILE,
            DispatchOutcome.Rejected(DispatchRejection.PERMISSION) to SynthesisEnd.DENIED,
            DispatchOutcome.Rejected(DispatchRejection.CONSTRAINT) to SynthesisEnd.PARTIAL)) {
            val w = Fixture().also { it.launchOutcome = outcome }
            val result = ProgramSynthesis("Find record in fixture", "fixture", w,
                { error("must not invoke model") }).run()
            assertEquals(end, result.end)
            assertEquals(0, result.calls)
            assertEquals(0, result.segments)
            assertEquals(1, w.actions.size)
            assertEquals(0L, w.version)
        }
    }

    @Test fun bootstrapRequiresObservationAndFuelBeforeSynthesis() {
        val w = Fixture().also { it.failObserve = true }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { error("must not invoke model") }).run()
        assertEquals(0, result.calls)
        assertEquals(FaultCode.OBSERVATION_FAILED, result.feedback.fault!!.code)
        assertEquals(1, w.actions.size)
        val low = Fixture()
        val stopped = ProgramSynthesis("Find record in fixture", "fixture", low,
            { error("must not invoke model") }, fuelLimit = 1).run()
        assertEquals(FaultCode.FUEL, stopped.feedback.fault!!.code)
        assertTrue(low.actions.isEmpty())
    }

    @Test fun singleFencedProgramCompilesAndRecordsFormatWithoutSource() {
        val w = Fixture()
        val reports = mutableListOf<ProgramCompileReport>()
        val source = "```lisp\n" + tap + "\n```"
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { i -> if (i.call == 1) source else src("""(program 1 (find n "text") (read n v) (finish @v))""") },
            onCompile = { reports.add(it) }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(ProgramSourceFormat.FENCED, reports.first().format)
        assertEquals(ProgramCompileStatus.ACCEPTED, reports.first().status)
        assertEquals(2, w.actions.size)
    }

    @Test fun proseMultipleFencesAndUnclosedFenceNeverExecuteModelActions() {
        for (invalid in listOf("Here is the program:\n" + tap,
            "```lisp\n" + tap + "\n```\nextra",
            "```lisp\n" + tap + "\n```\n```lisp\n" + tap + "\n```",
            "```lisp\n" + tap, "```python\n" + tap + "\n```",
            tap + " " + tap)) {
            val w = Fixture()
            val reports = mutableListOf<ProgramCompileReport>()
            val result = ProgramSynthesis("Find record in fixture", "fixture", w,
                { invalid }, onCompile = { reports.add(it) }).run()
            assertEquals(SynthesisEnd.PARTIAL, result.end)
            assertEquals(0, result.segments)
            assertEquals(3, reports.size)
            assertTrue(reports.all { it.status == ProgramCompileStatus.REJECTED })
            assertEquals(1, w.actions.size)
        }
    }

    @Test fun syntaxRepairReceivesTypedCauseAndCorrectOperatorForm() {
        val w = Fixture()
        val reports = mutableListOf<ProgramCompileReport>()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            when (input.call) {
                1 -> "(program 1 (find b))"
                2 -> {
                    assertEquals(SyntaxIssue.ARGUMENT_COUNT, input.feedback.syntax)
                    assertEquals(SyntaxOperator.FIND, input.feedback.operator)
                    assertEquals(1, w.actions.size) // only the host launch
                    tap
                }
                else -> src("""(program 1 (find n "text") (read n v) (finish @v))""")
            }
        }, onCompile = { reports.add(it) }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(SyntaxIssue.ARGUMENT_COUNT, reports.first().syntax)
        assertEquals(SyntaxOperator.FIND, reports.first().operator)
        assertEquals(2, w.actions.size)
        assertEquals("actual record", result.evidence.single().text)
    }

    @Test fun destinationFreeReadCanFinishLaterSegmentWithActualEvidence() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            if (input.call == 1) """(program 1 (find b "button" "Open") (tap b))"""
            else """(program 1 (find h "text" "actual record") (read h) (finish))"""
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(2, result.segments)
        assertEquals("actual record", result.evidence.single().text)
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
    }

    @Test fun naturalSegmentEndObservesNewScreenAndContinuesWithoutReplay() {
        val w = Fixture()
        val inputs = mutableListOf<SynthesisInput>()
        val reports = mutableListOf<ProgramCompileReport>()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            inputs.add(input)
            when (input.call) {
                1 -> """(program 1 (find b "button" "Open") (tap b))"""
                else -> {
                    assertEquals(SynthesisFeedbackCode.EXHAUSTED_SEGMENT, input.feedback.code)
                    assertEquals("actual record", input.snapshot!!.nodes.single().text)
                    assertEquals(2, input.effects.size)
                    assertTrue(input.fuelLeft < inputs.first().fuelLeft)
                    src("""(program 1 (find n "text" "actual record") (read n v) (finish @v))""")
                }
            }
        }, onCompile = { reports.add(it) }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(2, result.segments)
        assertTrue(reports.all { it.status == ProgramCompileStatus.ACCEPTED })
        assertEquals(listOf("actual record"), result.evidence.map { it.text })
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
    }

    @Test fun committedActionThenAbsentCanRecoverUsingNaturalEnd() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            when (input.call) {
                1 -> """(program 1 (find b "button" "Open") (tap b) (find x "text" "guessed label"))"""
                2 -> {
                    assertEquals(FaultCode.ABSENT, input.feedback.fault!!.code)
                    assertEquals("actual record", input.snapshot!!.nodes.single().text)
                    """(program 1 (find n "text" "actual record") (read n v))"""
                }
                else -> {
                    assertEquals(SynthesisFeedbackCode.EXHAUSTED_SEGMENT, input.feedback.code)
                    assertEquals("actual record", input.evidence.single().text)
                    "(program 1 (finish))"
                }
            }
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(3, result.segments)
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
        assertEquals("actual record", result.evidence.single().text)
    }

    @Test fun confirmedActionResetsRepairStreakEvenWhenLaterStatementFails() {
        val w = Fixture()
        val reports = mutableListOf<ProgramCompileReport>()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            when (input.call) {
                1 -> "(program 1 (find b))"
                2 -> """(program 1 (find b "button" "Open") (tap b) (find x "text" "guessed label"))"""
                3 -> {
                    assertEquals(FaultCode.ABSENT, input.feedback.fault!!.code)
                    assertEquals("actual record", input.snapshot!!.nodes.single().text)
                    "I found a record"
                }
                4 -> {
                    assertEquals(ProgramSourceFormat.OTHER, input.feedback.sourceFormat)
                    assertEquals("actual record", input.snapshot!!.nodes.single().text)
                    src("""(program 1 (find n "text" "actual record") (read n v) (finish @v))""")
                }
                else -> error("unexpected inference")
            }
        }, onCompile = { reports.add(it) }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(4, result.calls)
        assertEquals(listOf(ProgramCompileStatus.REJECTED, ProgramCompileStatus.ACCEPTED,
            ProgramCompileStatus.REJECTED, ProgramCompileStatus.ACCEPTED), reports.map { it.status })
        assertEquals("actual record", result.evidence.single().text)
        assertEquals(1, w.actions.count { it is WorldAction.Tap })
    }

    @Test fun repairFailuresWithoutConfirmedProgressStillStopAtThree() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, { input ->
            when (input.call) {
                1 -> "(program 1 (find b))"
                2 -> """(program 1 (find b "button" "Absent") (tap b))"""
                else -> "I found nothing"
            }
        }).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(3, result.calls)
        assertEquals(1, w.actions.size) // host launch only
        assertTrue(result.evidence.isEmpty())
    }

    @Test fun implicitYieldNeverRetriesUncertainOrDeniedAction() {
        for ((outcome, end) in listOf(
            DispatchOutcome.Unknown to SynthesisEnd.RECONCILE,
            DispatchOutcome.Rejected(DispatchRejection.PERMISSION) to SynthesisEnd.DENIED)) {
            val w = Fixture().also { it.tapOutcome = outcome }
            val result = ProgramSynthesis("Find record in fixture", "fixture", w,
                { """(program 1 (find b "button" "Open") (tap b))""" }).run()
            assertEquals(end, result.end)
            assertEquals(1, result.calls)
            assertEquals(1, w.actions.count { it is WorldAction.Tap })
            assertEquals(3L, w.version) // bootstrap, find, target; no implicit observation
        }
    }

    @Test fun naturalEndRespectsGlobalBudgetAndDoesNotCertifyGoal() {
        val w = Fixture()
        val result = ProgramSynthesis("Find record in fixture", "fixture", w,
            { "(program 1 (observe))" }, callLimit = 12, fuelLimit = 8).run()
        assertEquals(SynthesisEnd.PARTIAL, result.end)
        assertEquals(8, result.fuelUsed)
        assertEquals(2, result.calls)
        assertEquals(1, w.actions.size)
        assertEquals(SynthesisFeedbackCode.EXHAUSTED_SEGMENT, result.feedback.code)
        val capped = ProgramSynthesis("Find record in fixture", "fixture", Fixture(),
            { "(program 1 (observe))" }, callLimit = 1).run()
        assertEquals(SynthesisEnd.PARTIAL, capped.end)
        assertEquals(1, capped.calls)
        assertEquals(4, capped.fuelUsed)
    }

    @Test fun explicitFinishIsNotGoalSuccessAndEvidenceIdsSpanSegments() {
        val w = Fixture().also { it.changeOnTap = false }
        val result = ProgramSynthesis("Find record in fixture", "fixture", w, {
            src(when (it.call) {
                1 -> """(program 1 (find n "button") (read n v) (hole "continue"))"""
                else -> """(program 1 (find n "button") (read n v) (finish @v))"""
            })
        }).run()
        assertEquals(SynthesisEnd.FINISH_REQUESTED, result.end)
        assertEquals(listOf(1, 2), result.evidence.map { it.id })
        assertEquals(1, w.actions.size)
    }
}
