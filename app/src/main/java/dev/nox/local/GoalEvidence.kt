package dev.nox.local

/** Task-local evidence. Only a trusted, authorized observer may supply snapshots.
 * The planner cannot supply observation versions or mutate this store. */
internal class EvidenceStore {
    private var watermark = -1L
    private var latest: GoalObservation? = null

    fun invalidate(mutation: Long) {
        watermark = maxOf(watermark, mutation)
        latest = null
    }

    fun record(observation: GoalObservation): Boolean {
        if (observation.seq <= watermark || observation.pkg.isBlank()) return false
        // Freeze the node list; never retain an unbounded history of screen contents.
        latest = observation.copy(nodes = observation.nodes.toList())
        watermark = observation.seq
        return true
    }

    fun current(): GoalObservation? = latest
}

internal enum class PredicateVerdict { SATISFIED, CONTRADICTED, UNKNOWN }

/** Closed, non-executable predicates. No transient node ID, coordinates, regex or
 * model-supplied "done" flag. All node predicates require a unique enabled match. */
internal sealed interface ScreenCriterion {
    data object Foreground : ScreenCriterion
    data class VisibleText(val value: String) : ScreenCriterion
    data class NodePresent(val resource: String? = null, val label: String? = null) : ScreenCriterion
    data class NodeText(val resource: String? = null, val label: String? = null,
        val kind: String? = null, val editable: Boolean? = null,
        val expected: String) : ScreenCriterion
}

internal object CriteriaLint {
    fun valid(pkg: String, criteria: List<ScreenCriterion>): Boolean {
        if (pkg.isBlank() || pkg.length > 200 || criteria.size !in 1..8 ||
            criteria.distinct().size != criteria.size) return false
        return criteria.all {
            when (it) {
                ScreenCriterion.Foreground -> true
                is ScreenCriterion.VisibleText -> it.value.isNotBlank() && it.value.length <= 120 && it.value.none(Char::isISOControl)
                is ScreenCriterion.NodePresent -> listOfNotNull(it.resource, it.label).let { selectors ->
                    selectors.isNotEmpty() && selectors.all { value -> value.isNotBlank() && value.length <= 300 }
                }
                is ScreenCriterion.NodeText -> {
                    val selectors = listOfNotNull(it.resource, it.label, it.kind)
                    selectors.all { value -> value.isNotBlank() && value.length <= 300 } &&
                        (it.resource != null || it.label != null || it.editable == true) &&
                        it.expected.length <= 1000
                }
            }
        }
    }
}

/** Evaluates screen facts only. SATISFIED is not proof of the original user goal:
 * a separate trusted binding between goal and criteria is required. */
internal object PredicateEvaluator {
    fun evaluate(observation: GoalObservation?, afterMutation: Long, pkg: String,
        criteria: List<ScreenCriterion>): PredicateVerdict {
        if (!CriteriaLint.valid(pkg, criteria) || observation == null ||
            observation.seq <= afterMutation) return PredicateVerdict.UNKNOWN
        if (observation.pkg != pkg) return PredicateVerdict.CONTRADICTED
        val results = criteria.map { criterion ->
            when (criterion) {
                ScreenCriterion.Foreground -> PredicateVerdict.SATISFIED
                is ScreenCriterion.VisibleText -> {
                    // Exact actual text on a non-editable visible node. Never accept a
                    // guessed label, partial substring, or text typed into an input.
                    if (observation.nodes.count { !it.editable && it.text == criterion.value } == 1)
                        PredicateVerdict.SATISFIED else PredicateVerdict.UNKNOWN
                }
                is ScreenCriterion.NodePresent -> {
                    val match = observation.nodes.singleOrNull { n -> n.enabled &&
                        (criterion.resource == null || n.resource == criterion.resource) &&
                        (criterion.label == null || n.label == criterion.label) }
                    if (match != null) PredicateVerdict.SATISFIED else PredicateVerdict.UNKNOWN
                }
                is ScreenCriterion.NodeText -> {
                    val node = observation.nodes.singleOrNull { n ->
                        n.enabled &&
                            (criterion.resource == null || n.resource == criterion.resource) &&
                            (criterion.label == null || n.label == criterion.label) &&
                            (criterion.kind == null || n.kind == criterion.kind) &&
                            (criterion.editable == null || n.editable == criterion.editable)
                    }
                    val actual = node?.text
                    when {
                        actual == null -> PredicateVerdict.UNKNOWN
                        actual == criterion.expected -> PredicateVerdict.SATISFIED
                        else -> PredicateVerdict.CONTRADICTED
                    }
                }
            }
        }
        return when {
            PredicateVerdict.CONTRADICTED in results -> PredicateVerdict.CONTRADICTED
            PredicateVerdict.UNKNOWN in results -> PredicateVerdict.UNKNOWN
            else -> PredicateVerdict.SATISFIED
        }
    }
}
