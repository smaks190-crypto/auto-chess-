package dev.nox.local

import dev.nox.program.BoundTarget
import dev.nox.program.Direction
import dev.nox.program.DispatchOutcome
import dev.nox.program.DispatchRejection
import dev.nox.program.Snapshot
import dev.nox.program.World
import dev.nox.program.WorldAction
import dev.nox.program.WorldNode

/** Internal projection of the already published executor observation. */
internal data class ProgramBinding(val node: WorldNode, val executorId: String)
internal data class ProgramFrame(val snapshot: Snapshot, val pkg: String, val bindings: List<ProgramBinding>) {
    fun valid(): Boolean = snapshot.version > 0 && pkg.isNotBlank() &&
        snapshot.scope.isNotBlank() && snapshot.nodes == bindings.map { it.node } &&
        bindings.all { it.executorId.isNotBlank() } &&
        bindings.map { it.executorId }.distinct().size == bindings.size &&
        bindings.map { it.node.key }.distinct().size == bindings.size
}

/** R2a bridge: no independent device API, no new permission decisions. The
 * executor owns all dispatch-time checks and journal writes. Until R3, this
 * port is not reachable from the model. A full-screen guard is still stricter
 * than the synthetic interpreter's target check; never bypass its rejection. */
internal class ProgramExecutorWorld(
    private val execute: (AgentDecision.Tool) -> ToolOutcome,
    private val frame: () -> ProgramFrame?,
    private val discovered: (String) -> Boolean
) : World {
    private var observed: ProgramFrame? = null
    private var lastVersion = 0L
    private var suspended = false
    private var denied = false

    private fun current(): ProgramFrame? = frame()?.takeIf { it.valid() }
    private fun reject(reason: DispatchRejection) = DispatchOutcome.Rejected(reason)

    override fun observe(): Snapshot {
        check(!denied) { "Program port denied" }
        observed = null
        val result = execute(AgentDecision.Tool("observe", ""))
        val next = current()
        check(result is ToolOutcome.Ok && next != null && result.pkg == next.pkg &&
            next.snapshot.version > lastVersion) { "No fresh authorized complete program observation" }
        observed = next
        lastVersion = next.snapshot.version
        return next.snapshot
    }

    override fun dispatch(action: WorldAction): DispatchOutcome {
        if (suspended) return DispatchOutcome.Unknown
        if (denied) return reject(DispatchRejection.PERMISSION)
        val before = observed
        val current = current()
        val previousVersion = maxOf(lastVersion, current?.snapshot?.version ?: 0L)
        val decision: AgentDecision.Tool
        val expectedPackage: String
        if (action is WorldAction.Launch) {
            if (!discovered(action.app)) return reject(DispatchRejection.UNAVAILABLE)
            decision = AgentDecision.Tool("launch", action.app)
            expectedPackage = action.app
        } else {
            val target = when (action) {
                is WorldAction.Tap -> action.target
                is WorldAction.Type -> action.target
                is WorldAction.Scroll -> action.target
                is WorldAction.Launch -> error("Unreachable")
            }
            val binding = bind(before, current, target)
                ?: return reject(DispatchRejection.TARGET_CHANGED)
            val version = target.version
            expectedPackage = requireNotNull(before).pkg
            decision = when (action) {
                is WorldAction.Tap -> {
                    if (!binding.node.clickable) return reject(DispatchRejection.TARGET_CHANGED)
                    AgentDecision.Tool("click", binding.executorId, observationVersion = version)
                }
                is WorldAction.Type -> {
                    if (!binding.node.editable) return reject(DispatchRejection.TARGET_CHANGED)
                    AgentDecision.Tool("type", binding.executorId, action.text, observationVersion = version)
                }
                is WorldAction.Scroll -> {
                    if (!binding.node.scrollable) return reject(DispatchRejection.TARGET_CHANGED)
                    val dir = if (action.direction == Direction.DOWN) "down" else "up"
                    AgentDecision.Tool("scroll", dir + ":" + binding.executorId, observationVersion = version)
                }
                is WorldAction.Launch -> error("Unreachable")
            }
        }
        // No subsequent dispatch may use the prior screen. Unknown effects latch
        // this port, even if a caller ignores the interpreter's terminal status.
        observed = null
        val result = try { execute(decision) }
            catch (_: AgentPreDispatchDenied) {
                denied = true
                return reject(DispatchRejection.PERMISSION)
            }
            catch (_: Exception) { return unknown() }
        return when (result) {
            is ToolOutcome.RejectedBeforeAction -> {
                val reason = mapRejection(result.reason)
                if (reason == DispatchRejection.PERMISSION) denied = true
                reject(reason)
            }
            is ToolOutcome.Ok -> {
                val after = try { current() } catch (_: Exception) { null }
                if (after != null && after.pkg == expectedPackage && result.pkg == after.pkg &&
                    after.snapshot.version > previousVersion) {
                    lastVersion = after.snapshot.version
                    // The existing executor reported a fresh verified action-specific
                    // postcondition. It is not proof of the complete user goal.
                    DispatchOutcome.ObservedEffect
                } else unknown()
            }
            // Failed may be post-dispatch, NeedsUserTap may lead to user action,
            // LaunchRecheck is not evidence that launch did not occur.
            else -> unknown()
        }
    }

    private fun unknown(): DispatchOutcome {
        suspended = true
        return DispatchOutcome.Unknown
    }

    private fun bind(before: ProgramFrame?, current: ProgramFrame?, target: BoundTarget): ProgramBinding? {
        if (before == null || current == null || current != before ||
            target.version != before.snapshot.version || target.scope != before.snapshot.scope) return null
        return before.bindings.singleOrNull { it.node == target.node }
    }

    companion object {
        fun mapRejection(reason: RejectionReason?): DispatchRejection = when (reason) {
            RejectionReason.APP_POLICY_BLOCKED -> DispatchRejection.PERMISSION
            RejectionReason.WRONG_GOAL_APP, RejectionReason.APP_LABEL_MISMATCH,
            RejectionReason.GOAL_CONSTRAINT, RejectionReason.EFFECT_PRECONDITION -> DispatchRejection.CONSTRAINT
            RejectionReason.APP_NOT_DISCOVERED -> DispatchRejection.UNAVAILABLE
            RejectionReason.STALE_OBSERVATION, RejectionReason.NO_OBSERVATION,
            RejectionReason.TARGET_NOT_FOUND, RejectionReason.SCREEN_CHANGED, RejectionReason.WINDOW_CHANGED,
            RejectionReason.TARGET_CHANGED, RejectionReason.UNSUPPORTED_NODE, RejectionReason.SCROLL_TARGET,
            RejectionReason.NODE_CHANGED_OTHER -> DispatchRejection.TARGET_CHANGED
            null -> DispatchRejection.OTHER
        }
    }
}
