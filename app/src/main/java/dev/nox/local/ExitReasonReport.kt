package dev.nox.local

import org.json.JSONObject

internal enum class ExitKind { LOW_MEMORY, SIGNALED, CRASH, CRASH_NATIVE, ANR, OTHER }
internal data class ExitRecord(val pid: Int, val wallMs: Long, val reason: Int,
    val kind: ExitKind, val status: Int, val pssKb: Long, val rssKb: Long)

internal object ExitReasonReport {
    fun format(records: List<ExitRecord>): String = records.joinToString("\n") { r ->
        JSONObject().put("ev", "process_exit").put("pid", r.pid).put("wallMs", r.wallMs)
            .put("reason", r.reason).put("kind", r.kind.name).put("status", r.status)
            .put("pssKb", r.pssKb.takeIf { it > 0 } ?: JSONObject.NULL)
            .put("rssKb", r.rssKb.takeIf { it > 0 } ?: JSONObject.NULL).toString()
    }
}
