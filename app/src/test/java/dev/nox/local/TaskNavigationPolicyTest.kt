package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class TaskNavigationPolicyTest {
    private val state = NodeSemanticState(false, false, false, false, null)
    private val geometry = GeometryReading(GeometryReadCode.OK,
        WindowGeometry("[0,0][100,200]", "[0,0][100,200]", 0, true, true, true))
    private fun n(path: List<Int>, id: String, text: String? = null,
        children: Int = 0, scroll: Boolean = false, click: Boolean = false,
        cls: String = "android.widget.TextView") =
        ContextNode(path, NodeIdentity("fixture", "fixture:id/" + id, cls, text, null,
            "[0,0][100,100]", true, true, false, click, false, scroll), null, state, children)
    private val root = n(emptyList(), "root", children = 1, cls = "android.widget.FrameLayout")
    private val list = n(listOf(0), "list", children = 3, scroll = true, cls = "android.widget.ScrollView")
    private val title = n(listOf(0,0), "heading", "Catalogue")
    private val a = n(listOf(0,1), "entry_1", "Aster", click = true, cls = "android.widget.Button")
    private val b = n(listOf(0,2), "entry_2", "Cedar", click = true, cls = "android.widget.Button")
    private val frame = ProgramTargetContext("fixture", 7, geometry, listOf(root, list, title, a, b))
    private fun replace(old: ContextNode, new: ContextNode) = frame.copy(nodes = frame.nodes.map { if (it == old) new else it })
    private fun text(node: ContextNode, value: String) = node.copy(identity = node.identity.copy(text = value))

    @Test fun independentStructuralCatalogueCandidateAndBackAffordance() {
        assertEquals(NavigationCandidate.INDEXED_ENTRY, TaskNavigationPolicy.candidate(frame, true, a.path))
        val back = a.copy(identity = a.identity.copy(resource = "fixture:id/return_to_list", text = "Назад к списку"))
        assertEquals(NavigationCandidate.RETURN_CONTROL,
            TaskNavigationPolicy.candidate(replace(a, back), true, back.path))
    }

    @Test fun sensitiveActionsAndScreensCannotUseTaskNavigationScope() {
        for (label in listOf("Pay", "Buy now", "Send message", "Удалить", "Оплатить", "Перевести", "Подтвердить")) {
            assertNull(label, TaskNavigationPolicy.candidate(replace(a, text(a, label)), true, a.path))
        }
        for (label in listOf("Payment", "Confirm purchase", "Введите пароль", "Отправить сообщение")) {
            assertNull(label, TaskNavigationPolicy.candidate(replace(title, text(title, label)), true, a.path))
        }
        assertNull(TaskNavigationPolicy.candidate(replace(a, a.copy(identity = a.identity.copy(resource = "fixture:id/buy"))), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(title, title.copy(identity = title.identity.copy(editable = true))), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(a, a.copy(state = state.copy(checkable = true))), true, a.path))
    }

    @Test fun labelAloneOrIncompleteAndAmbiguousContextIsNotEnough() {
        assertNull(TaskNavigationPolicy.candidate(frame, false, a.path))
        assertNull(TaskNavigationPolicy.candidate(frame.copy(geometry = GeometryReading(GeometryReadCode.NO_WINDOW_MATCH)), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(a, a.copy(identity = a.identity.copy(resource = "fixture:id/unknown"))), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(b, text(b, "Aster")), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(b, b.copy(identity = b.identity.copy(resource = a.identity.resource))), true, a.path))
        assertNull(TaskNavigationPolicy.candidate(replace(list, list.copy(identity = list.identity.copy(clickable = true))), true, a.path))
        val ambiguousBack = a.copy(identity = a.identity.copy(resource = "fixture:id/unknown", text = "Back"))
        assertNull(TaskNavigationPolicy.candidate(replace(a, ambiguousBack), true, a.path))
    }
}
