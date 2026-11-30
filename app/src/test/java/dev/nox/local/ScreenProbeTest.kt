package dev.nox.local

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ScreenProbeTest {
    private fun sample(first: Int?, prior: Int?, current: Int, elapsed: Long, read: Long) =
        ProbeSample(elapsed, read, current, GeometryReadCode.OK,
            if (prior == null || prior == current) ScreenDiffCause.SAME else ScreenDiffCause.NODES_CHANGED,
            if (first == null || first == current) ScreenDiffCause.SAME else ScreenDiffCause.NODES_CHANGED, 0, 0)

    @Test fun exactlyTwentyReadsAndMonotonicSchedule() {
        var time = 0L
        val starts = mutableListOf<Long>()
        val report = runScreenProbe({ time }, { time += it }, { false },
            { budget -> assertTrue(budget > 0); starts.add(time); time += 5; 1 }, ::sample)
        assertTrue(report.complete)
        assertEquals(20, report.samples.size)
        assertEquals((0..19).map { it * 100L }, starts)
        assertEquals(1905L, report.samples.last().elapsedMs)
        assertEquals(5L, report.samples.last().readMs)
    }
    @Test fun cancellationAndLostScopeStopBeforeAnotherRead() {
        var time = 0L
        var reads = 0
        val cancelled = runScreenProbe({ time }, { time += it }, { reads >= 3 },
            { reads++; 1 }, ::sample)
        assertEquals(ProbeEnd.CANCELLED, cancelled.end)
        assertEquals(3, reads)
        assertFalse(cancelled.complete)
        time = 0L; reads = 0
        val lost = runScreenProbe({ time }, { time += it }, { false },
            { if (++reads == 3) null else 1 }, ::sample)
        assertEquals(ProbeEnd.READ_FAILED, lost.end)
        assertEquals(2, lost.samples.size)
        assertEquals(3, reads)
    }
    @Test fun lateCaptureIsNotCountedAndCannotExtendBudget() {
        var time = 0L
        var reads = 0
        val report = runScreenProbe({ time }, { time += it }, { false },
            { budget -> reads++; time += budget; 1 }, ::sample)
        assertEquals(ProbeEnd.DEADLINE, report.end)
        assertEquals(1, reads)
        assertTrue(report.samples.isEmpty())
    }
    @Test fun serializedProbeContainsOnlyBoundedEvidence() {
        val sample = sample(null, null, 2, 5, 5)
        val event = AgentTraceEvent.ScreenProbe(ScreenProbeReport(List(20) { sample }, ProbeEnd.COMPLETE))
        val json = JSONObject(event.json())
        assertEquals("screen_probe", json.getString("ev"))
        assertTrue(json.getBoolean("complete"))
        assertEquals(20, json.getJSONArray("samples").length())
        val row = json.getJSONArray("samples").getJSONObject(0)
        assertEquals(2, row.getInt("nodeCount"))
        assertEquals("OK", row.getString("geometry"))
        assertFalse(row.has("text"))
        assertFalse(row.has("bounds"))
        assertFalse(row.has("package"))
    }
}
