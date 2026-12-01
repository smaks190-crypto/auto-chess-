package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ProgramAppBindingTest {
    private val inventory = mapOf("com.sec.android.app.popupcalculator" to "Калькулятор",
        "com.avito.android" to "Авито", "fixture.notes" to "Foo Notes",
        "fixture.gallery" to "Gallery")
    @Test fun explicitCompoundRequestsBindWithoutAppSpecificWorkflows() {
        assertEquals("com.sec.android.app.popupcalculator", ProgramAppBinding.select(
            "Solve 7(3x-5)-4(x+6)=94 using Calculator, including intermediate steps and verification by substitution.", inventory))
        assertEquals("com.avito.android", ProgramAppBinding.select(
            "Open Avito and find RTX 4060 under 30000 RUB. Compare three listings and report titles and prices.", inventory))
        assertEquals("fixture.notes", ProgramAppBinding.select("Open Foo Notes and read Budget", inventory))
        assertEquals("fixture.notes", ProgramAppBinding.select("Найди заметку в приложении Foo Notes", inventory))
    }
    @Test fun matchingUsesFullInventoryRatherThanFirst80Labels() {
        val many = (1..130).associate { "fixture.other" + it to "AAA " + it } + inventory
        val truncated = many.entries.sortedBy { it.value }.take(80).associate { it.key to it.value }
        val request = "Solve 7(3x-5)-4(x+6)=94 using Calculator, including intermediate steps and verification by substitution."
        assertNull(ProgramAppBinding.select(request, truncated))
        assertEquals(ProgramBindingCode.BOUND, ProgramAppBinding.resolve(request, many).code)
        assertEquals("com.sec.android.app.popupcalculator", ProgramAppBinding.select(request, many))
        assertEquals(ProgramBindingCode.AMBIGUOUS,
            ProgramAppBinding.resolve("Open Foo Notes", many + ("other.notes" to "Foo Notes")).code)
    }
    @Test fun explicitUnresolvedAndNegatedReferencesFailClosed() {
        assertEquals(ProgramBindingCode.UNRESOLVED, ProgramAppBinding.resolve("Open missing app", inventory).code)
        assertEquals(ProgramBindingCode.UNRESOLVED, ProgramAppBinding.resolve("Open Gallery and open Missing", inventory).code)
        assertEquals(ProgramBindingCode.NO_REFERENCE, ProgramAppBinding.resolve("Find a record", inventory).code)
        for (request in listOf("Do not open Gallery", "Don't open Gallery", "How to open Gallery",
            "Не открывай Gallery", "Explain \"open Gallery\"", "If open Gallery")) {
            assertNull(ProgramAppBinding.select(request, inventory))
        }
        assertEquals(ProgramBindingCode.BOUND, ProgramAppBinding.resolve(
            "Open Avito and find RTX 4060. Do not buy or contact sellers.", inventory).code)
    }
    @Test fun inventoryOverflowIsNotTreatedAsUnique() {
        val many = (1..513).associate { "fixture.other" + it to "Other " + it } + inventory
        assertEquals(ProgramBindingCode.INVENTORY_LIMIT, ProgramAppBinding.resolve("Open Gallery", many).code)
    }
    @Test fun missingOrAmbiguousScopeDoesNotEnterProgramPilot() {
        assertNull(ProgramAppBinding.select("Find a record", inventory))
        assertNull(ProgramAppBinding.select("Open Gallery and open Foo Notes", inventory))
        assertNull(ProgramAppBinding.select("Open Gallery", inventory + ("other.gallery" to "Gallery")))
        assertNull(ProgramAppBinding.select("Open android", inventory))
    }
}
