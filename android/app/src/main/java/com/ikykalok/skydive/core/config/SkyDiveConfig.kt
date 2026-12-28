package com.ikykalok.skydive.core.config

import kotlinx.serialization.Serializable

/**
 * SkyDive v1.0.2 Execution Modes.
 * ALL 4 primary modes (Auto, Drive, Guide, Dry-run) are directly selectable with 1 tap
 * from BOTH the Home Screen and the Top Floating HUD — zero Settings lockouts!
 * Watch is available as an additional quick passive monitor pill / /watch command.
 */
@Serializable
enum class ExecutionMode(
    val title: String,
    val shortDescription: String,
    val wireName: String
) {
    AUTO(
        title = "Auto",
        shortDescription = "Direct Accessibility control with automatic gesture fallback.",
        wireName = "background"
    ),
    DRIVE(
        title = "Drive",
        shortDescription = "Full autonomous control with gliding arrow & real gestures.",
        wireName = "drive"
    ),
    GUIDE(
        title = "Guide",
        shortDescription = "Highlights & explains targets only — never clicks or types.",
        wireName = "guide"
    ),
    DRY_RUN(
        title = "Dry-run",
        shortDescription = "Previews arrow targets safely without touching the screen.",
        wireName = "dry_run"
    ),
    WATCH(
        title = "Watch",
        shortDescription = "Passively monitors the screen and alerts when condition matches.",
        wireName = "watch"
    );

    companion object {
        /** The 4 primary modes displayed in the unified 1-tap switcher on Home & HUD. */
        val primaryModes: List<ExecutionMode> = listOf(DRIVE, AUTO, GUIDE, DRY_RUN)
    }
}

/**
 * Three approval tiers (ported from Valen-Team/open-skydive).
 * TURBO is strictly session-only and ALWAYS resets to SMART on Stop or app restart.
 * The Hard Safety Floor applies across ALL 3 tiers and cannot be disabled.
 */
@Serializable
enum class ApprovalTier(val title: String, val description: String) {
    ASK_EVERY_TIME("Ask every time", "Previews target & asks before every tap or type."),
    SMART("Smart", "Runs low-risk steps automatically; asks before risky actions."),
    TURBO("Turbo (Session)", "Faster multi-step runs; resets to Smart on Stop/restart.")
}

@Serializable
enum class VerificationMode(val title: String, val description: String) {
    SINGLE("Single (Fast)", "Lowest latency (~1s/step) with direct execution."),
    DUAL("Verified (Dual)", "Checks target + screen change after every step.")
}

@Serializable
enum class AppPrivacyRule(val label: String) {
    ALLOW("Allow"),
    OBSERVE_ONLY("Observe Only"),
    EXCLUDE("Exclude")
}

@Serializable
enum class CapsuleSize(val label: String) {
    COMPACT("Compact"),
    STANDARD("Standard"),
    EXPANDED("Expanded")
}

@Serializable
enum class VoiceEngineMode(val label: String, val description: String) {
    AUTO("Auto (Smart Stitcher + VAD)", "Streams speech with 1.6s pause stitching; upgrades to Audio VAD if needed."),
    STREAMING_STITCHER("Streaming + Stitcher", "Android SpeechRecognizer with multi-segment utterance buffering."),
    VAD_AUDIO("High-Accuracy Audio VAD", "16kHz Mic VAD recording transcribed via Gemini/Whisper — zero OEM cutoffs.")
}

@Serializable
enum class ControlPacing(val label: String, val delayMs: Long) {
    FAST("Fast (350ms)", 350L),
    BALANCED("Balanced (600ms)", 600L),
    CAREFUL("Careful (900ms)", 900L)
}

@Serializable
enum class SpeedProfile(
    val label: String,
    val settleCapMs: Long,
    val settleDebounceMs: Long,
    val glideMs: Long,
    val sendVisionImages: Boolean
) {
    FAST_TURBO("Fast Turbo", 950L, 110L, 160L, false),
    BALANCED("Balanced", 1250L, 150L, 190L, true),
    ACCURATE("Accurate", 1600L, 210L, 230L, true)
}

@Serializable
enum class SttEngine(val id: String, val label: String) {
    ON_DEVICE("on-device", "On-Device (Android)"),
    OPENAI("openai:gpt-4o-mini-transcribe", "OpenAI Transcribe"),
    GROQ("groq:whisper-large-v3-turbo", "Groq Whisper Turbo"),
    GEMINI("gemini:gemini-2.5-flash", "Gemini Audio"),
    CUSTOM("custom:whisper", "Custom OpenAI-Compatible")
}

