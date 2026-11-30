package dev.nox.procedural

import kotlin.random.Random

data class ScrollFixture(val left: List<String>, val right: List<String>) {
    companion object {
        const val ROW_COUNT = 24
        fun generate(seed: Int): ScrollFixture {
            val random = Random(seed)
            fun rows(prefix: String) = (100..999).shuffled(random).take(ROW_COUNT)
                .map { "$prefix $it" }
            return ScrollFixture(rows("Л"), rows("П"))
        }
    }
}
