package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatGptPlannerTest {
    @Test fun legacyGptSelectionStaysInWorkAndExplicitModeWins() {
        assertEquals(ChatMode.WORK, ChatMode.fromPreference(null, legacyCloudSelected = true))
        assertEquals(ChatMode.CHAT, ChatMode.fromPreference(null, legacyCloudSelected = false))
        assertEquals(ChatMode.CHAT, ChatMode.fromPreference("chat", legacyCloudSelected = true))
        assertEquals(ChatMode.WORK, ChatMode.fromPreference("work", legacyCloudSelected = false))
    }

    @Test fun basicChoiceUsesTheAdvertisedNoneAndPrefersAnEligibleSelection() {
        val models = listOf(ChatGptModel("work", "Work", listOf("low", "high")),
            ChatGptModel("basic-first", "Basic", listOf("none")),
            ChatGptModel("chosen", "Chosen", listOf("none", "low")))
        assertEquals("chosen", ChatMode.basicModel(models, "chosen")?.slug)
        assertEquals("basic-first", ChatMode.basicModel(models, "work")?.slug)
        assertNull(ChatMode.basicModel(models.take(1), "work"))
        assertEquals("none", ChatMode.CHAT.cloudEffort(models[2], "low"))
        assertNull(ChatMode.CHAT.cloudEffort(models[0], "auto"))
        assertEquals("high", ChatMode.WORK.cloudEffort(models[0], "high"))
        assertNull(ChatMode.WORK.cloudEffort(models[0], "medium"))
        assertEquals("none", ChatMode.WORK.cloudEffort(models[2], "none"))
        assertEquals("xhigh", ChatMode.WORK.cloudEffort(ChatGptModel("advanced", "Advanced", listOf("xhigh")), "xhigh"))
        assertEquals("auto", ChatMode.WORK.cloudEffort(models[2], "auto"))
    }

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

    @Test fun catalogIntersectsAdvertisedEffortsWithTheResponsesSchema() {
        val models = ChatGptPlanner.parseCatalog(
            """{"models":[
             {"visibility":"list","slug":"gpt-menu","supported_reasoning_levels":[
               {"effort":"none"},{"effort":"low"},{"effort":"low"},{"effort":"xhigh"},
               {"effort":"max"},{"effort":"ultra"},{"effort":"auto"},{"effort":25},"high"
             ]},
             {"visibility":"list","slug":"gpt-unknown","supported_reasoning_efforts":["high"]}
            ]}"""
        )
        assertEquals(listOf("none", "low", "xhigh", "max"), models[0].efforts)
        assertEquals(emptyList<String>(), models[1].efforts)
    }

    @Test fun chatRequestUsesOnlyTheCurrentTextAndOmitsAutoEffort() {
        val automatic = ChatGptPlanner.responseRequest("gpt-test", "Текущая просьба", "auto")
        val current = automatic.getJSONArray("input")
        assertEquals(1, current.length())
        assertEquals("user", current.getJSONObject(0).getString("role"))
        assertEquals("Текущая просьба", current.getJSONObject(0).getString("content"))
        assertFalse(automatic.getBoolean("store"))
        assertTrue(automatic.getBoolean("stream"))
        assertFalse(automatic.has("reasoning"))
        assertFalse(automatic.has("tools"))
        val selected = ChatGptPlanner.responseRequest("gpt-test", "Текущая просьба", "xhigh")
        assertEquals("xhigh", selected.getJSONObject("reasoning").getString("effort"))
        assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.responseRequest("gpt-test", "Текущая просьба", "ultra")
        }
    }

    @Test fun ordinaryContextPreservesRolesAndPlainTextAndSkipsIncompleteMessages() {
        val previous = listOf(
            ContextTurn(true, "Меня зовут Анна."),
            ContextTurn(false, "Понял, Анна."),
            ContextTurn(false, "Черновой ответ", complete = false),
            ContextTurn(true, " ")
        )
        val input = ChatGptPlanner.responseRequest("gpt-test", "Как меня зовут?", "auto", previous)
            .getJSONArray("input")
        assertEquals(3, input.length())
        assertEquals(listOf("user", "assistant", "user"),
            (0 until input.length()).map { input.getJSONObject(it).getString("role") })
        assertEquals(listOf("Меня зовут Анна.", "Понял, Анна.", "Как меня зовут?"),
            (0 until input.length()).map { input.getJSONObject(it).getString("content") })
        assertTrue((0 until input.length()).all {
            val item = input.getJSONObject(it)
            item.getString("type") == "message" && !item.has("id")
        })
    }

    @Test fun ordinaryContextHasSeparateRecentMessageAndCharacterCaps() {
        val many = List(16) { ContextTurn(it % 2 == 0, "Текст $it") }
        val byCount = ChatGptPlanner.responseRequest("gpt-test", "Запрос", "auto", many)
            .getJSONArray("input")
        assertEquals(13, byCount.length())
        assertEquals("Текст 4", byCount.getJSONObject(0).getString("content"))

        val newest = "я".repeat(7900)
        val long = listOf(ContextTurn(true, "Старый контекст"), ContextTurn(false, "я".repeat(101)),
            ContextTurn(false, newest))
        val current = "ю".repeat(2000)
        val bySize = ChatGptPlanner.responseRequest("gpt-test", current, "auto", long).getJSONArray("input")
        assertEquals(2, bySize.length())
        assertEquals(newest, bySize.getJSONObject(0).getString("content"))
        assertEquals(current, bySize.getJSONObject(1).getString("content"))
    }

    @Test fun ordinaryChatStreamsCumulativeTextAndChecksCompletion() {
        val first = """data: {"type":"response.output_text.delta","delta":"Первая"}"""
        val second = """data: {"type":"response.output_text.delta","delta":" строка."}"""
        val complete = """data: {"type":"response.completed"}"""
        val partials = mutableListOf<String>()
        val answer = ChatGptPlanner.readChatResponse("$first\n\n$second\n\n$complete\n\n".reader().buffered(),
            { false }, { partials.add(it) })
        assertEquals(listOf("Первая", "Первая строка."), partials)
        assertEquals("Первая строка.", answer)
        assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.readChatResponse("$first\n\n".reader().buffered(), { false }, {})
        }
    }

    @Test fun quotaAndRateLimitAreTerminalEvenWhenReportedInTheStream() {
        val quota = ChatGptPlanner.providerFailure(429, "insufficient_quota")
        val rate = ChatGptPlanner.providerFailure(429, "rate_limit_exceeded")
        assertFalse(quota.retryable)
        assertFalse(rate.retryable)
        assertTrue(quota.message.orEmpty().contains("оплачиваются отдельно"))
        assertTrue(ChatGptPlanner.providerFailure(503, null).retryable)
        assertTrue(quota.usageStatus.isNotEmpty())
        assertTrue(rate.usageStatus.isNotEmpty())
        assertEquals("", ChatGptPlanner.providerFailure(429, null).usageStatus)
        assertEquals("", ChatGptPlanner.providerFailure(403, "unsupported_model").usageStatus)

        val error = """data: {"type":"response.failed","response":{"error":{"code":"insufficient_quota"}}}"""
        val failure = assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.readChatResponse("$error\n\n".reader().buffered(), { false }, {})
        }
        assertEquals(quota.message, failure.message)
        assertFalse(failure.retryable)

        val planLimit = """data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}"""
        val planFailure = assertThrows(ChatGptPlanningUnavailable::class.java) {
            ChatGptPlanner.readChatResponse("$planLimit\n\n".reader().buffered(), { false }, {})
        }
        assertTrue(planFailure.message.orEmpty().contains("Лимит ChatGPT Plan"))
        assertFalse(planFailure.retryable)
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
