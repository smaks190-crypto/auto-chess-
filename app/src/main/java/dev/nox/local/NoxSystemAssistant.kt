package dev.nox.local

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.Manifest
import android.app.assist.AssistStructure
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.widget.EditText
import android.widget.ImageButton
import kotlin.math.sin
import kotlin.math.pow
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.SystemClock
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object AssistantHandoff {
    const val EXTRA_TICKET = "dev.nox.local.ASSISTANT_TICKET"
    val gate = AssistantLaunchGate(SystemClock::elapsedRealtime, { UUID.randomUUID().toString() })
    fun issueDraft(context: Context, text: String, execute: Boolean = false): String? {
        val isActive = active(context)
        val unlocked = DeviceInteraction.unlocked(context)
        val ticket = when {
            execute -> gate.issueCommand(isActive, unlocked, text)
            text.isBlank() -> gate.issueOpenChat(isActive, unlocked)
            else -> gate.issueDraft(isActive, unlocked, text)
        } ?: return null
        Handler(Looper.getMainLooper()).postDelayed({ gate.expire(ticket) }, 5000L)
        return ticket
    }
    fun revoke() { gate.revoke() }
    fun active(context: Context): Boolean = runCatching {
        VoiceInteractionService.isActiveService(context, ComponentName(context, NoxSystemAssistant::class.java))
    }.getOrDefault(false)
}

/** Android owns this service's lifetime. Selection alone never starts a microphone. */
class NoxSystemAssistant : VoiceInteractionService() {
    companion object {
        private var readyService: java.lang.ref.WeakReference<NoxSystemAssistant>? = null
        internal var wakeCommand: Pair<String, Long>? = null
            private set
        internal fun takeWakeCommand(): String? {
            val value = wakeCommand
            wakeCommand = null
            return value?.takeIf { SystemClock.elapsedRealtime() < it.second }?.first
        }
        internal fun openFromWake(raw: String): Boolean {
            val service = readyService?.get() ?: return false
            if (!AssistantHandoff.active(service) || !DeviceInteraction.unlocked(service)) return false
            val command = AssistantVoiceCommand.fromResult(true, true, raw).orEmpty()
            wakeCommand = command to (SystemClock.elapsedRealtime() + 5000L)
            return runCatching { service.showSession(Bundle(), 0); true }.getOrElse {
                wakeCommand = null
                false
            }
        }
    }

    override fun onReady() {
        super.onReady()
        readyService = java.lang.ref.WeakReference(this)
        runCatching {
            // Android's own consent and per-app restrictions decide whether context is supplied.
            setDisabledShowContext(0)
        }
    }
    override fun onShutdown() {
        if (readyService?.get() === this) readyService = null
        wakeCommand = null
        AssistantHandoff.revoke()
        super.onShutdown()
    }
}

class NoxAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = NoxAssistantSession(this)
}

/** Capability tied to one visible external assistant invocation. */
internal class AssistantInvocationScreen(
    val allowed: () -> Boolean,
    val write: (File) -> Boolean
)

