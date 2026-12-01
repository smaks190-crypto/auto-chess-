package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class RigidScreenTranslationTest {
    private fun node(id: String, bounds: String, label: String = "secret$id") =
        StabilityNode(id, listOf(id.toInt()), label, "",
            NodeIdentity("test.app", "view$id", "Button", label, null, bounds,
                true, true, false, true, false, false))
    private val before = listOf(node("1", "[0,0][100,100]"), node("2", "[100,200][200,300]"))
    private val moved = listOf(node("1", "[5,-8][105,92]"), node("2", "[105,192][205,292]"))

    @Test fun identicalWholeWindowTranslationIsAdmissibleEvidence() {
        assertTrue(rigidScreenTranslation(before, moved))
        val delta = stabilityDelta(before, moved, true, before.first())
        assertTrue(delta.rigidTranslation)
        assertFalse(delta.sameShape)
        assertFalse(delta.targetUnchanged)
        assertFalse(delta.toString().contains("secret"))
        assertFalse(delta.toString().contains("[5,-8]"))
    }
    @Test fun scopeAndMembershipMustMatch() {
        assertFalse(stabilityDelta(before, moved, false, before.first()).rigidTranslation)
        assertFalse(rigidScreenTranslation(before, moved.take(1)))
        assertFalse(rigidScreenTranslation(before, moved.reversed()))
        assertFalse(rigidScreenTranslation(emptyList(), emptyList()))
        assertFalse(rigidScreenTranslation(before, before))
    }
    @Test fun independentMovementOrResizingIsNotTranslation() {
        assertFalse(rigidScreenTranslation(before, listOf(moved.first(), before.last())))
        assertFalse(rigidScreenTranslation(before, listOf(moved.first(), node("2", "[105,192][206,292]"))))
    }
    @Test fun semanticOrCapabilityChangeIsNotTranslation() {
        assertFalse(rigidScreenTranslation(before, listOf(node("1", "[5,-8][105,92]", "wrong"), moved.last())))
        val disabled = moved.first().copy(identity = moved.first().identity.copy(enabled = false))
        assertFalse(rigidScreenTranslation(before, listOf(disabled, moved.last())))
        assertFalse(rigidScreenTranslation(before, listOf(moved.first().copy(path = listOf(9)), moved.last())))
    }
    @Test fun invalidBoundsAreNotProof() {
        for (bounds in listOf("invalid", "[0,0][0,0]", "[2147483648,0][2147483649,100]")) {
            assertFalse(rigidScreenTranslation(before, listOf(node("1", bounds), moved.last())))
        }
    }
    @Test fun finalNodeCheckUsesFreshBoundsNotOldBounds() {
        val fresh = moved.first().identity
        assertEquals("BOUNDS", before.first().identity.mismatch(fresh))
        var dispatches = 0
        withVerifiedNode(fresh, fresh) { dispatches++ }
        assertThrows(NodeChanged::class.java) {
            withVerifiedNode(fresh, before.first().identity) { dispatches++ }
        }
        assertEquals(1, dispatches)
    }
}
