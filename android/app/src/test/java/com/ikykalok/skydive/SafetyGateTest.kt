package com.ikykalok.skydive

import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.safety.RiskCategory
import com.ikykalok.skydive.core.safety.SafetyGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {

    @Test
    fun paymentsLoginsAndSignaturesAlwaysAskEvenWhenOptionalTogglesOff() {
        val relaxed = SkyDiveSettings(
            confirmSend = false,
            confirmDelete = false,
            confirmCloseOrUninstall = false
        )

        val payCmd = CommandParser.parseLine("press #1")!!
        val payVerdict = SafetyGate.evaluate(payCmd, "Pay ₹500 via UPI", false, relaxed)
        assertTrue(payVerdict.requiresConfirmation)
        assertEquals(RiskCategory.PAYMENT, payVerdict.category)

        val pwCmd = CommandParser.parseLine("type #2 \"secret123\"")!!
        val pwVerdict = SafetyGate.evaluate(pwCmd, "Password", true, relaxed)
        assertTrue(pwVerdict.requiresConfirmation)
        assertEquals(RiskCategory.CREDENTIAL, pwVerdict.category)
        assertTrue(pwVerdict.isSensitiveTypedText)

        val sigVerdict = SafetyGate.evaluate(payCmd, "Apply Signature", false, relaxed)
        assertTrue(sigVerdict.requiresConfirmation)
        assertEquals(RiskCategory.SIGNATURE, sigVerdict.category)
    }

    @Test
    fun optionalConfirmationsRespectSettings() {
        val defaultSettings = SkyDiveSettings()
        val relaxed = defaultSettings.copy(confirmSend = false, confirmDelete = false)
        val press = CommandParser.parseLine("press #3")!!

        assertTrue(SafetyGate.evaluate(press, "Send Message", false, defaultSettings).requiresConfirmation)
        assertFalse(SafetyGate.evaluate(press, "Send Message", false, relaxed).requiresConfirmation)

        assertTrue(SafetyGate.evaluate(press, "Delete chat", false, defaultSettings).requiresConfirmation)
        assertFalse(SafetyGate.evaluate(press, "Delete chat", false, relaxed).requiresConfirmation)
    }

    @Test
    fun detectsMajorPasswordManagers() {
        assertTrue(SafetyGate.isPasswordManager("com.x8bit.bitwarden"))
        assertTrue(SafetyGate.isPasswordManager("com.onepassword.android"))
        assertTrue(SafetyGate.isPasswordManager("proton.android.pass"))
        assertFalse(SafetyGate.isPasswordManager("com.android.calculator2"))
    }
}
