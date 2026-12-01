package dev.nox.local

import dev.nox.program.*
import org.junit.Assert.*
import org.junit.Test

class ProgramExecutorWorldTest {
    private val node = WorldNode("opaque-1", "button", "Next", clickable = true)
    private fun screen(v: Long, id: String = "7", pkg: String = "fixture.app",
        n: WorldNode = node) = ProgramFrame(Snapshot(v, pkg + "/window", listOf(n)), pkg,
        listOf(ProgramBinding(n, id)))

    @Test fun programCallsExistingTypedExecutorWithCurrentVersionAndTarget() {
        var current = screen(0)
        val calls = mutableListOf<AgentDecision.Tool>()
        val w = ProgramExecutorWorld({ action ->
            calls.add(action)
            current = screen(current.snapshot.version + 1)
            ToolOutcome.Ok("screen", current.pkg)
        }, { current }, { it == "fixture.app" })
        val contract = ProgramContract("Navigate to a visible button", emptyMap(),
            setOf(Capability.OBSERVE, Capability.TAP))
        val p = (ProgramCompiler.compile("""(program 1 (find b "button" "Next") (tap b))""",
            contract) as CompileResult.Ready).program
        val r = ProgramRuntime(p, w).execute()
        assertEquals(RunStatus.SEGMENT_COMPLETE, r.status)
        assertEquals(listOf("observe", "observe", "click"), calls.map { it.name })
        assertEquals("7", calls.last().arg)
        assertEquals(2L, calls.last().observationVersion)
        assertEquals(AttemptState.OBSERVED_EFFECT, r.attempts.single().state)
    }

