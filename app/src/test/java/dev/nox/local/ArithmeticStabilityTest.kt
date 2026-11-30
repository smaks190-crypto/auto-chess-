package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ArithmeticStabilityTest {
    private val pkg = "com.sec.android.app.popupcalculator"
    private val key = "$pkg:id/calc_keypad_btn_"
    private fun node(id: String, label: String) = StabilityNode(id, listOf(id.toInt()), label, "",
        NodeIdentity(pkg, "resource$id", "Button", label, null, "[0,0][100,100]",
            true, true, false, true, false, false))
    private val target = node("1", "5")
    private val other = node("2", "private old")
    @Test fun deltaCountsContentWithoutLoggingLabels() {
        val delta = stabilityDelta(listOf(target, other), listOf(target, node("2", "private new")), true, target)
        assertTrue(delta.sameShape)
        assertTrue(delta.targetUnchanged)
        assertEquals(1, delta.contentChanges)
        assertFalse(delta.toString().contains("private"))
        assertFalse(delta.toString().contains("resource"))
    }
    @Test fun structuralChangeAndScopeChangeRejectRebaseline() {
        val before = listOf(target, other)
        assertFalse(stabilityDelta(before, listOf(target), true, target).sameShape)
        assertFalse(stabilityDelta(before, before, false, target).sameShape)
        val moved = target.copy(identity = target.identity.copy(bounds = "different"))
        val delta = stabilityDelta(before, listOf(moved, other), true, target)
        assertFalse(delta.sameShape)
        assertFalse(delta.targetUnchanged)
    }
    @Test fun duplicateOrChangedTargetRejectsEvenIfShapeMatches() {
        val changed = node("1", "wrong")
        assertFalse(stabilityDelta(listOf(target, other), listOf(changed, other), true, target).targetUnchanged)
        assertFalse(stabilityDelta(listOf(target, other), listOf(target, target), true, target).targetUnchanged)
    }
    @Test fun onlyTwoConsecutiveEqualReadsRecover() {
        var clock = 0L
        var reads = 0
        val frames = listOf("A", "B", "B")
        val stable = stableArithmeticRead({ clock }, { clock += it }, { frames[reads++] }, { true })
        assertEquals("B", stable)
        assertEquals(3, reads)
        assertEquals(100L, clock)
    }
    @Test fun unstableAndUnsafeReadsStopWithoutRetryingMutation() {
        var clock = 0L
        var reads = 0
        assertNull(stableArithmeticRead({ clock }, { clock += it }, { (reads++ % 2).toString() }, { true }))
        assertEquals(4, reads)
        reads = 0
        assertNull(stableArithmeticRead({ clock }, { clock += it }, { reads++; "unsafe" }, { false }))
        assertEquals(1, reads)
    }
    @Test fun deadlineIsSharedAndLateReadCannotRecover() {
        var clock = 0L
        var reads = 0
        val budgets = mutableListOf<Long>()
        assertNull(stableArithmeticRead({ clock }, { clock += it }, { budget ->
            budgets.add(budget); reads++; clock += 300; "A"
        }, { true }))
        assertEquals(2, reads)
        assertEquals(listOf(600L, 250L), budgets)
    }
    @Test fun rebaselineAllowsExactlyOneActualMutationAndRechecksGate() {
        var mutations = 0
        var checks = 0
        var reads = 0
        val result = dispatchWithSingleRebaseline("old", true, {
            reads++; "new"
        }, { checks++ }) { frame, recovered ->
            if (!recovered) throw NodeChanged("SCREEN")
            assertEquals("new", frame)
            assertEquals(1, checks)
            mutations++
            true
        }
        assertTrue(result)
        assertEquals(1, mutations)
        assertEquals(1, reads)
    }
    @Test fun noRecoveryAfterUnknownOrSecondMismatch() {
        var reads = 0
        var attempts = 0
        assertThrows(AgentUiTimeout::class.java) {
            dispatchWithSingleRebaseline("old", true, { reads++; "new" }, {}) { _, _ ->
                attempts++; throw AgentUiTimeout()
            }
        }
        assertEquals(0, reads)
        assertEquals(1, attempts)
        attempts = 0
        assertThrows(NodeChanged::class.java) {
            dispatchWithSingleRebaseline("old", true, { reads++; "new" }, {}) { _, _ ->
                attempts++; throw NodeChanged("SCREEN")
            }
        }
        assertEquals(1, reads)
        assertEquals(2, attempts)
    }
    @Test fun disabledRecoveryOrGateDenialNeverDispatches() {
        var reads = 0
        var mutations = 0
        for (allowed in listOf(false, true)) {
            assertThrows(NodeChanged::class.java) {
                dispatchWithSingleRebaseline("old", allowed, { reads++; "new" },
                    { throw NodeChanged("STOP") }) { _, recovered ->
                    if (!recovered) throw NodeChanged("SCREEN")
                    mutations++
                }
            }
        }
        assertEquals(1, reads)
        assertEquals(0, mutations)
    }
    private fun screen(g: GoalState, text: String, packageName: String = pkg) =
        GoalObservation(g.sequence(), packageName, listOf(
            GoalNode("$pkg:id/calc_edt_formula", text),
            GoalNode(key + "05", "5")))
    @Test fun onlySameExactFormulaAndNextKeyCanBeRevalidated() {
        val goal = GoalState("Open Calculator and calculate 35+12")
        val before = screen(goal, "3")
        assertTrue(goal.sameArithmeticState(before, screen(goal, "3"), key + "05"))
        assertFalse(goal.sameArithmeticState(before, screen(goal, "35"), key + "05"))
        assertFalse(goal.sameArithmeticState(before, screen(goal, "3", "other"), key + "05"))
        assertFalse(goal.sameArithmeticState(before, screen(goal, "3"), key + "03"))
        assertFalse(goal.sameArithmeticState(before, screen(goal, "3 Результат вычисления"), key + "05"))
        assertFalse(goal.sameArithmeticState(before, before, key + "05"))
        goal.mutation()
        assertFalse(goal.sameArithmeticState(before, screen(goal, "3"), key + "05"))
    }
}
