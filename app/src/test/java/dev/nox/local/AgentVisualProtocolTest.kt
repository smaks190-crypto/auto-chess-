package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentVisualProtocolTest {
    @Test fun inspectionDirectiveIsExactAndCannotCarryScreenContent() {
        assertTrue(AgentVisualProtocol.requested("""{ "inspect_screen": true }"""))
        for (body in listOf(
            """{"inspect_screen":"true"}""",
            """{"inspect_screen":false}""",
            """{"inspect_screen":true,"target":"private"}""",
            """{"inspect_screen":true} {"tool":"observe"}"""
        )) assertFalse(AgentVisualProtocol.requested(body))
    }

    @Test fun localProjectionAcceptsOnlyFixedRolesAndTemporaryNumericIds() {
        assertEquals(mapOf("3" to VisualClickRole.OPEN_SEARCH, "22" to VisualClickRole.OPEN_RESULT),
            AgentVisualProtocol.roles("""{"3":"OPEN_SEARCH","22":"OPEN_RESULT"}"""))
        for (body in listOf(
            """{"3":"private text"}""",
            """{"3":{"role":"NAVIGATE","text":"private text"}}""",
            """{"03":"BACK"}""",
            """{"1000":"NAVIGATE"}""",
            """{"3":"SEND"}"""
        )) assertTrue(AgentVisualProtocol.roles(body).isEmpty())
    }
}
