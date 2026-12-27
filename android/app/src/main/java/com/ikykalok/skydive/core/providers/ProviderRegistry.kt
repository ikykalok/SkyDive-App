package com.ikykalok.skydive.core.providers

enum class ProviderTier { TIER1, CLOUD, LOCAL, CUSTOM }
enum class ProviderProtocol { OPENAI, ANTHROPIC, GEMINI, FAKE }

data class ProviderSpec(
    val id: String,
    val displayName: String,
    val tier: ProviderTier,
    val protocol: ProviderProtocol,
    val defaultBaseUrl: String,
    val defaultPlanner: String,
    val defaultDecider: String,
    val keyPrefixes: List<String> = emptyList(),
    val defaultPort: Int? = null,
    val keyOptional: Boolean = false,
    val allowShortKey: Boolean = false,
    val supportsStt: Boolean = false,
    val defaultStt: String = "on-device",
    val hint: String = ""
)

/**
 * Universal worldwide LLM provider catalog matching src/freefall/providers/registry.py.
 */
object ProviderRegistry {
    val all: List<ProviderSpec> = listOf(
        // Local & Self-Hosted (FreeLLMAPI first-class!)
        ProviderSpec(
            id = "freellmapi",
            displayName = "FreeLLMAPI",
            tier = ProviderTier.LOCAL,
            protocol = ProviderProtocol.OPENAI,
            defaultBaseUrl = "http://127.0.0.1:31415/v1",
            defaultPlanner = "auto:smart",
            defaultDecider = "freellmapi:auto:fast",
            defaultPort = 31415,
            keyOptional = true,
            allowShortKey = true,
            hint = "Local or LAN FreeLLMAPI server (e.g. http://192.168.1.x:31415/v1; short keys like 'api' work)"
        ),
        // Tier-1 Cloud
        ProviderSpec(
            id = "openai",
            displayName = "OpenAI",
            tier = ProviderTier.TIER1,
            protocol = ProviderProtocol.OPENAI,
            defaultBaseUrl = "https://api.openai.com/v1",
            defaultPlanner = "gpt-4o-mini",
            defaultDecider = "openai:gpt-4o-mini",
            keyPrefixes = listOf("sk-proj-", "sk-svcacct-"),
            supportsStt = true,
            defaultStt = "openai:gpt-4o-mini-transcribe",
            hint = "platform.openai.com/api-keys"
        ),
        ProviderSpec(
            id = "anthropic",
            displayName = "Anthropic",
            tier = ProviderTier.TIER1,
            protocol = ProviderProtocol.ANTHROPIC,
            defaultBaseUrl = "https://api.anthropic.com/v1",
            defaultPlanner = "claude-sonnet-4-5",
            defaultDecider = "anthropic:claude-haiku-4-5",
            keyPrefixes = listOf("sk-ant-"),
            hint = "console.anthropic.com/settings/keys"
        ),
        ProviderSpec(
            id = "gemini",
            displayName = "Google Gemini",
            tier = ProviderTier.TIER1,
            protocol = ProviderProtocol.GEMINI,
            defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
            defaultPlanner = "gemini-2.5-flash",
            defaultDecider = "gemini:gemini-2.5-flash",
            keyPrefixes = listOf("AIza"),
            supportsStt = true,
            defaultStt = "gemini:gemini-2.5-flash",
            hint = "aistudio.google.com/apikey"
        ),
        ProviderSpec(
            id = "openrouter",
            displayName = "OpenRouter",
            tier = ProviderTier.TIER1,
            protocol = ProviderProtocol.OPENAI,
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            defaultPlanner = "anthropic/claude-haiku-4.5",
            defaultDecider = "openrouter:google/gemini-2.5-flash",
            keyPrefixes = listOf("sk-or-"),
            hint = "openrouter.ai/keys"
        ),
        ProviderSpec(
            id = "deepseek",
            displayName = "DeepSeek",
            tier = ProviderTier.TIER1,
            protocol = ProviderProtocol.OPENAI,
            defaultBaseUrl = "https://api.deepseek.com",
            defaultPlanner = "deepseek-chat",
            defaultDecider = "local",
            supportsStt = true,
            defaultStt = "deepseek:asr",
            hint = "platform.deepseek.com/api_keys"
        ),
        // High-Speed & Global Cloud
        ProviderSpec("groq", "Groq", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.groq.com/openai/v1", "meta-llama/llama-4-scout-17b-16e-instruct", "local", listOf("gsk_"), supportsStt = true, defaultStt = "groq:whisper-large-v3-turbo", hint = "console.groq.com/keys"),
        ProviderSpec("together", "Together AI", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.together.xyz/v1", "meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8", "local"),
        ProviderSpec("fireworks", "Fireworks AI", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.fireworks.ai/inference/v1", "accounts/fireworks/models/llama4-maverick-instruct-basic", "local", listOf("fw_")),
        ProviderSpec("mistral", "Mistral AI", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.mistral.ai/v1", "pixtral-large-latest", "local"),
        ProviderSpec("xai", "xAI (Grok)", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.x.ai/v1", "grok-4", "local", listOf("xai-")),
        ProviderSpec("perplexity", "Perplexity", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.perplexity.ai", "sonar-pro", "local", listOf("pplx-")),
        ProviderSpec("cohere", "Cohere", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.cohere.ai/compatibility/v1", "command-a-vision-07-2025", "local"),
        ProviderSpec("cerebras", "Cerebras", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.cerebras.ai/v1", "llama-3.3-70b", "local", listOf("csk-")),
        ProviderSpec("sambanova", "SambaNova", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.sambanova.ai/v1", "Llama-4-Maverick-17B-128E-Instruct", "local"),
        ProviderSpec("deepinfra", "DeepInfra", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.deepinfra.com/v1/openai", "meta-llama/Llama-4-Maverick-17B-128E-Instruct-FP8", "local"),
        ProviderSpec("huggingface", "Hugging Face", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://router.huggingface.co/v1", "Qwen/Qwen2.5-VL-72B-Instruct", "local", listOf("hf_")),
        ProviderSpec("nvidia", "NVIDIA NIM", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://integrate.api.nvidia.com/v1", "meta/llama-4-maverick-17b-128e-instruct", "local", listOf("nvapi-")),
        ProviderSpec("moonshot", "Moonshot (Kimi)", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.moonshot.ai/v1", "kimi-k2.5", "local"),
        ProviderSpec("qwen", "Qwen (DashScope)", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "qwen-vl-max", "local"),
        ProviderSpec("zhipu", "Zhipu (GLM)", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://open.bigmodel.cn/api/paas/v4", "glm-4.5v", "local"),
        ProviderSpec("siliconflow", "SiliconFlow", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.siliconflow.com/v1", "Qwen/Qwen2.5-VL-72B-Instruct", "local"),
        ProviderSpec("novita", "Novita AI", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.novita.ai/v3/openai", "meta-llama/llama-4-maverick-17b-128e-instruct-fp8", "local"),
        ProviderSpec("hyperbolic", "Hyperbolic", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.hyperbolic.xyz/v1", "Qwen/Qwen2.5-VL-72B-Instruct", "local"),
        ProviderSpec("replicate", "Replicate", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://api.replicate.com/v1", "meta/llama-4-maverick-instruct", "local", listOf("r8_")),
        ProviderSpec("azure", "Azure OpenAI", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "", "gpt-4o", "local"),
        ProviderSpec("vercel", "Vercel AI Gateway", ProviderTier.CLOUD, ProviderProtocol.OPENAI, "https://ai-gateway.vercel.sh/v1", "anthropic/claude-haiku-4.5", "local", listOf("vck_")),
        // Other Local / Self-Hosted / Custom
        ProviderSpec("ollama", "Ollama", ProviderTier.LOCAL, ProviderProtocol.OPENAI, "http://127.0.0.1:11434/v1", "qwen2.5vl:7b", "local", defaultPort = 11434, keyOptional = true, allowShortKey = true),
        ProviderSpec("lmstudio", "LM Studio", ProviderTier.LOCAL, ProviderProtocol.OPENAI, "http://127.0.0.1:1234/v1", "default", "local", defaultPort = 1234, keyOptional = true, allowShortKey = true),
        ProviderSpec("vllm", "vLLM / SGLang", ProviderTier.LOCAL, ProviderProtocol.OPENAI, "http://127.0.0.1:8000/v1", "default", "local", defaultPort = 8000, keyOptional = true, allowShortKey = true),
        ProviderSpec("llamacpp", "llama.cpp / LocalAI / Jan", ProviderTier.LOCAL, ProviderProtocol.OPENAI, "http://127.0.0.1:8080/v1", "default", "local", defaultPort = 8080, keyOptional = true, allowShortKey = true),
        ProviderSpec("openai-compatible", "Custom OpenAI-Compatible", ProviderTier.CUSTOM, ProviderProtocol.OPENAI, "http://127.0.0.1:8000/v1", "default", "local", keyOptional = true, allowShortKey = true),
        ProviderSpec("anthropic-compatible", "Custom Anthropic-Compatible", ProviderTier.CUSTOM, ProviderProtocol.ANTHROPIC, "https://api.anthropic.com/v1", "claude-sonnet-4-5", "local", allowShortKey = true),
        ProviderSpec("fake", "Demo (Offline)", ProviderTier.LOCAL, ProviderProtocol.FAKE, "", "demo", "local", keyOptional = true, allowShortKey = true, hint = "Scripted safe Dry-run demo — no key, no network")
    )

    fun byId(id: String): ProviderSpec? =
        all.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    fun splitSpec(spec: String): Pair<String, String> {
        val idx = spec.indexOf(':')
        return if (idx < 0) spec.trim().lowercase() to ""
        else spec.substring(0, idx).trim().lowercase() to spec.substring(idx + 1).trim()
    }
}
