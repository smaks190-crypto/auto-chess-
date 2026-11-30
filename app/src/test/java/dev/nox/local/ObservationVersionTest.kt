package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ObservationVersionTest {
    @Test fun repeatedPublicationHasNewVersionEvenAtSameTime() {
        val versions = ObservationVersions()
        versions.publish(100)
        val first = versions.current!!
        versions.publish(100)
        assertEquals(first.version + 1, versions.current!!.version)
        assertEquals(100L, versions.current!!.capturedAtMs)
        assertFalse(versions.accepts(first.version))
        assertTrue(versions.accepts(versions.current!!.version))
    }

    @Test fun clearingInvalidatesAndNeverReusesVersion() {
        val versions = ObservationVersions()
        versions.publish(100)
        val first = versions.current!!
        versions.clear()
        assertNull(versions.current)
        assertFalse(versions.accepts(first.version))
        versions.publish(200)
        assertEquals(first.version + 1, versions.current!!.version)
    }

    @Test fun delayedDecisionBindsToOriginalObservation() {
        val versions = ObservationVersions()
        versions.publish(100)
        val anchor = versions.current
        versions.publish(200)
        val decision = versions.bind(anchor, AgentDecision.Tool("click", "1")) as AgentDecision.Tool
        assertEquals(anchor!!.version, decision.observationVersion)
        assertFalse(versions.accepts(decision.observationVersion))
    }

    @Test fun explicitWrongVersionCannotBeReboundToCurrent() {
        val versions = ObservationVersions()
        versions.publish(100)
        val anchor = versions.current
        versions.publish(200)
        val decision = AgentDecision.Tool("type", "1", "x", observationVersion = versions.current!!.version)
        val bound = versions.bind(anchor, decision) as AgentDecision.Tool
        assertFalse(versions.accepts(bound.observationVersion))
        assertEquals(0L, bound.observationVersion)
    }

    @Test fun missingAnchorRejectsAllNodeOperations() {
        val versions = ObservationVersions()
        versions.publish(100)
        for (tool in listOf("click", "type", "scroll")) {
            val decision = versions.bind(null, AgentDecision.Tool(tool, "1")) as AgentDecision.Tool
            assertFalse(versions.accepts(decision.observationVersion))
        }
        assertFalse(versions.accepts(null))
        assertFalse(versions.accepts(0))
    }

    @Test fun trustedBindingPreservesAllActionArguments() {
        val versions = ObservationVersions()
        versions.publish(100)
        val raw = AgentDecision.Tool("click", "9", expect = ExpectedNode("text", "X"))
        val bound = versions.bind(versions.current, raw) as AgentDecision.Tool
        assertEquals(raw.copy(observationVersion = 1), bound)
        assertTrue(versions.accepts(bound.observationVersion))
        val finish = AgentDecision.Finish("done")
        assertSame(finish, versions.bind(null, finish))
        val launch = AgentDecision.Tool("launch", "test.app")
        assertSame(launch, versions.bind(null, launch))
    }

    @Test fun protocolSupportsVersionOnlyForNodeOperations() {
        assertEquals(AgentDecision.Tool("click", "2", expect = ExpectedNode("text", "X"), observationVersion = 12),
            AgentProtocol.parse("""{"tool":"click","arg":"2","obs":12,"expect":{"field":"text","value":"X"}}"""))
        assertEquals(AgentDecision.Tool("scroll", "down:2", observationVersion = 12),
            AgentProtocol.parse("""{"tool":"scroll","arg":"down:2","obs":12}"""))
        assertEquals(AgentDecision.Tool("type", "2", "X", observationVersion = 12),
            AgentProtocol.parse("""{"tool":"type","arg":"2","text":"X","obs":12}"""))
        for (value in listOf("0", "-1", "1.5", "\"12\"", "null", "true")) {
            assertThrows(IllegalArgumentException::class.java) {
                AgentProtocol.parse("""{"tool":"click","arg":"2","obs":$value}""")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            AgentProtocol.parse("""{"tool":"launch","arg":"test.app","obs":1}""")
        }
    }
}
