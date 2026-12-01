package dev.nox.local

/** Main-thread owner of one contextual frame from one Android assistant invocation. */
internal class AssistantScreenContext<T : Any>(
    private val clock: () -> Long,
    private val dispose: (T) -> Unit
) {
    companion object {
        const val MAX_AGE_MS = 90_000L
    }

    private var began = false
    private var startedAt: Long? = null
    private var targetVerified = false
    private var frame: T? = null

    fun begin(eligible: Boolean) {
        // Android does not attach a show generation to screenshot callbacks.
        if (began || !eligible) {
            clear()
            return
        }
        began = true
        startedAt = clock()
    }

    fun targetObserved(allowedSingleFocusedWindow: Boolean) {
        if (!active() || !allowedSingleFocusedWindow || targetVerified) {
            clear()
            return
        }
        targetVerified = true
    }

    fun imageObserved(image: T?) {
        val duplicate = frame === image
        if (!active() || image == null || frame != null) {
            clear()
            if (image != null && !duplicate) dispose(image)
            return
        }
        frame = image
    }

    fun available(): Boolean = active() && targetVerified && frame != null

    /** Transfers the frame and its disposal responsibility to the caller. */
    fun take(): T? {
        if (!available()) return null
        val owned = frame
        frame = null
        clear()
        return owned
    }

    fun clear() {
        began = true
        startedAt = null
        targetVerified = false
        val discarded = frame
        frame = null
        discarded?.let(dispose)
    }

    private fun active(): Boolean {
        val started = startedAt ?: return false
        if (clock() - started in 0 until MAX_AGE_MS) return true
        clear()
        return false
    }
}
