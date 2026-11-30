package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class StablePublicationTest {
    @Test fun changingGeometryIsNotPublishedUntilStable() {
        val gate = StablePublication<String>()
        var verificationCalls = 0
        fun accept(frame: String?) = gate.accept(frame) { verificationCalls++; true }
        assertFalse(accept("initial"))
        assertFalse(accept("new geometry"))
        assertEquals(0, verificationCalls)
        assertTrue(accept("new geometry"))
        assertEquals(1, verificationCalls)
    }

    @Test fun missingFrameBreaksConsecutiveAgreement() {
        val gate = StablePublication<String>()
        assertFalse(gate.accept("A") { true })
        assertFalse(gate.accept(null) { error("must not verify missing frame") })
        assertFalse(gate.accept("A") { true })
        assertTrue(gate.accept("A") { true })
    }

    @Test fun alternatingFramesNeverCallEffectVerifier() {
        val gate = StablePublication<String>()
        repeat(10) { index ->
            assertFalse(gate.accept(if (index % 2 == 0) "A" else "B") { error("unstable") })
        }
    }

    @Test fun stabilityAloneDoesNotProveExpectedEffect() {
        val gate = StablePublication<String>()
        assertFalse(gate.accept("wrong result") { false })
        assertFalse(gate.accept("wrong result") { false })
        assertFalse(gate.accept("right result") { true })
        assertTrue(gate.accept("right result") { true })
    }

    @Test fun diagnosticSeparatesGeometryAndCapabilityChanges() {
        val identity = NodeIdentity("test.app", "target", "Button", "private", null, "[0,0][100,100]",
            true, true, false, true, false, false)
        val node = StabilityNode("1", listOf(0), "private", "", identity)
        val changed = node.copy(path = listOf(1), identity = identity.copy(bounds = "different", enabled = false))
        val delta = stabilityDelta(listOf(node), listOf(changed), true, node)
        assertEquals(1, delta.pathChanges)
        assertEquals(1, delta.boundsChanges)
        assertEquals(1, delta.capabilityChanges)
        assertEquals(0, delta.resourceChanges)
        assertEquals(0, delta.idChanges)
        assertFalse(delta.sameShape)
        assertFalse(delta.toString().contains("private"))
        assertFalse(delta.toString().contains("different"))
    }
}
