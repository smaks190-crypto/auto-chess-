package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentTraceJournalTest {
    @get:Rule val dir = TemporaryFolder()
    private fun session(task: Long) = TraceSession(task, TraceModel(TraceProvider.LITERT, "gemma-e2b", TraceBackend.CPU), 123)
    private val stop = AgentTraceEvent.Stop(AgentStop.CANCELLED)

    @Test fun correlationAndModelFields() {
        val journal = AgentTraceJournal(File(dir.root, "trace"))
        val s = session(42)
        journal.append(s, AgentTraceEvent.PlannerCall(15, PlannerCallOutcome.RETURNED), 100, 50)
        journal.append(s, stop, 101, 51)
        val records = journal.snapshot().lines().map { JSONObject(it) }
        assertEquals(listOf(1L, 2L), records.map { it.getLong("seq") })
        assertEquals(42L, records[0].getLong("task"))
        assertEquals("gemma-e2b", records[0].getString("model"))
        assertEquals("LOCAL", records[0].getString("locality"))
        assertTrue(records[0].isNull("ttftMs"))
        assertEquals(51L, records[1].getLong("monotonicMs"))
    }

    @Test fun retainsLatestSessionsAndBoundedBytes() {
        val file = File(dir.root, "trace")
        val journal = AgentTraceJournal(file, maxBytes = 1024, maxSessions = 2)
        for (task in 1L..6L) journal.append(session(task), stop, 10, 10)
        assertTrue(file.length() <= 1024)
        val retained = journal.snapshot().lines().map { JSONObject(it).getLong("task") }
        assertEquals(listOf(5L, 6L), retained)
    }

    @Test fun partialRecordIsDiscarded() {
        val file = File(dir.root, "trace")
        val journal = AgentTraceJournal(file)
        file.writeText("{incomplete")
        journal.append(session(1), stop, 10, 10)
        assertEquals(1, journal.snapshot().lines().size)
        assertFalse(journal.snapshot().contains("incomplete"))
    }

    @Test fun unknownProviderDoesNotExportArbitraryModelName() {
        val model = TraceModel(TraceProvider.CUSTOM, "api-key-private", TraceBackend.REMOTE)
        assertNull(model.modelId())
        assertNull(TraceModel(TraceProvider.OPENAI, "private user text", TraceBackend.REMOTE).modelId())
    }
}
