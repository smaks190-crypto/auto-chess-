package dev.nox.local

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal enum class TraceProvider { NONE, LITERT, OPENAI, ANTHROPIC, GOOGLE, ALIBABA, DEEPSEEK, XAI, CUSTOM, UNKNOWN }
internal enum class TraceBackend { NONE, CPU, GPU, REMOTE, UNKNOWN }

/** Configured model identifiers only, never request/response or credentials. */
internal data class TraceModel(val provider: TraceProvider, val model: String?, val backend: TraceBackend) {
    fun modelId(): String? = when (provider) {
        TraceProvider.LITERT -> model?.takeIf { it in setOf("gemma-e2b", "qwen-2b", "qwen-4b") }
        TraceProvider.OPENAI -> model?.takeIf { it.matches(Regex("(gpt|o[1-9])[-.a-zA-Z0-9]{0,63}")) }
        else -> null
    }
}

internal class TraceSession(val task: Long, val model: TraceModel, val pid: Int,
    val id: String = UUID.randomUUID().toString()) {
    private var seq = 0L
    @Synchronized fun record(event: AgentTraceEvent, wallMs: Long, monotonicMs: Long): JSONObject =
        JSONObject(event.json()).put("session", id).put("task", task).put("seq", ++seq)
            .put("wallMs", wallMs).put("monotonicMs", monotonicMs).put("pid", pid)
            .put("provider", model.provider.name).put("model", model.modelId() ?: JSONObject.NULL)
            .put("backend", model.backend.name)
            .put("locality", when (model.backend) {
                TraceBackend.CPU, TraceBackend.GPU -> "LOCAL"
                TraceBackend.REMOTE -> "CLOUD"
                TraceBackend.NONE -> "NONE"
                else -> "UNKNOWN"
            })
}

/** Worker-only writer; atomically publishes a bounded snapshot for read-only export. */
internal class AgentTraceJournal(private val file: File, private val maxBytes: Int = 256 * 1024,
    private val maxSessions: Int = 20) {
    init { require(maxBytes > 0 && maxSessions > 0) }

    private fun readLines(): List<String> {
        if (!file.isFile || file.length() > maxBytes) return emptyList()
        return file.readLines(Charsets.UTF_8).filter { line ->
            runCatching { JSONObject(line).getString("session").isNotBlank() }.getOrDefault(false)
        }
    }

    @Synchronized fun append(session: TraceSession, event: AgentTraceEvent, wallMs: Long, monotonicMs: Long) {
        val record = session.record(event, wallMs, monotonicMs).toString()
        val lines = (readLines() + record)
        val latest = lines.map { JSONObject(it).getString("session") }.distinct().takeLast(maxSessions).toSet()
        val retained = lines.filter { JSONObject(it).getString("session") in latest }.toMutableList()
        fun size(line: String) = line.toByteArray(Charsets.UTF_8).size + 1
        var bytes = retained.sumOf(::size)
        while (bytes > maxBytes && retained.isNotEmpty()) bytes -= size(retained.removeAt(0))
        val parent = checkNotNull(file.parentFile)
        val tmp = File.createTempFile("agent-trace-", ".tmp", parent)
        try {
            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                retained.forEach { writer.append(it).append('\n') }
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    fun snapshot(): String = readLines().joinToString("\n")
}