/** Use the existing microphone owner. System context is used only for a local screen question. */
private class NoxAssistantSession(private val ctx: Context) : VoiceInteractionSession(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private var status: TextView? = null
    private var input: EditText? = null
    private var talk: ImageButton? = null
    private var chat: ImageButton? = null
    private var send: ImageButton? = null
    private var wave: AssistantWave? = null
    private var panel: FrameLayout? = null
    private var service: NoxService? = null
    private var bound = false
    private var shown = false
    private var restricted = false
    private var inAppTarget: MainActivity? = null
    private var autoStartDeadline = 0L
    private var autoExecuteRecording = false
    private var session: Long? = null
    private var draftBefore = ""
    private var lastPartial = ""
    private var notice: String? = null
    private var answer: TextView? = null
    private data class PendingRequest(val text: String, val deadline: Long, val speak: Boolean)
    private var pendingCommand: PendingRequest? = null
    private var dictatedDraft: String? = null
    private var modelLoadAttempted = false
    private var requestId: Long? = null
    private var agentHandoff: CompletableFuture<Boolean>? = null
    private data class ScreenTarget(val bounds: Rect, val displayWidth: Int, val displayHeight: Int)
    private data class ScreenFrame(val image: Bitmap, val target: ScreenTarget)
    private val screenContext = AssistantScreenContext(SystemClock::elapsedRealtime, Bitmap::recycle)
    private var screenTarget: ScreenTarget? = null
    private var prepared = false
    private var screenConsumed = false
    @Volatile private var screenOpen = false
    @Volatile private var screenDeadline = 0L
    private var screenStatus = "callback_missing"
    private val expireScreen = Runnable { clearScreen("expired") }
    private fun dp(value: Int) = (value * ctx.resources.displayMetrics.density + .5f).toInt()
    private fun allowed() = shown && AssistantHandoff.active(ctx) &&
        (if (restricted) DeviceInteraction.lockedPanel(ctx) else DeviceInteraction.unlocked(ctx))

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (!shown) return
            service = (binder as? NoxService.LocalBinder)?.service
            service?.assistantPanelVisibility(true, restricted)
            if (pendingCommand != null) drainCommand() else maybeAutoStart()
            refresh()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            autoStartDeadline = 0L
            autoExecuteRecording = false
            if (session != null) input?.setText(draftBefore)
            session = null
            notice = "Ядро отключено"; refresh()
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (!shown) return
            if (!allowed()) {
                clearScreen("revoked")
                cancelRecording()
                if (restricted) hide() else refresh()
                return
            }
            maybeAutoStart()
            refresh()
            main.postDelayed(this, if (session != null) 40L else 100L)
        }
    }

    override fun onCreateContentView(): View {
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { hide() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val surface = FrameLayout(ctx).apply {
            isClickable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(Color.rgb(41, 41, 50))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.rgb(85, 82, 95))
            }
            clipToOutline = true
            elevation = dp(8).toFloat()
        }
        panel = surface
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(4))
        }
        status = TextView(ctx).apply {
            textSize = 11f
            setTextColor(Color.rgb(169, 161, 183))
            maxLines = 2
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }.also { content.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        answer = TextView(ctx).apply {
            textSize = 15f
            setTextColor(Color.rgb(244, 242, 248))
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        val answerScroll = object : android.widget.ScrollView(ctx) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED)
                    dp(160) else View.MeasureSpec.getSize(heightMeasureSpec)
                val height = minOf(dp(160), available)
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            isFillViewport = false
            addView(answer, FrameLayout.LayoutParams(-1, -2))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            visibility = View.GONE
        }
        content.addView(answerScroll)
        input = EditText(ctx).apply {
            hint = "Спроси что-нибудь…"
            contentDescription = "Сообщение для Нокс"
            setHintTextColor(Color.rgb(156, 153, 163))
            setTextColor(Color.rgb(244, 242, 248))
            textSize = 16f
            background = null
            setPadding(dp(2), dp(4), dp(2), dp(4))
            minHeight = dp(48)
            maxLines = 3
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(InputFilter.LengthFilter(2000))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (dictatedDraft != s?.toString()?.trim()) dictatedDraft = null
                    updateButtons()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        val controls = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chat = control(R.drawable.ic_nox_chat, "Открыть чат") { launch(false) }
            .also { controls.addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
        controls.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        talk = control(R.drawable.ic_nox_mic, "Начать диктовку") { toggleRecording() }
            .also { controls.addView(it, LinearLayout.LayoutParams(dp(48), dp(48))) }
        send = control(R.drawable.ic_nox_send, "Отправить команду") {
            val text = input?.text?.toString()?.trim().orEmpty()
            if (pendingCommand != null) {
                pendingCommand = null
                notice = "Запрос отменён"
                refresh()
            } else if (requestId != null) {
                if (requestId == service?.assistantRequestId) service?.cancelGeneration()
                refresh()
            } else if (session == null && text.isNotEmpty()) submitInPlace(text, speak = text == dictatedDraft)
        }.also { controls.addView(it, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(5) }) }
        controls.addView(control(R.drawable.ic_nox_close, "Закрыть") { hide() },
            LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(5) })
        content.addView(controls, LinearLayout.LayoutParams(-1, -2))
        wave = AssistantWave(ctx).also {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            it.visibility = View.GONE
            content.addView(it, LinearLayout.LayoutParams(dp(88), dp(10)))
        }
        surface.addView(content, FrameLayout.LayoutParams(-1, -2))
        val params = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        params.setMargins(dp(12), 0, dp(12), dp(10))
        root.addView(surface, params)
        surface.requestFocus()
        refresh()
        return root
    }

    private fun control(icon: Int, label: String, click: () -> Unit): ImageButton = ImageButton(ctx).apply {
        setImageResource(icon)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        contentDescription = label
        backgroundTintList = null
        val surface = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(47, 46, 51))
        }
        background = RippleDrawable(ColorStateList.valueOf(Color.rgb(94, 82, 120)), surface, null)
        isFocusable = true
        setOnClickListener { click() }
    }

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        inAppTarget = MainActivity.foregroundAssistantTarget()?.takeIf {
            DeviceInteraction.unlocked(ctx) && it.assistantCanStayInChat() &&
                NoxSystemAssistant.wakeCommand?.first.isNullOrBlank()
        }
        val contextFlags = SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT
        val eligible = !prepared && inAppTarget == null && NoxSystemAssistant.wakeCommand == null &&
            DeviceInteraction.unlocked(ctx) && AssistantHandoff.active(ctx) &&
            (showFlags and contextFlags) == contextFlags && permitsScreenContext()
        prepared = true
        screenContext.begin(eligible)
        if (eligible) {
            screenOpen = true
            screenDeadline = SystemClock.elapsedRealtime() + AssistantScreenContext.MAX_AGE_MS
            screenStatus = "callback_missing"
            main.postDelayed(expireScreen, AssistantScreenContext.MAX_AGE_MS)
        } else clearScreen("not_requested")
        // Disable UI before Android creates or shows the assistant window.
        setUiEnabled(inAppTarget == null)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val target = inAppTarget?.takeIf { DeviceInteraction.unlocked(ctx) }
        inAppTarget = null
        if (target == null) setUiEnabled(true)
        val wake = NoxSystemAssistant.takeWakeCommand()
        if (target != null) {
            target.acceptAssistantInvocation()
            main.post { hide(); finish() }
            return
        }
        getWindow().window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.06f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        val newlyShown = !shown
        if (newlyShown) restricted = DeviceInteraction.lockedPanel(ctx)
        shown = true; notice = null
        service?.assistantPanelVisibility(true, restricted)
        if (newlyShown) autoStartDeadline = if (allowed() && wake.isNullOrBlank())
            SystemClock.elapsedRealtime() + AssistantAutoListen.MAX_WAIT_MS else 0L
        if (newlyShown && wake.isNullOrBlank()) android.util.Log.i("NoxVoice", "assistant_panel_shown")
        if (!wake.isNullOrBlank() && allowed() && !restricted) {
            autoStartDeadline = 0L
            modelLoadAttempted = false
            pendingCommand = PendingRequest(wake, SystemClock.elapsedRealtime() + 120_000L, speak = true)
            input?.setText(wake)
        }
        if (allowed() && !bound) {
            bound = runCatching { ctx.bindService(Intent(ctx, NoxService::class.java), connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        }
        panel?.apply {
            requestFocus()
            if (ValueAnimator.areAnimatorsEnabled()) {
                alpha = 0f; translationY = dp(12).toFloat()
                animate().alpha(1f).translationY(0f).setDuration(180L).start()
            }
        }
        if (pendingCommand != null) drainCommand() else maybeAutoStart()
        refresh()
        main.removeCallbacks(tick); main.post(tick)
    }

    override fun onHide() {
        val handoff = agentHandoff
        agentHandoff = null
        shown = false
        release()
        super.onHide()
        handoff?.complete(true)
        // Source callbacks do not carry invocation IDs. End the binder session before reusing UI.
        runCatching { finish() }
    }

    override fun onDestroy() {
        agentHandoff?.complete(false)
        agentHandoff = null
        shown = false
        release()
        super.onDestroy()
    }

    /** Called on the service worker only after routing a real request to AGENT.
     * Do not observe or launch until Android acknowledges hiding this window. */
    private fun handoffToAgent(): Boolean {
        val ready = CompletableFuture<Boolean>()
        main.post {
            if (ready.isDone || restricted || !allowed() || requestId == null || service?.busy != true || agentHandoff != null) {
                ready.complete(false)
            } else {
                val started = runCatching {
                    ctx.startService(Intent(ctx, NoxService::class.java).setAction(NoxService.KEEP_ALIVE)) != null
                }.getOrDefault(false)
                if (!started) ready.complete(false)
                else {
                    agentHandoff = ready
                    if (runCatching { hide() }.isFailure) {
                        agentHandoff = null
                        ready.complete(false)
                    }
                }
            }
        }
        return try { ready.get(5, TimeUnit.SECONDS) }
        catch (_: Exception) {
            ready.complete(false)
            main.post { if (agentHandoff === ready) agentHandoff = null }
            false
        }
    }

    private fun release() {
        clearScreen("revoked")
        main.removeCallbacks(tick)
        inAppTarget = null
        autoStartDeadline = 0L
        pendingCommand = null
        dictatedDraft = null
        requestId = null
        showAnswer("")
        cancelRecording()
        service?.assistantPanelVisibility(false)
        restricted = false
        wave?.setListening(false, 0f, false)
        panel?.animate()?.cancel()
        if (bound) { bound = false; runCatching { ctx.unbindService(connection) } }
        service = null
        input?.setText("")
        notice = null
    }

    override fun onLockscreenShown() {
        clearScreen("revoked")
        super.onLockscreenShown()
    }

    private fun permitsScreenContext(): Boolean = runCatching {
        (getUserDisabledShowContext() and (SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)) == 0
    }.getOrDefault(false)

    private fun screenAllowed() = screenOpen && SystemClock.elapsedRealtime() < screenDeadline &&
        DeviceInteraction.unlocked(ctx) && AssistantHandoff.active(ctx) && permitsScreenContext()

    private fun clearScreen(reason: String) {
        main.removeCallbacks(expireScreen)
        screenOpen = false
        screenTarget = null
        screenStatus = reason
        screenContext.clear()
    }

    override fun onHandleAssist(state: AssistState) {
        if (screenConsumed || !screenAllowed()) return
        val target = runCatching { assistantScreenTarget(state) }.getOrNull()
        if (target == null || screenTarget != null) {
            clearScreen("target_rejected")
            return
        }
        screenTarget = target
        screenContext.targetObserved(true)
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (screenConsumed || !screenAllowed()) {
            screenshot?.recycle()
            return
        }
        if (screenshot == null || screenshot.width.toLong() * screenshot.height > 12_000_000L) {
            screenshot?.recycle()
            clearScreen("image_rejected")
            return
        }
        screenContext.imageObserved(screenshot)
    }

    @Suppress("DEPRECATION")
    private fun assistantScreenTarget(state: AssistState): ScreenTarget? {
        if (!state.isFocused || state.count != 1) return null
        val structure = state.assistStructure ?: return null
        val pkg = structure.activityComponent?.packageName ?: return null
        if (pkg == ctx.packageName || pkg in setOf("android", "com.android.systemui", "com.android.settings",
                "dev.nox.local", "dev.nox.local.dev") || pkg.contains("permissioncontroller") ||
            pkg.contains("packageinstaller") || structure.windowNodeCount != 1) return null
        val window = structure.getWindowNodeAt(0)
        if (window.displayId != Display.DEFAULT_DISPLAY || !safeRoot(window.rootViewNode)) return null
        val display = ctx.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val size = Point().also(display::getRealSize)
        val left = window.left
        val top = window.top
        val width = window.width
        val height = window.height
        if (left < 0 || top < 0 || width <= size.x / 2 || height <= size.y / 2 ||
            width > size.x - left || height > size.y - top) return null
        val bounds = Rect(left, top, left + width, top + height)
        val windowManager = ctx.createDisplayContext(display).getSystemService(WindowManager::class.java) ?: return null
        val insets = windowManager.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        if (!bounds.intersect(insets.left, insets.top, size.x - insets.right, size.y - insets.bottom)) return null
        return ScreenTarget(bounds, size.x, size.y)
    }

    private fun safeRoot(root: AssistStructure.ViewNode): Boolean {
        val remaining = ArrayDeque<AssistStructure.ViewNode>()
        remaining.add(root)
        var examined = 0
        while (remaining.isNotEmpty()) {
            val node = remaining.removeLast()
            if (++examined > 500 || node.isAssistBlocked) return false
            val type = node.inputType
            val variation = type and InputType.TYPE_MASK_VARIATION
            when (type and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> if (variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                        InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) return false
                InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return false
            }
            if (node.childCount > 500 - examined - remaining.size) return false
            for (index in 0 until node.childCount) remaining.add(node.getChildAt(index))
        }
        return true
    }

    private fun writeInvocationScreen(file: File): Boolean {
        val claimed = CompletableFuture<ScreenFrame?>()
        if (!main.post {
                val target = screenTarget
                val image = if (screenAllowed() && target != null) screenContext.take() else null
                if (image == null || target == null) {
                    android.util.Log.i("NoxVision", "route=screen assist=$screenStatus")
                    claimed.complete(null)
                } else {
                    screenConsumed = true
                    screenTarget = null
                    screenStatus = "consumed"
                    if (!claimed.complete(ScreenFrame(image, target))) image.recycle()
                }
            }) return false
        val frame = try {
            claimed.get(1000, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            if (!claimed.complete(null)) claimed.getNow(null)?.image?.recycle()
            if (error is InterruptedException) Thread.currentThread().interrupt()
            return false
        } ?: return false
        val image = frame.image
        val target = frame.target
        try {
            if (!screenAllowed() || image.width != target.displayWidth || image.height != target.displayHeight)
                return false
            val bounds = target.bounds
            val crop = Bitmap.createBitmap(image, bounds.left, bounds.top, bounds.width(), bounds.height())
            try {
                val ratio = (1280.0 / maxOf(crop.width, crop.height)).coerceAtMost(1.0)
                val scaled = if (ratio == 1.0) crop else Bitmap.createScaledBitmap(crop,
                    (crop.width * ratio).toInt().coerceAtLeast(1), (crop.height * ratio).toInt().coerceAtLeast(1), true)
                try {
                    return screenAllowed() &&
                        file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) } &&
                        file.length() in 1L..2_000_000L && screenAllowed()
                } finally { if (scaled !== crop) scaled.recycle() }
            } finally { if (crop !== image) crop.recycle() }
        } finally {
            image.recycle()
        }
    }

    private fun maybeAutoStart() {
        if (autoStartDeadline == 0L) return
        when (AssistantAutoListen.decide(autoStartDeadline, SystemClock.elapsedRealtime(),
            allowed() && session == null && pendingCommand == null && requestId == null &&
                input?.text.isNullOrBlank(), service?.canStartWebDictation(restricted) == true)) {
            AssistantAutoListen.Decision.WAIT -> Unit
            AssistantAutoListen.Decision.CANCEL -> autoStartDeadline = 0L
            AssistantAutoListen.Decision.START -> {
                autoStartDeadline = 0L
                toggleRecording()
            }
        }
    }

    private fun toggleRecording() {
        autoStartDeadline = 0L
        if (!allowed()) { refresh(); return }
        val s = service ?: run { notice = "Ядро подключается"; refresh(); return }
        session?.let {
            // A manual stop may retain partial text, never run an unfinished command.
            autoExecuteRecording = false
            s.stopWebDictation(it); refresh(); return
        }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            notice = "Разреши микрофон в чате Нокс"; refresh(); return
        }
        draftBefore = input?.text?.toString().orEmpty()
        lastPartial = ""; notice = null
        input?.clearFocus()
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
            ?.hideSoftInputFromWindow(input?.windowToken, 0)
        session = s.startWebDictation(restricted)
        autoExecuteRecording = session != null
        if (session == null) notice = if (s.busy) "Нокс занят" else "Микрофон недоступен"
        refresh()
    }

    private fun cancelRecording() {
        autoStartDeadline = 0L
        autoExecuteRecording = false
        val id = session ?: return
        session = null
        service?.cancelWebDictation(id)
        input?.setText(draftBefore)
        lastPartial = ""
    }

    private fun joined(text: String) = listOf(draftBefore.trimEnd(), text.trim()).filter { it.isNotEmpty() }.joinToString(" ").take(2000)

    private fun showAnswer(text: String) {
        answer?.apply {
            if (this.text.toString() != text) this.text = text
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
            (parent as? View)?.visibility = visibility
        }
    }

    private fun submitInPlace(text: String, speak: Boolean) {
        if (!allowed() || session != null || requestId != null || pendingCommand != null ||
            text.isBlank() || text.length > 2000) return
        autoStartDeadline = 0L
        showAnswer("")
        notice = null
        modelLoadAttempted = false
        dictatedDraft = null
        pendingCommand = PendingRequest(text, SystemClock.elapsedRealtime() + 120_000L, speak)
        drainCommand()
        refresh()
    }

    private fun drainCommand() {
        val (command, deadline, speak) = pendingCommand ?: return
        if (!allowed() || SystemClock.elapsedRealtime() >= deadline) {
            pendingCommand = null
            notice = "Команда отменена или истекло время ожидания"
            return
        }
        val s = service ?: return
        if (s.busy) return
        val timer = LockedAssistantPolicy.timerRequested(command) || LockedAssistantPolicy.cancelTimerRequested(command)
        val deterministic = timer || NativeCommands.parse(command) != null || ExtraTools.parse(command) != null || if (restricted)
            LockedAssistantPolicy.needsUnlock(command) || LockedAssistantPolicy.publicSearch(command) ||
                AssistantVoiceCommand.isScreenRequest(command)
            else GoalState(command).requiresNoModel || s.canPlanWithChatGpt(command)
        // A screen question chooses its installed visual model in ask(), on the request worker.
        if (s.loaded == null && !deterministic && !AssistantVoiceCommand.isScreenRequest(command) &&
            !modelLoadAttempted && AssistantVoiceCommand.dedicatedToolUnavailable(command) == null) {
            modelLoadAttempted = true
            if (s.prepareAssistantModel(restricted)) {
                notice = "Загружаю локальную модель…"
                return
            }
        }
        pendingCommand = null
        requestId = if (restricted) s.askLockedInPlace(command, speak = speak)
            else s.askInPlace(command, speak = speak, prepareAgent = ::handoffToAgent,
                screen = if (AssistantVoiceCommand.isScreenRequest(command) && permitsScreenContext())
                    AssistantInvocationScreen(::screenAllowed, ::writeInvocationScreen) else null)
        if (requestId == null) notice = "Не удалось запустить команду"
        else {
            notice = null
            input?.setText(command)
        }
    }

    private fun refresh() {
        val permitted = allowed()
        val s = service
        var burst = false
        val id = session
        if (id != null) {
            if (!permitted || s == null || s.webDictationSession != id) {
                cancelRecording()
            } else if (s.webDictationActive) {
                val partial = s.recognizedText
                burst = partial.isNotEmpty() && partial != lastPartial
                if (partial != lastPartial) {
                    lastPartial = partial
                    input?.setText(joined(partial))
                }
            } else {
                val final = s.webDictationResult
                val command = AssistantVoiceCommand.fromResult(autoExecuteRecording, s.webDictationFinal, final)
                autoExecuteRecording = false
                input?.setText(joined(final))
                dictatedDraft = if (final.isNotBlank()) input?.text?.toString()?.trim() else null
                session = null
                s.cancelWebDictation(id)
                notice = if (final.isEmpty()) (if (restricted) "Речь не распознана" else s.status) else null
                if (command != null && allowed() && !s.busy) {
                    submitInPlace(command, speak = true)
                    return
                }
            }
        }
        if (permitted) drainCommand()
        val running = requestId?.let { s != null && s.assistantRequestId == it && s.busy } == true
        requestId?.let { id ->
            if (s != null && s.assistantRequestId == id && permitted) {
                if (running) showAnswer(if (restricted) "" else s.partial)
                else {
                    showAnswer(s.assistantReply.ifBlank { if (restricted) "Ответ не получен." else s.status })
                    requestId = null
                }
            } else requestId = null
        }
        val recording = session != null
        val message = when {
            !permitted -> "Разблокируй телефон"
            recording -> if (s?.status == "Слушаю…") "Слушаю…" else "Подключаю микрофон…"
            pendingCommand != null -> if (s == null) "Ядро подключается…" else if (restricted) "Подготавливаю запрос…" else s.status
            running -> if (restricted) "Думаю…" else s?.status ?: "Думаю…"
            autoStartDeadline != 0L -> if (restricted) "Подключаю микрофон…" else s?.status ?: "Ядро подключается…"
            notice != null -> notice
            s == null -> "Ядро подключается…"
            restricted -> "Разговор и таймер · экран заблокирован"
            else -> null
        }
        status?.apply {
            if (text.toString() != message.orEmpty()) text = message.orEmpty()
            visibility = if (message == null) View.GONE else View.VISIBLE
        }
        input?.apply {
            isFocusableInTouchMode = permitted && !recording
            isFocusable = permitted && !recording
            isCursorVisible = permitted && !recording
        }
        wave?.setListening(recording && permitted, s?.manualVoiceLevel ?: 0f, burst)
        updateButtons()
    }

    private fun updateButtons() {
        val permitted = allowed()
        val recording = session != null
        talk?.apply {
            val enabled = permitted && service != null && (recording || service?.busy == false)
            isEnabled = enabled
            alpha = if (enabled) 1f else .45f
            val label = if (recording) "Остановить диктовку" else "Начать голосовую команду"
            if (contentDescription != label) {
                setImageResource(if (recording) R.drawable.ic_nox_stop else R.drawable.ic_nox_mic)
                contentDescription = label
            }
        }
        chat?.apply { isEnabled = permitted && !restricted && !recording; alpha = if (isEnabled) 1f else .45f }
        send?.apply {
            val running = requestId != null || pendingCommand != null
            visibility = if (running || (!recording && !input?.text.isNullOrBlank())) View.VISIBLE else View.GONE
            isEnabled = permitted && (running || service?.busy == false)
            val label = if (running) "Отменить запрос" else "Отправить команду"
            if (contentDescription != label) {
                contentDescription = label
                setImageResource(if (running) R.drawable.ic_nox_stop else R.drawable.ic_nox_send)
            }
        }
    }

    private fun launch(submit: Boolean, draft: String = "", execute: Boolean = false) {
        if (!allowed() || restricted || session != null || !DeviceInteraction.unlocked(ctx)) { refresh(); return }
        autoStartDeadline = 0L
        val text = if (submit) draft.trim() else input?.text?.toString()?.trim().orEmpty()
        val ticket = AssistantHandoff.issueDraft(ctx, text, execute) ?: return
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        intent.putExtra(AssistantHandoff.EXTRA_TICKET, ticket)
        try { ctx.startActivity(intent); hide() }
        catch (_: RuntimeException) {
            AssistantHandoff.revoke()
            notice = "Не удалось открыть чат"; refresh()
        }
    }
}

