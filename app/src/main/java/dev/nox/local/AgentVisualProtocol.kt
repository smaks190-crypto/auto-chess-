package dev.nox.local

import org.json.JSONObject
import org.json.JSONTokener

/** Optional planner directive. It is never a device mutation or a cloud image request. */
internal object AgentVisualProtocol {
    const val REQUEST = """{"inspect_screen":true}"""
    private val id = Regex("[1-9][0-9]{0,2}")

    private fun parse(raw: String): JSONObject? {
        if (raw.length > 1800) return null
        val text = raw.trim()
        val body = if (text.startsWith("```json\n") && text.endsWith("```"))
            text.removePrefix("```json\n").removeSuffix("```").trim() else text
        return runCatching {
            val tokens = JSONTokener(body)
            (tokens.nextValue() as? JSONObject)?.takeIf { tokens.nextClean() == '\u0000' }
        }.getOrNull()
    }

    fun requested(raw: String): Boolean = parse(raw)?.let {
        it.length() == 1 && it.opt("inspect_screen") == true
    } ?: false

    fun roles(raw: String): Map<String, VisualClickRole> {
        val obj = parse(raw) ?: return emptyMap()
        if (obj.length() > 20) return emptyMap()
        val roles = linkedMapOf<String, VisualClickRole>()
        for (key in obj.keys()) {
            if (!id.matches(key)) return emptyMap()
            val value = obj.opt(key) as? String ?: return emptyMap()
            val role = VisualClickRole.entries.firstOrNull { it.name == value } ?: return emptyMap()
            roles[key] = role
        }
        return roles
    }
}
