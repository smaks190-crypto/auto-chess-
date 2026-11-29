package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudUiProjectionTest {
    @Test fun explicitPublicAvitoLookupDoesNotAuthorizeAnotherApp() {
        val goal = GoalState("Найди на Авито RTX 4060 и сравни два объявления")
        assertTrue(goal.publicAvitoLookup)
        assertTrue(goal.allowsLaunch(CLOUD_AVITO_PACKAGE))
        assertFalse(goal.allowsLaunch("com.android.chrome"))
        assertFalse(GoalState("Объясни, как искать на Авито").publicAvitoLookup)
    }

    private fun search(id: String, label: String = "Поиск", enabled: Boolean = true, editable: Boolean = false) =
        GoalNode("", label, id, description = label, kind = "ImageButton",
            enabled = enabled, clickable = true, editable = editable)

    @Test fun exactPublicSearchControlCanBeProjectedWithoutOtherScreenContent() {
        val hidden = listOf(search("2", "Личный чат"), search("3", enabled = false), search("4", editable = true))
        assertEquals(mapOf("1" to "открыть поиск"), cloudClickRoles("com.avito.android", hidden + search("1")))
        assertTrue(cloudClickRoles("com.avito.android", listOf(search("1"), search("5"))).isEmpty())
        assertTrue(cloudClickRoles("org.telegram.messenger", listOf(search("1"))).isEmpty())
    }

    @Test fun clickableAvitoPlaceholderIsRecognizedWithoutMatchingListingText() {
        val placeholder = search("4", "").copy(hint = "Найти…", kind = "View")
        val listing = search("5", "Найти… похожие товары")
        val field = placeholder.copy(id = "6", editable = true)
        assertEquals(mapOf("4" to "открыть поиск"), cloudClickRoles(CLOUD_AVITO_PACKAGE, listOf(placeholder, listing, field)))
        assertTrue(cloudClickRoles(CLOUD_AVITO_PACKAGE, listOf(listing, field)).isEmpty())
    }

    @Test fun calculatorExposesOnlyKnownEnabledKeysWithTemporaryNumericIds() {
        val calculator = "com.sec.android.app.popupcalculator"
        val key = GoalNode("$calculator:id/calc_keypad_btn_04", "private", id = "9", clickable = true)
        assertEquals(mapOf("9" to "04"), cloudClickRoles(calculator, listOf(key,
            key.copy(id = "10", enabled = false), key.copy(id = "bad"), key.copy(id = "11", resource = "arbitrary"))))
    }

    @Test fun cloudTypingExposesOnlyTheUniqueSearchFieldAsAFixedRole() {
        val field = GoalNode("private resource", "private text", id = "7", hint = "Search", kind = "EditText",
            editable = true, text = "private prior query")
        assertEquals("7" to "ввести поисковый запрос", cloudSearchTypeRole(listOf(field)))
        assertEquals("7" to "ввести поисковый запрос", cloudSearchTypeRole(listOf(field, field.copy(id = "8", enabled = false))))
        assertEquals(null, cloudSearchTypeRole(listOf(field, field.copy(id = "8"))))
        assertEquals(null, cloudSearchTypeRole(listOf(field, field.copy(id = "8", hint = "Message"))))
        assertEquals(null, cloudSearchTypeRole(listOf(field.copy(hint = "", label = "Search", text = "Search"))))
        assertEquals(null, cloudSearchTypeRole(listOf(field.copy(id = "007"))))
    }

    @Test fun cloudTypingRequiresVerbatimBoundedTextFromTheCurrentRequest() {
        val request = "Найди ‘Синий чайник’ (2 л) и сравни результаты."
        assertTrue(cloudSearchTextAllowed(request, "Синий чайник"))
        assertTrue(cloudSearchTextAllowed(request, "2 л"))
        assertFalse(cloudSearchTextAllowed(request, "синий чайник"))
        assertFalse(cloudSearchTextAllowed(request, "иний чай"))
        assertFalse(cloudSearchTextAllowed(request, " Синий чайник"))
        assertFalse(cloudSearchTextAllowed(request, " "))
        assertFalse(cloudSearchTextAllowed("Найди A\nB", "A\nB"))
        assertFalse(cloudSearchTextAllowed("Найди ${"я".repeat(81)}", "я".repeat(81)))
    }
}
