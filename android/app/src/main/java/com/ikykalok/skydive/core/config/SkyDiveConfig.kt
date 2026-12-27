package com.ikykalok.skydive.core.config

import kotlinx.serialization.Serializable

/**
 * Exact behavioral parity with Freefall Desktop execution modes.
 */
@Serializable
enum class ExecutionMode(
    val title: String,
    val shortDescription: String,
    val wireName: String
) {
    BACKGROUND(
        title = "Background",
        shortDescription = "Acts via accessibility nodes without hijacking touch.",
        wireName = "background"
    ),
    DRY_RUN(
        title = "Dry-run",
        shortDescription = "Plans steps and marks targets; clicks nothing.",
        wireName = "dry-run"
    ),
    DRIVE(
        title = "Drive",
        shortDescription = "Opt-in real touch gestures. Touching stops it.",
        wireName = "drive"
    ),
    GUIDE(
        title = "Guide",
        shortDescription = "Explains and draws arrows/circles. Never acts.",
        wireName = "guide"
    )
}

@Serializable
enum class SttEngine(val id: String, val label: String) {
    ON_DEVICE("on-device", "On-Device (Android)"),
    OPENAI("openai:gpt-4o-mini-transcribe", "OpenAI Whisper/Transcribe"),
    GROQ("groq:whisper-large-v3-turbo", "Groq Whisper Turbo"),
    DEEPSEEK("deepseek:asr", "DeepSeek ASR"),
    GEMINI("gemini:gemini-2.5-flash", "Google Gemini Audio"),
    CUSTOM("openai-compatible:whisper-1", "Custom OpenAI-Compatible"),
    WHISPER_LOCAL("whisper-local:whisper-1", "Offline Whisper (Local)")
}

@Serializable
enum class HudPlacement(val label: String) {
    TOP_CENTER("Top Center (Around Cutout)"),
    TOP_LEFT("Top Left"),
    TOP_RIGHT("Top Right")
}

@Serializable
data class VoiceMacro(
    val phrase: String,
    val instruction: String
)

@Serializable
data class SkyDiveSettings(
    // Onboarding & Privacy Disclosure
    val onboardingComplete: Boolean = false,
    val disclosureAccepted: Boolean = false,

    // 1. API & Models
    val providerId: String = "freellmapi",
    val baseUrl: String = "http://127.0.0.1:31415/v1",
    val plannerSpec: String = "freellmapi:auto:smart",
    val deciderSpec: String = "freellmapi:auto:fast",
    val liveModelSpec: String = "gemini-live:gemini-live-1",
    val customHeadersJson: String = "{}",

    // 2. Modes & Agent Behavior
    val defaultMode: ExecutionMode = ExecutionMode.BACKGROUND,
    val driveAllowed: Boolean = false,
    val instantCommandsEnabled: Boolean = true,
    val streamingDispatch: Boolean = true,
    val maxTurns: Int = 8,
    val maxSeconds: Int = 120,
    val speedFactor: Float = 0.5f, // 0 = Careful, 1 = Fast
    val remoteBrainEnabled: Boolean = false,
    val remoteBrainUrl: String = "ws://127.0.0.1:8765/v1/session",

    // 3. Voice & Language
    val sttEngine: SttEngine = SttEngine.ON_DEVICE,
    val sttLanguage: String = "auto", // ISO 639-1 or "auto" or "hi-Latn"
    val liveVoiceMode: Boolean = false,
    val spokenReplies: Boolean = false,
    val volumeKillSwitchEnabled: Boolean = true,
    val volumeTriggerEnabled: Boolean = false,

    // 4. Top HUD & Experience
    val topHudEnabled: Boolean = true,
    val hudPlacement: HudPlacement = HudPlacement.TOP_CENTER,
    val showStreamingResponses: Boolean = true,
    val showElapsedTimer: Boolean = true,
    val soundCuesEnabled: Boolean = false,
    val soundVolume: Float = 0.4f,
    val reducedMotion: Boolean = false,

    // 5. Safety & Privacy
    val privateModeEnabled: Boolean = false,
    val privateAppPackage: String = "",
    val privateAppLabel: String = "",
    val confirmSend: Boolean = true,
    val confirmDelete: Boolean = true,
    val confirmCloseOrUninstall: Boolean = true,
    val confirmCountdownSeconds: Int = 5,
    val hidePasswordsAndManagers: Boolean = true,
    val appNotes: Map<String, String> = emptyMap(),

    // Capture Tuning
    val maxFrameEdge: Int = 1080,
    val jpegQuality: Int = 70,
    val frameDiffThreshold: Float = 1.5f,

    // Smart Performance, Failover & Custom Routines
    val autoFailoverEnabled: Boolean = true,
    val fallbackModelSpec: String = "freellmapi:auto:fast",
    val hapticsEnabled: Boolean = true,
    val voiceMacros: List<VoiceMacro> = listOf(
        VoiceMacro("morning brief", "Summarize what is visible on my screen concisely"),
        VoiceMacro("quick scroll", "scroll down 3"),
        VoiceMacro("go back home", "go home")
    )
)

data class SupportedLanguage(val code: String, val label: String)

object SkyDiveLanguages {
    val all: List<SupportedLanguage> = listOf(
        SupportedLanguage("auto", "Auto-detect"),
        SupportedLanguage("en", "English"),
        SupportedLanguage("hi", "Hindi (हिन्दी)"),
        SupportedLanguage("hi-Latn", "Hinglish"),
        SupportedLanguage("es", "Spanish"),
        SupportedLanguage("fr", "French"),
        SupportedLanguage("de", "German"),
        SupportedLanguage("ar", "Arabic"),
        SupportedLanguage("zh", "Chinese"),
        SupportedLanguage("ja", "Japanese"),
        SupportedLanguage("ko", "Korean"),
        SupportedLanguage("pt-BR", "Portuguese (BR)"),
        SupportedLanguage("ru", "Russian")
    )
}