/** Low-cost coloured point field, driven only by the actual recording level. */
private class AssistantWave(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = IntArray(80) { i -> Color.HSVToColor(floatArrayOf((310f - i * 3.35f + 360f) % 360f, .64f, 1f)) }
    private var active = false
    private var level = 0f
    private var smooth = 0f
    private var pulseAt = 0L
    private val density = resources.displayMetrics.density

    fun setListening(listening: Boolean, amplitude: Float, burst: Boolean) {
        active = listening
        level = if (listening) amplitude.coerceIn(0f, 1f) else 0f
        if (burst && listening) pulseAt = SystemClock.uptimeMillis()
        visibility = if (listening) VISIBLE else GONE
        if (!listening) { smooth = 0f; pulseAt = 0L }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!active || !isShown || width == 0 || height == 0) return
        val animated = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        smooth = if (animated) VoiceMeter.follow(smooth, level) else level
        val cols = (width / (4.0f * density)).toInt().coerceIn(24, 80)
        val t = if (animated) now / 330.0 else 0.0
        for (i in 0 until cols) {
            val u = i.toFloat() / (cols - 1)
            val envelope = sin(u * Math.PI).pow(1.7).toFloat()
            val ridge = envelope * smooth * (.78f + .22f * sin(i * .24 + t).toFloat())
            val count = (ridge * 11f).toInt().coerceIn(0, 11)
            val x = (i + .5f) * width / cols
            for (j in 0..count) {
                paint.color = colors[i * (colors.size - 1) / (cols - 1)]
                paint.alpha = ((.24f + .76f * smooth) * (1f - j * .04f) * 255).toInt().coerceIn(0, 255)
                canvas.drawCircle(x, height - (j + 1f) * height / 13f, 1.05f * density, paint)
            }
        }
        val age = (now - pulseAt) / 1000f
        if (animated && pulseAt != 0L && age in 0f..0.7f) {
            for (i in 0..16) {
                paint.color = colors[(i * 11) % colors.size]
                paint.alpha = ((1f - age / .7f) * 175).toInt()
                canvas.drawCircle(width * (.22f + i * .033f) + sin(i + t).toFloat() * 7f * density,
                    height * (1f - age), .9f * density, paint)
            }
        }
        if (animated) postInvalidateOnAnimation()
    }
}

/** Android requires a recognition-service component in assistant metadata for compatibility.
 * Not a general dictation provider: reject third-party recognition without recording anything.
 * All actual Nox recognition remains in NoxService / SilentRecognizer. */
class NoxAssistantRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onStopListening(listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_CLIENT)
    }
    override fun onCancel(listener: Callback) = Unit
}