    @Test fun outdatedBindingNeverDispatchesEvenIfIdWasRecycled() {
        var current = screen(1)
        var calls = 0
        val w = ProgramExecutorWorld({ calls++; ToolOutcome.Ok("screen", current.pkg) }, { current }, { true })
        val s = w.observe()
        current = screen(2, n = node.copy(key = "replacement"))
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.TARGET_CHANGED),
            w.dispatch(WorldAction.Tap(BoundTarget(s.version, s.scope, node))))
        assertEquals(1, calls)
    }

    @Test fun matchingVersionButChangedProjectionStillRefuses() {
        var current = screen(1)
        var calls = 0
        val w = ProgramExecutorWorld({ calls++; ToolOutcome.Ok("screen", current.pkg) }, { current }, { true })
        val s = w.observe()
        current = screen(1, id = "8")
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.TARGET_CHANGED),
            w.dispatch(WorldAction.Tap(BoundTarget(s.version, s.scope, node))))
        assertEquals(1, calls)
    }

    @Test fun reportedOkWithoutNewEvidenceLatchesUnknownAndNeverReplays() {
        var calls = 0
        val current = screen(1)
        val w = ProgramExecutorWorld({ calls++; ToolOutcome.Ok("reported", current.pkg) }, { current }, { true })
        val s = w.observe()
        val a = WorldAction.Tap(BoundTarget(s.version, s.scope, node))
        assertEquals(DispatchOutcome.Unknown, w.dispatch(a))
        assertEquals(DispatchOutcome.Unknown, w.dispatch(a))
        assertEquals(2, calls)
    }

    @Test fun allUncertainAndExceptionOutcomesLatchWithoutNewDispatch() {
        for (outcome in listOf(ToolOutcome.Unverified("unknown"), ToolOutcome.Failed("error"),
            ToolOutcome.LaunchRecheck("pending"), ToolOutcome.NeedsUserTap("manual"), null)) {
            var calls = 0
            val w = ProgramExecutorWorld({
                calls++
                if (calls == 1) ToolOutcome.Ok("screen", "fixture.app")
                else outcome ?: error("unknown exception")
            }, { screen(1) }, { true })
            val s = w.observe()
            val a = WorldAction.Tap(BoundTarget(s.version, s.scope, node))
            assertEquals(DispatchOutcome.Unknown, w.dispatch(a))
            assertEquals(DispatchOutcome.Unknown, w.dispatch(a))
            assertEquals(2, calls)
        }
    }

    @Test fun rejectedTypedExecutorOutcomeIsNotReportedAsEffect() {
        val w = ProgramExecutorWorld({ action ->
            if (action.name == "observe") ToolOutcome.Ok("screen", "fixture.app")
            else ToolOutcome.RejectedBeforeAction("private detail", RejectionReason.SCREEN_CHANGED)
        }, { screen(1) }, { true })
        val s = w.observe()
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.TARGET_CHANGED),
            w.dispatch(WorldAction.Tap(BoundTarget(s.version, s.scope, node))))
        assertEquals(DispatchRejection.PERMISSION, ProgramExecutorWorld.mapRejection(RejectionReason.APP_POLICY_BLOCKED))
        assertEquals(DispatchRejection.CONSTRAINT, ProgramExecutorWorld.mapRejection(RejectionReason.GOAL_CONSTRAINT))
    }

    @Test fun launchRequiresDiscoveredPackageAndFreshMatchingForeground() {
        var calls = 0
        var current = screen(1)
        val w = ProgramExecutorWorld({ action ->
            calls++
            assertEquals("launch", action.name)
            current = screen(2, pkg = action.arg)
            ToolOutcome.Ok("screen", current.pkg)
        }, { current }, { it == "fixture.app" })
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.UNAVAILABLE), w.dispatch(WorldAction.Launch("unlisted.app")))
        assertEquals(0, calls)
        assertEquals(DispatchOutcome.ObservedEffect, w.dispatch(WorldAction.Launch("fixture.app")))
        assertEquals(1, calls)
    }

    @Test fun typeAndScrollPreserveVersionAndExplicitContainer() {
        val input = WorldNode("input", "input", "", editable = true)
        val list = WorldNode("list", "list", "", scrollable = true)
        var current = screen(0, n = input)
        val calls = mutableListOf<AgentDecision.Tool>()
        val w = ProgramExecutorWorld({ a ->
            calls.add(a)
            current = screen(current.snapshot.version + 1, n = if (a.name == "type" || current.snapshot.nodes.single() == list) list else input)
            ToolOutcome.Ok("screen", current.pkg)
        }, { current }, { true })
        val s = w.observe()
        assertEquals(DispatchOutcome.ObservedEffect, w.dispatch(WorldAction.Type(BoundTarget(s.version, s.scope, input), "query")))
        val next = w.observe()
        assertEquals(DispatchOutcome.ObservedEffect, w.dispatch(WorldAction.Scroll(BoundTarget(next.version, next.scope, list), Direction.DOWN)))
        assertEquals("query", calls[1].text)
        assertEquals(1L, calls[1].observationVersion)
        assertEquals("down:7", calls[3].arg)
        assertEquals(3L, calls[3].observationVersion)
    }

    @Test fun incompleteOrInvalidProjectionCannotBecomeWorldObservation() {
        for (frame in listOf(null, screen(1).copy(bindings = emptyList()))) {
            val w = ProgramExecutorWorld({ ToolOutcome.Ok("screen", "fixture.app") }, { frame }, { true })
            try { w.observe(); fail("Missing projection accepted") } catch (_: IllegalStateException) {}
        }
    }

    @Test fun userDenialLatchesProgramPortEvenAcrossNewSegments() {
        var calls = 0
        val w = ProgramExecutorWorld({
            calls++
            if (calls == 1) ToolOutcome.Ok("screen", "fixture.app")
            else throw AgentPreDispatchDenied()
        }, { screen(1) }, { true })
        val s = w.observe()
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.PERMISSION),
            w.dispatch(WorldAction.Tap(BoundTarget(s.version, s.scope, node))))
        assertEquals(DispatchOutcome.Rejected(DispatchRejection.PERMISSION), w.dispatch(WorldAction.Launch("fixture.app")))
        try { w.observe(); fail("Denied port still observes") } catch (_: IllegalStateException) {}
        assertEquals(2, calls)
    }

    @Test fun rejectionMetadataIsClosedAndNotDerivedFromScreenText() {
        assertEquals(RejectionReason.SCREEN_CHANGED, RejectionFeedback.nodeChanged("SCREEN"))
        assertEquals(RejectionReason.NODE_CHANGED_OTHER, RejectionFeedback.nodeChanged("private screen data"))
        val outcome = ToolOutcome.RejectedBeforeAction("private screen data", RejectionReason.SCREEN_CHANGED)
        assertTrue(RejectionFeedback.render(outcome).contains("SCREEN_CHANGED"))
        assertFalse(RejectionFeedback.render(outcome).contains("private screen data"))
        val trace = AgentTraceEvent.result("click", outcome, true).json()
        assertTrue(trace.contains("\"reason\":\"SCREEN_CHANGED\""))
        assertFalse(trace.contains("private screen data"))
    }
}
