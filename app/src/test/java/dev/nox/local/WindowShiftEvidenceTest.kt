package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class WindowShiftEvidenceTest {
    private val state = NodeSemanticState(false, false, false, false, "private state")
    private fun node(bounds: String, state: NodeSemanticState? = this.state, text: String = "private") =
        StabilityNode("1", listOf(0), text, "", NodeIdentity("test.app", "view1", "Button",
            text, null, bounds, true, true, false, true, false, false), state)
    private val old = listOf(node("[10,20][30,40]"))
    private val moved = listOf(node("[15,27][35,47]"))
    private val a = WindowGeometry("[0,0][100,200]", "[0,0][100,200]", 0, true, true, true)
    private val b = a.copy(rootBounds = "[5,7][105,207]", windowBounds = "[5,7][105,207]")
    private fun proof(new: WindowGeometry? = b, nodes: List<StabilityNode> = moved,
        sameScope: Boolean = true) = windowShiftEvidence(old, nodes, a, new, sameScope)

    @Test fun onlyMatchingWindowRootAndNodeTranslationIsExplained() {
        val evidence = proof()
        assertTrue(evidence.explained)
        assertTrue(evidence.rootMatchesWindow)
        assertFalse(proof(a).explained)
        assertFalse(proof(b.copy(rootBounds = a.rootBounds)).explained)
        assertFalse(proof(b.copy(windowBounds = a.windowBounds)).explained)
        assertFalse(proof(b.copy(windowBounds = "[6,7][106,207]")).explained)
        assertFalse(proof(nodes = listOf(node("[16,27][36,47]"))).explained)
        assertFalse(evidence.toString().contains("[5,7]"))
        assertFalse(evidence.toString().contains("private"))
    }
    @Test fun unknownUnfocusedOrDifferentDisplayCannotExplainMovement() {
        assertFalse(proof(null).geometryAvailable)
        assertFalse(proof(null).explained)
        assertFalse(proof(b.copy(displayId = 1)).explained)
        assertFalse(proof(b.copy(active = false)).explained)
        assertFalse(proof(b.copy(focused = false)).explained)
        assertFalse(proof(b.copy(application = false)).explained)
        assertFalse(proof(sameScope = false).explained)
    }
    @Test fun contentAndStateMustBeKnownAndUnchangedEvenWhenBoundsMove() {
        assertFalse(proof(nodes = listOf(node("[15,27][35,47]", null))).explained)
        assertFalse(proof(nodes = listOf(node("[15,27][35,47]", state.copy(selected = true)))).explained)
        assertFalse(proof(nodes = listOf(node("[15,27][35,47]", text = "other"))).explained)
        val delta = stabilityDelta(old, listOf(node("[15,27][35,47]", text = "other")), true, old.first())
        assertEquals(1, delta.textChanges)
        assertEquals(1, delta.contentChanges)
    }
    @Test fun geometryEventSurvivesPersistentJournalWithoutPrivateValues() {
        val delta = stabilityDelta(old, moved, true, old.first())
        val event = AgentTraceEvent.GeometryMismatch(delta, proof(), false)
        val file = java.io.File.createTempFile("geometry-test", ".jsonl")
        try {
            val journal = AgentTraceJournal(file)
            val session = TraceSession(42, TraceModel(TraceProvider.NONE, null, TraceBackend.NONE), 1)
            journal.append(session, event, 100, 50)
            val report = journal.snapshot()
            val json = org.json.JSONObject(report)
            assertEquals("geometry_mismatch", json.getString("ev"))
            assertTrue(json.getBoolean("explained"))
            assertEquals(1, json.getInt("boundsChanges"))
            assertEquals(42L, json.getLong("task"))
            assertFalse(report.contains("private"))
            assertFalse(report.contains("[10,20]"))
            assertFalse(report.contains("test.app"))
            assertFalse(report.contains("view1"))
            assertFalse(report.contains("stateDescription"))
        } finally { file.delete() }
    }
    @Test fun resizeAndInvalidGeometryAreNotProof() {
        assertFalse(proof(b.copy(windowBounds = "[5,7][106,207]")).explained)
        assertFalse(proof(b.copy(rootBounds = "bad")).explained)
    }
}
