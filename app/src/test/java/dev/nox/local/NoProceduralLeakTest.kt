package dev.nox.local

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NoProceduralLeakTest {
    @Test fun productionHasNoProceduralFixtureKnowledge() {
        val root = File(checkNotNull(System.getProperty("nox.mainSourceDir")))
        assertTrue("source root unavailable", root.isDirectory)
        val markers = listOf("dev.nox.procedural", "ProceduralGenerator", "ProceduralActivity", "Procedural Lab")
        val violations = root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "xml", "html", "js") }
            .filter { file -> val contents = file.readText(); markers.any { it in contents } }
            .map { it.relativeTo(root).path }.toList()
        assertTrue("Fixture-specific knowledge in production: $violations", violations.isEmpty())
    }
}
