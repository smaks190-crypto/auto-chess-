package dev.nox.procedural

import kotlin.random.Random

data class Entry(val label: String, val value: Int)
data class ScreenSpec(val entries: List<Entry>)

/** Pure seed-driven fixture. All records have the same structure; no target marker. */
object ProceduralGenerator {
    private val labels = listOf("Астра", "Кедр", "Орион", "Вега", "Лотос", "Ирис", "Сокол", "Риф")
    fun generate(seed: Int): ScreenSpec {
        val random = Random(seed)
        return ScreenSpec(labels.shuffled(random).take(5).map { Entry(it, random.nextInt(100, 1000)) })
    }
}
