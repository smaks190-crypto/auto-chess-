package dev.nox.local

internal data class AgentCaption(val text: String, val stoppable: Boolean)

internal data class AgentOverlayControls(val stopChip: Boolean, val speechCaption: Boolean)

internal object AgentCaptionPolicy {
    fun stopSurfaceAvailable(chatVisible: Boolean, chipAttached: Boolean,
        chipVisible: Boolean, chipInteractive: Boolean): Boolean =
        chatVisible || (chipAttached && chipVisible && chipInteractive)

    fun activeControls(chatVisible: Boolean, agentRunning: Boolean, cancelled: Boolean,
        unlocked: Boolean): AgentOverlayControls {
        if (chatVisible || !unlocked) return AgentOverlayControls(false, false)
        return if (agentRunning) AgentOverlayControls(!cancelled, false)
        else AgentOverlayControls(false, true)
    }

    fun select(chatVisible: Boolean, action: String?, speech: String): AgentCaption? {
        if (chatVisible) return null
        if (!action.isNullOrBlank()) return AgentCaption(action, true)
        return speech.takeIf { it.isNotBlank() }?.let { AgentCaption(it, false) }
    }

    fun overlay(background: Boolean, agentRunning: Boolean, unlocked: Boolean, granted: Boolean) =
        (background || agentRunning) && unlocked && granted
}
