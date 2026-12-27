package com.ikykalok.skydive.core.safety

import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.config.SkyDiveSettings

enum class RiskCategory(val label: String, val mandatory: Boolean) {
    PAYMENT("Payment / Financial Transfer", mandatory = true),
    CREDENTIAL("Password / OTP / Login", mandatory = true),
    SIGNATURE("Signature / Legal Consent", mandatory = true),
    SEND_MESSAGE("Send Message / Email", mandatory = false),
    DELETE("Delete / Discard Item", mandatory = false),
    SYSTEM_CRITICAL("Uninstall / Force-Stop / Reset", mandatory = false)
}

data class SafetyVerdict(
    val requiresConfirmation: Boolean,
    val category: RiskCategory? = null,
    val reason: String = "",
    val isSensitiveTypedText: Boolean = false
)

/**
 * Out-of-model Safety Gate combining Freefall + OpenSky's 15-language danger-button list.
 * Payments, purchases, logins, OTPs & signatures ALWAYS ask — even if optional toggles are off!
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

    private val paymentRegex = Regex(
        """\b(?:pay|payment|upi|gpay|phonepe|paytm|checkout|buy(?:\s+now)?|place\s+(?:your\s+)?order|confirm\s+payment|purchase|transfer|send\s+money|bank|card\s+number|cvv|billing|bhim|razorpay|stripe|pagar|comprar|payer|acheter|bezahlen|kaufen|jetzt\s+bestellen|оплатить|купить|zapłać|kup)\b|भुगतान|खरीदें|पेमेंट|付款|支付|購入|결제|الدفع""",
        RegexOption.IGNORE_CASE
    )
    private val credentialRegex = Regex(
        """\b(?:password|passwd|otp|pin|passcode|login|sign\s+in|authenticate|verification\s+code|secret\s+key|2fa|biometric|mot\s+de\s+passe|contraseña)\b|पासवर्ड|ओटीपी|كلمة\s+المرور|密码|パスワード|비밀번호""",
        RegexOption.IGNORE_CASE
    )
    private val signatureRegex = Regex(
        """\b(?:signature|sign\s+document|e-sign|authorize|legal\s+agreement|i\s+agree)\b|हस्ताक्षर""",
        RegexOption.IGNORE_CASE
    )
    private val sendRegex = Regex(
        """\b(?:send|submit|post|publish|reply\s+all|whatsapp|sms|tweet|email|bhejo|enviar|envoyer|senden|inviar|отправить)\b|भेजें|भेजो|发送|送信|보내기|إرسال""",
        RegexOption.IGNORE_CASE
    )
    private val deleteRegex = Regex(
        """\b(?:delete|remove|erase|trash|discard|don['’]?t\s+save|clear\s+all|format|wipe|destroy|hatao|mita\s+do|eliminar|borrar|supprimer|löschen|não\s+salvar|удалить|usuń)\b|हटाएं|मिटाएं|डिलीट|删除|削除|삭제|حذف""",
        RegexOption.IGNORE_CASE
    )
    private val criticalSystemRegex = Regex(
        """\b(?:uninstall|force\s+stop|factory\s+reset|disable\s+security|revoke|bootloader)\b|अनइंस्टॉल""",
        RegexOption.IGNORE_CASE
    )

    fun isPasswordManager(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return passwordManagerPackages.any { packageName.equals(it, true) || packageName.startsWith(it, true) }
    }

    fun evaluate(
        command: AgentCommand,
        targetLabel: String,
        targetIsPassword: Boolean,
        settings: SkyDiveSettings
    ): SafetyVerdict {
        if (!command.isMutating) return SafetyVerdict(false)

        val combined = buildString {
            append(targetLabel)
            append(' ')
            append(command.raw)
            if (command is AgentCommand.TypeElement) append(' ').append(command.text)
            if (command is AgentCommand.TypeText) append(' ').append(command.text)
        }

        // MANDATORY confirmations — ALWAYS ask regardless of Settings toggles!
        if (targetIsPassword || credentialRegex.containsMatchIn(targetLabel) ||
            (command is AgentCommand.TypeText && credentialRegex.containsMatchIn(combined))
        ) {
            return SafetyVerdict(true, RiskCategory.CREDENTIAL, "About to enter a login, password, or OTP.", isSensitiveTypedText = true)
        }
        if (paymentRegex.containsMatchIn(targetLabel) ||
            (command is AgentCommand.PressElement && paymentRegex.containsMatchIn(combined))
        ) {
            return SafetyVerdict(true, RiskCategory.PAYMENT, "About to confirm a payment, order, or transfer.", isSensitiveTypedText = true)
        }
        if (signatureRegex.containsMatchIn(targetLabel)) {
            return SafetyVerdict(true, RiskCategory.SIGNATURE, "About to apply a signature or legal consent.")
        }

        // Optional confirmations
        if (settings.confirmSend && sendRegex.containsMatchIn(targetLabel)) {
            return SafetyVerdict(true, RiskCategory.SEND_MESSAGE, "About to send a message, email, or post.")
        }
        if (settings.confirmDelete && deleteRegex.containsMatchIn(targetLabel)) {
            return SafetyVerdict(true, RiskCategory.DELETE, "About to delete, discard, or clear data.")
        }
        if (settings.confirmCloseOrUninstall && criticalSystemRegex.containsMatchIn(targetLabel)) {
            return SafetyVerdict(true, RiskCategory.SYSTEM_CRITICAL, "About to uninstall an app or reset a system setting.")
        }

        return SafetyVerdict(false)
    }
}
