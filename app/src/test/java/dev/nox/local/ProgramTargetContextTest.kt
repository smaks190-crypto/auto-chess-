package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ProgramTargetContextTest {
    private val state = NodeSemanticState(false, false, false, false, null)
    private val geometry = GeometryReading(GeometryReadCode.OK,
        WindowGeometry("[0,0][100,200]", "[0,0][100,200]", 0, true, true, true))
    private fun n(path: List<Int>, resource: String, text: String? = null,
        children: Int = 0, scroll: Boolean = false, click: Boolean = false,
        cls: String = "android.widget.TextView") =
        ContextNode(path, NodeIdentity("fixture", resource, cls, text, null, "[0,0][100,100]",
            true, true, false, click, false, scroll), null, state, children)

    private val root = n(emptyList(), "root", children = 2, cls = "android.widget.FrameLayout")
    private val list = n(listOf(0), "list", children = 1, scroll = true, cls = "android.widget.ScrollView")
    private val item = n(listOf(0,0), "item", "record")
    private val banner = n(listOf(1), "banner", "old")
    private val before = ProgramTargetContext("fixture", 7, geometry, listOf(root, list, item, banner))
    private val salt = ByteArray(32) { 1 }
    private fun replace(old: ContextNode, new: ContextNode) = before.copy(nodes = before.nodes.map { if (it == old) new else it })
    private fun withText(node: ContextNode, text: String) = node.copy(identity = node.identity.copy(text = text))

    @Test fun passiveOutsideBranchTextChangePreservesScrollTarget() {
        val after = replace(banner, withText(banner, "new"))
        assertTrue(before.valid())
        assertTrue(before.allowsPassiveScrollChange(after, list.path))
        assertEquals(before.fingerprint(list.path, salt), after.fingerprint(list.path, salt))
        assertNotEquals(before.fingerprint(banner.path, salt), after.fingerprint(banner.path, salt))
    }

    @Test fun changedRecordContextRejectsEvenIdenticalScrollControl() {
        val after = replace(item, withText(item, "different record"))
        assertFalse(before.allowsPassiveScrollChange(after, list.path))
        assertNotEquals(before.fingerprint(list.path, salt), after.fingerprint(list.path, salt))
    }

    @Test fun identicalButtonInRecycledRowHasDifferentContextFingerprint() {
        val row = n(listOf(0,0), "row", children = 2, cls = "android.widget.LinearLayout")
        val title = n(listOf(0,0,0), "title", "Product A")
        val button = n(listOf(0,0,1), "open", "Open", click = true)
        val a = before.copy(nodes = listOf(root, list, row, title, button, banner))
        val b = a.copy(nodes = a.nodes.map { if (it == title) withText(it, "Product B") else it })
        assertTrue(a.valid())
        assertNotEquals(a.fingerprint(button.path, salt), b.fingerprint(button.path, salt))
    }

    @Test fun actionableOrSelectedOutsideChangeIsNotPassive() {
        for (old in listOf(banner.copy(identity = banner.identity.copy(clickable = true)),
            banner.copy(state = state.copy(selected = true)),
            banner.copy(state = state.copy(checkable = true)))) {
            val base = replace(banner, old)
            val after = base.copy(nodes = base.nodes.map { if (it == old) withText(it, "new") else it })
            assertFalse(base.allowsPassiveScrollChange(after, list.path))
        }
    }

    @Test fun ancestorActionMakesChangedLeafIneligible() {
        val parent = n(listOf(1), "card", children = 1, click = true)
        val leaf = n(listOf(1,0), "label", "old")
        val a = before.copy(nodes = listOf(root, list, item, parent, leaf))
        val b = a.copy(nodes = a.nodes.map { if (it == leaf) withText(it, "new") else it })
        assertFalse(a.allowsPassiveScrollChange(b, list.path))
    }

    @Test fun duplicateResourceMissingChildAndWindowChangesFailClosed() {
        val changed = replace(banner, withText(banner, "new"))
        assertFalse(before.allowsPassiveScrollChange(changed.copy(window = 8), list.path))
        assertFalse(before.allowsPassiveScrollChange(changed.copy(geometry = GeometryReading(GeometryReadCode.FLAG_DISABLED)), list.path))
        val unknownGeometry = before.copy(geometry = GeometryReading(GeometryReadCode.FLAG_DISABLED))
        assertFalse(unknownGeometry.allowsPassiveScrollChange(changed.copy(geometry = unknownGeometry.geometry), list.path))
        val dup = banner.copy(identity = banner.identity.copy(resource = "list"))
        val a = replace(banner, dup)
        val b = a.copy(nodes = a.nodes.map { if (it == dup) withText(it, "new") else it })
        assertFalse(a.allowsPassiveScrollChange(b, list.path))
        val incomplete = before.copy(nodes = before.nodes.filter { it != item })
        assertFalse(incomplete.allowsPassiveScrollChange(changed.copy(nodes = changed.nodes.filter { it != item }), list.path))
        assertFalse(before.copy(nodes = listOf(root, item, banner)).valid())
    }

    @Test fun movedTargetOrCapabilityAndGeometryChangeRefused() {
        for (fresh in listOf(list.copy(identity = list.identity.copy(bounds = "[0,1][100,101]")),
            list.copy(identity = list.identity.copy(scrollable = false)),
            list.copy(state = state.copy(focused = true)))) {
            assertFalse(before.allowsPassiveScrollChange(replace(list, fresh), list.path))
        }
        val moved = geometry.copy(value = geometry.value!!.copy(focused = false))
        assertFalse(before.allowsPassiveScrollChange(replace(banner, withText(banner, "new")).copy(geometry = moved), list.path))
    }

    @Test fun liveIdentityIncludesExactStateHintAndChildCount() {
        assertTrue(before.liveTargetMatches(list.path, list.identity, null, state, 1))
        assertFalse(before.liveTargetMatches(list.path, list.identity, "new hint", state, 1))
        assertFalse(before.liveTargetMatches(list.path, list.identity, null, state.copy(focused = true), 1))
        assertFalse(before.liveTargetMatches(list.path, list.identity, null, state, 2))
        assertFalse(before.liveTargetMatches(list.path, list.identity.copy(enabled = false), null, state, 1))
    }

    @Test fun fingerprintsAreTaskSaltedAndDoNotContainRawText() {
        val one = before.fingerprint(item.path, salt)!!
        assertEquals(64, one.length)
        assertFalse(one.contains("record"))
        assertNotEquals(one, before.fingerprint(item.path, ByteArray(32) { 2 }))
        assertNotEquals(one, before.fingerprint(list.path, salt))
        assertNull(before.fingerprint(listOf(9), salt))
    }
}
