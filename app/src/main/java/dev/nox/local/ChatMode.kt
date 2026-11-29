package dev.nox.local

internal enum class ChatMode(val wire: String, val cloudActiveKey: String, val localEffortKey: String) {
    CHAT("chat", "basic_chatgpt", "basic_chat_effort"),
    WORK("work", "active_chatgpt", "chat_effort");

    fun cloudEffort(model: ChatGptModel, requested: String): String? = when (this) {
        CHAT -> "none".takeIf { it in model.efforts }
        WORK -> requested.takeIf { it == "auto" || (it in workEfforts && it in model.efforts) }
    }

    companion object {
        const val PREF = "chat_mode"
        const val BASIC_MODEL = "basic_chatgpt_model"
        const val BASIC_ACCOUNT = "basic_chatgpt_account"
        val workEfforts = setOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

        fun fromPreference(value: String?, legacyCloudSelected: Boolean): ChatMode =
            entries.firstOrNull { it.wire == value } ?: if (legacyCloudSelected) WORK else CHAT

        fun basicModel(models: List<ChatGptModel>, vararg preferred: String): ChatGptModel? {
            val eligible = models.filter { "none" in it.efforts }
            return preferred.firstNotNullOfOrNull { slug -> eligible.firstOrNull { it.slug == slug } }
                ?: eligible.firstOrNull()
        }
    }
}
