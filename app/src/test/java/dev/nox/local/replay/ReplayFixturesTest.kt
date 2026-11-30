package dev.nox.local.replay

import dev.nox.local.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Synthetic executor replay, not device evidence. Every invocation must match the fixture. */
class ReplayFixturesTest {
    @Test fun replayAllFixtures() {
        val input = checkNotNull(javaClass.getResourceAsStream("/replay/f0-baseline.json"))
        val cases = input.bufferedReader().use { JSONArray(it.readText()) }
        assertTrue(cases.length() >= 17)
        for (i in 0 until cases.length()) replay(cases.getJSONObject(i))
    }

    private fun replay(f: JSONObject) {
        val id = f.getString("id")
        val request = f.getString("request")
        val model = f.optJSONArray("model") ?: JSONArray()
        val fast = f.optJSONArray("fast") ?: JSONArray()
        val calls = f.getJSONArray("calls")
        var mi = 0
        var fi = 0
        var ci = 0
        var batchCalls = 0
        val events = mutableListOf<AgentTraceEvent>()
        val core = AgentCore(
            decide = {
                assertTrue("$id unexpected model call", mi < model.length())
                AgentProtocol.parse(model.getJSONObject(mi++).toString())
            },
            execute = { error("legacy executor not permitted") },
            cancelled = { f.optBoolean("cancel", false) },
            maxSteps = f.optInt("maxSteps", 14),
            goal = if (f.optBoolean("useGoal", true)) GoalState(request) else null,
            fastDecision = { if (fi < fast.length()) AgentProtocol.parse(fast.getJSONObject(fi++).toString()) else null },
            verifyFinish = { if (f.has("verified")) f.getString("verified") else null },
            runVerifiedGoal = { batchCalls++; if (f.has("batch")) f.getString("batch") else null },
            diagnostic = { events.add(it) },
            executeTyped = { action ->
                assertTrue("$id extra executor invocation: ${action.name}", ci < calls.length())
                val call = calls.getJSONObject(ci++)
                assertEquals(id, call.getString("tool"), action.name)
                if (call.has("arg")) assertEquals(id, call.getString("arg"), action.arg)
                if (call.has("input")) assertEquals(id, call.getString("input"), action.text)
                val text = call.optString("text", "synthetic observation")
                when (call.getString("outcome")) {
                    "OK" -> ToolOutcome.Ok(text, if (call.has("pkg")) call.getString("pkg") else null)
                    "REJECTED" -> ToolOutcome.RejectedBeforeAction(text)
                    "FAILED" -> ToolOutcome.Failed(text)
                    "UNVERIFIED" -> ToolOutcome.Unverified(text)
                    "DENIED" -> throw AgentDenied(text)
                    "NEEDS_TAP" -> ToolOutcome.NeedsUserTap(text)
                    else -> error("$id unknown fixture outcome")
                }
            }
        )
        val result = core.run(request, "")
        assertTrue("$id unexpected answer: $result", result.contains(f.getString("answerContains")))
        assertEquals("$id executor invocations", calls.length(), ci)
        assertEquals("$id model decisions consumed", model.length(), mi)
        assertEquals("$id fast decisions consumed", fast.length(), fi)
        if (f.has("batch")) assertEquals("$id batch", 1, batchCalls)
        assertEquals("$id terminal event", listOf(AgentTraceEvent.Stop(AgentStop.valueOf(f.getString("stop")))),
            events.filterIsInstance<AgentTraceEvent.Stop>())
        if (f.has("outcome")) assertTrue("$id expected outcome missing",
            events.filterIsInstance<AgentTraceEvent.Result>().any { it.outcome.name == f.getString("outcome") })
    }
}
