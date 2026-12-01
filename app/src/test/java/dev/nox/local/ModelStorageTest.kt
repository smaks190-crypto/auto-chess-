package dev.nox.local

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ModelStorageTest {
    @Test fun importDoesNotOverwriteCatalogOrOtherImports() {
        val dir = Files.createTempDirectory("model-test").toFile()
        try {
            val catalog = File(dir, "gemma.litertlm").apply { writeText("catalog") }
            val first = ModelStorage.importModel(dir, "gemma", "custom".byteInputStream()) { false }
            assertNotEquals(catalog, first)
            assertEquals("catalog", catalog.readText())
            assertEquals("custom", first.readText())
            assertTrue(ModelStorage.matches(first, first.length(), ModelStorage.sha256(first) { false }) { false })
            assertFalse(ModelStorage.matches(first, first.length(), "0".repeat(64)) { false })
            assertEquals(first, ModelStorage.importModel(dir, "gemma", "custom".byteInputStream()) { false })
            val second = ModelStorage.importModel(dir, "gemma", "other".byteInputStream()) { false }
            assertNotEquals(first, second)
            assertEquals("custom", first.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun deletionRemovesAllCopiesOfOnlySelectedModel() {
        val dir = Files.createTempDirectory("model-delete").toFile()
        try {
            val hash = "a".repeat(64)
            val names = listOf("gemma.litertlm", "gemma.litertlm.part",
                "gemma.imported.$hash.litertlm", "gemma.catalog.$hash.litertlm",
                "gemma.catalog.12345678-abcd-1234-abcd-123456789abc.litertlm.part",
                "gemma-import-123.part")
            val keep = listOf("qwen.litertlm", "gemma-other.litertlm", "gemma.notes.litertlm", "chat.db")
            (names + keep).forEach { File(dir, it).writeText("123") }
            File(dir, "gemma.catalog." + "b".repeat(64) + ".litertlm").mkdir()
            assertEquals(names.toSet(), ModelStorage.localFiles(dir, "gemma").map { it.name }.toSet())
            assertEquals(18L, ModelStorage.deleteLocalFiles(dir, "gemma"))
            assertTrue(ModelStorage.localFiles(dir, "gemma").isEmpty())
            keep.forEach { assertEquals("123", File(dir, it).readText()) }
            assertEquals(0L, ModelStorage.deleteLocalFiles(dir, "gemma"))
            assertThrows(IllegalArgumentException::class.java) { ModelStorage.deleteLocalFiles(dir, "../gemma") }
        } finally { dir.deleteRecursively() }
    }

    @Test fun cancellationRemovesOnlyTemporaryCopy() {
        val dir = Files.createTempDirectory("model-cancel").toFile()
        try {
            val catalog = File(dir, "gemma.litertlm").apply { writeText("catalog") }
            assertThrows(IllegalStateException::class.java) {
                ModelStorage.importModel(dir, "gemma", "cancel".byteInputStream()) { true }
            }
            assertEquals(listOf(catalog.name), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }
}
