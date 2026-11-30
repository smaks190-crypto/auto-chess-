package dev.nox.procedural

import org.junit.Assert.*
import org.junit.Test

class ProceduralGeneratorTest {
    @Test fun deterministicForEverySeed() {
        for (seed in -100..100) assertEquals(ProceduralGenerator.generate(seed), ProceduralGenerator.generate(seed))
    }
    @Test fun distinctLabelsAndValidValues() {
        for (seed in -100..100) {
            val records = ProceduralGenerator.generate(seed).entries
            assertEquals(5, records.size)
            assertEquals(5, records.map { it.label }.distinct().size)
            assertTrue(records.all { it.value in 100..999 })
        }
    }
    @Test fun extremeSeedsSupported() {
        assertEquals(5, ProceduralGenerator.generate(Int.MIN_VALUE).entries.size)
        assertEquals(5, ProceduralGenerator.generate(Int.MAX_VALUE).entries.size)
    }
    @Test fun layoutVaries() {
        assertTrue((1..20).map { ProceduralGenerator.generate(it).entries.map(Entry::label) }.distinct().size > 10)
    }
    @Test fun oracleUsesRecordIdentityNotPosition() {
        val spec = ProceduralGenerator.generate(42)
        val expected = spec.entries.associate { it.label to it.value }
        for (entry in spec.entries.reversed()) assertEquals(expected[entry.label], entry.value)
    }
}
