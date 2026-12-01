package dev.nox.local

/** Bounded task-local recovery memory. It does not execute, authorize or certify actions.
 * A screen fact is not progress just because its observation version increased. */
internal class RecoveryLadder {
    private data class ScreenState(val pkg: String, val nodes: List<GoalNode>)
    private data class ReadKey(val tool: String, val query: String, val state: Any)
    private val reads = linkedMapOf<ReadKey, Int>()
    private val blockedLaunches = linkedMapOf<String, RejectionReason>()
    private var lastScreen: ScreenState? = null
    private var lastVersion = 0L
    private val navigation = NavigationCycle<ScreenState>()
    val navigationVerdict: NavigationCycleVerdict get() = navigation.verdict
    var navigationSignal: RecoveryEvent? = null
        private set
    val navigationHint: String? get() = if (navigationVerdict == NavigationCycleVerdict.REPEATED)
        "Одинаковый маршрут между экранами повторён дважды. Выбери другой доступный переход или уточни цель. Не повторяй тот же маршрут." else null
    var readCount = 0
        private set
    var hint: String? = null
        private set

    fun blockedLaunch(action: AgentDecision.Tool): RejectionReason? =
        if (action.name == "launch") blockedLaunches[action.arg] else null

    /** Only explicit, task-stable pre-dispatch reasons are retained.
     * APP_NOT_DISCOVERED can be repaired by inventory discovery; label ambiguity may
     * change with discovery. Neither a generic failure nor UNKNOWN is a negative proof. */
    fun record(action: AgentDecision.Tool, outcome: ToolOutcome, observation: GoalObservation?) {
        readCount = 0
        navigationSignal = null
        if (outcome is ToolOutcome.RejectedBeforeAction) {
            val reason = outcome.reason
            if (action.name == "launch" &&
                (reason == RejectionReason.WRONG_GOAL_APP || reason == RejectionReason.APP_POLICY_BLOCKED)) {
                if (blockedLaunches.size >= 24) blockedLaunches.remove(blockedLaunches.keys.first())
                blockedLaunches[action.arg] = reason
            }
            hint = when (reason) {
                RejectionReason.APP_NOT_DISCOVERED -> "Нужен apps: найди пакет в реальном списке приложений, затем выбери подходящий."
                RejectionReason.WRONG_GOAL_APP, RejectionReason.APP_POLICY_BLOCKED ->
                    "Этот вариант запуска исключён проверкой ядра. Не повторяй его; выбери разрешённую альтернативу."
                RejectionReason.APP_LABEL_MISMATCH -> "Название или пакет неоднозначны. Уточни выбор по реальному списку."
                null -> "Действие отклонено до выполнения. Используй свежее наблюдение и измени подход."
            }
            return
        }
        if (outcome !is ToolOutcome.Ok) {
            navigation.reset()
            return
        }
        val current = observation?.takeIf {
            it.pkg == outcome.pkg && it.seq > lastVersion && it.seq > 0
        }?.let {
            lastVersion = it.seq
            ScreenState(it.pkg, it.nodes.map { n -> n.copy(id = "") })
        }
        val previousVerdict = navigation.verdict
        when (action.name) {
            "observe" -> navigation.observe(current)
            "apps" -> Unit
            "click", "scroll", "back" -> {
                if (current == null || lastScreen?.pkg != current.pkg) {
                    navigation.reset()
                    navigation.observe(current)
                } else navigation.transition(current)
            }
            // Typing, switching apps or other effects may be genuine progress
            // even if the same screen becomes visible again.
            else -> {
                navigation.reset()
                navigation.observe(current)
            }
        }
        if (navigation.verdict != previousVerdict) navigationSignal = when (navigation.verdict) {
            NavigationCycleVerdict.REPEATED -> RecoveryEvent.NAVIGATION_CYCLE
            NavigationCycleVerdict.EXHAUSTED -> RecoveryEvent.NAVIGATION_EXHAUSTED
            NavigationCycleVerdict.NONE -> null
        }
        if (action.name == "observe" || action.name == "apps") {
            val state: Any = if (action.name == "observe") current ?: stableReadText(outcome.text)
                else outcome.text
            val key = ReadKey(action.name, if (action.name == "apps") action.arg else "", state)
            if (key !in reads && reads.size >= 24) reads.remove(reads.keys.first())
            readCount = (reads[key] ?: 0) + 1
            reads[key] = readCount
            if (readCount == 2) hint =
                "Повторное наблюдение не дало новых данных. Не повторяй тот же запрос: выбери иной видимый переход, уточни поиск или честно сообщи о тупике."
        } else if (current != null && lastScreen != null && current != lastScreen) {
            // Only a positively observed screen change after an action resets read cycles.
            // A new plan, OK without a screen, or another read cannot reset them.
            reads.clear()
            hint = null
        }
        if (current != null) lastScreen = current
    }

    fun noteBlockedLaunch() {
        hint = "Повтор запрещён: ядро уже доказало, что этот запуск недопустим. Выбери другой способ, не меняя исходную цель."
    }

    companion object {
        private val versionLine = Regex("Версия наблюдения: [0-9]+")
        /** Fallback for non-Android test executors or missing structured projection.
         * Remove only the generated leading version header, not arbitrary screen content. */
        fun stableReadText(text: String): String {
            val first = text.substringBefore('\n')
            return if (versionLine.matches(first)) text.substringAfter('\n', "") else text
        }
    }
}
