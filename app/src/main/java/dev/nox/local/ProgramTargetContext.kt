package dev.nox.local

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Private task-local evidence, including otherwise unlabelled visible ancestors.
 * No raw tree, digest, path or geometry is written to diagnostic logs. */
internal data class ContextNode(
    val path: List<Int>,
    val identity: NodeIdentity,
    val hint: String?,
    val state: NodeSemanticState,
    val childCount: Int
)

internal data class ProgramTargetContext(
    val pkg: String,
    val window: Int,
    val geometry: GeometryReading,
    val nodes: List<ContextNode>
) {
    private val byPath = nodes.associateBy { it.path }
    private fun List<Int>.within(parent: List<Int>) =
        size >= parent.size && take(parent.size) == parent

    /** All visible ancestors must be present. Hidden children are not read;
     * their omission disqualifies the stricter passive-change proof below. */
    fun valid(): Boolean = pkg.isNotBlank() && nodes.size in 1..450 &&
        byPath.size == nodes.size && emptyList<Int>() in byPath &&
        nodes.all { n ->
            n.path.size <= 20 && n.path.all { it in 0..99 } &&
                n.identity.pkg == pkg && n.identity.visible && !n.identity.password &&
                n.childCount in 0..100 &&
                (n.path.isEmpty() || byPath[n.path.dropLast(1)]?.let {
                    n.path.last() < it.childCount
                } == true)
        }

    private fun completeTree(): Boolean = valid() &&
        nodes.all { n ->
            (0 until n.childCount).all { i -> n.path + i in byPath }
        }

    /** The target's top-level branch and all ancestors are retained in the
     * fingerprint. Recycled rows with identical button labels cannot inherit
     * the previous binding when their observed surrounding content differs.
     * Hashes are only in RAM, salted per program port. This is not a claim
     * that Android exposes a persistent object identity. */
    fun fingerprint(path: List<Int>, salt: ByteArray): String? {
        if (!valid() || path !in byPath) return null
        val branch = path.take(1)
        val members = nodes.filter { it.path.within(branch) || path.within(it.path) }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        DataOutputStream(DigestOutputStream(object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }, md)).use { out ->
            fun str(s: String?) {
                out.writeInt(s?.length ?: -1)
                s?.forEach { out.writeChar(it.code) }
            }
            fun ints(p: List<Int>) {
                out.writeInt(p.size)
                p.forEach(out::writeInt)
            }
            str(pkg)
            out.writeInt(window)
            ints(path)
            out.writeInt(members.size)
            for (n in members) {
                ints(n.path)
                val i = n.identity
                listOf(i.pkg, i.resource, i.cls, i.text, i.description, i.bounds, n.hint,
                    n.state.stateDescription).forEach(::str)
                listOf(i.enabled, i.visible, i.password, i.clickable, i.editable, i.scrollable,
                    n.state.checkable, n.state.checked, n.state.selected, n.state.focused)
                    .forEach(out::writeBoolean)
                out.writeInt(n.childCount)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Only an already selected scroll container can use this narrow proof.
     * Changes must be text-only in passive leaves outside the target branch
     * and outside every actionable ancestor, with full concrete window
     * evidence. It never authorizes generic click/type or target relocation. */
    fun allowsPassiveScrollChange(after: ProgramTargetContext, path: List<Int>): Boolean {
        if (!completeTree() || !after.completeTree() || path.isEmpty() ||
            pkg != after.pkg || window != after.window ||
            geometry.code != GeometryReadCode.OK || geometry != after.geometry) return false
        val g = geometry.value ?: return false
        if (!g.active || !g.focused || !g.application || g.displayId != 0) return false
        val target = byPath[path] ?: return false
        val i = target.identity
        if (!i.scrollable || !i.enabled || i.resource.isBlank() ||
            nodes.count { it.identity.resource == i.resource } != 1 ||
            after.nodes.count { it.identity.resource == i.resource } != 1 ||
            after.byPath[path] != target || byPath.keys != after.byPath.keys) return false
        val branch = path.take(1)
        var changed = false
        for ((p, old) in byPath) {
            val fresh = after.byPath.getValue(p)
            if (old == fresh) continue
            changed = true
            if (p.within(branch) || path.within(p) || old.childCount != 0 ||
                old.identity.text == null || fresh.identity.text == null ||
                old.identity.cls != "android.widget.TextView" ||
                old != fresh.copy(identity = fresh.identity.copy(text = old.identity.text))) return false
            // No text exception inside an actionable card, button, editor or list.
            if (byPath.values.any { ancestor -> p.within(ancestor.path) &&
                (ancestor.identity.clickable || ancestor.identity.editable || ancestor.identity.scrollable ||
                    ancestor.state.checkable || ancestor.state.selected || ancestor.state.focused ||
                    !ancestor.identity.enabled) }) return false
        }
        return changed
    }

    fun liveTargetMatches(path: List<Int>, actual: NodeIdentity, hint: String?,
        state: NodeSemanticState, childCount: Int): Boolean =
        byPath[path] == ContextNode(path, actual, hint, state, childCount)
}
