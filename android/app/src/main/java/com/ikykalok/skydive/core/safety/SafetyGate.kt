package com.ikykalok.skydive.core.safety

import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.config.SkyDiveSettings

enum class RiskCategory(val label: String, val mandatory: Boolean) {
    PAYMENT("Payment / Financial Transfer", mandatory = true),
    CREDENTIAL("Password / OTP / Login", mandatory = true),
    SIGNATURE("Signature / Legal Consent", mandatory = true),
    SEND_MESSAGE("Send Message / Email", mandatory = false),
    DELETE("Delete Item / Data", mandatory = false),
    SYSTEM_CRITICAL("Uninstall / Force-Stop / Critical Setting", mandatory = false)
}

data class SafetyVerdict(
    val requiresConfirmation: Boolean,
    val category: RiskCategory? = null,
    val reason: String = "",
    val isSensitiveTypedText: Boolean = false
)

/**
 * Safety Gate enforcing exact SECURITY.md guarantees:
 * - Logins, credentials, OTPs, signatures, and payments ALWAYS ask even when
 *   optional confirmations are toggled off in Settings.
 * - Detects major password manager apps for frame blackout.
 * - Marks typed sensitive values so logs/history never store them.
 */
object SafetyGate {

    val passwordManagerPackages: Set<String> = setOf(
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.kunzisoft.keepass.free",
        "com.kunzisoft.keepass.libre",
        "keepass2android.keepass2android",
        "proton.android.pass",
        "com.dashlane",
        "com.lastpass.lpandroid",
        "com.google.android.gms.auth.api.credentials"
    )

    private val paymentWords = Regex("""\b(pay|payment|upi|gpay|phonepe|paytm|checkout|buy\s+now|place\s+order|purchase|transfer|send\s+money|bank|card\s+number|cvv|billing|bhim|razorpay|stripe)\b""", RegexOption.IGNORE_CASE)
    private val credentialWords = Regex("""\b(password|passwd|otp|pin|passcode|login|sign\s+in|authenticate|verification\s+code|secret\s+key|2fa|biometric|bhej\s+otp)\b""", RegexOption.IGNORE_CASE)
    private val signatureWords = Regex("""\b(signature|sign\s+document|e-sign|authorize|legal\s+agreement|i\s+agree)\b""", RegexOption.IGNORE_CASE)
    private val sendWords = Regex("""\b(send|submit|post|publish|reply\s+all|whatsapp|sms|tweet|email|bhejo|send\s+message)\b""", RegexOption.IGNORE_CASE)
    private val deleteWords = Regex("""\b(delete|remove|erase|trash|clear\s+all|format|wipe|destroy|hatao|mita\s+do)\b""", RegexOption.IGNORE_CASE)
    private val criticalSystemWords = Regex("""\b(uninstall|force\s+stop|factory\s+reset|disable\s+security|revoke|permissions|bootloader|developer\s+options)\b""", RegexOption.IGNORE_CASE)

    fun isPasswordManager(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return passwordManagerPackages.any { packageName.equals(it, ignoreCase = true) || packageName.startsWith(it, ignoreCase = true) }
    }

    fun evaluate(
        command: AgentCommand,
        targetLabel: String,
        targetIsPassword: Boolean,
        settings: SkyDiveSettings
    ): SafetyVerdict {
        if (!command.isMutating) {
            return SafetyVerdict(requiresConfirmation = false)
        }

        val combinedText = buildString {
            append(targetLabel)
            append(" ")
            append(command.raw)
            if (command is AgentCommand.TypeElement) append(" ").append(command.text)
            if (command is AgentCommand.TypeText) append(" ").append(command.text)
        }

        // Mandatory confirmations — ALWAYS ask regardless of Settings toggles!
        if (targetIsPassword || credentialWords.containsMatchIn(targetLabel) ||
            (command is AgentCommand.TypeText && credentialWords.containsMatchIn(combinedText))
        ) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.CREDENTIAL,
                reason = "About to enter a login, password, or OTP.",
                isSensitiveTypedText = true
            )
        }

        if (paymentWords.containsMatchIn(targetLabel) ||
            (command is AgentCommand.PressElement && paymentWords.containsMatchIn(combinedText))
        ) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.PAYMENT,
                reason = "About to confirm a payment, checkout, or transfer.",
                isSensitiveTypedText = true
            )
        }

        if (signatureWords.containsMatchIn(targetLabel)) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.SIGNATURE,
                reason = "About to apply a signature or legal agreement."
            )
        }

        // Optional confirmations (enabled by default in Settings)
        if (settings.confirmSend && sendWords.containsMatchIn(targetLabel)) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.SEND_MESSAGE,
                reason = "About to send a message, post, or email."
            )
        }

        if (settings.confirmDelete && deleteWords.containsMatchIn(targetLabel)) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.DELETE,
                reason = "About to delete or clear data."
            )
        }

        if (settings.confirmCloseOrUninstall && criticalSystemWords.containsMatchIn(targetLabel)) {
            return SafetyVerdict(
                requiresConfirmation = true,
                category = RiskCategory.SYSTEM_CRITICAL,
                reason = "About to uninstall an app or change a critical setting."
            )
        }

        return SafetyVerdict(requiresConfirmation = false)
    }
}
