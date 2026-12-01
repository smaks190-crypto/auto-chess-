package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class RequestRouterTest {
    private fun noClassifier(request: String, expected: RequestMode, image: Boolean = false) {
        assertEquals(expected, RequestRouter.route(request, image) { error("Unexpected classification") })
    }

    @Test fun greetingsAndArithmeticNeverEnterAgent() {
        noClassifier("Привет!", RequestMode.CHAT)
        noClassifier("Нокс, сколько будет два плюс два?", RequestMode.CHAT)
    }
    @Test fun explicitInterfaceActionsUseAgent() {
        noClassifier("Открой Telegram и напиши Сане привет", RequestMode.AGENT)
        noClassifier("Прочитай экран", RequestMode.AGENT)
        noClassifier("Найди видеокарту на Авито и сравни два объявления", RequestMode.AGENT)
        assertEquals(RequestMode.CHAT, RequestRouter.route("Объясни, как искать видеокарту на Авито", false) { "CHAT" })
    }
    @Test fun imageRequestsDoNotUseAgent() {
        noClassifier("Открой Telegram", RequestMode.CHAT, true)
    }
    @Test fun ambiguousRequestsAreClassifiedWithoutPriorCommands() {
        assertEquals(RequestMode.AGENT, RequestRouter.route("Напиши Сане привет", false) { "AGENT" })
        assertEquals(RequestMode.CHAT, RequestRouter.route("Как открыть Telegram?", false) { "CHAT" })
        assertEquals(RequestMode.CHAT, RequestRouter.route("Напиши стихотворение", false) { "CHAT" })
    }
    @Test fun nontrivialTextRequestsUseSemanticClassification() {
        for (request in listOf("Перефразируй одним предложением: встреча завтра",
            "Напиши короткое письмо о встрече", "Объясни принцип работы",
            "Объясни круговорот воды", "Explain the water cycle in five paragraphs.", "Как открыть Telegram?")) {
            var calls = 0
            assertEquals(RequestMode.CHAT, RequestRouter.route(request, false) { calls++; "CHAT" })
            assertEquals(1, calls)
        }
    }
    @Test fun combinedTextAndDeviceRequestsStillUseClassifier() {
        var called = false
        val mode = RequestRouter.route("Перефразируй текст и отправь его в Telegram", false) {
            called = true
            "AGENT"
        }
        assertTrue(called)
        assertEquals(RequestMode.AGENT, mode)
    }
    @Test fun ambiguousRecipientAndLiveAppRequestsAreNotForcedToChat() {
        for (request in listOf("Напиши сообщение Сане", "Объясни что видно на экране",
            "Как открыть Telegram и отправь сообщение", "Explain what is on my screen",
            "Explain the answer, then open calculator", "Объясни результат и включи фонарик")) {
            assertEquals(RequestMode.AGENT, RequestRouter.route(request, false) { "AGENT" })
        }
    }
    @Test fun invalidClassificationCannotGrantTools() {
        assertEquals(RequestMode.UNRESOLVED, RequestRouter.route("Расскажи о себе", false) { "AGENT and then CHAT" })
    }
}
