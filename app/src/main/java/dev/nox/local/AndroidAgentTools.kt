package dev.nox.local

import android.accessibilityservice.AccessibilityService
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.os.Build
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.Debug
import android.os.Trace
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.nox.program.Snapshot as ProgramSnapshot
import dev.nox.program.World
import dev.nox.program.WorldNode
import java.io.File
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** One instance per user task. Screen data and node handles never leave the device. */
internal class AndroidAgentTools(
    private val context: Context,
    private val cancelled: () -> Boolean,
    announce: (String) -> Unit,
    private val canLaunchDirectly: () -> Boolean = { false },
    private val goal: GoalState = GoalState(""),
    private val onResultVerified: () -> Unit = {},
    private val beforeMutation: () -> Unit = {},
    private val mutationObserved: (AgentDecision.Tool, ToolOutcome, Int?) -> Unit = { _, _, _ -> },
    private val cloudRequest: String = "",
    private val diagnostic: (AgentTraceEvent) -> Unit = {},
    // Only the active, journal-backed task constructor may provide a program port.
    private val journaledProgramPort: Boolean = false
) {
    private val actionGate = AgentActionGate(cancelled, announce)
    private val main = Handler(Looper.getMainLooper())
    private val uiTraceIds = AtomicLong()
    private val runningUi = AtomicInteger()
    // Accessed only by tasks on the main thread.
    private var activeUiBudget: UiOperationBudget? = null
    private val apps = mutableMapOf<String, String>()
    fun discoveredApp(pkg: String): Boolean = pkg in apps
    private val observationVersions = ObservationVersions()
    private var snapshot: Screen? = null
        set(value) {
            field = value
            if (value == null) observationVersions.clear()
            else observationVersions.publish(value.capturedAtMs)
        }

    fun observationStamp(): ObservationStamp? = observationVersions.current
    fun bindDecision(anchor: ObservationStamp?, decision: AgentDecision): AgentDecision =
        observationVersions.bind(anchor, decision)
    private var cloudClickIds = emptySet<String>()
    private var cloudTypeTarget: Pair<Screen, String>? = null
    private var cloudDecision: AgentDecision.Tool? = null
    private var cloudCorrection = ""
    private var visualFrame: PlannerFrame? = null
    private var visualProjection: PlannerProjection? = null
    private val cloudSearchRequested = Regex(
        "(?iu)(?<![\\p{L}\\p{N}])(?:найди|найдите|поищи|поищите|ищи|искать|поиск|find|search|look up)(?![\\p{L}\\p{N}])"
    ).containsMatchIn(cloudRequest)
    private var calcPlan: CalcPlanPermit? = null
    private var expectedLaunch: String? = null
    // A single serial, journal-backed port per task. Never recreate it after UNKNOWN.
    private var programPortActive = false
    private var programPackage: String? = null
    private val grantPrefs = context.getSharedPreferences("nox_agent_grants", Context.MODE_PRIVATE)
    private val permissions = AgentPermissionPolicy(
        saved = { pkg -> grantPrefs.getString(pkg, null)?.let { runCatching { AppGrant.valueOf(it) }.getOrNull() } },
        persist = { pkg, grant -> check(grantPrefs.edit().putString(pkg, grant.name).commit()) { "Не удалось сохранить разрешение" } }
    )

    private data class Node(val id: String, val path: List<Int>, val label: String, val kind: String,
        val resource: String, val hint: String, val bounds: String, val clickable: Boolean, val editable: Boolean,
        val scrollable: Boolean, val enabled: Boolean, val identity: NodeIdentity,
        val semanticState: NodeSemanticState? = null)
    private data class PlannerFrame(val screen: Screen, val stillAllowed: () -> Boolean)
    private data class PlannerProjection(val frame: PlannerFrame, val roles: Map<String, String>)
    private class VisualPlannerIdentity(private val screen: Screen) {
        override fun equals(other: Any?): Boolean = other is VisualPlannerIdentity && screen == other.screen
        override fun hashCode(): Int = screen.hashCode()
        override fun toString(): String = "VisualPlannerIdentity"
    }
    private class Screen(val pkg: String, val window: Int, val nodes: List<Node>,
        val geometry: GeometryReading = GeometryReading(GeometryReadCode.NOT_REQUESTED),
        val completeProjection: Boolean = false,
        val targetContext: ProgramTargetContext? = null) {
        private val structural = ScreenIdentity(pkg, window, nodes)
        override fun equals(other: Any?): Boolean = other is Screen && structural == other.structural
        override fun hashCode(): Int = structural.hashCode()
        fun sameForAction(other: Screen): Boolean =
            exactScreenMatch(structural, other.structural, geometry, other.geometry)
        fun recoveryMatches(other: Screen, target: Node, candidate: Node, explained: () -> Boolean): Boolean =
            arithmeticRecoveryMatch(structural, other.structural, geometry, other.geometry, target, candidate,
                candidate.enabled && candidate.clickable && candidate.identity.visible && !candidate.identity.password,
                explained)
        // Freshness and optional diagnostic metadata do not change structural equality.
        val capturedAtMs = SystemClock.elapsedRealtime()
        fun describe(): String = buildString {
            append("Активное приложение: ").append(pkg).append('\n')
            nodes.forEach { n ->
                append(n.id).append(" | ").append(n.kind).append(" | ").append(n.label)
                if (n.hint.isNotBlank() && n.hint != n.label) append(" [hint: ").append(n.hint).append("]")
                if (n.resource.isNotBlank()) append(" [resource: ").append(n.resource.substringAfterLast('/')).append("]")
                if (n.enabled && n.clickable) append(" [click]")
                if (n.enabled && n.editable) append(" [type]")
                if (n.enabled && n.scrollable) append(" [scroll]")
                if (!n.enabled) append(" [disabled]")
                append('\n')
            }
        }.take(7200)
    }

    private fun checkActive() {
        if (cancelled() || !DeviceInteraction.unlocked(context)) throw AgentDenied()
    }
    private fun nav(): NoxNavigationService {
        NoxNavigationService.current?.let { return it }
        val code = NoxNavigationService.connectionCode(context)
        Log.w("NoxLC", "nav_missing code=$code pid=${android.os.Process.myPid()} t=${SystemClock.elapsedRealtime()}")
        throw AgentToolUnavailable(when (code) {
            "ACCESSIBILITY_DISABLED" -> "Управление экраном Нокс отключено в специальных возможностях."
            "SERVICE_RECONNECTING", "BOUND" -> "Служба управления экраном временно недоступна; возможно, переподключается."
            else -> "Не удалось проверить состояние службы управления экраном."
        })
    }
    private fun checkUiBudget() {
        if (cancelled()) throw AgentDenied()
        activeUiBudget?.check()
    }
    private fun <T> ui(timeoutMillis: Long = 5000, block: () -> T): T {
        checkActive()
        val id = uiTraceIds.incrementAndGet()
        val budget = UiOperationBudget(timeoutMillis, SystemClock::elapsedRealtime)
        val inFlight = runningUi.get()
        val task = FutureTask<T> {
            budget.start()
            runningUi.incrementAndGet()
            activeUiBudget = budget
            val cpu = Debug.threadCpuTimeNanos()
            var result = "OK"
            Trace.beginSection("NoxCapture#$id")
            try {
                checkActive()
                budget.check()
                block()
            } catch (e: Exception) {
                result = if (e is AgentUiTimeout) "DEADLINE" else e.javaClass.simpleName
                throw e
            } finally {
                budget.end()
                Trace.endSection()
                activeUiBudget = null
                runningUi.decrementAndGet()
                Log.i("NoxCapture", "id=$id result=$result stage=${budget.stage} queueMs=${budget.queueMs()} rootMs=${budget.rootMs} walkMs=${budget.walkMs} runMs=${budget.runMs()} cpuMs=${(Debug.threadCpuTimeNanos() - cpu) / 1000000} nodes=${budget.nodes} getChild=${budget.childCalls} inFlightAtPost=$inFlight")
            }
        }
        if (!main.post(task)) {
            task.cancel(false)
            throw AgentToolUnavailable("UI-поток недоступен. Задача остановлена.")
        }
        return try {
            awaitAgentUi(task, budget.remaining())
        } catch (e: AgentUiTimeout) {
            budget.cancel()
            Log.w("NoxCapture", "TIMEOUT id=$id state=${budget.timeoutState()} stage=${budget.stage} queueMs=${budget.queueMs()} runMs=${budget.runMs()} nodes=${budget.nodes} getChild=${budget.childCalls}")
            throw e
        } finally {
            // Also stop an already-running read when awaitAgentUi is interrupted.
            budget.cancel()
            main.removeCallbacks(task)
        }
    }
    private fun screenRoot(): AccessibilityNodeInfo? {
        checkUiBudget()
        val budget = activeUiBudget
        budget?.stage = "ROOT"
        val started = SystemClock.elapsedRealtime()
        try {
            return nav().rootInActiveWindow.also { checkUiBudget() }
        } finally {
            if (budget != null) budget.rootMs += SystemClock.elapsedRealtime() - started
        }
    }
    private fun screenChild(node: AccessibilityNodeInfo, index: Int): AccessibilityNodeInfo? {
        checkUiBudget()
        activeUiBudget?.let { it.childCalls++ }
        return node.getChild(index).also { checkUiBudget() }
    }
    private fun identity(node: AccessibilityNodeInfo): NodeIdentity = NodeIdentity(
        node.packageName?.toString().orEmpty(), node.viewIdResourceName.orEmpty(),
        node.className?.toString().orEmpty(), node.text?.toString(), node.contentDescription?.toString(),
        Rect().also { node.getBoundsInScreen(it) }.toShortString(),
        node.isEnabled, node.isVisibleToUser, node.isPassword, node.isClickable, node.isEditable, node.isScrollable
    )
    private fun semanticState(node: AccessibilityNodeInfo) = NodeSemanticState(
        node.isCheckable, node.isChecked, node.isSelected, node.isFocused, node.stateDescription?.toString())

    /** Only the already-authorized active window; never read other window contents. */
    private fun windowGeometry(root: AccessibilityNodeInfo): GeometryReading {
        checkUiBudget()
        val rootBounds = Rect().also { root.getBoundsInScreen(it) }.toShortString()
        if (Build.VERSION.SDK_INT < 34) return GeometryReading(GeometryReadCode.API_UNAVAILABLE, rootBounds = rootBounds)
        val service = nav()
        if (service.serviceInfo.flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0)
            return GeometryReading(GeometryReadCode.FLAG_DISABLED, rootBounds = rootBounds)
        val matches = service.windows.filter { it.id == root.windowId }
        if (matches.size != 1) return GeometryReading(if (matches.isEmpty())
            GeometryReadCode.NO_WINDOW_MATCH else GeometryReadCode.DUPLICATE_WINDOW, rootBounds = rootBounds)
        val window = matches.single()
        val geometry = WindowGeometry(rootBounds,
            Rect().also { window.getBoundsInScreen(it) }.toShortString(),
            window.displayId, window.isActive, window.isFocused,
            window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION)
        checkUiBudget()
        return GeometryReading(GeometryReadCode.OK, geometry)
    }

    private fun resolveNode(before: Screen, target: Node): AccessibilityNodeInfo {
        activeUiBudget?.stage = "RESOLVE"
        val root = screenRoot() ?: throw NodeChanged("NO_ROOT")
        activeUiBudget?.stage = "RESOLVE"
        if (root.windowId != before.window || root.packageName?.toString() != before.pkg)
            throw NodeChanged("WINDOW")
        var node = root
        if (node.isPassword) throw NodeChanged("PASSWORD")
        for (index in target.path) {
            node = screenChild(node, index) ?: throw NodeChanged("MISSING")
            if (node.isPassword) throw NodeChanged("PASSWORD")
        }
        return node
    }
    private fun staleNode(e: NodeChanged): ToolOutcome {
        snapshot = null
        Log.w("NoxCapture", "NODE_CHANGED:${e.reason}")
        return ToolOutcome.RejectedBeforeAction("NODE_CHANGED:${e.reason}. Действие не выполнено. Сделай observe и выбери элемент заново.",
            RejectionFeedback.nodeChanged(e.reason))
    }
    private fun pause(ms: Long) {
        var remaining = ms
        while (remaining > 0) {
            checkActive()
            val delay = minOf(remaining, 100L)
            Thread.sleep(delay)
            remaining -= delay
        }
    }
    private fun permitted(pkg: String): Boolean {
        // Never operate on own UI, system permissions, lock screens, installers or settings.
        return (programPackage == null || programPackage == pkg) &&
            pkg.isNotBlank() && pkg != context.packageName &&
            pkg != "dev.nox.local" && pkg != "dev.nox.local.dev" &&
            pkg != "android" && pkg != "com.android.systemui" &&
            pkg != "com.android.settings" && pkg != "com.google.android.permissioncontroller" &&
            !pkg.contains("permissioncontroller") && !pkg.contains("packageinstaller")
    }
    private fun readScreen(root: AccessibilityNodeInfo = screenRoot() ?: error("Активный экран недоступен"),
                           verifyVisualPrivacy: Boolean = false,
                           collectGeometry: Boolean = goal.exactArithmetic || programPortActive): Screen {
        val budget = activeUiBudget
        budget?.stage = "WALK"
        val started = SystemClock.elapsedRealtime()
        try {
        val pkg = root.packageName?.toString().orEmpty()
        require(permitted(pkg) && goal.screenScopeAllows(pkg)) { "Этот экран не доступен агенту: " + pkg }
        require(permissions.allowed(pkg)) { "Нет разрешения на управление текущим приложением" }
        // Extra reads are scoped to exact arithmetic, program execution or the explicit read-only probe.
        val geometryAtStart = if (collectGeometry) windowGeometry(root)
            else GeometryReading(GeometryReadCode.NOT_REQUESTED)
        val nodes = mutableListOf<Node>()
        val contextNodes = if (programPortActive) mutableListOf<ContextNode>() else null
        var contextChars = 0
        var visited = 0
        var completeProjection = true
        fun walk(n: AccessibilityNodeInfo, path: List<Int>) {
            checkUiBudget()
            if (visited >= 450 || path.size > 20 || !verifyVisualPrivacy && nodes.size >= 90) {
                completeProjection = false
                if (verifyVisualPrivacy) throw AgentDenied("Не удалось полностью проверить окно для чтения.")
                return
            }
            visited++
            budget?.let { it.nodes++ }
            if (n.isPassword) {
                completeProjection = false
                if (verifyVisualPrivacy) throw AgentDenied("Окно содержит защищённое поле ввода.")
                return
            }
            if (n.isVisibleToUser && n.packageName?.toString() != pkg) completeProjection = false
            if (nodes.size < 90 && n.isVisibleToUser && n.packageName?.toString() == pkg) {
                val contextNode = if (contextNodes != null) {
                    val key = identity(n)
                    val hint = n.hintText?.toString()
                    val state = semanticState(n)
                    val fields = listOf(key.pkg, key.resource, key.cls, key.text, key.description, key.bounds,
                        hint, state.stateDescription)
                    if (fields.any { (it?.length ?: 0) > 4096 }) {
                        completeProjection = false
                        null
                    } else {
                        contextChars += fields.sumOf { it?.length ?: 0 }
                        if (contextChars > 65_536) {
                            completeProjection = false
                            null
                        } else ContextNode(path, key, hint, state, n.childCount).also { contextNodes.add(it) }
                    }
                } else null
                val label = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
                    .distinct().joinToString(" / ").replace(Regex("[\\r\\n\\t]+"), " ").take(180)
                if (label.isNotBlank() || n.isClickable || n.isEditable || n.isScrollable) {
                    val key = contextNode?.identity ?: identity(n)
                    nodes.add(Node((nodes.size + 1).toString(), path, label,
                        key.cls.substringAfterLast('.').ifBlank { "View" },
                        key.resource, n.hintText?.toString()?.take(180).orEmpty(), key.bounds, key.clickable, key.editable,
                        key.scrollable, key.enabled, key, contextNode?.state ?: if (collectGeometry) semanticState(n) else null))
                }
            }
            val children = n.childCount
            if (children > 100) completeProjection = false
            if (verifyVisualPrivacy && children > 100) throw AgentDenied("Не удалось полностью проверить окно для чтения.")
            for (i in 0 until children.coerceAtMost(100)) {
                if (!verifyVisualPrivacy && (visited >= 450 || nodes.size >= 90 || path.size >= 20)) {
                    completeProjection = false
                    break
                }
                val child = screenChild(n, i)
                if (child == null) {
                    completeProjection = false
                    if (verifyVisualPrivacy) throw AgentDenied("Не удалось полностью проверить окно для чтения.")
                    continue
                }
                walk(child, path + i)
            }
        }
        walk(root, emptyList())
        checkUiBudget()
        val geometryAtEnd = if (collectGeometry) screenRoot()?.takeIf {
            it.windowId == root.windowId && it.packageName?.toString() == pkg
        }?.let(::windowGeometry) ?: GeometryReading(GeometryReadCode.ROOT_CHANGED)
        else GeometryReading(GeometryReadCode.NOT_REQUESTED)
        val geometry = combineGeometry(geometryAtStart, geometryAtEnd)
        val targetContext = contextNodes?.let { ProgramTargetContext(pkg, root.windowId, geometry, it.toList()) }
        return Screen(pkg, root.windowId, nodes, geometry,
            completeProjection = completeProjection && nodes.size < 90 && visited < 450 &&
                (targetContext == null || targetContext.valid()), targetContext = targetContext)
        } finally {
            if (budget != null) budget.walkMs += SystemClock.elapsedRealtime() - started
        }
    }

    private fun Node.effectNode() = EffectNode(path, resource, kind, identity.text, hint,
        identity.description, editable, enabled)
    private fun Screen.effectFrame(seq: Long) = EffectFrame(seq, pkg, window, nodes.map { it.effectNode() })

    private fun Node.goalNode() = GoalNode(resource, label, id, hint, identity.description.orEmpty(),
        kind, enabled, clickable, editable, identity.text)
    private fun goalObservation(screen: Screen) =
        GoalObservation(goal.sequence(), screen.pkg, screen.nodes.map { it.goalNode() })
    /** Projection of the already published, authorized screen. No new read and
     * no synthetic observation version; used only as advisory subgoal/recovery evidence. */
    fun subgoalObservation(pkg: String): GoalObservation? {
        val screen = snapshot ?: return null
        val version = observationStamp()?.version ?: return null
        if (screen.pkg != pkg || cancelled() || !DeviceInteraction.unlocked(context) ||
            !permitted(pkg) || !permissions.allowed(pkg)) return null
        return GoalObservation(version, pkg, screen.nodes.filter {
            it.identity.visible && !it.identity.password
        }.map { it.goalNode().copy(id = "") })
    }

    /** R2 conservative bridge, dormant until R3 enables synthesis.
     * Opaque task-local keys include exact prior identity and path, never a transient
     * screen index. Refuse truncated/password-containing projections rather than
     * claiming a unique target in an incomplete observation. */
    fun discoverProgramApp(request: String): ProgramAppResolution {
        check(!programPortActive && journaledProgramPort)
        checkActive()
        val resolution = try {
            // The 80-entry apps response is a model-output limit, not a discovery limit.
            // Match before truncating, and never send the full inventory to the model.
            val pm = context.packageManager
            val candidates = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .distinctBy { it.activityInfo.packageName }
                .filter { permitted(it.activityInfo.packageName) }
            if (candidates.size > ProgramAppBinding.INVENTORY_LIMIT)
                ProgramAppResolution(ProgramBindingCode.INVENTORY_LIMIT)
            else {
                val inventory = candidates.associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                ProgramAppBinding.resolve(request, inventory).also { binding ->
                    binding.pkg?.let { pkg -> apps[pkg] = inventory.getValue(pkg) }
                }
            }
        } catch (e: AgentDenied) { throw e }
        catch (_: Exception) { ProgramAppResolution(ProgramBindingCode.DISCOVERY_FAILED) }
        checkActive()
        runCatching { diagnostic(AgentTraceEvent.ProgramBinding(resolution.code)) }
        return resolution
    }

    fun programWorld(pkg: String, onTool: (String) -> Unit = {}): World {
        check(journaledProgramPort && !programPortActive && discoveredApp(pkg)) {
            "Program execution requires a fresh journal-backed port and discovered app"
        }
        programPortActive = true
        programPackage = pkg
        snapshot = null
        val salt = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        fun projection(): ProgramFrame? {
            val screen = snapshot ?: return null
            val version = observationStamp()?.version ?: return null
            if (!screen.completeProjection || cancelled() || !DeviceInteraction.unlocked(context) ||
                !permitted(screen.pkg) || !goal.screenScopeAllows(screen.pkg) ||
                !permissions.allowed(screen.pkg)) return null
            val scope = screen.pkg + "/" + screen.window
            val targetContext = screen.targetContext ?: return null
            val bindings = mutableListOf<ProgramBinding>()
            for (n in screen.nodes) {
                if (!n.identity.visible || n.identity.password) return null
                val key = targetContext.fingerprint(n.path, salt) ?: return null
                val observedText = n.identity.text ?: n.identity.description.orEmpty()
                if (observedText.length > 4096) return null
                bindings.add(ProgramBinding(WorldNode(key, n.kind.lowercase(Locale.ROOT), observedText,
                    clickable = n.enabled && n.clickable,
                    editable = n.enabled && n.editable,
                    scrollable = n.enabled && n.scrollable), n.id))
            }
            return ProgramFrame(ProgramSnapshot(version, scope, bindings.map { it.node }), screen.pkg, bindings)
        }
        // All dispatches still go through execute(), including its existing
        // live screen/identity guard, confirmation and durable mutation callbacks.
        return ProgramExecutorWorld({ action ->
            onTool(action.name)
            try {
                execute(action).also { result ->
                    runCatching { diagnostic(AgentTraceEvent.result(action.name, result, true)) }
                }
            } catch (denied: AgentPreDispatchDenied) {
                runCatching { diagnostic(AgentTraceEvent.PreDispatchBlocked(
                    TraceTool.from(action.name), denied.reason)) }
                throw denied
            } finally { onTool("") }
        }, ::projection, ::discoveredApp)
    }

    private fun sameProgramContext(before: Screen, after: Screen): Boolean =
        before.completeProjection && after.completeProjection && before.targetContext != null &&
            before.targetContext == after.targetContext

    private fun verifyProgramLiveTarget(screen: Screen, target: Node, node: AccessibilityNodeInfo) {
        if (screen.targetContext?.liveTargetMatches(target.path, identity(node),
                node.hintText?.toString(), semanticState(node), node.childCount) != true)
            throw NodeChanged("TARGET_CONTEXT")
    }

    private fun describeGoal(screen: Screen): String =
        (if (snapshot === screen) observationStamp()?.let { "Версия наблюдения: ${it.version}\n" }.orEmpty() else "") +
        screen.describe() +
        (goal.hint(goalObservation(screen))?.let { "\n" + it } ?: "")

    /** Opt in only for exact arithmetic goals with an already verified screen and
     * a complete, bounded resource sequence. Every gesture uses the existing executor. */
    fun runVerifiedArithmetic(maxSteps: Int): String? {
        if (!goal.arithmetic || calcPlan != null || maxSteps !in 1..26) return null
        val first = snapshot ?: return null
        val observed = goalObservation(first)
        val keys = goal.approvedSequence(observed) ?: return null
        if (keys.isEmpty() || keys.size > maxSteps || goal.fastResource(observed) != keys.first()) return null
        val task = "verified-arithmetic"
        fun state(screen: Screen): SemanticObservation<ResourceSequence>? {
            val o = goalObservation(screen)
            val remaining = if (goal.fastFinish(o)) emptyList() else goal.approvedSequence(o) ?: return null
            return ResourceSequence.of(remaining).observation(task, screen.pkg, screen.window, o.seq)
        }
        val initial = ResourceSequence.of(keys).observation(task, first.pkg, first.window, observed.seq)
        val started = SystemClock.elapsedRealtime()
        val result = runVerifiedResources(initial, SystemClock::elapsedRealtime, cancelled,
            started + 30000L, maxSteps) { previous, resource ->
            checkActive()
            val current = snapshot ?: return@runVerifiedResources VerifiedDispatch.Rejected
            val actual = state(current) ?: return@runVerifiedResources VerifiedDispatch.Rejected
            if (actual.key.pkg != previous.key.pkg || actual.key.epoch != previous.key.epoch ||
                actual.key.signature != previous.key.signature)
                return@runVerifiedResources VerifiedDispatch.Rejected
            val node = current.nodes.singleOrNull { it.resource == resource }
                ?: return@runVerifiedResources VerifiedDispatch.Rejected
            if (!node.enabled || !node.clickable || !node.identity.visible || node.identity.password)
                return@runVerifiedResources VerifiedDispatch.Rejected
            val action = AgentDecision.Tool("click", node.id, observationVersion = observationStamp()?.version)
            when (traceBatchDispatch(diagnostic) { execute(action) }) {
                is ToolOutcome.Ok -> {
                    val next = snapshot?.let { state(it) } ?: return@runVerifiedResources VerifiedDispatch.Unknown
                    if (next.state.remaining != previous.state.remaining.drop(1))
                        VerifiedDispatch.Unknown else VerifiedDispatch.Observed(next)
                }
                is ToolOutcome.RejectedBeforeAction -> VerifiedDispatch.Rejected
                else -> VerifiedDispatch.Unknown
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - started
        Log.i("NoxPlan", "source=VERIFIED_LOOP status=${result.status} confirmed=${result.confirmed} hits=${result.speculativeHits} elapsedMs=$elapsed")
        runCatching { diagnostic(AgentTraceEvent.Batch(result.status, result.confirmed, result.speculativeHits, elapsed, result.denial?.reason)) }
        result.denial?.let {
            calcPlan?.revoke()
            throw it
        }
        if (cancelled()) return "Задача отменена."
        if (result.status == LoopStatus.GOAL_VERIFIED) {
            return verifyFinish() ?: "Последовательность выполнена, но итог не подтверждён свежим экраном."
        }
        calcPlan?.revoke()
        return "Проверяемый цикл остановлен: ${result.status}. Подтверждено действий: ${result.confirmed}. Повторять действия не буду."
    }

    /** Derive only one next action from the last independently verified snapshot.
     *  The ordinary executor still checks permission, veto, identity and postcondition.
     */
    fun fastDecision(): AgentDecision? {
        val anchor = observationStamp()
        return fastDecisionUnbound()?.let { bindDecision(anchor, it) }
    }

    private fun fastDecisionUnbound(): AgentDecision? {
        if (goal.screenGoal != null) {
            val screen = snapshot
            if (screen == null) return if (goal.hasLaunched) null
                else goal.screenLaunchPackage(apps)?.let { AgentDecision.Tool("launch", it) }
            return if (goal.finish(goalObservation(screen)) != null) AgentDecision.Finish("") else null
        }
        if (goal.explicitClick) {
            val current = snapshot
            if (current == null) return if (goal.hasLaunched) null
                else goal.clickLaunchPackage(apps)?.let { AgentDecision.Tool("launch", it) }
            val observed = goalObservation(current)
            if (goal.finish(observed) != null) return AgentDecision.Finish("")
            return goal.explicitClickNode(observed)?.let { AgentDecision.Tool("click", it.id) }
        }
        if (goal.directOpenTarget != null) {
            val screen = snapshot
            if (screen != null) return if (goal.finish(goalObservation(screen)) != null)
                AgentDecision.Finish("") else null
            return goal.directOpenPackage(apps)?.let { AgentDecision.Tool("launch", it) }
        }
        if (goal.telegramOpenWrite) {
            val screen = snapshot
            if (screen != null) return if (goal.finish(goalObservation(screen)) != null)
                AgentDecision.Finish("") else null
            return apps.keys.singleOrNull(TelegramDraft::isTelegram)?.let { AgentDecision.Tool("launch", it) }
        }
        if (goal.searchNavigation && snapshot == null)
            return if (goal.hasLaunched) null else goal.searchLaunchPackage(apps)?.let { AgentDecision.Tool("launch", it) }
        if (goal.publicAvitoLookup && snapshot == null && !goal.hasLaunched && CLOUD_AVITO_PACKAGE in apps)
            return AgentDecision.Tool("launch", CLOUD_AVITO_PACKAGE)
        val current = snapshot ?: return null
        val observed = goalObservation(current)
        if (goal.searchNavigation) {
            if (goal.finish(observed) != null) return AgentDecision.Finish("")
            val query = goal.searchQuery
            if (query != null) goal.searchInput(observed)?.let { return AgentDecision.Tool("type", it, query) }
            return goal.searchNext(observed)?.let { AgentDecision.Tool("click", it) }
        }
        if (goal.telegramDraftGoal && !goal.telegramSendRequested) {
            if (goal.finish(observed) != null) return AgentDecision.Finish("")
            goal.telegramComposer(observed)?.let {
                if (!TelegramDraft.empty(it)) return null
                return AgentDecision.Tool("type", it.id, goal.telegramDraftText.orEmpty())
            }
        }
        if (!goal.arithmetic || !goal.allowsLaunch(current.pkg)) return null
        if (goal.fastFinish(observed)) {
            Log.i("NoxPlan", "source=VERIFIED_GOAL action=finish")
            return AgentDecision.Finish("") // AgentCore requires another fresh finish verification.
        }
        val resource = goal.fastResource(observed) ?: return null
        val node = current.nodes.singleOrNull { it.resource == resource } ?: return null
        if (!node.enabled || !node.clickable || !node.identity.visible || node.identity.password) return null
        if (goal.reject(observed, "click", node.resource) != null) return null
        Log.i("NoxPlan", "source=VERIFIED_GOAL action=click")
        return AgentDecision.Tool("click", node.id)
    }

    fun verifyFinish(): String? {
        if (calcPlan?.complete() == false) return null
        val previous = snapshot ?: return null
        // Final proof is a fresh authorized read, including after a temporary rebind.
        // No action can be dispatched from this path.
        val outcome = describeAfter("Проверяю конечный результат.", expectedPackage = previous.pkg) {
            goal.finish(goalObservation(it)) != null
        }
        if (outcome !is ToolOutcome.Ok) return null
        return snapshot?.let { goal.finish(goalObservation(it)) }?.also { onResultVerified() }
    }

    /** The only automatic replay substitute: inspect a previously observed target without dispatch. */
    fun reobserveRecoveredLaunch(pkg: String): Boolean {
        if (!permitted(pkg) || !permissions.allowed(pkg)) return false
        return ui {
            val root = screenRoot() ?: return@ui false
            checkActive()
            permissions.allowed(pkg) && root.packageName?.toString() == pkg
        }
    }

    /** Wait for the user to return to Calculator; this path cannot launch or clear it. */
    fun verifyCalculatorCheckpoint(prefixLength: Int): Boolean {
        val calculator = "com.sec.android.app.popupcalculator"
        if (!goal.exactArithmetic || prefixLength !in 2..25 || !permissions.allowed(calculator)) return false
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            checkActive()
            val screen = ui(timeoutMillis = minOf(1500L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))) {
                val root = screenRoot()?.takeIf { it.packageName?.toString() == calculator } ?: return@ui null
                if (!permissions.allowed(calculator)) throw AgentDenied("Разрешение калькулятора отозвано.")
                readScreen(root)
            }
            if (screen != null) {
                if (goal.recoveryPrefix(goalObservation(screen)) != prefixLength) return false
                snapshot = screen
                return true
            }
            pause(160)
        }
        return false
    }

    /** Opaque local content identity, including for a valid window with no clickable nodes. */
    fun visualPlannerIdentity(): Any? {
        val screen = snapshot ?: return null
        val frame = PlannerFrame(screen) { true }
        if (!runCatching { frameEligible(frame) && nav().matchesFocusedPlannerWindow(screen.pkg, screen.window) }
                .getOrDefault(false)) return null
        return VisualPlannerIdentity(screen)
    }

    /** One window-only capture for local inference; the caller must discard the cache file after use. */
    fun capturePlannerFrame(file: File, allowed: () -> Boolean): Boolean {
        visualFrame = null
        visualProjection = null
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        val screen = snapshot ?: return false
        val target = runCatching { file.canonicalFile }.getOrNull() ?: return false
        val cache = runCatching { context.cacheDir.canonicalFile }.getOrNull() ?: return false
        if (!target.isFile || target.length() != 0L || target.extension.lowercase(Locale.ROOT) != "jpg" ||
            target.parentFile != cache) return false
        val frame = PlannerFrame(screen, allowed)
        val completed = runCatching {
            frameMatchesCurrentWindow(frame) &&
                nav().readPlannerWindow(target, screen.pkg, screen.window) { frameEligible(frame) } &&
                target.length() in 1L..2_000_000L &&
                frameMatchesCurrentWindow(frame)
        }.getOrDefault(false)
        if (!completed) {
            target.delete()
            return false
        }
        visualFrame = frame
        return true
    }

    /** Sensitive labels/bounds for the local visual model only, from the same snapshot as the image. */
    fun visualPlannerNodes(): String {
        val frame = visualFrame?.takeIf(::frameEligible) ?: return ""
        return frame.screen.nodes.filter(::isVisualClickCandidate).joinToString("\n") {
            "${it.id} | ${it.bounds} | ${it.kind} | ${it.label.take(100)}"
        }
    }

    /** Commit only fixed, validated roles from a single still-current local frame. */
    fun projectVisualClickRoles(roles: Map<String, VisualClickRole>): Boolean {
        val frame = visualFrame ?: return false
        visualFrame = null
        visualProjection = null
        val candidates = frame.screen.nodes.filter(::isVisualClickCandidate).map(Node::id)
        val safeRoles = safeVisualClickRoles(candidates, roles)
        if (safeRoles.isEmpty() || !runCatching { frameMatchesCurrentWindow(frame) }.getOrDefault(false))
            return false
        visualProjection = PlannerProjection(frame, safeRoles)
        return true
    }

    private fun isVisualClickCandidate(node: Node): Boolean =
        node.enabled && node.clickable && !node.editable && node.identity.visible && !node.identity.password

    private fun frameEligible(frame: PlannerFrame): Boolean =
        snapshot === frame.screen && !cancelled() && DeviceInteraction.unlocked(context) &&
            permitted(frame.screen.pkg) && permissions.allowed(frame.screen.pkg) &&
            (expectedLaunch == null || expectedLaunch == frame.screen.pkg) && frame.stillAllowed()

    private fun frameMatchesCurrentWindow(frame: PlannerFrame): Boolean =
        frameEligible(frame) && ui(timeoutMillis = 1800) {
            frameEligible(frame) && nav().matchesFocusedPlannerWindow(frame.screen.pkg, frame.screen.window) &&
                readScreen(verifyVisualPrivacy = true).sameForAction(frame.screen)
        }

    private fun cloudTypeRole(screen: Screen): Pair<String, String>? {
        if (!cloudSearchRequested || !permitted(screen.pkg) || !permissions.allowed(screen.pkg) ||
            (expectedLaunch != null && expectedLaunch != screen.pkg)) return null
        return cloudSearchTypeRole(screen.nodes.map { it.goalNode() })
    }

    private fun projectedCloudTypeAllowed(action: AgentDecision.Tool): Boolean {
        val (screen, id) = cloudTypeTarget ?: return false
        return screen === snapshot && action.arg == id && cloudTypeRole(screen)?.first == id &&
            cloudSearchTextAllowed(cloudRequest, action.text)
    }

    /** A capability projection for GPT. Raw screen contents and arbitrary app inventory stay on device. */
    fun cloudObservation(): String {
        val screen = snapshot
        val projected = visualProjection?.takeIf { runCatching { frameEligible(it.frame) }.getOrDefault(false) }
        if (projected == null) visualProjection = null
        val clicks = if (screen == null) emptyMap() else
            projected?.roles.orEmpty() + cloudClickRoles(screen.pkg, screen.nodes.map { it.goalNode() })
        cloudClickIds = clicks.keys
        val typing = screen?.let(::cloudTypeRole)
        cloudTypeTarget = if (screen != null && typing != null) screen to typing.first else null
        return buildString {
            if (goal.arithmetic && CLOUD_CALCULATOR_PACKAGE in apps)
                appendLine("Калькулятор найден: $CLOUD_CALCULATOR_PACKAGE")
            if (CLOUD_AVITO_PACKAGE in apps) appendLine("Авито найден: $CLOUD_AVITO_PACKAGE")
            if (cloudCorrection.isNotEmpty()) appendLine(cloudCorrection)
            if (screen == null) {
                appendLine("Свежего наблюдения нет.")
            } else if (clicks.isEmpty() && typing == null) {
                appendLine("Свежий экран получен. Доступных для GPT нажатий нет.")
            } else {
                clicks.forEach { (id, role) -> appendLine("click $id · $role") }
                typing?.let { (id, role) -> appendLine("type $id · $role") }
            }
        }
    }

    fun cloudWindowAnchor(): Pair<String, Int>? = ui {
        val root = screenRoot() ?: return@ui null
        root.packageName?.toString().orEmpty() to root.windowId
    }

    fun verifyCloudDecision(anchor: Pair<String, Int>?, decision: AgentDecision) {
        checkActive()
        cloudDecision = null
        if (decision !is AgentDecision.Tool || decision.name in setOf("apps", "observe")) return
        if (anchor == null || cloudWindowAnchor() != anchor)
            throw AgentDenied("Экран изменился за время планирования. Действие не выполнено.")
        val saved = snapshot
        if (saved != null && !ui { readScreen().sameForAction(saved) })
            throw AgentDenied("Экран изменился за время планирования. Действие не выполнено.")
        cloudDecision = decision
    }

    fun probeScreen(pkg: String): ScreenProbeReport {
        checkActive()
        require(permitted(pkg) && permissions.allowed(pkg)) {
            "Диагностика требует уже выданного разрешения для указанного приложения."
        }
        // User may switch from the chat to the explicitly requested application.
        val waitUntil = SystemClock.elapsedRealtime() + 10_000L
        var windowId: Int? = null
        while (SystemClock.elapsedRealtime() < waitUntil && windowId == null) {
            checkActive()
            windowId = ui(timeoutMillis = minOf(500L,
                (waitUntil - SystemClock.elapsedRealtime()).coerceAtLeast(1L))) {
                screenRoot()?.takeIf { it.packageName?.toString() == pkg && permissions.allowed(pkg) }?.windowId
            }
            if (windowId == null) pause(minOf(100L, (waitUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L)))
        }
        val anchor = windowId ?: return ScreenProbeReport(emptyList(), ProbeEnd.READ_FAILED)
        fun diff(a: Screen?, b: Screen): ScreenDiffCause = if (a == null) ScreenDiffCause.SAME else
            screenDiffCause(a.pkg == b.pkg && a.window == b.window, a.nodes == b.nodes, a.geometry, b.geometry)
        return runScreenProbe(SystemClock::elapsedRealtime, { Thread.sleep(it) },
            stopped = { cancelled() || !DeviceInteraction.unlocked(context) },
            read = { remaining ->
                try { ui(timeoutMillis = remaining) {
                    val root = screenRoot()?.takeIf { it.windowId == anchor && it.packageName?.toString() == pkg }
                        ?: return@ui null
                    if (!permissions.allowed(pkg)) return@ui null
                    val frame = readScreen(root, verifyVisualPrivacy = true, collectGeometry = true)
                    val fresh = screenRoot()?.takeIf { it.windowId == anchor && it.packageName?.toString() == pkg }
                    frame.takeIf { fresh != null && permissions.allowed(pkg) }
                } } catch (_: AgentUiTimeout) { null }
                catch (_: AgentDenied) { null }
                catch (_: AgentToolUnavailable) { null }
            },
            describe = { first, previous, frame, elapsed, readMs ->
                val delta = if (previous != null && previous.nodes.isNotEmpty())
                    arithmeticDelta(previous, frame, previous.nodes.first()) else null
                ProbeSample(elapsed, readMs, frame.nodes.size, frame.geometry.code, diff(previous, frame),
                    diff(first, frame), delta?.boundsChanges ?: 0, delta?.contentChanges ?: 0,
                    previous?.let { rootsComparable(it.geometry, frame.geometry) } == true,
                    previous?.let { rootBoundsChanged(it.geometry, frame.geometry) } == true,
                    previous?.let { GeometryFieldMask.changes(it.geometry, frame.geometry) } ?: 0,
                    delta?.rigidTranslation == true,
                    previous?.let { arithmeticWindowEvidence(it, frame).explained } == true)
            })
    }

    private fun observe(): String {
        snapshot = null
        var pkg = ui { nav().rootInActiveWindow?.packageName?.toString().orEmpty() }
        if (goal.telegramDraftGoal) {
            // The explicit system-assistant panel may just be closing. Wait for
            // the underlying window without navigating or reading another app.
            for (attempt in 0 until 6) {
                if (pkg != context.packageName && pkg.isNotBlank()) break
                pause(200)
                pkg = ui { nav().rootInActiveWindow?.packageName?.toString().orEmpty() }
            }
            if (!TelegramDraft.isTelegram(pkg)) throw AgentDenied("Открой нужный чат Telegram. Я не буду открывать приложения автоматически.")
        }
        require(permitted(pkg)) { "Этот экран не доступен агенту: " + pkg }
        require(expectedLaunch == null || expectedLaunch == pkg) { "Ожидается экран " + expectedLaunch }
        authorize(pkg)
        val screen = ui { readScreen().also { require(it.pkg == pkg) { "Активное приложение изменилось" } } }
        expectedLaunch = null
        snapshot = screen
        return describeGoal(screen)
    }
    private fun describeAfter(prefix: String, previous: Screen? = null,
                              changeSignal: UiChangeSignal? = null, changeMarker: Long = 0L,
                              expectedPackage: String? = previous?.pkg,
                              stabilizeFrame: Boolean = false,
                              condition: (Screen) -> Boolean = { true }): ToolOutcome {
        // This runs on the agent worker. Only bounded, read-only captures are posted to main.
        check(Looper.myLooper() != Looper.getMainLooper()) { "Post-action settle must run off main" }
        val started = SystemClock.elapsedRealtime()
        val recovery = ObservationRecovery(SystemClock::elapsedRealtime)
        var reason = "NO_ROOT"
        Log.i("NoxLC", "settle_start pid=${android.os.Process.myPid()} t=$started thread=${Thread.currentThread().name}")
        fun remaining() = recovery.remaining()
        fun waitForRead(ms: Long) { pause(minOf(ms, remaining())) }
        fun read(): Screen? {
            checkActive()
            val budget = remaining()
            if (budget == 0L) return null
            return try {
                ui(timeoutMillis = budget) {
                    val root = screenRoot()
                    if (root == null) {
                        reason = "NO_ROOT"
                        return@ui null
                    }
                    if (expectedPackage != null && root.packageName?.toString() != expectedPackage) {
                        reason = "PACKAGE_CHANGED"
                        return@ui null
                    }
                    if (previous != null && (root.windowId != previous.window || root.packageName?.toString() != previous.pkg)) {
                        reason = "WINDOW_CHANGED"
                        return@ui null
                    }
                    readScreen(root)
                }
            } catch (e: AgentUiTimeout) {
                reason = "UI_TIMEOUT"
                null
            } catch (e: AgentDenied) {
                throw e
            } catch (e: AgentToolUnavailable) {
                reason = NoxNavigationService.connectionCode(context).let { if (it == "BOUND") "SERVICE_UNAVAILABLE" else it }
                if (reason == "ACCESSIBILITY_DISABLED")
                    throw AgentAccessibilityDisabledDuringObservation()
                if (reason == "SERVICE_RECONNECTING" || reason == "SERVICE_UNAVAILABLE") {
                    recovery.reconnecting()
                    Log.i("NoxLC", "settle_reconnect remainingMs=" + remaining())
                }
                null // Retry only observation, never dispatch.
            } catch (_: Exception) {
                reason = "READ_FAILED"
                null
            }
        }
        try {
            fun matches(observed: Screen): Boolean {
                checkActive()
                if (condition(observed)) return true
                reason = "EXPECT_NOT_MET"
                return false
            }
            var marker = changeMarker
            var screen: Screen? = null
            var reads = 0
            var eventWakes = 0
            var fallbackWakes = 0
            val publication = if (stabilizeFrame) StablePublication<Screen> { a, b -> a.sameForAction(b) } else null
            while (remaining() > 0L) {
                checkActive()
                reads++
                val observed = read()
                if (remaining() > 0L) {
                    val matched = if (publication == null) observed != null && matches(observed)
                    else publication.accept(observed?.takeIf { it.nodes.isNotEmpty() && !it.geometry.unstable }, ::matches)
                    if (matched && remaining() > 0L) {
                        screen = observed
                        break
                    }
                }
                if (remaining() == 0L) break
                val wait = minOf(if (reason.startsWith("SERVICE_")) 200L else 120L, remaining())
                if (changeSignal == null) waitForRead(wait)
                else {
                    val next = try {
                        changeSignal.awaitAfter(marker, wait, ::checkActive)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw AgentDenied("Ожидание изменения экрана прервано.")
                    }
                    if (next != marker) {
                        eventWakes++
                        // Rate limit unsuccessful reads under event storms.
                        if (remaining() > 0L) waitForRead(25L)
                    } else fallbackWakes++
                    marker = next
                }
            }
            Log.i("NoxCapture", "settle_event wakes=$eventWakes fallback=$fallbackWakes reads=$reads stableRequired=$stabilizeFrame verified=" + (screen != null))
            checkActive()
            if (screen == null) {
                snapshot = null
                val detail = when (reason) {
                    "SERVICE_RECONNECTING", "SERVICE_UNAVAILABLE" -> "Служба управления экраном временно недоступна."
                    "ACCESSIBILITY_DISABLED" -> "Служба управления экраном отключена в специальных возможностях."
                    "UI_TIMEOUT" -> "Интерфейс не ответил вовремя."
                    "EXPECT_NOT_MET" -> "Ожидаемое изменение экрана не подтверждено."
                    else -> "Не удалось подтвердить состояние экрана."
                }
                return ToolOutcome.Unverified("$detail Результат действия неизвестен; не повторяю автоматически. [$reason]")
            }
            reason = "VERIFIED"
            snapshot = screen
            return ToolOutcome.Ok(prefix + "\n" + describeGoal(screen), screen.pkg)
        } catch (e: AgentDenied) {
            reason = e.observationCode
            snapshot = null
            throw e
        } finally {
            Log.i("NoxLC", "settle_end reason=$reason elapsedMs=${SystemClock.elapsedRealtime() - started} pid=${android.os.Process.myPid()} thread=${Thread.currentThread().name}")
        }
    }
    private fun choose(label: String, options: List<String>): Int {
        checkActive()
        val decision = CompletableFuture<Int>()
        val panel = ui {
            val service = nav()
            val reduceMotion = context.getSharedPreferences("nox_ui", Context.MODE_PRIVATE)
                .getBoolean("reduce_motion", false)
            AgentApprovalPanel.show(service, label, options, reduceMotion,
                onChoice = { index -> decision.complete(index) },
                onFailure = { decision.complete(-1) })
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            while (System.nanoTime() < deadline) {
                checkActive()
                try {
                    val choice = decision.get(200, TimeUnit.MILLISECONDS)
                    if (choice < 0) throw AgentPreDispatchDenied("Не удалось закрыть подтверждение. Задача остановлена.")
                    return choice
                } catch (_: TimeoutException) {}
            }
            throw AgentPreDispatchDenied("Время ожидания подтверждения истекло. Задача остановлена.")
        } finally {
            // Cleanup must run even after cancellation; not routed through checkActive.
            main.post { panel.dismiss() }
        }
    }

    private fun appLabel(pkg: String): String = apps[pkg] ?: runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun authorize(pkg: String, explicitlyRequested: Boolean = false) {
        checkActive()
        require(permitted(pkg)) { "Управление этим приложением запрещено" }
        if (goal.screenGoal != null && (goal.screenLaunchPackage(apps) != pkg ||
                goal.hasLaunched && !goal.screenScopeAllows(pkg)))
            throw AgentPreDispatchDenied("Для этой задачи доступно только указанное приложение.")
        if (permissions.blocked(pkg)) throw AgentPreDispatchDenied("Управление «" + appLabel(pkg) + "» запрещено в настройках Нокса.")
        if (permissions.allowed(pkg)) return
        if (explicitlyRequested) {
            permissions.apply(pkg, AppGrant.ONCE)
            return
        }
        runCatching { diagnostic(AgentTraceEvent.ApprovalPrompt(ApprovalPromptKind.APP_ACCESS)) }
        val programScope = programPortActive && programPackage == pkg
        val scopeDescription = if (programScope)
            "\nРазрешает открытие, чтение и распознанную навигацию в этой задаче без повторных вопросов. Критические и нераспознанные действия подтверждаются отдельно. Интерфейс стороннего приложения не гарантирует обратимость нажатий."
            else "\nРазрешает открытие, чтение экрана и проверенные безопасные действия без повторных вопросов. Неизвестные и критические действия требуют отдельного подтверждения."
        val choice = choose("Управление «" + appLabel(pkg) + "»\n" + pkg + scopeDescription,
            listOf("Разрешать всегда", "Разрешить на эту задачу", "Запретить всегда", "Отмена"))
        checkActive()
        when (choice) {
            0 -> {
                permissions.apply(pkg, AppGrant.ALWAYS)
                if (programScope) permissions.allowNavigationForTask(pkg)
            }
            1 -> {
                permissions.apply(pkg, AppGrant.ONCE)
                if (programScope) permissions.allowNavigationForTask(pkg)
            }
            2 -> { permissions.apply(pkg, AppGrant.NEVER); throw AgentPreDispatchDenied("Управление приложением запрещено.") }
            else -> throw AgentPreDispatchDenied()
        }
    }

    private fun confirmed(label: String, kind: ApprovalPromptKind = ApprovalPromptKind.NODE_ACTION) {
        runCatching { diagnostic(AgentTraceEvent.ApprovalPrompt(kind)) }
        if (choose(label, listOf("Разрешить действие", "Отмена")) != 0) throw AgentPreDispatchDenied()
        checkActive()
    }

    /**
     * A background service cannot reliably open another app on recent Android versions.
     * A direct Activity PendingIntent in a user-tapped notification is the supported fallback.
     * Do not trampoline through our service or claim that the target was opened on posting.
     */
    private fun offerLaunch(pkg: String, label: String, launchIntent: Intent): ToolOutcome {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return ToolOutcome.NeedsUserTap(
                "Не могу открыть «" + label + "» из фона: для этого нужен доступ к уведомлениям. " +
                "Разреши уведомления N.O.X. или открой его чат на экране и повтори команду.")
        }
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val channelId = "nox_launch_actions"
        manager.createNotificationChannel(NotificationChannel(channelId, "Нокс — открытие приложений",
            NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Подтверждение запуска приложения из фонового режима"
        })
        // The pending intent targets the app directly. A tap is a fresh user gesture.
        val pending = PendingIntent.getActivity(context, pkg.hashCode(), Intent(launchIntent),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("N.O.X. · Открыть " + label)
            .setContentText("Нажми, чтобы открыть приложение.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        manager.notify(pkg.hashCode(), notification)
        return ToolOutcome.NeedsUserTap(
            "Я подготовил открытие «" + label + "». Нажми уведомление N.O.X. для запуска. " +
            "Пока ты не нажмёшь его, приложение не открыто.")
    }

    private fun Node.stabilityNode() = StabilityNode(id, path, label, hint, identity, semanticState)

    private fun arithmeticWindowEvidence(before: Screen, current: Screen) =
        windowShiftEvidence(before.nodes.map { it.stabilityNode() }, current.nodes.map { it.stabilityNode() },
            before.geometry.value, current.geometry.value, before.pkg == current.pkg && before.window == current.window)

    private fun arithmeticDelta(before: Screen, current: Screen, target: Node) =
        stabilityDelta(before.nodes.map { it.stabilityNode() }, current.nodes.map { it.stabilityNode() },
            before.pkg == current.pkg && before.window == current.window, target.stabilityNode())

    private fun actOnNode(action: AgentDecision.Tool, cloudSearchTyping: Boolean): ToolOutcome {
        val before = snapshot ?: return ToolOutcome.RejectedBeforeAction("Сначала используй observe", RejectionReason.NO_OBSERVATION)
        if (goal.arithmetic && !goal.allowsLaunch(before.pkg)) return ToolOutcome.RejectedBeforeAction("Нужен экран калькулятора.")
        val target = before.nodes.firstOrNull { it.id == action.arg } ?: return ToolOutcome.RejectedBeforeAction("Неизвестный ID; обнови экран", RejectionReason.TARGET_NOT_FOUND)
        if (!(target.enabled && if (action.name == "type") target.editable else target.clickable)) {
            snapshot = null
            return ToolOutcome.RejectedBeforeAction("UNSUPPORTED_NODE: узел не поддерживает это действие. Выбери другой доступный узел после observe.", RejectionReason.UNSUPPORTED_NODE)
        }
        val beforeGoal = goalObservation(before)
        val explicitTarget = if (goal.explicitClick) goal.explicitClickNode(beforeGoal) else null
        if (goal.explicitClick && (action.name != "click" || explicitTarget?.id != target.id))
            return ToolOutcome.RejectedBeforeAction("Нужна однозначная кнопка из команды пользователя.")
        if (goal.searchNavigation) {
            val allowed = when (action.name) {
                "click" -> goal.searchNext(beforeGoal) == target.id
                "type" -> goal.searchQuery != null && action.text == goal.searchQuery && goal.searchInput(beforeGoal) == target.id
                else -> false
            }
            if (!allowed) return ToolOutcome.RejectedBeforeAction(
                "Поиск: разрешена только проверенная навигация или точный запрошенный текст в однозначном поле поиска. Не вводи сообщения.\n" + describeGoal(before))
        }
        if (goal.telegramDraftGoal) {
            val allowed = goal.safeDraftAction(beforeGoal, action.name, target.id, action.text)
            if (!allowed) return ToolOutcome.RejectedBeforeAction(
                "Telegram: разрешён только точный запрошенный текст в однозначном поле текущего чата. Отправка сообщения не выполняется.\n" + describeGoal(before))
        }
        goal.reject(beforeGoal, action.name, target.resource)?.let {
            if (calcPlan != null) { calcPlan?.revoke(); throw AgentDenied("План изменился. Задача остановлена.") }
            return ToolOutcome.RejectedBeforeAction(it + "\n" + describeGoal(before), RejectionReason.GOAL_CONSTRAINT)
        }
        val generic = !goal.arithmetic && !goal.searchNavigation
        val beforeEffect = before.effectFrame(beforeGoal.seq)
        val targetEffect = target.effectNode()
        if (generic || action.name == "type") {
            val rejection = if (action.name == "click") EffectCheck.clickRejection(beforeEffect, action.expect)
                else EffectCheck.typeRejection(targetEffect, action.text)
            if (rejection != null)
                return ToolOutcome.RejectedBeforeAction(rejection + "\n" + describeGoal(before), RejectionReason.EFFECT_PRECONDITION)
        }
        authorize(before.pkg)
        val actionText = if (action.name == "type") "Ввести «" + action.text.take(1000) + "»"
            else "Нажать «" + target.label.ifBlank { target.kind + " " + target.resource } + "»"
        val narration = if (action.name == "type") AgentNarration.type(target.hint.ifBlank { target.label }, target.resource, action.text)
            else AgentNarration.click(target.label, target.resource)
        // Preserve the existing search relocation rules. The approval policy
        // is separate: an exact search already checked locally needs no second
        // prompt merely because a cloud planner chose its projected field.
        val exactSearch = goal.safeSearchAction(beforeGoal, action.name, target.id, action.text)
        val safeSearch = !cloudSearchTyping && exactSearch
        val calculatorKey = !cloudSearchTyping && goal.screenGoal == null &&
            AgentPermissionPolicy.safeAction(before.pkg, action.name, target.label, target.resource, target.kind)
        val genericCalculatorKey = calculatorKey && !goal.arithmetic && !goal.searchNavigation &&
            !goal.telegramDraftGoal && !goal.explicitClick
        val exactDraft = !cloudSearchTyping && goal.safeDraftAction(beforeGoal, action.name, target.id, action.text)
        val safe = safeSearch || (calculatorKey && goal.arithmetic)
        val requiresConfirmation = AgentPermissionPolicy.requiresNodeConfirmation(
            action.name, calculatorKey, exactSearch, exactDraft)
        val navigationCandidate = if (requiresConfirmation && action.name == "click" &&
            programPortActive && programPackage == before.pkg && !cloudSearchTyping &&
            !goal.supported)
            TaskNavigationPolicy.candidate(before.targetContext, before.completeProjection, target.path)
            else null
        val navigationGranted = navigationCandidate != null && permissions.navigationAllowed(before.pkg)
        if (calcPlan == null && safe) {
            val sequence = goal.approvedSequence(beforeGoal)
            if (sequence != null && sequence.firstOrNull() == target.resource) {
                // An exact arithmetic request already authorizes these allowlisted keys.
                // Keep the per-key scoped permit, deadline, cancellation and proof.
                checkActive()
                calcPlan = CalcPlanPermit(before.pkg, before.window, sequence,
                    SystemClock.elapsedRealtime() + 30000L, SystemClock::elapsedRealtime)
            }
        }
        val plan = calcPlan
        if (plan != null) {
            if (!safe || action.name != "click" || !plan.allows(before.pkg, before.window, target.resource)) {
                plan.revoke()
                throw AgentPreDispatchDenied("Разрешённый план изменился или истёк. Задача остановлена.", PreDispatchReason.PLAN_REJECTED)
            }
            checkActive()
            actionGate.before(narration)
        } else {
            // The model cannot decide that an unknown action is safe.
            // A previously saved ordinary app grant is not automatically
            // converted into the new task-local navigation authorization.
            actionGate.before(narration, requiresConfirmation = requiresConfirmation && !navigationGranted) {
                val label = appLabel(before.pkg) + " · " + before.pkg + "\n" + actionText
                if (navigationCandidate != null) {
                    runCatching { diagnostic(AgentTraceEvent.ApprovalPrompt(ApprovalPromptKind.TASK_NAVIGATION)) }
                    when (choose(label + "\nРазрешить распознанную навигацию до конца этой задачи? Критические и неизвестные действия отдельно. Стороннее приложение может иметь непредвиденные эффекты.",
                        listOf("Навигация на эту задачу", "Только это действие", "Отмена"))) {
                        0 -> permissions.allowNavigationForTask(before.pkg)
                        1 -> Unit
                        else -> throw AgentPreDispatchDenied()
                    }
                    checkActive()
                } else confirmed(label)
            }
            if (navigationGranted) runCatching {
                diagnostic(AgentTraceEvent.NavigationAuthorized(navigationCandidate!!))
            }
        }
        snapshot = null
        // Subscribe before dispatch; marker captured immediately before the single mutation.
        val changeSignal = NoxNavigationService.uiChanges.begin(before.pkg, if (goal.arithmetic) before.window else null)
        var changeMarker = 0L
        try {
        fun dispatchFrom(expected: Screen, recovered: Boolean): Boolean {
            val evidenceEvent = AtomicReference<AgentTraceEvent.GeometryMismatch?>()
            return try {
                ui {
                require(permissions.allowed(before.pkg)) { "Разрешение отозвано" }
                val current = readScreen(verifyVisualPrivacy = recovered)
                // Recheck the task capability and the same conservative
                // classification against the live screen before skipping approval.
                if (navigationGranted && (!permissions.navigationAllowed(before.pkg) ||
                    TaskNavigationPolicy.candidate(current.targetContext, current.completeProjection, target.path) != navigationCandidate))
                    throw NodeChanged("TARGET_CONTEXT")
                // Unknown-effect click/type retains strict screen AND ancestor
                // context equality, even if a model proposes a plausible label.
                if (programPortActive && !sameProgramContext(expected, current))
                    throw NodeChanged("TARGET_CONTEXT")
                if (cloudSearchTyping && cloudTypeRole(current)?.first != target.id)
                    throw NodeChanged("SEARCH_NOT_UNIQUE")
                val compatible = current.sameForAction(expected)
                if (plan != null && goal.exactArithmetic && (!compatible || expected.geometry != current.geometry)) {
                    val delta = arithmeticDelta(expected, current, target)
                    val evidence = arithmeticWindowEvidence(expected, current)
                    Log.i("NoxCapture", "arithmetic_delta " + delta)
                    Log.i("NoxCapture", "arithmetic_window " + evidence)
                    evidenceEvent.set(AgentTraceEvent.GeometryMismatch(delta, evidence, recovered,
                        expected.geometry.code, current.geometry.code,
                        screenDiffCause(delta.sameScope, expected.nodes == current.nodes,
                            expected.geometry, current.geometry),
                        rootsComparable(expected.geometry, current.geometry),
                        rootBoundsChanged(expected.geometry, current.geometry), compatible))
                }
                val dispatchTarget = if (compatible) {
                    if (!recovered) target else {
                        // Only the already-admitted target may be resolved in the
                        // revalidated screen. Never reuse its old screen bounds.
                        val fresh = current.nodes.singleOrNull { it.id == target.id && it.resource == target.resource }
                            ?: throw NodeChanged("MISSING")
                        if (!before.recoveryMatches(current, target, fresh) {
                                arithmeticWindowEvidence(before, current).explained
                            }) throw NodeChanged("SCREEN")
                        fresh
                    }
                } else {
                    if (!safeSearch) {
                        throw NodeChanged("SCREEN")
                    }
                    if (current.pkg != before.pkg || current.window != before.window)
                        throw NodeChanged("WINDOW")
                    val observed = goalObservation(current)
                    val semanticId = if (action.name == "type") goal.searchInput(observed)
                        else goal.searchNext(observed)
                    val candidate = current.nodes.singleOrNull { it.id == semanticId }
                        ?: throw NodeChanged("SEARCH_NOT_UNIQUE")
                    if (!goal.safeSearchAction(observed, action.name, candidate.id, action.text))
                        throw NodeChanged("SEARCH_STATE")
                    target.identity.searchRelocationMismatch(candidate.identity)?.let { throw NodeChanged(it) }
                    if (target.hint != candidate.hint) throw NodeChanged("SEARCH_HINT")
                    Log.i("NoxCapture", "search_relocated pathChanged=" + (candidate.path != target.path) +
                        " boundsChanged=" + (candidate.bounds != target.bounds))
                    candidate
                }
                if (recovered) {
                    val freshRoot = screenRoot() ?: throw NodeChanged("NO_ROOT")
                    if (freshRoot.windowId != current.window || freshRoot.packageName?.toString() != current.pkg)
                        throw NodeChanged("WINDOW")
                    val liveGeometry = windowGeometry(freshRoot)
                    // Relocation still requires positive concrete proof; a missing
                    // optional reading cannot authorize it.
                    if (!recoveredGeometryMatches(before == current, current.geometry, liveGeometry))
                        throw NodeChanged("WINDOW_GEOMETRY")
                }
                val node = resolveNode(current, dispatchTarget)
                // Strict identity check immediately before dispatch against the fresh selection.
                withVerifiedNode(dispatchTarget.identity, identity(node)) {
                    if (goal.exactArithmetic && dispatchTarget.semanticState != semanticState(node))
                        throw NodeChanged("STATE")
                    if (programPortActive) verifyProgramLiveTarget(current, dispatchTarget, node)
                    checkActive()
                    require(permissions.allowed(before.pkg)) { "Разрешение отозвано" }
                    checkUiBudget()
                    activeUiBudget?.stage = "DISPATCH"
                    changeMarker = changeSignal?.mark() ?: 0L
                    if (action.name == "type") {
                        if (!node.isEditable) throw NodeChanged("CAPABILITY")
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, action.text)
                        })
                    } else {
                        if (!node.isClickable) throw NodeChanged("CAPABILITY")
                        if (plan != null && !plan.dispatch(before.pkg, before.window, target.resource))
                            throw AgentPreDispatchDenied("Разрешённый план истёк или изменился. Действие не выполнено.", PreDispatchReason.PLAN_REJECTED)
                        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    }
                }
                }
            } finally {
                // UI callback produces evidence only; journal I/O stays on agent worker.
                evidenceEvent.get()?.let { event -> runCatching { diagnostic(event) } }
            }
        }
        val accepted = try {
            dispatchWithSingleRebaseline(before,
                canRecover = plan != null && safe && goal.exactArithmetic && action.name == "click",
                rebaseline = {
                    try {
                        stableArithmeticRead(SystemClock::elapsedRealtime, ::pause,
                            read = { budget -> ui(timeoutMillis = budget) { readScreen(verifyVisualPrivacy = true) } },
                            eligible = { fresh ->
                                val candidate = fresh.nodes.singleOrNull { it.resource == target.resource }
                                candidate != null && candidate.id == target.id &&
                                    before.recoveryMatches(fresh, target, candidate) {
                                        arithmeticWindowEvidence(before, fresh).explained
                                    } &&
                                    plan?.allows(fresh.pkg, fresh.window, target.resource) == true &&
                                    goal.sameArithmeticState(beforeGoal, goalObservation(fresh), target.resource)
                            }, skip = { it.geometry.unstable },
                            same = { a, b -> a.sameForAction(b) })
                    } catch (_: AgentUiTimeout) {
                        // This attempt was a read only; no platform action began.
                        null
                    }
                },
                beforeRevalidatedDispatch = {
                    // Recheck the stop surface, then keep the strict full-screen
                    // and live-node checks for the final dispatch.
                    actionGate.before(narration)
                    Log.i("NoxCapture", "arithmetic_stable_read rebaseline_ready=true")
                },
                dispatch = ::dispatchFrom)
        } catch (e: NodeChanged) {
            if (plan != null) {
                plan.revoke()
                Log.w("NoxCapture", "NODE_CHANGED:${e.reason}")
                throw AgentPreDispatchDenied("Экран изменился. План остановлен; действие не выполнено.", PreDispatchReason.NODE_CHANGED)
            }
            return staleNode(e)
        } catch (e: Exception) {
            plan?.revoke()
            throw e
        }
        val mutation = goal.mutation()
        if (!accepted) {
            plan?.revoke()
            return ToolOutcome.Unverified("Android не подтвердил действие. Повторять не буду.")
        }
        val outcome = try {
            val prefix = if (generic && action.name == "click" && action.expect == null)
                "Android принял нажатие: " + actionText + ". Наблюдается изменение интерфейса, не доказательство выполнения цели."
                else "Android принял действие: " + actionText + ". Проверяй фактический результат."
            describeAfter(prefix,
                if (goal.arithmetic) before else null,
                changeSignal = changeSignal, changeMarker = changeMarker, expectedPackage = before.pkg,
                stabilizeFrame = goal.exactArithmetic) { after ->
                when {
                    goal.arithmetic -> goal.afterClick(beforeGoal, target.resource, goalObservation(after))
                    goal.searchNavigation && action.name == "type" -> {
                        val observed = goalObservation(after)
                        val field = SearchNavigation.inputField(observed.nodes)
                        val current = after.nodes.singleOrNull { it.id == field?.id }
                        val semantic = goal.searchTyped(beforeGoal, observed)
                        val mismatch = if (current == null) "NO_UNIQUE_SEARCH_FIELD"
                            else if (!semantic) "GOAL_MISMATCH"
                            else EffectCheck.searchMismatch(beforeEffect, mutation, after.effectFrame(observed.seq),
                                targetEffect, current.effectNode(), action.text)
                        Log.i("NoxCapture", "search_verify reason=" + (mismatch ?: "VERIFIED") +
                            " nodesBefore=" + before.nodes.size + " nodesAfter=" + after.nodes.size +
                            " pathChanged=" + (current?.path != target.path))
                        mismatch == null
                    }
                    goal.telegramDraftGoal && action.name == "type" -> {
                        val observed = goalObservation(after)
                        goal.telegramTyped(beforeGoal, observed, action.text) &&
                            EffectCheck.typed(beforeEffect, mutation, after.effectFrame(observed.seq), targetEffect, action.text)
                    }
                    goal.searchNavigation -> goal.searchAfter(beforeGoal, goalObservation(after))
                    goal.explicitClick && action.name == "click" -> {
                        val observed = goalObservation(after)
                        EffectCheck.clicked(beforeEffect, mutation, after.effectFrame(observed.seq), action.expect) &&
                            explicitTarget != null && goal.clickObserved(beforeGoal, observed, explicitTarget)
                    }
                    genericCalculatorKey && action.expect == null ->
                        EffectCheck.calculatorFieldChanged(beforeEffect, mutation, after.effectFrame(goal.sequence()))
                    action.name == "click" -> EffectCheck.clicked(beforeEffect, mutation, after.effectFrame(goal.sequence()), action.expect)
                    else -> EffectCheck.typed(beforeEffect, mutation, after.effectFrame(goal.sequence()), targetEffect, action.text)
                }
            }
        } catch (e: Exception) { plan?.revoke(); throw e }
        if (plan != null) {
            if (outcome is ToolOutcome.Ok) {
                if (!plan.verified()) throw AgentPostDispatchDenied("План потерял подтверждение. Задача остановлена.")
            } else plan.revoke()
        }
        return outcome
        } finally {
            if (changeSignal != null) NoxNavigationService.uiChanges.end(changeSignal)
        }
    }

    fun execute(action: AgentDecision.Tool): ToolOutcome {
        checkActive()
        if (action.name in setOf("apps", "observe")) return executeAllowed(action)
        if (ObservationVersions.requiresObservation(action.name) &&
            !observationVersions.accepts(action.observationVersion)) {
            cloudDecision = null
            return ToolOutcome.RejectedBeforeAction(
                "STALE_OBSERVATION: действие не выполнено. Сделай observe и выбери узел заново.", RejectionReason.STALE_OBSERVATION)
        }
        val fromCloud = action === cloudDecision
        if (fromCloud) {
            cloudDecision = null
            if (action.name == "click" && action.arg !in cloudClickIds) {
                cloudCorrection = "Предыдущее нажатие не выполнено: ID не был доступен для click."
                return ToolOutcome.RejectedBeforeAction(
                    "UNSUPPORTED_NODE: нажатие не выполнено. GPT может выбирать только обозначенные элементы свежего экрана.")
            }
            if (action.name == "type" && !projectedCloudTypeAllowed(action)) {
                cloudCorrection = "Предыдущий ввод отклонён. Требуются обозначенное поле поиска и точный фрагмент запроса пользователя."
                return ToolOutcome.RejectedBeforeAction(cloudCorrection)
            }
        }
        // Writing the intent on the worker before final local guards makes a crash conservative.
        // A restored pending action is never replayed, even if it actually stopped at a guard.
        beforeMutation()
        val result = resolvePreDispatchDenial(
            resolve = { denied ->
                calcPlan?.revoke()
                mutationObserved(action, ToolOutcome.RejectedBeforeAction(denied.message.orEmpty()), null)
            }
        ) { executeAllowed(action, cloudSearchTyping = fromCloud && action.name == "type") }
        val prefix = if (action.name == "click" && result is ToolOutcome.Ok && goal.exactArithmetic)
            snapshot?.let { goal.recoveryPrefix(goalObservation(it)) } else null
        mutationObserved(action, result, prefix)
        if (fromCloud) {
            cloudCorrection = if (result is ToolOutcome.RejectedBeforeAction)
                "Предыдущее действие отклонено до выполнения. Выбери другой допустимый шаг." else ""
        }
        return result
    }

    private fun executeAllowed(action: AgentDecision.Tool, cloudSearchTyping: Boolean = false): ToolOutcome {
        checkActive()
        if (calcPlan != null && action.name != "click") {
            calcPlan?.revoke()
            throw AgentDenied("Для разрешённого плана допустимы только подтверждённые клавиши. Задача остановлена.")
        }
        if (goal.screenGoal != null && action.name !in setOf("apps", "launch", "observe", "click", "scroll", "back"))
            return ToolOutcome.RejectedBeforeAction("Для показа экрана допустима только навигация без ввода текста.")
        if (goal.explicitClick && action.name !in setOf("apps", "launch", "observe", "click"))
            return ToolOutcome.RejectedBeforeAction("Запрошено только нажатие конкретной кнопки.")
        if (goal.explicitClick && action.name == "launch" && goal.clickApp == null)
            return ToolOutcome.RejectedBeforeAction("Запрошено нажатие в текущем приложении, запуск не разрешён.")
        if (goal.searchNavigation && action.name !in setOf("apps", "launch", "observe", "click") &&
            !(action.name == "type" && goal.searchQuery != null))
            return ToolOutcome.RejectedBeforeAction("Для поиска допустимы только поиск приложения, наблюдение, проверенная навигация и явно запрошенный ввод поиска.")
        if (goal.directOpenTarget != null && action.name !in setOf("apps", "launch", "observe"))
            return ToolOutcome.RejectedBeforeAction("Запрошено только открытие приложения; другие действия запрещены.")
        if (goal.telegramOpenWrite && action.name !in setOf("apps", "launch", "observe"))
            return ToolOutcome.RejectedBeforeAction("Сначала открой Telegram и уточни получателя и текст. Не вводи и не отправляй сообщение.")
        if (goal.telegramDraftGoal && (goal.telegramSendRequested || action.name !in setOf("observe", "type")))
            return ToolOutcome.RejectedBeforeAction("Для текущего чата Telegram допустимы только наблюдение и ввод точного текста черновика; запуск приложений и отправка не выполняются.")
        if (goal.arithmetic && action.name !in setOf("apps", "launch", "observe", "click"))
            return ToolOutcome.RejectedBeforeAction("Для этой задачи нужны только кнопки калькулятора.")
        if (action.name == "launch" && !goal.allowsLaunch(action.arg))
            return ToolOutcome.RejectedBeforeAction(if (goal.publicAvitoLookup) "Для этого поиска нужен Avito."
                else "Запрошено другое приложение.", RejectionReason.WRONG_GOAL_APP)
        return when (action.name) {
            "apps" -> {
                val pm = context.packageManager
                val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .distinctBy { it.activityInfo.packageName }
                    .filter { permitted(it.activityInfo.packageName) }
                    .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                    .filter { action.arg.isBlank() || it.first.contains(action.arg, true) || it.second.contains(action.arg, true) ||
                        SearchNavigation.matchesApp(action.arg, it.first, it.second) }
                    .sortedBy { it.first.lowercase(Locale.ROOT) }.take(80)
                list.forEach { apps[it.second] = it.first }
                ToolOutcome.Ok(list.joinToString("\n") { it.first + " = " + it.second }.ifBlank { "Не найдено. Попробуй другое написание или пустой поиск." })
            }
            "launch" -> {
                if (!permitted(action.arg))
                    return ToolOutcome.RejectedBeforeAction("Пакет запрещён политикой управления.", RejectionReason.APP_POLICY_BLOCKED)
                val label = apps[action.arg] ?: return ToolOutcome.RejectedBeforeAction(
                    "Сначала вызови apps по имени приложения из запроса. Запуск не выполнялся. Не угадывай пакет.", RejectionReason.APP_NOT_DISCOVERED)
                if (!goal.matchesSearchApp(action.arg, label))
                    return ToolOutcome.RejectedBeforeAction("Выбрано не то приложение. Найди через apps именно приложение из запроса.", RejectionReason.APP_LABEL_MISMATCH)
                if (goal.screenGoal != null && goal.screenLaunchPackage(apps) != action.arg)
                    return ToolOutcome.RejectedBeforeAction("Запрошенное приложение не определено однозначно.", RejectionReason.APP_LABEL_MISMATCH)
                val explicitlyRequested = goal.explicitlyRequestedLaunch(action.arg, apps)
                authorize(action.arg, explicitlyRequested)
                goal.launched(action.arg, label)
                val already = runCatching { ui {
                    require(nav().rootInActiveWindow?.packageName?.toString() == action.arg) { "Другое приложение" }
                    readScreen()
                } }.getOrNull()
                if (already?.pkg == action.arg) {
                    expectedLaunch = null
                    snapshot = already
                    return ToolOutcome.Ok("Приложение уже открыто; продолжай с текущего экрана.\n" + describeGoal(already), already.pkg)
                }
                expectedLaunch = action.arg
                actionGate.before(AgentNarration.launch(label))
                snapshot = null
                goal.mutation()
                val launch = context.packageManager.getLaunchIntentForPackage(action.arg)
                    ?: error("У приложения «" + label + "» нет запускаемого экрана")
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!canLaunchDirectly()) return offerLaunch(action.arg, label, launch)
                // A launch changes windows. Target-app events can wake the worker,
                // but the freshly read screen must still confirm the package.
                val changeSignal = NoxNavigationService.uiChanges.begin(action.arg, null)
                var changeMarker = 0L
                try {
                    try {
                        // Starting activities needs no Accessibility permission when our activity is
                        // visible, or our visible overlay qualifies for Android's BAL exemption.
                        ui {
                            changeMarker = changeSignal?.mark() ?: 0L
                            context.startActivity(launch)
                        }
                    } catch (e: SecurityException) {
                        // Android may deny a start from the foreground service even with its overlay.
                        return offerLaunch(action.arg, label, launch)
                    } catch (e: android.content.ActivityNotFoundException) {
                        return ToolOutcome.Failed("ERROR[APP_NOT_FOUND] Не удалось найти экран запуска для «" + label + "».")
                    }
                    val outcome = describeAfter("Запуск подтверждён: " + action.arg,
                        changeSignal = changeSignal, changeMarker = changeMarker,
                        expectedPackage = action.arg, stabilizeFrame = goal.exactArithmetic) { it.pkg == action.arg }
                    if (outcome is ToolOutcome.Ok) {
                        expectedLaunch = null
                        return outcome
                    }
                    // A failed observation is not permission to repeat startActivity.
                    return ToolOutcome.LaunchRecheck(
                        "Android получил запрос на запуск «" + label + "», но экран ещё не подтвердил переход.")
                } finally {
                    if (changeSignal != null) NoxNavigationService.uiChanges.end(changeSignal)
                }
            }
            "observe" -> ToolOutcome.Ok(observe(), snapshot?.pkg)
            "click", "type" -> actOnNode(action, cloudSearchTyping)
            "back", "home" -> {
                val pkg = ui { nav().rootInActiveWindow?.packageName?.toString().orEmpty() }
                authorize(pkg)
                actionGate.before(if (action.name == "back") "Возвращаюсь назад." else "Перехожу на главный экран.")
                snapshot = null
                goal.mutation()
                val ok = ui { require(nav().rootInActiveWindow?.packageName?.toString() == pkg && permissions.allowed(pkg)) { "Экран изменился" }; nav().performGlobalAction(if (action.name == "back") AccessibilityService.GLOBAL_ACTION_BACK
                    else AccessibilityService.GLOBAL_ACTION_HOME) }
                if (ok) describeAfter("Android принял навигацию.") else ToolOutcome.Unverified("Навигация не подтверждена Android.")
            }
            "scroll" -> {
                val before = snapshot ?: return ToolOutcome.RejectedBeforeAction("Сначала используй observe", RejectionReason.NO_OBSERVATION)
                val request = ScrollRequest.parse(action.arg)
                    ?: return ToolOutcome.RejectedBeforeAction("Укажи down:ID или up:ID.")
                val target = request.select(before.nodes, Node::id) {
                    it.scrollable && it.enabled && it.identity.visible && !it.identity.password
                } ?: return ToolOutcome.RejectedBeforeAction(
                    "SCROLL_TARGET: выбери один доступный узел [scroll] по свежему ID.", RejectionReason.SCROLL_TARGET)
                authorize(before.pkg)
                actionGate.before(if (request.down) "Листаю вниз." else "Листаю вверх.")
                snapshot = null
                val changeSignal = NoxNavigationService.uiChanges.begin(before.pkg, before.window)
                var marker = 0L
                try {
                    val ok = try {
                        ui {
                            val current = readScreen()
                            val strict = current.sameForAction(before) &&
                                (!programPortActive || sameProgramContext(before, current))
                            val passiveChange = !strict && programPortActive &&
                                before.completeProjection && current.completeProjection &&
                                current.targetContext?.let { fresh ->
                                    before.targetContext?.allowsPassiveScrollChange(fresh, target.path)
                                } == true
                            if (!strict && !passiveChange) throw NodeChanged("SCREEN")
                            val freshTarget = current.nodes.singleOrNull {
                                it.path == target.path && it.identity == target.identity
                            } ?: throw NodeChanged("TARGET_CONTEXT")
                            val n = resolveNode(current, freshTarget)
                            withVerifiedNode(freshTarget.identity, identity(n)) {
                                if (programPortActive) {
                                    verifyProgramLiveTarget(current, freshTarget, n)
                                    if (passiveChange) {
                                        val root = screenRoot() ?: throw NodeChanged("NO_ROOT")
                                        if (root.windowId != current.window || root.packageName?.toString() != current.pkg ||
                                            windowGeometry(root) != current.geometry) throw NodeChanged("WINDOW_GEOMETRY")
                                    }
                                }
                                checkActive()
                                require(permissions.allowed(before.pkg)) { "Разрешение отозвано" }
                                checkUiBudget()
                                val direction = if (request.down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                                if (!n.isScrollable || n.actionList.none { it.id == direction })
                                    throw NodeChanged("CAPABILITY")
                                marker = changeSignal?.mark() ?: 0L
                                activeUiBudget?.stage = "DISPATCH"
                                n.performAction(direction)
                            }
                        }
                    } catch (e: NodeChanged) { return staleNode(e) }
                    goal.mutation()
                    if (!ok) return ToolOutcome.Unverified("Прокрутка не подтверждена Android.")
                    val selected = ScrollObservation(target.path, target.identity)
                    val previous = before.nodes.map { ScrollObservation(it.path, it.identity) }
                    describeAfter("Наблюдается изменение содержимого выбранной области.", before,
                        changeSignal = changeSignal, changeMarker = marker, expectedPackage = before.pkg) { after ->
                        scrollContentChanged(selected, previous,
                            after.nodes.map { ScrollObservation(it.path, it.identity) })
                    }
                } finally {
                    if (changeSignal != null) NoxNavigationService.uiChanges.end(changeSignal)
                }
            }
            "volume" -> {
                if (action.arg !in setOf("up", "down"))
                    return ToolOutcome.RejectedBeforeAction("Укажи up или down.")
                actionGate.before(if (action.arg == "up") "Увеличиваю громкость." else "Уменьшаю громкость.",
                    requiresConfirmation = !goal.claimExplicitVolumeApproval(action.arg)) {
                    confirmed("Изменить громкость устройства", ApprovalPromptKind.MEDIA_VOLUME)
                }
                goal.mutation()
                snapshot = null
                ui {
                val audio = requireNotNull(context.getSystemService(AudioManager::class.java))
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    if (action.arg == "up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                ToolOutcome.Ok("Громкость медиа: " + audio.getStreamVolume(AudioManager.STREAM_MUSIC) + " из " + audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                }
            }
            else -> error("Неизвестный инструмент")
        }
    }
}
