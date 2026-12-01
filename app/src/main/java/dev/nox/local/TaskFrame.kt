package dev.nox.local

import org.json.JSONArray
import org.json.JSONObject

/** A plan is an advisory model proposal, never proof, a permission or an executable script. */
internal data class TaskPlan(val steps: List<String>, val focus: Int) {
    init {
        require(steps.size in 1..4 && focus in steps.indices) { "plan: 1–4 шага и индекс focus" }
        require(steps.all { it.isNotBlank() && it.length <= 90 && it.none { ch -> ch.isISOControl() } }) {
            "plan: каждый шаг — короткая непустая строка"
        }
    }
}

/** RAM only, owned by a single agent run. Keep the original request immutable.
 * Old observations are data, not authority; no transient target IDs or plan completion claims. */
internal class TaskFrame(val origin: String) {
    private data class Event(val tool: TraceTool, val status: TraceOutcome, val summary: String,
        val reason: RejectionReason?)
    private val events = ArrayDeque<Event>()
    private var plan: TaskPlan? = null
    private var revision = 0
    private var currentPackage: String? = null
    private var initialPackage: String? = null
    private var observedMutations = 0

    fun propose(proposal: TaskPlan) {
        if (plan != proposal) {
            plan = proposal.copy(steps = proposal.steps.toList())
            revision++
        }
    }

    fun record(action: AgentDecision.Tool, outcome: ToolOutcome) {
        val result = AgentTraceEvent.result(action.name, outcome, true)
        val pkg = (outcome as? ToolOutcome.Ok)?.pkg
        if (pkg != null) {
            if (initialPackage == null) initialPackage = pkg
            currentPackage = pkg
            if (result.outcome == TraceOutcome.OK_REPORTED) observedMutations++
        }
        // A brief RAM-only result summary, not a stored target or reusable permission.
        // Do not retain echoed input text; the current full observation is separate.
        val summary = if (result.tool == TraceTool.TYPE) "" else
            outcome.text.lineSequence().firstOrNull().orEmpty().take(100)
        if (events.size == 12) events.removeFirst()
        events.addLast(Event(result.tool, result.outcome, summary, result.reason))
    }

    /** Preserve JSON boundaries while capping the context; latest full screen is separate.
     * OK_REPORTED means an observed tool effect, NOT a completed subgoal. */
    fun render(): String {
        val obj = JSONObject()
            .put("planRevision", revision)
            .put("plan", plan?.let { JSONObject().put("steps", JSONArray(it.steps)).put("focus", it.focus) }
                ?: JSONObject.NULL)
            .put("firstObservedApp", initialPackage?.take(100) ?: JSONObject.NULL)
            .put("lastObservedApp", currentPackage?.take(100) ?: JSONObject.NULL)
            .put("observedMutations", observedMutations)
        val rows = events.map {
            JSONObject().put("tool", it.tool.name).put("outcome", it.status.name)
                .put("summary", it.summary).apply { it.reason?.let { reason -> put("reason", reason.name) } }
        }
        for (drop in 0..rows.size) {
            obj.put("events", JSONArray(rows.drop(drop)))
            val rendered = obj.toString()
            if (rendered.length <= 2200) return rendered
        }
        // Quoted/escaped plan strings may expand; never truncate into malformed JSON.
        return JSONObject().put("planRevision", revision).put("observedMutations", observedMutations).toString()
    }
}
