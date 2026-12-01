package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExitReasonReportTest {
    @Test fun signalIsNotLowMemory() {
        val record = ExitRecord(123, 1234, 2, ExitKind.SIGNALED, 9, 0, 0)
        val obj = JSONObject(ExitReasonReport.format(listOf(record)))
        assertEquals("SIGNALED", obj.getString("kind"))
        assertEquals(9, obj.getInt("status"))
        assertTrue(obj.isNull("pssKb"))
        assertTrue(obj.isNull("rssKb"))
    }

    @Test fun reportsMemoryAndNativeCrashSeparately() {
        val obj = JSONObject(ExitReasonReport.format(listOf(ExitRecord(1, 2, 5, ExitKind.CRASH_NATIVE, 0, 11, 22))))
        assertEquals("CRASH_NATIVE", obj.getString("kind"))
        assertEquals(11L, obj.getLong("pssKb"))
        assertEquals(22L, obj.getLong("rssKb"))
    }
}
