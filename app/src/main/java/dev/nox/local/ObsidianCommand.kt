package dev.nox.local

import org.json.JSONObject

/** Validate the complete message, not coercing JSON types. */
internal data class ObsidianCommand(val op: String, val text: String = "", val model: Int = -1, val effort: Int = -1, val agent: Boolean = false, val enabled: Boolean = false, val voice: Boolean = false, val messageId: Long = 0L, val cloudEffort: String = "auto") {
    companion object {
        private val plain = setOf("ready", "cancel", "clear", "new_chat", "chat_history", "chat_older", "toggle_vision", "background", "bluetooth", "grants", "system_assistant", "search_settings", "overlay_permission", "accessibility_permission", "model_load", "model_import", "model_catalog", "model_cancel", "benchmark", "benchmark_log", "benchmark_share", "nano_probe", "pick_image", "perception", "analyze", "remove_image", "review", "voice_open", "voice_close", "voice_start", "voice_stop", "chatgpt_sign_in", "chatgpt_disconnect", "chatgpt_models", "chatgpt_probe")
        private val pages = setOf("chat", "actions", "settings")
        fun parse(raw: String): ObsidianCommand? {
            if (raw.length > 20000) return null
            return runCatching {
                val obj = JSONObject(raw)
                val op = obj.opt("op") as? String ?: return null
                val keys = obj.keys().asSequence().toSet()
                when {
                    op in plain && keys == setOf("op") -> ObsidianCommand(op)
                    op == "send" && (keys == setOf("op", "text", "agent") || keys == setOf("op", "text", "agent", "voice")) -> {
                        val text = (obj.opt("text") as? String)?.trim() ?: return null
                        val agent = obj.opt("agent") as? Boolean ?: return null
                        val voice = if ("voice" in keys) obj.opt("voice") as? Boolean ?: return null else false
                        if (text.isEmpty() || text.length > 2000) null else ObsidianCommand(op, text = text, agent = agent, voice = voice)
                    }
                    op in setOf("chat_edit", "chat_regenerate") && keys == setOf("op", "message") -> {
                        val id = (obj.opt("message") as? String)?.takeIf {
                            it.matches(Regex("[1-9][0-9]{0,18}"))
                        }?.toLongOrNull() ?: return null
                        ObsidianCommand(op, messageId = id)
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
                    op == "model_select" && keys == setOf("op", "model") -> {
                        val model = obj.opt("model") as? Int ?: return null
                        if (model !in 0..2) null else ObsidianCommand(op, model = model)
                    }
                    op in setOf("model_gpu", "model_vision", "reduce_motion", "float_button", "chatgpt_agent") &&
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
                        if (t.length > 16000) null else ObsidianCommand(op, text = t)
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
