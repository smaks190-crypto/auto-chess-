package dev.nox.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TaskJournalTest {
    @Test fun restartKeepsUnknownInputSeparateFromCleanInterruption() {
        assertEquals("interrupted", TaskRecoveryPolicy.interruptedState(false))
        assertEquals("uncertain", TaskRecoveryPolicy.interruptedState(true))
        assertTrue(TaskRecoveryPolicy.canResume("interrupted", false, false))
        assertFalse(TaskRecoveryPolicy.canResume("uncertain", true, false))
        assertFalse(TaskRecoveryPolicy.canResume("interrupted", false, true))
        assertFalse(TaskRecoveryPolicy.canResume("stopped", false, false))
        assertFalse(TaskRecoveryPolicy.canResume("verified", false, false))
    }

    @Test fun restoredLaunchOnlyAllowsReadOnlyVerificationOfRecordedPackage() {
        val pkg = "com.example.target"
        assertTrue(TaskRecoveryPolicy.canVerifySavedLaunch("interrupted", false, pkg))
        assertFalse(TaskRecoveryPolicy.canVerifySavedLaunch("interrupted", false, null))
        assertFalse(TaskRecoveryPolicy.canVerifySavedLaunch("interrupted", true, pkg))
        assertFalse(TaskRecoveryPolicy.canVerifySavedLaunch("uncertain", true, pkg))
    }

    @Test fun onlyInterruptedCalculatorEvidenceIsEligibleForFreshScopeCheck() {
        assertTrue(TaskRecoveryPolicy.canResume("interrupted", false, true, calculatorPrefix = 3))
        assertFalse(TaskRecoveryPolicy.canResume("stopped", false, true, calculatorPrefix = 3))
        assertFalse(TaskRecoveryPolicy.canResume("uncertain", true, true, calculatorPrefix = 3))
        assertFalse(TaskRecoveryPolicy.canResume("interrupted", false, true, calculatorPrefix = 1))
        assertFalse(TaskRecoveryPolicy.canResume("interrupted", false, true, calculatorPrefix = 26))
    }

    @Test fun unavailablePlannerStopsBeforeAnyActionAndPropagatesRecoverySignal() {
        val offline = ChatGptPlanningUnavailable("Вне сети", retryable = true)
        val core = AgentCore(
            decide = { throw offline },
            execute = { error("Unexpected action after planner error") },
            cancelled = { false }
        )
        try {
            core.run("Продолжи задачу", "")
            fail("Expected planner availability error")
        } catch (actual: ChatGptPlanningUnavailable) {
            assertSame(offline, actual)
        }
    }
}
