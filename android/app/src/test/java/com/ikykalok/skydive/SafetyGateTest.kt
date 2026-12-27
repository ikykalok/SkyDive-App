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
    fun paymentsLoginsAndSignaturesAlwaysAskEvenInOtherLanguages() {
        val relaxed = SkyDiveSettings(confirmSend = false, confirmDelete = false, confirmCloseOrUninstall = false)
        val press = CommandParser.parseLine("press #1")!!

        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "Place your order", false, relaxed).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "Pay ₹500 via UPI", false, relaxed).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "भुगतान करें", false, relaxed).category)
        assertEquals(RiskCategory.PAYMENT, SafetyGate.evaluate(press, "jetzt bestellen", false, relaxed).category)

        val pwCmd = CommandParser.parseLine("type #2 \"secret123\"")!!
        val pwVerdict = SafetyGate.evaluate(pwCmd, "Password", true, relaxed)
        assertTrue(pwVerdict.requiresConfirmation)
        assertTrue(pwVerdict.isSensitiveTypedText)

        assertEquals(RiskCategory.SIGNATURE, SafetyGate.evaluate(press, "Apply Signature", false, relaxed).category)
    }

    @Test
    fun optionalConfirmationsRespectSettingsAndOpenSkyDangerTerms() {
        val defaultSettings = SkyDiveSettings()
        val relaxed = defaultSettings.copy(confirmSend = false, confirmDelete = false)
        val press = CommandParser.parseLine("press #3")!!

        assertTrue(SafetyGate.evaluate(press, "Send Message", false, defaultSettings).requiresConfirmation)
        assertFalse(SafetyGate.evaluate(press, "Send Message", false, relaxed).requiresConfirmation)

        assertTrue(SafetyGate.evaluate(press, "Don't Save", false, defaultSettings).requiresConfirmation)
        assertTrue(SafetyGate.evaluate(press, "हटाएं", false, defaultSettings).requiresConfirmation)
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
