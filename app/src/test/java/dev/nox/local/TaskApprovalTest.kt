package dev.nox.local

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class TaskApprovalTest {
    private val telegram = "org.telegram.messenger"
    private val calc = "com.sec.android.app.popupcalculator"
    private val apps = mapOf(telegram to "Telegram", calc to "Calculator", "com.example.other" to "Other")
    private val composer = GoalNode("message", "", "1", hint = "Сообщение",
        kind = "EditText", editable = true, text = "")
    private fun draft(goal: GoalState, vararg nodes: GoalNode, pkg: String = telegram) =
        GoalObservation(goal.sequence(), pkg, nodes.toList())

    @Test fun explicitAppLaunchGrantsOnlyTheNamedPackageForThisTask() {
        val goal = GoalState("открой Telegram и нажми Поиск")
        assertTrue(goal.explicitlyRequestedLaunch(telegram, apps))
        assertFalse(goal.explicitlyRequestedLaunch(calc, apps))
        assertFalse(goal.explicitlyRequestedLaunch(telegram, emptyMap()))
        assertFalse(goal.explicitlyRequestedLaunch(telegram, apps + ("com.example.duplicate" to "Telegram")))
        val compound = GoalState("открой Telegram и напиши привет")
        assertTrue(compound.explicitlyRequestedLaunch(telegram, apps))
        assertFalse(compound.explicitlyRequestedLaunch("com.example.other", apps))
        assertTrue(GoalState("Open Calculator and calculate 42+19").explicitlyRequestedLaunch(calc, apps))
        assertFalse(GoalState("привет").explicitlyRequestedLaunch(calc, apps))
    }

    @Test fun explicitTaskGrantNeverOverridesSavedDenyOrPersistsAutomatically() {
        val saved = mutableMapOf(telegram to AppGrant.NEVER)
        var writes = 0
        val policy = AgentPermissionPolicy({ saved[it] }, { pkg, grant -> writes++; saved[pkg] = grant })
        policy.apply(telegram, AppGrant.ONCE)
        assertFalse(policy.allowed(telegram))
        policy.apply(calc, AppGrant.ONCE)
        assertTrue(policy.allowed(calc))
        assertEquals(0, writes)
        assertFalse(AgentPermissionPolicy({ saved[it] }, { _, _ -> error("no write") }).allowed(calc))
    }

    @Test fun exactEmptyCurrentChatDraftNeedsNoExtraActionPrompt() {
        val goal = GoalState("напиши привет в чате тг")
        val evidence = goal.safeDraftAction(draft(goal, composer), "type", "1", "привет")
        assertTrue(evidence)
        assertFalse(AgentPermissionPolicy.requiresNodeConfirmation("type", false, false, evidence))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("click", false, false, evidence))
    }

    @Test fun wrongTextExistingDraftWrongAppAndAmbiguousFieldNeverProvideEvidence() {
        val goal = GoalState("напиши привет в чате тг")
        assertFalse(goal.safeDraftAction(draft(goal, composer), "type", "1", "другой текст"))
        assertFalse(goal.safeDraftAction(draft(goal, composer.copy(text = "draft")), "type", "1", "привет"))
        assertFalse(goal.safeDraftAction(draft(goal, composer, pkg = "other.app"), "type", "1", "привет"))
        assertFalse(goal.safeDraftAction(draft(goal, composer, composer.copy(id = "2")), "type", "1", "привет"))
        val before = draft(goal, composer)
        goal.mutation()
        assertFalse(goal.safeDraftAction(before, "type", "1", "привет"))
    }

    @Test fun sendRequestAndSendButtonNeverBecomeSafeDraft() {
        val send = GoalState("отправь привет в чате тг")
        assertFalse(send.safeDraftAction(draft(send, composer), "type", "1", "привет"))
        val goal = GoalState("напиши привет в чате тг")
        assertFalse(goal.safeDraftAction(draft(goal, composer), "click", "1", "привет"))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("click", false, false, false))
    }

    @Test fun exactSearchAndCalculatorEvidenceOnlyApplyToTheCorrespondingAction() {
        assertFalse(AgentPermissionPolicy.requiresNodeConfirmation("click", true, false, false))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("type", true, false, false))
        assertFalse(AgentPermissionPolicy.requiresNodeConfirmation("type", false, true, false))
        assertFalse(AgentPermissionPolicy.requiresNodeConfirmation("click", false, true, false))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("click", false, false, false))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("type", false, false, false))
        assertTrue(AgentPermissionPolicy.requiresNodeConfirmation("unknown", true, true, true))
    }

    @Test fun volumeDirectionMustMatchExplicitUserRequest() {
        val goal = GoalState("громче")
        assertFalse(goal.claimExplicitVolumeApproval("down"))
        assertFalse(goal.claimExplicitVolumeApproval("anything"))
        assertTrue(goal.claimExplicitVolumeApproval("up"))
        assertFalse(goal.claimExplicitVolumeApproval("up"))
        assertFalse(GoalState("открой Авито").claimExplicitVolumeApproval("up"))
    }

    @Test fun approvalJournalUsesOnlyClosedReasonCodes() {
        for (kind in ApprovalPromptKind.entries) {
            val obj = JSONObject(AgentTraceEvent.ApprovalPrompt(kind).json())
            assertEquals("approval_prompt", obj.getString("ev"))
            assertEquals(kind.name, obj.getString("kind"))
            assertEquals(2, obj.length())
        }
    }
}
