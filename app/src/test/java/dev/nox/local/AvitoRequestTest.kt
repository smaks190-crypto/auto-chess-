package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AvitoRequestTest {
    @Test fun extractsProductFromExplicitRussianAndEnglishComparison() {
        assertEquals("RTX 4060",
            AvitoRequest.parse("Найди на Авито RTX 4060, открой два объявления и сравни цены"))
        assertEquals("rtx 4060",
            AvitoRequest.parse("Найди мне на авито rtx 4060 и открой первые два объявления и сравни их цены."))
        assertEquals("ASUS RTX 4060 (8 GB)",
            AvitoRequest.parse("Нокс, найди «ASUS RTX 4060 (8 GB)» на Avito, открой 2 объявления и сравни цены."))
        assertEquals("RTX 4060",
            AvitoRequest.parse("Find me RTX 4060 on Avito, open the first two listings and compare their prices."))
        assertEquals("RTX 4060",
            AvitoRequest.parse("Find on Avito \"RTX 4060\" and open 2 listings and compare prices."))
    }

    @Test fun doesNotAdmitContactPaymentOrExtraActions() {
        val commands = listOf(
            "Найди на Авито RTX 4060, открой два объявления и сравни цены, потом напиши продавцу",
            "Найди на Авито RTX 4060 и оплати заказ, открой два объявления и сравни цены",
            "Найди на Авито RTX 4060 и позвони продавцу открой два объявления и сравни цены",
            "Найди на Авито RTX 4060 и добавь товар в избранное, открой два объявления и сравни цены",
            "Find RTX 4060 on Avito, open two listings and compare prices, then buy the cheaper one",
            "Find RTX 4060 and message the seller on Avito, open two listings and compare prices"
        )
        commands.forEach { assertNull(it, AvitoRequest.parse(it)) }
    }

    @Test fun understandsBilingualSpeechAndConciseTwoListingComparisons() {
        assertEquals("RTX 4060",
            AvitoRequest.parse("Найди на авито RTX 4060. Open two public listings and compare the prices."))
        assertEquals("видеокарту",
            AvitoRequest.parse("Найди видеокарту на Авито и сравни два объявления"))
        assertEquals("rtx 4060",
            AvitoRequest.parse("Найди мне на авито rtx 4060 и сравни цены в двух объявлениях."))
        assertEquals("RTX 4060 Ti",
            AvitoRequest.parse("найди на авито RTX 4060 Ti, сравни цены в первых 2 объявлениях"))
        assertNull(AvitoRequest.parse("Найди на Авито RTX 4060 и сравни два объявления, затем напиши продавцу."))
        assertNull(AvitoRequest.parse("Найди на Авито RTX 4060 и сравни цены в объявлениях."))
    }

    @Test fun doesNotGuessTheAppTheProductOrTheComparison() {
        val commands = listOf(
            "Найди мне на Авито RTX 4060",
            "Найди на Авито RTX 4060, открой три объявления и сравни цены",
            "Найди на Авито RTX 4060, открой два объявления",
            "Найди на Ozon RTX 4060, открой два объявления и сравни цены",
            "Объясни, как найти на Авито RTX 4060, открыть два объявления и сравнить цены",
            "Найди на Авито, открой два объявления и сравни цены",
            "Найди на Авито RTX 4060\nоткрой два объявления и сравни цены",
            "Найди на Авито " + "x".repeat(101) + ", открой два объявления и сравни цены"
        )
        commands.forEach { assertNull(it, AvitoRequest.parse(it)) }
    }
}
