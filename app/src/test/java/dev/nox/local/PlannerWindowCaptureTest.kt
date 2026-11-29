package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerWindowCaptureTest {
    private val app = PlannerWindow("example.app", 18, 0, application = true, active = true, focused = true)

    @Test fun captureRequiresExactFocusedApplicationOnPrimaryDisplay() {
        assertTrue(matchesPlannerWindow("example.app", 18, app))
        assertFalse(matchesPlannerWindow("different.app", 18, app))
        assertFalse(matchesPlannerWindow("example.app", 19, app))
        assertFalse(matchesPlannerWindow("example.app", -1, app.copy(id = -1)))
        assertFalse(matchesPlannerWindow("example.app", 18, app.copy(display = 1)))
        assertFalse(matchesPlannerWindow("example.app", 18, app.copy(application = false)))
        assertFalse(matchesPlannerWindow("example.app", 18, app.copy(active = false)))
        assertFalse(matchesPlannerWindow("example.app", 18, app.copy(focused = false)))
    }

    @Test fun projectionContainsOnlyFixedRolesForCurrentCandidates() {
        val offered = mapOf(
            "3" to VisualClickRole.OPEN_SEARCH,
            "8" to VisualClickRole.OPEN_RESULT,
            "81" to VisualClickRole.NAVIGATE,
            "private@example.com" to VisualClickRole.BACK,
            "03" to VisualClickRole.BACK
        )
        assertEquals(mapOf("3" to "открыть поиск", "8" to "открыть результат"),
            safeVisualClickRoles(listOf("3", "8", "private@example.com", "03"), offered))
        assertTrue(safeVisualClickRoles(emptyList(), offered).isEmpty())
    }
}
