package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantScreenContextTest {
    private var now = 100L
    private val disposed = mutableListOf<String>()
    private val context = AssistantScreenContext({ now }, disposed::add)

    @Test fun imageWaitsForFocusedSingleWindowProofAndCanBeTakenOnlyOnce() {
        context.begin(true)
        context.imageObserved("frame")
        assertNull(context.take())
        assertFalse(context.available())
        context.targetObserved(true)
        assertTrue(context.available())
        assertEquals("frame", context.take())
        assertNull(context.take())
        assertEquals(emptyList<String>(), disposed)
        context.imageObserved("late")
        assertEquals(listOf("late"), disposed)
    }

    @Test fun duplicateCallbacksInvalidateTheCandidate() {
        context.begin(true)
        context.targetObserved(true)
        context.imageObserved("first")
        context.imageObserved("duplicate")
        assertNull(context.take())
        assertEquals(listOf("first", "duplicate"), disposed)
    }

    @Test fun repeatedTargetProofOrNullImageInvalidatesTheCandidate() {
        context.begin(true)
        context.targetObserved(true)
        context.targetObserved(true)
        context.imageObserved("late")
        assertNull(context.take())
        assertEquals(listOf("late"), disposed)

        val another = AssistantScreenContext({ now }, disposed::add)
        another.begin(true)
        another.imageObserved(null)
        another.targetObserved(true)
        another.imageObserved("late after null")
        assertNull(another.take())
        assertEquals(listOf("late", "late after null"), disposed)
    }

    @Test fun expirationDisposesCachedImageAndCannotBeRearmed() {
        context.begin(true)
        context.targetObserved(true)
        context.imageObserved("old")
        now += AssistantScreenContext.MAX_AGE_MS
        assertNull(context.take())
        context.begin(true)
        context.targetObserved(true)
        context.imageObserved("new")
        assertNull(context.take())
        assertEquals(listOf("old", "new"), disposed)
    }

    @Test fun rejectionAndClearBothDiscardPendingFrame() {
        context.begin(true)
        context.imageObserved("unverified")
        context.targetObserved(false)
        assertEquals(listOf("unverified"), disposed)

        val another = AssistantScreenContext({ now }, disposed::add)
        another.begin(true)
        another.imageObserved("hidden")
        another.clear()
        another.clear()
        another.targetObserved(true)
        assertNull(another.take())
        assertEquals(listOf("unverified", "hidden"), disposed)
    }

    @Test fun aSecondShowCannotUseCallbacksFromTheFirstShow() {
        context.begin(true)
        context.begin(true)
        context.targetObserved(true)
        context.imageObserved("previous show")
        assertNull(context.take())
        assertEquals(listOf("previous show"), disposed)
    }

    @Test fun ineligibleSessionCannotBecomeEligible() {
        context.begin(false)
        context.begin(true)
        context.targetObserved(true)
        context.imageObserved("ineligible")
        assertNull(context.take())
        assertEquals(listOf("ineligible"), disposed)
    }
}
