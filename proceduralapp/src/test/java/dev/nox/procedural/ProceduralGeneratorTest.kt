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
        val expected = ProceduralGenerator.generate(42).entries.associate { it.label to it.value }
        val observed = ProceduralGenerator.generate(42).entries.reversed()
        for (entry in observed) assertEquals(expected[entry.label], entry.value)
    }

    @Test fun namedRecordCanOccurInDifferentPositions() {
        val positions = (1..100).mapNotNull { seed ->
            ProceduralGenerator.generate(seed).entries.indexOfFirst { it.label == "Астра" }.takeIf { it >= 0 }
        }.toSet()
        assertEquals((0..4).toSet(), positions)
    }

    @Test fun sameLabelDoesNotRevealCodeAcrossSeeds() {
        val codes = (1..100).mapNotNull { seed ->
            ProceduralGenerator.generate(seed).entries.find { it.label == "Астра" }?.value
        }
        assertTrue(codes.distinct().size > 10)
    }

    @Test fun oracleRejectsWrongValueAndMissingRecord() {
        val expected = ProceduralGenerator.generate(42).entries.associate { it.label to it.value }
        val record = expected.entries.first()
        fun accepts(label: String, value: Int) = expected[label] == value
        assertTrue(accepts(record.key, record.value))
        assertFalse(accepts(record.key, record.value + 1))
        assertFalse(accepts("Нет такой записи", record.value))
    }
}
