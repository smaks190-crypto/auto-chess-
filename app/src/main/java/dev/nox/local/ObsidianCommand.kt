package dev.nox.local

import org.json.JSONObject

/** Validate the complete message, not coercing JSON types. */
internal data class ObsidianCommand(val op: String, val text: String = "", val model: Int = -1, val effort: Int = -1, val agent: Boolean = false, val enabled: Boolean = false, val voice: Boolean = false, val messageId: Long = 0L, val cloudEffort: String = "auto") {
    companion object {
        private val plain = setOf("ready", "cancel", "clear", "new_chat", "chat_history", "chat_older", "toggle_vision", "background", "bluetooth", "grants", "system_assistant", "search_settings", "overlay_permission", "accessibility_permission", "model_load", "model_import", "model_catalog", "model_cancel", "model_unload", "benchmark", "benchmark_log", "benchmark_share", "agent_trace_log", "agent_trace_share", "nano_probe", "pick_image", "pick_file", "perception", "analyze", "remove_image", "review", "voice_open", "voice_close", "voice_start", "voice_stop", "chatgpt_sign_in", "chatgpt_disconnect", "chatgpt_models", "chatgpt_probe", "phone_mcp_settings", "github_settings", "custom_connector_settings")
        private val pages = setOf("chat", "actions", "connectors", "settings")
        private const val COPY_TEXT_LIMIT = 64_000
        private const val MESSAGE_LIMIT = 20_000
        private const val COPY_WIRE_LIMIT = 400_000
        fun parse(raw: String): ObsidianCommand? {
            if (raw.length > COPY_WIRE_LIMIT) return null
            return runCatching {
                val obj = JSONObject(raw)
                val op = obj.opt("op") as? String ?: return null
                if (raw.length > MESSAGE_LIMIT && op != "copy") return null
                val keys = obj.keys().asSequence().toSet()
                when {
                    op in plain && keys == setOf("op") -> ObsidianCommand(op)
                    op == "send" && (keys == setOf("op", "text", "agent") || keys == setOf("op", "text", "agent", "voice")) -> {
                        val text = (obj.opt("text") as? String)?.trim() ?: return null
                        val agent = obj.opt("agent") as? Boolean ?: return null
                        val voice = if ("voice" in keys) obj.opt("voice") as? Boolean ?: return null else false
                        if (text.isEmpty() || text.length > 2000) null else ObsidianCommand(op, text = text, agent = agent, voice = voice)
                    }
                    (op in setOf("chat_regenerate", "chat_branch", "copy_reply") && keys == setOf("op", "message")) ||
                        (op == "chat_edit" && keys == setOf("op", "message", "text")) -> {
                        val id = (obj.opt("message") as? String)?.takeIf {
                            it.matches(Regex("[1-9][0-9]{0,18}"))
                        }?.toLongOrNull() ?: return null
                        val replacement = if (op == "chat_edit") (obj.opt("text") as? String)?.trim()
                            ?.takeIf { it.length in 1..2000 } ?: return null else ""
                        ObsidianCommand(op, text = replacement, messageId = id)
                    }
                    op == "resume_task" && keys == setOf("op", "task") -> {
                        val id = (obj.opt("task") as? String)?.takeIf {
                            it.matches(Regex("[1-9][0-9]{0,18}"))
                        }?.toLongOrNull() ?: return null
                        ObsidianCommand(op, messageId = id)
                    }
                    op == "choice" && keys == setOf("op", "model", "effort") -> {
                        val m = obj.opt("model") as? Int ?: return null
                        val e = obj.opt("effort") as? Int ?: return null
                        if (m !in 0..2 || e !in 0..3) null else ObsidianCommand(op, model = m, effort = e)
                    }
                    op in setOf("model_select", "model_delete") && keys == setOf("op", "model") -> {
                        val model = obj.opt("model") as? Int ?: return null
                        if (model !in 0..2) null else ObsidianCommand(op, model = model)
                    }
                    op in setOf("model_gpu", "model_vision", "reduce_motion", "float_button") &&
                        keys == setOf("op", "enabled") -> {
                        val enabled = obj.opt("enabled") as? Boolean ?: return null
                        ObsidianCommand(op, enabled = enabled)
                    }
                    op == "chatgpt_choice" && keys == setOf("op", "model", "effort") -> {
                        val slug = obj.opt("model") as? String ?: return null
                        val effort = obj.opt("effort") as? String ?: return null
                        if (!slug.matches(Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,95}")) ||
                            effort !in setOf("auto", "none", "minimal", "low", "medium", "high", "xhigh", "max")) null
                        else ObsidianCommand(op, text = slug, cloudEffort = effort)
                    }
                    op == "copy" && keys == setOf("op", "text") -> {
                        val t = obj.opt("text") as? String ?: return null
                        if (t.length > COPY_TEXT_LIMIT) null else ObsidianCommand(op, text = t)
                    }
                    op == "page" && keys == setOf("op", "page") -> {
                        val page = obj.opt("page") as? String ?: return null
                        if (page !in pages) null else ObsidianCommand(op, text = page)
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
}

private val reasonNames = listOf("think", "analysis", "reasoning")
private val reasonTag = Regex("<\\s*(/?)\\s*(think|analysis|reasoning)(?:\\s+[^<>]*?)?\\s*>", RegexOption.IGNORE_CASE)
private val codeFence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")

/** Keep ordinary text and fenced literals while removing explicitly marked reasoning. */
internal fun publicReplyText(text: String, streaming: Boolean = false): String {
    if ('<' !in text) return text
    val hidden = ArrayDeque<String>()
    var fence: String? = null
    var removed = false
    val out = StringBuilder(text.length)
    val lines = text.splitToSequence('\n').iterator()
    while (lines.hasNext()) {
        val line = lines.next()
        val marker = codeFence.matchEntire(line.trimEnd('\r'))
        val open = fence
        if (open != null) {
            val end = marker?.groupValues?.get(1)
            if (end != null && end.first() == open.first() && end.length >= open.length &&
                marker.groupValues[2].isBlank()) fence = null
            out.append(line)
        } else if (hidden.isEmpty() && marker != null) {
            fence = marker.groupValues[1]
            out.append(line)
        } else {
            var from = 0
            for (tag in reasonTag.findAll(line)) {
                if (hidden.isEmpty()) out.append(line, from, tag.range.first)
                val name = tag.groupValues[2].lowercase(java.util.Locale.ROOT)
                if (tag.groupValues[1].isEmpty()) hidden.addLast(name)
                else if (hidden.lastOrNull() == name) hidden.removeLast()
                from = tag.range.last + 1
                removed = true
            }
            if (hidden.isEmpty()) {
                var end = line.length
                if (streaming && !lines.hasNext()) {
                    val angle = line.lastIndexOf('<')
                    if (angle >= from && line.indexOf('>', angle) == -1) {
                        val candidate = line.substring(angle + 1).trimStart().removePrefix("/")
                            .trimStart().lowercase(java.util.Locale.ROOT)
                        if (reasonNames.any { candidate.length <= it.length && it.startsWith(candidate) ||
                                candidate.startsWith(it) && candidate.getOrNull(it.length)?.isWhitespace() == true }) {
                            end = angle
                            removed = true
                        }
                    }
                }
                out.append(line, from, end)
            }
        }
        if (lines.hasNext() && hidden.isEmpty()) out.append('\n')
    }
    return if (removed) out.toString().trim('\n', '\r') else text
}
