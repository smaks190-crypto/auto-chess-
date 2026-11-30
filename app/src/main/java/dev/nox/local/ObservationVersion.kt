package dev.nox.local

/** Task-local observation metadata, deliberately separate from structural screen equality. */
internal data class ObservationStamp(val version: Long, val capturedAtMs: Long)

/** Owned by the serial agent worker. Provisional reads do not publish a version. */
internal class ObservationVersions {
    private var sequence = 0L
    var current: ObservationStamp? = null
        private set

    fun publish(capturedAtMs: Long) {
        require(capturedAtMs >= 0)
        current = ObservationStamp(++sequence, capturedAtMs)
    }

    fun clear() { current = null }

    fun accepts(version: Long?): Boolean =
        version != null && version > 0 && current?.version == version

    /** Bind only to the observation available before planning, never to the latest
     * screen after a delayed decision. Zero is an explicitly invalid binding. */
    fun bind(anchor: ObservationStamp?, decision: AgentDecision): AgentDecision {
        if (decision !is AgentDecision.Tool || !requiresObservation(decision.name)) return decision
        val expected = anchor?.version
        val supplied = decision.observationVersion
        return decision.copy(observationVersion =
            if (expected != null && (supplied == null || supplied == expected)) expected else 0L)
    }

    companion object {
        fun requiresObservation(tool: String): Boolean = tool in setOf("click", "type", "scroll")
    }
}
