package dev.nox.procedural

import org.junit.Assert.*
import org.junit.Test

class ScrollFixtureTest {
    @Test fun sameSeedProducesIdenticalIndependentLists() {
        for (seed in -100..100) {
            val fixture = ScrollFixture.generate(seed)
            assertEquals(fixture, ScrollFixture.generate(seed))
            assertEquals(ScrollFixture.ROW_COUNT, fixture.left.size)
            assertEquals(ScrollFixture.ROW_COUNT, fixture.right.size)
            assertEquals(fixture.left.size, fixture.left.distinct().size)
            assertEquals(fixture.right.size, fixture.right.distinct().size)
            assertTrue(fixture.left.all { it.startsWith("Л ") })
            assertTrue(fixture.right.all { it.startsWith("П ") })
        }
    }

    @Test fun differentSeedsVaryBothLists() {
        val fixtures = (1..20).map { ScrollFixture.generate(it) }
        assertTrue(fixtures.map { it.left }.distinct().size > 10)
        assertTrue(fixtures.map { it.right }.distinct().size > 10)
    }

    @Test fun extremeSeedsDoNotFail() {
        for (seed in listOf(Int.MIN_VALUE, Int.MAX_VALUE)) {
            val fixture = ScrollFixture.generate(seed)
            assertEquals(24, fixture.left.size)
            assertEquals(24, fixture.right.size)
        }
    }

    @Test fun prefixesDistinguishTheContainersWithoutAMarkedTarget() {
        val fixture = ScrollFixture.generate(17)
        assertTrue(fixture.left.intersect(fixture.right.toSet()).isEmpty())
        assertTrue((fixture.left + fixture.right).all { it.matches(Regex("[ЛП] [1-9][0-9]{2}")) })
    }
}
