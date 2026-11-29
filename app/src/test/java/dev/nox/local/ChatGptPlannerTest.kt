package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ChatGptPlannerTest {
    @Test fun catalogUsesVisibleUniqueSlugsInProviderOrder() {
        val models = ChatGptPlanner.parseCatalog(
            """{"models":[
             {"visibility":"hidden","slug":"private"},
             {"visibility":"list","slug":"gpt-6.2-sol","display_name":"GPT"},
             {"visibility":"list","slug":"gpt-6.2-sol","display_name":"Duplicate"},
             {"visibility":"list","slug":"bad slug"},
             {"visibility":"list","slug":"another"}
            ]}"""
        )
        assertEquals(listOf(ChatGptModel("gpt-6.2-sol", "GPT"), ChatGptModel("another", "another")), models)
    }

    @Test fun streamMustCompleteBeforeAPlanCanBeParsed() {
        val event = """data: {"type":"response.output_text.delta","delta":"{\"tool\":\"observe\",\"arg\":\"\"}"}"""
        val complete = """data: {"type":"response.completed"}"""
        val answer = ChatGptPlanner.readResponse("$event\n\n$complete\n\n".reader().buffered()) { false }
        assertEquals(AgentDecision.Tool("observe", ""), AgentProtocol.parse(answer))
        assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.readResponse("$event\n\n".reader().buffered()) { false }
        }
    }

    @Test fun largeCatalogMayHaveVisibleModelsAfterHiddenEntries() {
        val metadata = "x".repeat(1024)
        val hidden = """{"visibility":"hidden","description":"$metadata"}"""
        val models = List(260) { hidden } + """{"visibility":"list","slug":"gpt-plan"}"""
        val catalog = """{"models":[${models.joinToString(",")}]}"""
        assertEquals(
            listOf(ChatGptModel("gpt-plan", "gpt-plan")),
            ChatGptPlanner.readCatalog(catalog.reader().buffered())
        )
    }

    @Test fun cancelledAndRefusedStreamsNeverProduceAnAction() {
        val text = """data: {"type":"response.refusal.done"}""" + "\n\n"
        assertThrows(AgentDenied::class.java) {
            ChatGptPlanner.readResponse(text.reader().buffered()) { true }
        }
        assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.readResponse(text.reader().buffered()) { false }
        }
    }
}
