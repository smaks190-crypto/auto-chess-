package dev.nox.local

import java.util.ArrayDeque

internal enum class NavigationCycleVerdict { NONE, REPEATED, EXHAUSTED }

/** Detect a repeated closed route, not proof that the user's goal is impossible.
 * Only uninterrupted, fresh observed navigation states enter the bounded path. */
internal class NavigationCycle<S : Any> {
    private val path = ArrayDeque<S>()
    var verdict = NavigationCycleVerdict.NONE
        private set

    fun reset() {
        path.clear()
        verdict = NavigationCycleVerdict.NONE
    }

    fun observe(state: S?) {
        if (state == null || path.lastOrNull() != state) {
            reset()
            if (state != null) path.addLast(state)
        }
    }

    fun transition(state: S?) {
        // Missing evidence or an unchanged screen may conceal an effect; do not
        // manufacture an edge from a previous or indistinguishable observation.
        if (state == null || path.isEmpty() || path.last() == state) {
            reset()
            if (state != null) path.addLast(state)
            return
        }
        if (path.size >= 13) path.removeFirst()
        path.addLast(state)
        val states = path.toList()
        fun repeats(cycles: Int): Boolean = (2..4).any { period ->
            val length = period * cycles + 1
            if (states.size < length) false else {
                val tail = states.takeLast(length)
                (0 until length - period).all { tail[it] == tail[it + period] }
            }
        }
        verdict = when {
            repeats(3) -> NavigationCycleVerdict.EXHAUSTED
            repeats(2) -> NavigationCycleVerdict.REPEATED
            else -> NavigationCycleVerdict.NONE
        }
    }
}
