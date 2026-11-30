package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExitReasonReportCoverageTest {
    @Test fun allKindsRemainDistinct() {
        val records = ExitKind.entries.mapIndexed { i, kind ->
            ExitRecord(i + 1, 1000L + i, i, kind, i, 12, 24)
        }
        val rows = ExitReasonReport.format(records).lines().map { JSONObject(it) }
        assertEquals(ExitKind.entries.map { it.name }, rows.map { it.getString("kind") })
        assertEquals(records.map { it.reason }, rows.map { it.getInt("reason") })
    }

    @Test fun emptyHistoryDoesNotInventExit() {
        assertEquals("", ExitReasonReport.format(emptyList()))
    }

    @Test fun memoryFieldsAreIndependentAndNonpositiveValuesAreUnknown() {
        val rows = ExitReasonReport.format(listOf(
            ExitRecord(1, 10, 3, ExitKind.LOW_MEMORY, 0, -1, 2400),
            ExitRecord(2, 20, 6, ExitKind.ANR, 0, 1200, 0)
        )).lines().map { JSONObject(it) }
        assertTrue(rows[0].isNull("pssKb"))
        assertEquals(2400L, rows[0].getLong("rssKb"))
        assertEquals(1200L, rows[1].getLong("pssKb"))
        assertTrue(rows[1].isNull("rssKb"))
    }

    @Test fun reportUsesOnlyClosedDiagnosticFieldsAndPreservesCorrelation() {
        val row = JSONObject(ExitReasonReport.format(listOf(
            ExitRecord(43, 123456L, 3, ExitKind.LOW_MEMORY, 0, 12, 34)
        )))
        assertEquals(setOf("ev", "pid", "wallMs", "reason", "kind", "status", "pssKb", "rssKb"),
            row.keys().asSequence().toSet())
        assertEquals("process_exit", row.getString("ev"))
        assertEquals(43, row.getInt("pid"))
        assertEquals(123456L, row.getLong("wallMs"))
    }
}
