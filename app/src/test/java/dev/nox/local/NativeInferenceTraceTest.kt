package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeInferenceTraceTest {
    @Test fun recordsActualGenerationSeparatelyFromPlannerCall() {
        val event = AgentTraceEvent.NativeInference(NativeInferenceRole.ROUTER, NativeInferenceOutcome.RETURNED,
            200, 25, 20, 12, 60.0, 96, 0)
        val obj = JSONObject(event.json())
        assertEquals("native_inference", obj.getString("ev"))
        assertEquals("ROUTER", obj.getString("modelRole"))
        assertEquals(12, obj.getInt("outputTokens"))
        assertEquals(20L, obj.getLong("ttftMs"))
        assertEquals(25L, obj.getLong("firstChunkMs"))
        assertTrue(obj.isNull("inputTokens"))
    }

    @Test fun reusedConversationDoesNotReportFirstTurnsTtft() {
        assertEquals(4024L, traceNativeTtftMs(4.024, 4476, false, true))
        assertNull(traceNativeTtftMs(4.024, 1832, true, true))
        // Even a plausible cached value is not proof of this turn's TTFT.
        assertNull(traceNativeTtftMs(0.5, 1832, true, true))
    }

    @Test fun impossibleOrUnavailableTtftIsNotAValidMeasurement() {
        assertNull(traceNativeTtftMs(4.024, 1832, false, true))
        assertNull(traceNativeTtftMs(Double.NaN, 1832, false, true))
        assertNull(traceNativeTtftMs(-1.0, 1832, false, true))
        assertNull(traceNativeTtftMs(0.5, 1832, false, false))
        assertNull(traceNativeTtftMs(null, 1832, false, true))
    }

    @Test fun absentAndInvalidMeasurementsRemainUnknown() {
        val event = AgentTraceEvent.NativeInference(NativeInferenceRole.TACTICAL, NativeInferenceOutcome.TIMEOUT,
            120000, -1, null, 0, Double.NaN, 512, 0)
        val obj = JSONObject(event.json())
        assertEquals("TIMEOUT", obj.getString("outcome"))
        assertTrue(obj.isNull("firstChunkMs"))
        assertTrue(obj.isNull("ttftMs"))
        assertTrue(obj.isNull("outputTokens"))
        assertTrue(obj.isNull("decodeTokensPerSecond"))
    }
}
