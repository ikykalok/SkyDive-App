package com.ikykalok.skydive.core.config

import kotlinx.serialization.Serializable

/**
 * SkyDive v1.0.1 Execution Modes (Auto, Drive, Guide, Watch from DeskDive/OpenSky).
 */
@Serializable
enum class ExecutionMode(
    val title: String,
    val shortDescription: String,
    val wireName: String
) {
    AUTO(
        title = "Auto",
        shortDescription = "Smart tap/type via Accessibility with gesture fallback.",
        wireName = "background"
    ),
    DRIVE(
        title = "Drive",
        shortDescription = "Visible arrow glides and performs touch gestures.",
        wireName = "drive"
    ),
    GUIDE(
        title = "Guide",
        shortDescription = "Points and draws on screen only — never clicks.",
        wireName = "guide"
    ),
    WATCH(
        title = "Watch",
        shortDescription = "Passively monitors screen and alerts when ready.",
        wireName = "watch"
    )
}

@Serializable
enum class ControlPacing(val label: String, val delayMs: Long) {
    FAST("Fast (350ms)", 350L),
    BALANCED("Balanced (600ms)", 600L),
    CAREFUL("Careful (900ms)", 900L)
}

@Serializable
enum class SttEngine(val id: String, val label: String) {
    ON_DEVICE("on-device", "On-Device (Android)"),
    OPENAI("openai:gpt-4o-mini-transcribe", "OpenAI Transcribe"),
    GROQ("groq:whisper-large-v3-turbo", "Groq Whisper Turbo"),
    GEMINI("gemini:gemini-2.5-flash", "Gemini Audio")
}

@Serializable
data class WorkflowStep(
    val action: String,
    val expectText: String = ""
)

@Serializable
data class SavedWorkflow(
    val id: String,
    val title: String,
    val triggerPhrase: String,
    val steps: List<WorkflowStep>
)

@Serializable
data class VoiceMacro(
    val phrase: String,
    val instruction: String
)

@Serializable
data class SkyDiveSettings(
    // API Connection (auto-populated by 1-Box Connect!)
    val apiConnected: Boolean = false,
    val providerId: String = "",
    val providerDisplayName: String = "",
    val baseUrl: String = "",
    val plannerSpec: String = "",
    val modelId: String = "",
    val modelSupportsVision: Boolean = true,
    val lastLatencyMs: Long = 0L,
    val availableModels: List<String> = emptyList(),

    // Modes, Pointer & Execution
    val defaultMode: ExecutionMode = ExecutionMode.AUTO,
    val showPointerArrow: Boolean = true,
    val pacing: ControlPacing = ControlPacing.BALANCED,
    val maxStepsPerTask: Int = 15,
    val loopGuardEnabled: Boolean = true,
    val instantCommandsEnabled: Boolean = true,
    val showNumberedControlsShortcut: Boolean = true,

    // Voice & Language
    val sttEngine: SttEngine = SttEngine.ON_DEVICE,
    val sttLanguage: String = "auto",
    val spokenReplies: Boolean = false,
    val sayStopEnabled: Boolean = true,
    val autoMuteInSettings: Boolean = true,
    val volumeKillSwitchEnabled: Boolean = true,

    // HUD & Experience
    val topHudEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val reducedMotion: Boolean = false,

    // Safety & Privacy (payments, logins, OTPs & signatures ALWAYS ask!)
    val disclosureAccepted: Boolean = true,
    val confirmSend: Boolean = true,
    val confirmDelete: Boolean = true,
    val confirmCloseOrUninstall: Boolean = true,
    val confirmCountdownSeconds: Int = 8,
    val privateModeEnabled: Boolean = false,
    val privateAppPackage: String = "",
    val hidePasswordsAndManagers: Boolean = true,

    // Capture Tuning
    val jpegQuality: Int = 68,
    val frameDiffThreshold: Float = 1.5f,

    // OpenSky Workflows & Macros
    val voiceMacros: List<VoiceMacro> = listOf(
        VoiceMacro("morning brief", "Summarize what is visible on my screen"),
        VoiceMacro("quick scroll", "scroll down 3"),
        VoiceMacro("show buttons", "show numbers")
    ),
    val savedWorkflows: List<SavedWorkflow> = listOf(
        SavedWorkflow(
            id = "wf_youtube_lofi",
            title = "YouTube Search",
            triggerPhrase = "play lofi on youtube",
            steps = listOf(
                WorkflowStep("open \"YouTube\"", "YouTube"),
                WorkflowStep("tap Search", "Search")
            )
        )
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
        SupportedLanguage("pt", "Portuguese"),
        SupportedLanguage("it", "Italian"),
        SupportedLanguage("nl", "Dutch"),
        SupportedLanguage("ru", "Russian"),
        SupportedLanguage("pl", "Polish"),
        SupportedLanguage("ar", "Arabic"),
        SupportedLanguage("bn", "Bengali"),
        SupportedLanguage("zh", "Chinese"),
        SupportedLanguage("ja", "Japanese"),
        SupportedLanguage("ko", "Korean")
    )
}
