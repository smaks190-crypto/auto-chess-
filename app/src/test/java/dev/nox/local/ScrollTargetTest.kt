package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ScrollTargetTest {
    private data class Candidate(val id: String, val eligible: Boolean = true)
    private fun select(arg: String, vararg nodes: Candidate) =
        ScrollRequest.parse(arg)!!.select(nodes.toList(), Candidate::id, Candidate::eligible)

    @Test fun explicitTargetDoesNotSelectFirstContainer() {
        assertEquals(Candidate("2"), select("down:2", Candidate("1"), Candidate("2")))
        assertFalse(ScrollRequest.parse("up:2")!!.down)
    }
    @Test fun legacyDirectionOnlyAcceptsUniqueEligibleContainer() {
        assertNull(select("down", Candidate("1"), Candidate("2")))
        assertEquals(Candidate("2"), select("down", Candidate("1", false), Candidate("2")))
        assertNull(select("up"))
    }
    @Test fun unknownDisabledAndDuplicateIdsRejected() {
        assertNull(select("down:3", Candidate("1")))
        assertNull(select("down:2", Candidate("2", false)))
        assertNull(select("down:2", Candidate("2"), Candidate("2")))
    }
    @Test fun protocolSupportsTargetAndRejectsMalformedArguments() {
        assertEquals(AgentDecision.Tool("scroll", "down:12"),
            AgentProtocol.parse("""{"tool":"scroll","arg":"down:12"}"""))
        assertEquals(AgentDecision.Tool("scroll", "up"),
            AgentProtocol.parse("""{"tool":"scroll","arg":"up"}"""))
        for (arg in listOf("left", "down:0", "down:1000", "down:01", "up:1:2", "down:")) {
            assertNull(ScrollRequest.parse(arg))
            assertThrows(IllegalArgumentException::class.java) {
                AgentProtocol.parse("""{"tool":"scroll","arg":"$arg"}""")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentProtocol.parse("""{"tool":"volume","arg":"down:12"}""")
        }
    }
    private fun node(path: List<Int>, label: String?, container: Boolean = false) =
        ScrollObservation(path, NodeIdentity("test.app", if (container) "list" else "row",
            if (container) "List" else "Text", label, null, "[0,0][100,100]", true,
            true, false, false, false, container))
    private val target = node(listOf(0), null, true)
    private val child = node(listOf(0, 0), "A")
    private val sibling = node(listOf(1), "X")
    private val before = listOf(target, child, sibling)

    @Test fun changedSelectedContentIsObservable() {
        assertTrue(scrollContentChanged(target, before, listOf(target, node(listOf(0, 0), "B"), sibling)))
    }
    @Test fun unchangedAndUnrelatedContentDoNotVerifyScroll() {
        assertFalse(scrollContentChanged(target, before, before))
        assertFalse(scrollContentChanged(target, before, listOf(target, child, node(listOf(1), "Y"))))
    }
    @Test fun missingOrReplacedContainerDoesNotVerifyScroll() {
        assertFalse(scrollContentChanged(target, before, listOf(child, sibling)))
        val replaced = target.copy(identity = target.identity.copy(resource = "other"))
        assertFalse(scrollContentChanged(target, before, listOf(replaced, node(listOf(0, 0), "B"))))
    }
    @Test fun inaccessibleChildrenAreNotProofOfScroll() {
        assertFalse(scrollContentChanged(target, before, listOf(target, sibling)))
        assertFalse(scrollContentChanged(target, listOf(target), before))
    }
}
