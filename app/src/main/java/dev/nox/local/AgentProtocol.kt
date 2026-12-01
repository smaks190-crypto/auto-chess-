package dev.nox.local

import org.json.JSONObject
import org.json.JSONTokener

internal object AgentProtocol {
    fun parse(raw: String, allowPlan: Boolean = false): AgentDecision {
        val trimmed = raw.trim()
        val body = if (trimmed.startsWith("```json\n") && trimmed.endsWith("```"))
            trimmed.removePrefix("```json\n").removeSuffix("```").trim() else trimmed
        require(body.length <= 5000) { "Слишком длинный ответ агента" }
        val tokener = JSONTokener(body)
        val obj = tokener.nextValue() as? JSONObject ?: error("Ожидался JSON-объект")
        require(tokener.nextClean() == '\u0000') { "Лишний текст после JSON" }
        val keys = obj.keys().asSequence().toSet()
        fun string(key: String): String = obj.opt(key) as? String ?: error("Отсутствует строка " + key)
        if (keys == setOf("finish")) {
            val answer = string("finish")
            require(answer.isNotBlank() && answer.length <= 3000) { "finish: ожидается непустой ответ длиной до 3000 символов" }
            return AgentDecision.Finish(answer)
        }
        val name = string("tool")
        val noArg = name in setOf("observe", "home", "back")
        val expected = if (name == "type") setOf("tool", "arg", "text") else setOf("tool", "arg")
        val hasObservation = ObservationVersions.requiresObservation(name) && "obs" in keys
        val hasPlan = allowPlan && "plan" in keys
        val baseKeys = keys - (if (hasObservation) setOf("obs") else emptySet()) -
            (if (hasPlan) setOf("plan") else emptySet())
        val hasExpect = name == "click" && baseKeys == expected + "expect"
        require(baseKeys == expected || hasExpect || (noArg && baseKeys == setOf("tool"))) {
            "Некорректный набор полей: ожидаются " + expected.joinToString(", ")
        }
        val arg = when {
            noArg && !obj.has("arg") -> ""
            name in setOf("click", "type") && obj.opt("arg") is Number -> obj.opt("arg").toString()
            else -> string("arg")
        }
        val text = if (name == "type") string("text") else ""
        when (name) {
            "apps" -> require(arg.length <= 100) { "apps: поисковая строка длиннее 100 символов" }
            "launch" -> require(arg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+"))) { "launch: нужен точный пакет из apps" }
            "observe", "home", "back" -> require(arg.isEmpty()) { "Для этого инструмента arg должен быть пустым" }
            "click", "type" -> require(arg.matches(Regex("[1-9][0-9]{0,2}"))) { "ID узла должен быть целым числом от 1 до 999" }
            "scroll" -> require(ScrollRequest.parse(arg) != null) { "scroll: up:ID или down:ID; без ID только для единственного контейнера" }
            "volume" -> require(arg == "up" || arg == "down") { "arg должен быть up или down" }
            else -> error("Неизвестный инструмент: " + name)
        }
        require(text.length <= 1000) { "text: больше 1000 символов" }
        val expectation = if (hasExpect) {
            val e = obj.opt("expect") as? JSONObject ?: error("expect должен быть объектом")
            require(e.keys().asSequence().toSet() == setOf("field", "value")) { "expect: нужны только field и value" }
            ExpectedNode(e.opt("field") as? String ?: error("expect.field должен быть строкой"),
                e.opt("value") as? String ?: error("expect.value должен быть строкой"))
        } else null
        val observation = if (hasObservation) {
            val value = obj.opt("obs")
            require(value is Int || value is Long) { "obs: нужна целочисленная версия" }
            (value as Number).toLong().also { require(it > 0) { "obs: версия должна быть положительной" } }
        } else null
        val plan = if (hasPlan) {
            val p = obj.optJSONObject("plan") ?: error("plan должен быть объектом")
            val planKeys = p.keys().asSequence().toSet()
            require(planKeys == setOf("steps", "focus") || planKeys == setOf("steps", "focus", "check")) {
                "plan: только steps, focus и необязательный check"
            }
            val steps = p.optJSONArray("steps") ?: error("plan.steps должен быть массивом")
            require(steps.length() in 1..4) { "plan: 1–4 шага" }
            val focus = p.opt("focus")
            require(focus is Int) { "plan.focus должен быть целым числом" }
            val check = if ("check" in planKeys) SubgoalCheck.parse(
                p.optJSONObject("check") ?: error("plan.check должен быть объектом")) else null
            TaskPlan((0 until steps.length()).map { steps.opt(it) as? String ?: error("plan: шаг должен быть строкой") }, focus, check)
        } else null
        return AgentDecision.Tool(name, arg, text, expectation, observation, plan)
    }
}
