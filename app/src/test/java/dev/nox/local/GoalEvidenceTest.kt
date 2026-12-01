package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class GoalEvidenceTest {
    private val pkg = "example.app"
    private val field = GoalNode("example.app:id/value", "Value", editable = true, text = "42")
    private val criterion = ScreenCriterion.NodeText(resource = field.resource, expected = "42")
    private fun screen(seq: Long = 3, nodes: List<GoalNode> = listOf(field), app: String = pkg) =
        GoalObservation(seq, app, nodes)
    private fun evaluate(o: GoalObservation?, after: Long = 2,
        criteria: List<ScreenCriterion> = listOf(criterion)) =
        PredicateEvaluator.evaluate(o, after, pkg, criteria)

    @Test fun evidenceInvalidatedByMutationAndCannotBeReplayed() {
        val store = EvidenceStore()
        assertTrue(store.record(screen()))
        store.invalidate(4)
        assertNull(store.current())
        assertFalse(store.record(screen(3)))
        assertFalse(store.record(screen(4)))
        assertTrue(store.record(screen(5)))
        assertFalse(store.record(screen(4)))
        assertEquals(5L, store.current()?.seq)
    }

    @Test fun evidenceFreezesCallerOwnedList() {
        val nodes = mutableListOf(field)
        val store = EvidenceStore()
        assertTrue(store.record(screen(nodes = nodes)))
        nodes.clear()
        assertEquals(listOf(field), store.current()?.nodes)
    }

    @Test fun freshUniqueExactTextIsEvidence() {
        assertEquals(PredicateVerdict.SATISFIED, evaluate(screen()))
        assertEquals(PredicateVerdict.CONTRADICTED, evaluate(screen(nodes = listOf(field.copy(text = "420")))))
        assertEquals(PredicateVerdict.CONTRADICTED, evaluate(screen(app = "other.app")))
    }

    @Test fun missingAmbiguousDisabledAndStaleEvidenceAreUnknown() {
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(null))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(2)))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(nodes = emptyList())))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(nodes = listOf(field, field))))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(nodes = listOf(field.copy(enabled = false)))))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(nodes = listOf(field.copy(text = null)))))
    }

    @Test fun criteriaMustBeBoundedAndMeaningful() {
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(), criteria = emptyList()))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(), criteria = listOf(criterion, criterion)))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(), criteria =
            listOf(ScreenCriterion.NodeText(expected = "42"))))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(), criteria =
            listOf(ScreenCriterion.NodeText(resource = "", expected = "42"))))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(), criteria =
            (1..9).map { ScreenCriterion.NodeText(resource = "field"+it, expected = "42") }))
    }

    @Test fun allCriteriaRequiredAndUniqueEditableRoleSupported() {
        val editable = ScreenCriterion.NodeText(editable = true, expected = "42")
        assertEquals(PredicateVerdict.SATISFIED, evaluate(screen(), criteria =
            listOf(ScreenCriterion.Foreground, editable)))
        assertEquals(PredicateVerdict.UNKNOWN, evaluate(screen(nodes = listOf(field,
            field.copy(resource = "another"))), criteria = listOf(editable)))
        assertEquals(PredicateVerdict.CONTRADICTED, evaluate(screen(), criteria =
            listOf(ScreenCriterion.Foreground, editable.copy(expected = "43"))))
    }
}
