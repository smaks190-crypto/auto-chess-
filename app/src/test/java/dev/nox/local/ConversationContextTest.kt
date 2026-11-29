package dev.nox.local

import org.junit.Assert.*
import org.junit.Test

class ConversationContextTest {
    @Test fun retainsMoreThanFourTurnsAndFullRecentText() {
        val long = "a".repeat(600) + "END"
        val turns = (1..6).flatMap { listOf(ContextTurn(true,"user-$it"), ContextTurn(false,if(it==6)long else "reply-$it")) }
        val result = ConversationContext.build("Follow up", turns)
        assertTrue(result.contains("user-1"))
        assertTrue(result.contains(long))
        assertTrue(result.endsWith("Follow up"))
    }
    @Test fun failedOrInterruptedRepliesAreNotFacts() {
        assertFalse(ConversationContext.build("Question", listOf(ContextTurn(false,"unverified",false))).contains("unverified"))
    }
    @Test fun keepsEntireCurrentRequestWithinExistingModelBudget() {
        val request = "x".repeat(2000)
        val result = ConversationContext.build(request, listOf(ContextTurn(false,"z".repeat(9000))))
        assertTrue(result.length <= 3700)
        assertTrue(result.endsWith(request))
        assertTrue(result.contains("сокращено"))
    }

    @Test fun onlyCompletePairsFromTheSameChatGptAccountAreShared() {
        val account = "cloud_chat:owned"
        val local = listOf(ContextTurn(true, "private local question"), ContextTurn(false, "local answer", kind = "chat"))
        val other = listOf(ContextTurn(true, "other account question"), ContextTurn(false, "other answer", kind = "cloud_chat:other"))
        val shared = listOf(ContextTurn(true, "cloud question"), ContextTurn(false, "cloud answer", kind = account))
        val incomplete = listOf(ContextTurn(true, "incomplete question"), ContextTurn(false, "draft", false, account))
        assertEquals(shared, ConversationContext.cloudPrevious(local + other + shared, account))
        assertTrue(ConversationContext.cloudPrevious(shared + incomplete, account).isEmpty())
        assertTrue(ConversationContext.cloudPrevious(shared, "cloud_chat:other").isEmpty())
    }

    @Test fun cloudContextKeepsPairOrderAndBoundsLongReplies() {
        val account = "cloud_chat:owned"
        val turns = (1..8).flatMap {
            listOf(ContextTurn(true, "request $it"), ContextTurn(false, "x".repeat(5000), kind = account))
        }
        val previous = ConversationContext.cloudPrevious(turns, account)
        assertEquals(listOf("request 6", "request 7", "request 8"), previous.filter(ContextTurn::user).map(ContextTurn::text))
        assertTrue(previous.sumOf { it.text.length } <= 8000)
        assertTrue(previous.last().text.contains("сокращено"))
    }
}
