package dev.nox.local

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class RecoveryPolicyTest {
    private val bounds = "[0,0][100,200]"
    private val window = WindowGeometry(bounds, bounds, 0, true, true, true)
    private val movedWindow = window.copy(rootBounds = "[1,2][101,202]", windowBounds = "[1,2][101,202]")
    private val known = GeometryReading(GeometryReadCode.OK, window)
    private val missing = GeometryReading(GeometryReadCode.NO_WINDOW_MATCH, rootBounds = bounds)
    private val moved = GeometryReading(GeometryReadCode.OK, movedWindow)
    private val node = StabilityNode("1", listOf(0), "button", "",
        NodeIdentity("test.app", "view", "Button", "button", null, "[10,20][30,40]",
            true, true, false, true, false, false), NodeSemanticState(false, false, false, false, null))
    private val translated = node.copy(identity = node.identity.copy(bounds = "[11,22][31,42]"))
    private val original = ScreenIdentity("test.app", 7, listOf(node))
    private fun allowed(candidate: StabilityNode, geometry: GeometryReading,
        valid: Boolean = true, scope: Int = 7): Boolean {
        val after = ScreenIdentity("test.app", scope, listOf(candidate))
        return arithmeticRecoveryMatch(original, after, known, geometry, node, candidate, valid) {
            windowShiftEvidence(original.nodes, after.nodes, known.value, geometry.value,
                original.pkg == after.pkg && original.window == after.window).explained
        }
    }

    @Test fun exactIdentityCanMatchWithoutOptionalWindowMetadata() {
        assertTrue(exactScreenMatch(original, original, known, missing))
        assertTrue(allowed(node, missing))
        assertFalse(allowed(node, known, valid = false))
        assertFalse(allowed(node, known, scope = 8))
        assertFalse(allowed(node.copy(label = "changed"), missing))
        assertFalse(allowed(node, moved))
    }

    @Test fun relocationRequiresAllPositiveEvidence() {
        assertTrue(allowed(translated, moved))
        assertFalse(allowed(translated, missing))
        assertFalse(allowed(translated, known))
        assertFalse(allowed(translated, moved, scope = 8))
        assertFalse(allowed(translated, moved, valid = false))
        assertFalse(allowed(translated.copy(hint = "changed"), moved))
        assertFalse(allowed(translated, GeometryReading(GeometryReadCode.SAMPLES_DIFFER)))
    }

    @Test fun finalLiveReadingMustStillAgree() {
        assertTrue(recoveredGeometryMatches(true, known, missing))
        assertFalse(recoveredGeometryMatches(true, known, moved))
        assertTrue(recoveredGeometryMatches(false, moved, moved))
        assertFalse(recoveredGeometryMatches(false, moved, missing))
        assertFalse(recoveredGeometryMatches(false, moved, known))
    }

    @Test fun maskSeparatesKnownChangesFromMissingValues() {
        assertEquals(0, GeometryFieldMask.changes(known, known))
        assertEquals(GeometryFieldMask.ROOT_BOUNDS or GeometryFieldMask.WINDOW_BOUNDS,
            GeometryFieldMask.changes(known, moved))
        assertEquals(GeometryFieldMask.CODE or GeometryFieldMask.WINDOW_AVAILABILITY,
            GeometryFieldMask.changes(known, missing))
        assertEquals(GeometryFieldMask.ACTIVE or GeometryFieldMask.FOCUSED or GeometryFieldMask.APPLICATION or
            GeometryFieldMask.DISPLAY, GeometryFieldMask.changes(known,
            GeometryReading(GeometryReadCode.OK, window.copy(active = false, focused = false,
                application = false, displayId = 1))))
    }

    @Test fun compatibleTelemetryAndProbeCompletionAreNotAgentFailuresOrSuccesses() {
        val delta = stabilityDelta(original.nodes, original.nodes, true, node)
        val evidence = windowShiftEvidence(original.nodes, original.nodes, known.value, missing.value, true)
        val event = AgentTraceEvent.GeometryMismatch(delta, evidence, false, snapshotCompatible = true)
        assertEquals("geometry_compatible_change", JSONObject(event.json()).getString("ev"))
        assertEquals("PROBE_COMPLETE", JSONObject(AgentTraceEvent.Stop(AgentStop.PROBE_COMPLETE).json()).getString("code"))
        val sample = ProbeSample(100, 5, 1, GeometryReadCode.OK, ScreenDiffCause.NODES_CHANGED,
            ScreenDiffCause.NODES_CHANGED, 1, 0, true, true, 20, true, true)
        val row = JSONObject(AgentTraceEvent.ScreenProbe(ScreenProbeReport(listOf(sample), ProbeEnd.READ_FAILED)).json())
            .getJSONArray("samples").getJSONObject(0)
        assertEquals(20, row.getInt("geometryChangeMask"))
        assertTrue(row.getBoolean("rigidTranslation"))
        assertTrue(row.getBoolean("windowExplained"))
        assertFalse(row.has("bounds"))
    }
}
