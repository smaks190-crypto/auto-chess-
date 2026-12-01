package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class RequestContractTest {
    @Test fun actualToolUseIsNotAnArithmeticOrTextShortcut() {
        val requests = listOf(
            "Solve 7(3x-5)-4(x+6)=94 using Calculator, including intermediate steps and verification by substitution.",
            "Объясни решение и проверь его в приложении калькулятора.",
            "Сколько будет два плюс два? Проверь в приложении.",
            "Explain the result using the actual app.",
            "Напиши краткое письмо и проверь данные в приложении.")
        for (request in requests) {
            var calls = 0
            val c = RequestRouter.resolve(request, false) { prompt ->
                calls++
                assertTrue(prompt.contains("фактическое чтение интерфейса"))
                assertTrue(prompt.endsWith(request))
                "AGENT"
            }
            assertEquals(1, calls)
            assertEquals(request, c.originalRequest)
            assertTrue(c.requiresDeviceEvidence)
            assertEquals(RouteSource.CLASSIFIED, c.source)
        }
    }

    @Test fun malformedOrUncertainClassificationDoesNotEnterChatOrAgent() {
        for (answer in listOf("", "CHAT AGENT", "UNRESOLVED", "I opened it", "AGENT\nCHAT")) {
            val c = RequestRouter.resolve("Solve the equation using the app.", false) { answer }
            assertEquals(RequestMode.UNRESOLVED, c.mode)
            assertFalse(c.requiresDeviceEvidence)
            assertEquals(RouteSource.CLASSIFICATION_UNRESOLVED, c.source)
        }
        assertTrue(RequestReport.UNRESOLVED.contains("Действия не выполнялись"))
    }

    @Test fun ordinaryMathAndNegativeHypotheticalRequestsStayTextWhenClassified() {
        assertEquals(RequestMode.CHAT, RequestRouter.resolve("2+2", false) { error("unused") }.mode)
        for (request in listOf("Solve the equation 7(3x-5)-4(x+6)=94.",
            "Explain how to open an app, do not open it.", "Переведи цитату «открой приложение»")) {
            assertEquals(RequestMode.CHAT, RequestRouter.resolve(request, false) { "CHAT" }.mode)
        }
    }

    @Test fun routeTraceContainsNoPrivateRequestOrModelOutput() {
        val c = RequestRouter.resolve("private account details", false) { "AGENT" }
        assertEquals("""{"ev":"request_route","mode":"AGENT","source":"CLASSIFIED"}""", c.trace().json())
        assertFalse(c.trace().json().contains(c.originalRequest))
    }

    @Test fun textReportProvenanceIsNotChosenByModel() {
        val rendered = RequestReport.textOnly("Проверка в калькуляторе подтверждена.")
        assertTrue(rendered.startsWith("**Текстовый режим — действия в приложениях телефона не выполнялись.**"))
        assertTrue(RequestReport.chatPrompt("request").contains("Не заявляй"))
        assertEquals("", RequestReport.textOnly(""))
    }
}
