package dev.nox.local

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ObsidianCommandTest {
    @Test fun connectorsAcceptOnlyFixedPayloads() {
        assertEquals("connectors", ObsidianCommand.parse("""{"op":"page","page":"connectors"}""")?.text)
        for (op in listOf("phone_mcp_settings", "github_settings", "custom_connector_settings", "pick_file")) {
            assertEquals(op, ObsidianCommand.parse("""{"op":"$op"}""")?.op)
            assertNull(ObsidianCommand.parse("""{"op":"$op","url":"https://example.org"}"""))
        }
        assertNull(ObsidianCommand.parse("""{"op":"chatgpt_usage"}"""))
        assertNull(ObsidianCommand.parse("""{"op":"chat_mode","mode":"work"}"""))
    }

    @Test fun modelRemovalRequiresExactCatalogueIndex() {
        assertEquals(ObsidianCommand("model_delete", model=2), ObsidianCommand.parse("""{"op":"model_delete","model":2}"""))
        assertEquals(ObsidianCommand("model_unload"), ObsidianCommand.parse("""{"op":"model_unload"}"""))
        for (raw in listOf("""{"op":"model_delete"}""", """{"op":"model_delete","model":3}""",
            """{"op":"model_delete","model":"2"}""", """{"op":"model_delete","model":0,"path":"chat.db"}""",
            """{"op":"model_unload","model":0}""")) assertNull(raw, ObsidianCommand.parse(raw))
    }

    @Test fun acceptsOnlyExactTypedCommands() {
        assertEquals(ObsidianCommand("ready"), ObsidianCommand.parse("""{"op":"ready"}"""))
        for (op in listOf("new_chat", "chat_history", "chat_older")) {
            assertEquals(ObsidianCommand(op), ObsidianCommand.parse("""{"op":"$op"}"""))
            assertNull(ObsidianCommand.parse("""{"op":"$op","id":"arbitrary"}"""))
        }
        assertEquals(ObsidianCommand("send", text="hello", agent=true), ObsidianCommand.parse("""{"op":"send","text":" hello ","agent":true}"""))
        assertEquals(ObsidianCommand("choice", model=2, effort=3), ObsidianCommand.parse("""{"op":"choice","model":2,"effort":3}"""))
        assertNull(ObsidianCommand.parse("""{"op":"page","page":"vision"}"""))
        assertEquals("settings", ObsidianCommand.parse("""{"op":"page","page":"settings"}""")?.text)
        for (op in listOf("pick_image", "perception", "review", "analyze", "remove_image"))
            assertEquals(op, ObsidianCommand.parse("""{"op":"$op"}""")?.op)
    }
    @Test fun replyModalityIsPerRequestAndStrictlyTyped() {
        assertEquals(true, ObsidianCommand.parse("""{"op":"send","text":"hello","agent":false,"voice":true}""")?.voice)
        assertEquals(false, ObsidianCommand.parse("""{"op":"send","text":"hello","agent":false,"voice":false}""")?.voice)
        assertEquals(false, ObsidianCommand.parse("""{"op":"send","text":"hello","agent":false}""")?.voice)
        assertNull(ObsidianCommand.parse("""{"op":"send","text":"hello","agent":false,"voice":"true"}"""))
        assertNull(ObsidianCommand.parse("""{"op":"send","text":"hello","agent":false,"voice":null}"""))
        assertNull(ObsidianCommand.parse("""{"op":"tts"}"""))
    }
    @Test fun branchCommandsAcceptOnlyExactPositiveMessageIds() {
        assertEquals(ObsidianCommand("chat_edit",text="Исправлено",messageId=123),
            ObsidianCommand.parse("""{"op":"chat_edit","message":"123","text":" Исправлено "}"""))
        assertEquals(ObsidianCommand("chat_branch",messageId=123),
            ObsidianCommand.parse("""{"op":"chat_branch","message":"123"}"""))
        assertEquals(ObsidianCommand("chat_regenerate",messageId=9), ObsidianCommand.parse("""{"op":"chat_regenerate","message":"9"}"""))
        for (bad in listOf("""{"op":"chat_edit","message":"1"}""", """{"op":"chat_edit","message":"1","text":" "}""",
            """{"op":"chat_edit","message":1,"text":"ok"}""", """{"op":"chat_regenerate","message":"0"}""",
            """{"op":"chat_edit","message":"-1"}""", """{"op":"chat_edit","message":"9999999999999999999"}""",
            """{"op":"chat_regenerate","message":"9","agent":true}"""))
            assertNull(ObsidianCommand.parse(bad))
    }
    @Test fun fullReplyCopyAcceptsOnlyAnExactPositiveMessageId() {
        assertEquals(ObsidianCommand("copy_reply", messageId = Long.MAX_VALUE),
            ObsidianCommand.parse("""{"op":"copy_reply","message":"9223372036854775807"}"""))
        for (raw in listOf(
            """{"op":"copy_reply","message":13}""",
            """{"op":"copy_reply","message":"0"}""",
            """{"op":"copy_reply","message":"9223372036854775808"}""",
            """{"op":"copy_reply","message":"13","text":"custom"}""",
            """{"op":"copy_reply"}"""
        )) assertNull(raw, ObsidianCommand.parse(raw))
    }
    @Test fun largeCodeCopyDoesNotTruncateAndOtherCommandsStayBounded() {
        val fullCode = "\n".repeat(64_000)
        val code = JSONObject().put("op", "copy").put("text", fullCode)
        assertEquals(fullCode, ObsidianCommand.parse(code.toString())?.text)
        assertNull(ObsidianCommand.parse(code.put("text", fullCode + "x").toString()))
        assertNull(ObsidianCommand.parse(" ".repeat(20_001) + """{"op":"ready"}"""))
    }
    @Test fun explicitReasoningIsHiddenWhileOrdinaryAndFencedTextIsPreserved() {
        val fenced = "```xml\n<think>literal</think>\n```"
        val visible = "Ответ\n\n$fenced"
        assertEquals(visible, publicReplyText("<THINK id='private'>секрет\n<analysis>ещё</analysis></THINK>\n$visible"))
        assertEquals("Ответ", publicReplyText("Ответ\n<reasoning>незавершённый этап"))
        assertEquals("X", publicReplyText("X<ana", streaming = true))
        assertEquals("X<ana", publicReplyText("X<ana"))
        assertEquals("Правило: x < y", publicReplyText("Правило: x < y", streaming = true))
        assertEquals(fenced, publicReplyText(fenced, streaming = true))
    }
    @Test fun rejectsArbitraryCommandsAndExtraFields() {
        for (raw in listOf("""{"op":"shell","command":"id"}""", """{"op":"launch","package":"com.example"}""", """{"op":"ready","url":"https://example.com"}""", """{"op":"send","text":"hi","agent":true,"permission":"always"}""")) assertNull(raw, ObsidianCommand.parse(raw))
    }
    @Test fun rejectsCoercionAndOutOfBounds() {
        for (raw in listOf("""{"op":"choice","model":"1","effort":0}""", """{"op":"choice","model":3,"effort":0}""", """{"op":"choice","model":0,"effort":4}""", """{"op":"send","text":"hi","agent":"true"}""", """{"op":"send","text":" ","agent":false}""", """{"op":"page","page":"outside"}""", "{")) assertNull(raw, ObsidianCommand.parse(raw))
    }
    @Test fun cloudSelectionRequiresAValidSlugAndExplicitEffort() {
        assertEquals(ObsidianCommand("chatgpt_choice", text = "gpt-6.2-sol", cloudEffort = "low"),
            ObsidianCommand.parse("""{"op":"chatgpt_choice","model":"gpt-6.2-sol","effort":"low"}"""))
        for (raw in listOf(
            """{"op":"chatgpt_choice","model":"gpt","effort":1}""",
            """{"op":"chatgpt_choice","model":"gpt","effort":"unlimited"}""",
            """{"op":"chatgpt_choice","model":"/gpt","effort":"auto"}""",
            """{"op":"chatgpt_choice","model":"gpt"}""",
            """{"op":"chatgpt_choice","model":"gpt","effort":"auto","agent":true}"""
        )) assertNull(raw, ObsidianCommand.parse(raw))
    }
    @Test fun settingsOperationsAreTypedAndBounded() {
        assertEquals(ObsidianCommand("model_select", model=2), ObsidianCommand.parse("""{"op":"model_select","model":2}"""))
        assertEquals(ObsidianCommand("model_gpu", enabled=true), ObsidianCommand.parse("""{"op":"model_gpu","enabled":true}"""))
        assertEquals(ObsidianCommand("reduce_motion", enabled=false), ObsidianCommand.parse("""{"op":"reduce_motion","enabled":false}"""))
        for (op in listOf("system_assistant","overlay_permission","accessibility_permission","model_load","model_import","model_catalog","model_cancel","benchmark","benchmark_log","benchmark_share","nano_probe","phone_mcp_settings")) {
            assertEquals(op, ObsidianCommand.parse("""{"op":"$op"}""")?.op)
            assertNull(ObsidianCommand.parse("""{"op":"$op","package":"com.example"}"""))
        }
        assertNull(ObsidianCommand.parse("""{"op":"settings"}"""))
        assertNull(ObsidianCommand.parse("""{"op":"model_gpu","enabled":"true"}"""))
        assertNull(ObsidianCommand.parse("""{"op":"model_vision","enabled":1}"""))
        assertNull(ObsidianCommand.parse("""{"op":"model_select","model":3}"""))
        assertNull(ObsidianCommand.parse("""{"op":"model_select","model":-1}"""))
        assertNull(ObsidianCommand.parse("""{"op":"model_import","uri":"file:///sdcard/test"}"""))
    }
}
