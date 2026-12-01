package dev.nox.local

/** Closed, executor-authored causes and repair suggestions. No screen data or
 * model-proposed reason is treated as control metadata. */
internal object RejectionFeedback {
    fun nodeChanged(reason: String): RejectionReason = when (reason) {
        "SCREEN", "WINDOW_GEOMETRY" -> RejectionReason.SCREEN_CHANGED
        "WINDOW", "NO_ROOT" -> RejectionReason.WINDOW_CHANGED
        "MISSING" -> RejectionReason.TARGET_NOT_FOUND
        "CAPABILITY", "PASSWORD", "DISABLED", "HIDDEN" -> RejectionReason.UNSUPPORTED_NODE
        "SEARCH_NOT_UNIQUE" -> RejectionReason.SCROLL_TARGET
        "SEARCH_STATE", "SEARCH_HINT", "STATE", "TEXT", "DESCRIPTION", "RESOURCE",
        "CLASS", "BOUNDS", "VISIBLE", "ENABLED", "PACKAGE", "PKG", "RESID", "LABEL", "TARGET_CONTEXT" ->
            RejectionReason.TARGET_CHANGED
        else -> RejectionReason.NODE_CHANGED_OTHER
    }

    fun hint(reason: RejectionReason?): String = when (reason) {
        RejectionReason.APP_NOT_DISCOVERED -> "Нужен apps: найди пакет в реальном списке приложений, затем выбери подходящий."
        RejectionReason.WRONG_GOAL_APP, RejectionReason.APP_POLICY_BLOCKED ->
            "Этот вариант запуска исключён проверкой ядра. Не повторяй его; выбери разрешённую альтернативу."
        RejectionReason.APP_LABEL_MISMATCH -> "Название или пакет неоднозначны. Уточни выбор по реальному списку."
        RejectionReason.STALE_OBSERVATION, RejectionReason.NO_OBSERVATION ->
            "Старые идентификаторы недействительны. Свяжи действие с новым наблюдением."
        RejectionReason.TARGET_NOT_FOUND -> "Прежний элемент отсутствует. Найди фактический доступный элемент, не угадывай ID."
        RejectionReason.SCREEN_CHANGED -> "Интерфейс изменился до нажатия. Сопоставь свежий экран с подцелью и пересмотри переход."
        RejectionReason.WINDOW_CHANGED -> "Активное окно изменилось. Проверь приложение и контекст, прежде чем выбрать действие."
        RejectionReason.TARGET_CHANGED -> "Идентичность или состояние цели изменились. Не используй прежнюю привязку."
        RejectionReason.UNSUPPORTED_NODE -> "Элемент не поддерживает запрошенное действие. Выбери подходящий доступный элемент."
        RejectionReason.EFFECT_PRECONDITION -> "Предусловие проверяемого эффекта не выполнено. Измени ожидаемый эффект или способ действия."
        RejectionReason.GOAL_CONSTRAINT -> "Действие несовместимо с исходной целью или ограничениями. Не меняй цель; ищи допустимый путь."
        RejectionReason.SCROLL_TARGET -> "Не найден однозначный доступный элемент для операции. Уточни выбор по свежему экрану."
        RejectionReason.NODE_CHANGED_OTHER, null ->
            "Действие отклонено до выполнения. Используй свежее наблюдение и измени подход."
    }

    fun render(outcome: ToolOutcome.RejectedBeforeAction): String =
        "Причина отказа ядра: " + (outcome.reason?.name ?: "UNCLASSIFIED") + ". " + hint(outcome.reason)
}