@Serializable
enum class SttMode(val label: String, val description: String) {
    AUTO("Auto (Smart Fallback)", "On-device first; auto-falls back to Cloud STT if needed."),
    ON_DEVICE("On-Device Only", "Live partial words using Android SpeechRecognizer."),
    CLOUD("Cloud STT", "Records 16kHz WAV and transcribes via connected AI."),
    OFFLINE_PACK("Offline Pack", "Uses downloaded SHA-256 verified speech pack.")
}

@Serializable
data class CustomProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val protocol: String = "openai", // "openai" or "anthropic"
    val defaultModel: String = "auto:smart",
    val availableModels: List<String> = emptyList(),
    val lastLatencyMs: Long = 0L,
    val customHeaders: Map<String, String> = emptyMap()
)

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
    // API Connection (auto-populated by 1-Box Connect or Custom Provider!)
    val apiConnected: Boolean = false,
    val providerId: String = "",
    val providerDisplayName: String = "",
    val baseUrl: String = "",
    val plannerSpec: String = "",
    val modelId: String = "",
    val modelSupportsVision: Boolean = true,
    val lastLatencyMs: Long = 0L,
    val availableModels: List<String> = emptyList(),

    // Custom AI Providers CRUD list (keys stored strictly in SecureKeyStore!)
    val customProviders: List<CustomProviderConfig> = emptyList(),
    val activeCustomProviderId: String = "",

    // Modes, Pointer, Grid & Verification (ALL 4 primary modes unlocked by default!)
    val defaultMode: ExecutionMode = ExecutionMode.DRIVE,
    val showPointerArrow: Boolean = true,
    val showSkywingCompanion: Boolean = true,
    val showGridShortcut: Boolean = true,
    val setOfMarkEnabled: Boolean = true,
    val hudCapsuleSize: CapsuleSize = CapsuleSize.COMPACT,
    val pacing: ControlPacing = ControlPacing.BALANCED,
    val speedProfile: SpeedProfile = SpeedProfile.BALANCED,
    val arrowGlideMs: Long = 190L,
    val maxStepsPerTask: Int = 25,
    val loopGuardEnabled: Boolean = true,
    val checkEachStep: Boolean = true,
    val verificationMode: VerificationMode = VerificationMode.DUAL,
    val useOcrFallback: Boolean = true,
    val smartOcrThreshold: Int = 6,
    val deepLinksEnabled: Boolean = true,
    val ultraFastAccessibilityMode: Boolean = false,
    val minimizeOnStart: Boolean = true,
    val instantCommandsEnabled: Boolean = true,
    val showNumberedControlsShortcut: Boolean = false,

    // Voice, Tap-ON/OFF Floating Mic & Live Mode
    val handsFreeContinuous: Boolean = false,
    val liveModeEnabled: Boolean = false,
    val voiceEngineMode: VoiceEngineMode = VoiceEngineMode.AUTO,
    val utteranceStitchWindowMs: Long = 1600L,
    val sttMode: SttMode = SttMode.AUTO,
    val sttEngine: SttEngine = SttEngine.ON_DEVICE,
    val sttLanguage: String = "auto",
    val wideEndpointing: Boolean = true,
    val spokenReplies: Boolean = false,
    val sayStopEnabled: Boolean = true,
    val autoMuteInSettings: Boolean = true,
    val volumeKillSwitchEnabled: Boolean = true,

    // HUD & Experience
    val topHudEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val reducedMotion: Boolean = false,

    // Safety, Approval Tiers & Per-App Privacy
    val approvalTier: ApprovalTier = ApprovalTier.SMART,
    val disclosureAccepted: Boolean = true,
    val confirmSend: Boolean = true,
    val confirmDelete: Boolean = true,
    val confirmCloseOrUninstall: Boolean = true,
    val confirmCountdownSeconds: Int = 8,
    val privateModeEnabled: Boolean = false,
    val privateAppPackage: String = "",
    val hidePasswordsAndManagers: Boolean = true,
    val appPrivacyRules: Map<String, AppPrivacyRule> = emptyMap(),
    val appNotes: Map<String, String> = emptyMap(),

    // Capture Tuning (540px JPEG 55 = ultra-fast <30KB frames)
    val jpegQuality: Int = 55,
    val frameDiffThreshold: Float = 1.5f,

    // Workflows & Macros
    val voiceMacros: List<VoiceMacro> = listOf(
        VoiceMacro("morning brief", "Summarize what is visible on my screen"),
        VoiceMacro("quick scroll", "scroll down 3"),
        VoiceMacro("show buttons", "show numbers"),
        VoiceMacro("aim grid", "show grid")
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
        SupportedLanguage("pt-BR", "Portuguese (BR)"),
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
