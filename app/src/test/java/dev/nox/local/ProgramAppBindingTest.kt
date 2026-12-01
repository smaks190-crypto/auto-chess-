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
    @Test fun missingOrAmbiguousScopeDoesNotEnterProgramPilot() {
        assertNull(ProgramAppBinding.select("Find a record", inventory))
        assertNull(ProgramAppBinding.select("Open Gallery and open Foo Notes", inventory))
        assertNull(ProgramAppBinding.select("Open Gallery", inventory + ("other.gallery" to "Gallery")))
        assertNull(ProgramAppBinding.select("Open android", inventory))
    }
}
