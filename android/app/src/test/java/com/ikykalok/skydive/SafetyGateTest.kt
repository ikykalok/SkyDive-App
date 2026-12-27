package com.ikykalok.skydive

import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.config.AppPrivacyRule
import com.ikykalok.skydive.core.config.ApprovalTier
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.safety.RiskCategory
import com.ikykalok.skydive.core.safety.SafetyGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    @Test
    fun paymentsLoginsAndSignaturesAlwaysAskEvenInTurboAndOtherLanguages() {
        val turbo = SkyDiveSettings(
            approvalTier = ApprovalTier.TURBO,
            confirmSend = false,
            confirmDelete = false,
            confirmCloseOrUninstall = false
        )
        val press = CommandParser.parseLine("press #1")!!

        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "Place your order", false, turbo).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "Pay ₹500 via UPI", false, turbo).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "भुगतान करें", false, turbo).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "jetzt bestellen", false, turbo).category)
        assertEquals(RiskCategory.SEND_MESSAGE, SafetyGate.evaluate(press, "Send message", false, turbo).category)

        val pwCmd = CommandParser.parseLine("type #2 \"secret123\"")!!
        val pwVerdict = SafetyGate.evaluate(pwCmd, "Password", true, turbo)
        assertTrue(pwVerdict.requiresConfirmation)
        assertTrue(pwVerdict.isSensitiveTypedText)

        assertEquals(RiskCategory.SIGNATURE, SafetyGate.evaluate(press, "Apply Signature", false, turbo).category)
    }

    @Test
    fun threeApprovalTiersAndBenignBackspaceEditWorkProperly() {
        val press = CommandParser.parseLine("press #3")!!
        val askAll = SkyDiveSettings(approvalTier = ApprovalTier.ASK_EVERY_TIME)
        val smart = SkyDiveSettings(approvalTier = ApprovalTier.SMART)

        assertTrue(SafetyGate.evaluate(press, "Open Music", false, askAll).requiresConfirmation)
        assertFalse(SafetyGate.evaluate(press, "Open Music", false, smart).requiresConfirmation)

        // Benign clear-search / backspace text edit is not treated as destructive delete
        assertFalse(SafetyGate.evaluate(press, "Clear search", false, smart).requiresConfirmation)
        assertTrue(SafetyGate.evaluate(press, "Delete account", false, smart).requiresConfirmation)
        assertTrue(SafetyGate.evaluate(press, "Don't Save", false, smart).requiresConfirmation)
        assertTrue(SafetyGate.evaluate(press, "हटाएं", false, smart).requiresConfirmation)
    }

    @Test
    fun perAppPrivacyRulesBlockExcludedAndObserveOnlyApps() {
        val settings = SkyDiveSettings(
            appPrivacyRules = mapOf(
                "com.phonepe.app" to AppPrivacyRule.EXCLUDE,
                "com.example.reader" to AppPrivacyRule.OBSERVE_ONLY
            )
        )
        val press = CommandParser.parseLine("press #1")!!
        val say = CommandParser.parseLine("say \"hi\"")!!

        assertTrue(SafetyGate.evaluate(press, "Next", false, settings, "com.phonepe.app").blockedByPrivacy)
        assertTrue(SafetyGate.evaluate(say, "", false, settings, "com.phonepe.app").blockedByPrivacy)

        assertTrue(SafetyGate.evaluate(press, "Next", false, settings, "com.example.reader").blockedByPrivacy)
        assertFalse(SafetyGate.evaluate(say, "", false, settings, "com.example.reader").blockedByPrivacy)
    }

    @Test
    fun detectsMajorPasswordManagers() {
        assertTrue(SafetyGate.isPasswordManager("com.x8bit.bitwarden"))
        assertTrue(SafetyGate.isPasswordManager("com.onepassword.android"))
        assertTrue(SafetyGate.isPasswordManager("proton.android.pass"))
        assertFalse(SafetyGate.isPasswordManager("com.android.calculator2"))
    }
}
