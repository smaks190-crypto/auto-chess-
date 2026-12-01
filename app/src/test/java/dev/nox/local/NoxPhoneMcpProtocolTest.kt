package dev.nox.local

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NoxPhoneMcpProtocolTest {
    @Test fun acceptsOnlyTheLocalServerTokenFormat() {
        assertTrue(NoxPhoneMcpProtocol.validToken("ab".repeat(32)))
        assertFalse(NoxPhoneMcpProtocol.validToken("ab".repeat(31)))
        assertFalse(NoxPhoneMcpProtocol.validToken("ab".repeat(32) + "\r\n"))
    }

    @Test fun versionComesFromTheAuthenticatedStatusOfTheKnownServer() {
        val handshake = JSONObject().put("serverInfo", JSONObject().put("name", "nox-phone-mcp"))
        val details = JSONObject().put("name", "nox-phone-mcp").put("version", "1.8.1")
        val status = JSONObject().put("isError", false).put("content",
            JSONArray().put(JSONObject().put("type", "text").put("text", details.toString())))
        assertEquals("1.8.1", NoxPhoneMcpProtocol.version(handshake, status))
        assertThrows(IOException::class.java) {
            NoxPhoneMcpProtocol.version(handshake, status.put("isError", true))
        }
    }

    @Test fun rejectsMismatchedRepliesAndBoundsTheTransport() {
        val matching = """{"jsonrpc":"2.0","id":2,"result":{"ok":true}}"""
        assertTrue(NoxPhoneMcpProtocol.result(matching.reader().buffered(), 2).getBoolean("ok"))
        assertThrows(IOException::class.java) { NoxPhoneMcpProtocol.result(matching.reader().buffered(), 1) }
        assertThrows(IOException::class.java) { NoxPhoneMcpProtocol.result("x".repeat(32769).reader().buffered(), 2) }
    }
}
