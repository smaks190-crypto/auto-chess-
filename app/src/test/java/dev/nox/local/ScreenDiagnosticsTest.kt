package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ScreenDiagnosticsTest {
    private val bounds = "[0,0][100,200]"
    private val window = WindowGeometry(bounds, bounds, 0, true, true, true)
    private val stable = GeometryReading(GeometryReadCode.OK, window)
    private val missing = GeometryReading(GeometryReadCode.NO_WINDOW_MATCH, rootBounds = bounds)
    private val unstable = GeometryReading(GeometryReadCode.SAMPLES_DIFFER)
    private val identity = ScreenIdentity("test.app", 7, listOf("private button"))

    @Test fun missingTelemetryCannotChangeStrictIdentity() {
        val copy = ScreenIdentity("test.app", 7, listOf("private button"))
        assertEquals(identity, copy)
        assertTrue(compatibleGeometry(missing, stable))
        assertTrue(compatibleGeometry(stable, missing))
        assertTrue(compatibleGeometry(missing, missing))
        assertFalse(compatibleGeometry(stable, unstable))
        assertFalse(compatibleGeometry(unstable, stable))
        assertNotEquals(identity, copy.copy(window = 8))
        assertNotEquals(identity, copy.copy(pkg = "other.app"))
        assertNotEquals(identity, copy.copy(nodes = listOf("different")))
    }
    @Test fun conflictingConcreteGeometryAndRootCannotBeIgnored() {
        val moved = window.copy(rootBounds = "[1,0][101,200]", windowBounds = "[1,0][101,200]")
        val other = GeometryReading(GeometryReadCode.OK, moved)
        assertFalse(compatibleGeometry(stable, other))
        assertTrue(rootsComparable(missing, other))
        assertTrue(rootBoundsChanged(missing, other))
        assertFalse(compatibleGeometry(missing, other))
        assertFalse(compatibleGeometry(missing, GeometryReading(GeometryReadCode.DUPLICATE_WINDOW)))
        assertFalse(compatibleGeometry(stable, GeometryReading(GeometryReadCode.ROOT_CHANGED)))
    }
    @Test fun samplesDistinguishAbsentAndUnstable() {
        assertEquals(missing, combineGeometry(missing, missing))
        assertEquals(stable, combineGeometry(stable, stable))
        assertEquals(GeometryReadCode.SAMPLES_DIFFER, combineGeometry(missing, stable).code)
        assertTrue(combineGeometry(missing, stable).unstable)
        assertEquals(GeometryReadCode.ROOT_CHANGED,
            combineGeometry(stable, GeometryReading(GeometryReadCode.ROOT_CHANGED)).code)
        assertTrue(combineGeometry(stable, GeometryReading(GeometryReadCode.OK, window.copy(focused = false))).unstable)
        assertFalse(missing.toString().contains(bounds))
    }
    @Test fun screenDiffNamesTheActualDifference() {
        assertEquals(ScreenDiffCause.GEOMETRY_ONLY, screenDiffCause(true, true, missing, stable))
        assertEquals(ScreenDiffCause.GEOMETRY_UNSTABLE, screenDiffCause(true, true, missing, unstable))
        assertEquals(ScreenDiffCause.NODES_CHANGED, screenDiffCause(true, false, missing, stable))
        assertEquals(ScreenDiffCause.SCOPE_CHANGED, screenDiffCause(false, true, stable, stable))
        assertEquals(ScreenDiffCause.SAME, screenDiffCause(true, true, missing, missing))
    }
    @Test fun stablePublicationDoesNotRequireOptionalWindowMetadata() {
        val gate = StablePublication<GeometryReading>(::compatibleGeometry)
        assertFalse(gate.accept(missing) { true })
        assertTrue(gate.accept(stable) { true })
        assertFalse(gate.accept(unstable) { error("must not publish unstable") })
        assertFalse(gate.accept(stable) { error("must have two matching reads") })
        assertTrue(gate.accept(stable) { true })
    }
    @Test fun boundedReadOnlyStabilizationSkipsUnstableWithoutDispatch() {
        var clock = 0L
        var reads = 0
        val samples = listOf(unstable, stable, missing)
        val result = stableArithmeticRead({ clock }, { clock += it },
            { samples[reads++] }, { !it.unstable }, skip = { it.unstable }, same = ::compatibleGeometry)
        assertEquals(missing, result)
        assertEquals(3, reads)
        assertEquals(100L, clock)
    }
    @Test fun absentGeometryDoesNotProveTranslation() {
        val a = StabilityNode("1", listOf(0), "button", "",
            NodeIdentity("test.app", "view", "Button", "button", null, bounds, true, true, false, true, false, false),
            NodeSemanticState(false, false, false, false, null))
        val moved = a.copy(identity = a.identity.copy(bounds = "[1,0][101,200]"))
        assertTrue(rigidScreenTranslation(listOf(a), listOf(moved)))
        assertFalse(windowShiftEvidence(listOf(a), listOf(moved), missing.value, stable.value, true).explained)
    }
    @Test fun exactProbeCommandCannotBeModelInstructionOrWildcard() {
        assertEquals("com.example.app", screenProbePackage("diagnose screen com.example.app"))
        assertEquals("dev.nox.procedural", screenProbePackage("диагностика экрана dev.nox.procedural"))
        assertNull(screenProbePackage("diagnose screen *"))
        assertNull(screenProbePackage("diagnose screen com.example.app and click"))
        assertNull(screenProbePackage("read diagnose screen com.example.app"))
        assertNull(screenProbePackage("diagnose screen com/example/app"))
    }
}
