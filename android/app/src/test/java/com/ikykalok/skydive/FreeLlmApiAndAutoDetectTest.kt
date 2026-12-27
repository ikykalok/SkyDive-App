package com.ikykalok.skydive

import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.FreeLlmApiAdapter
import com.ikykalok.skydive.core.providers.LlmClient
import com.ikykalok.skydive.core.providers.SecretRedactor
import com.ikykalok.skydive.core.providers.SkyDiveNetworkPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeLlmApiAndAutoDetectTest {

    @Test
    fun fusionIsAlwaysForbidden() {
        assertTrue(FreeLlmApiAdapter.isForbiddenModel("fusion"))
        assertTrue(FreeLlmApiAdapter.isForbiddenModel("FUSION"))
        assertTrue(FreeLlmApiAdapter.isForbiddenModel("fusion:fast"))
        assertFalse(FreeLlmApiAdapter.isForbiddenModel("auto:smart"))
    }

    @Test
    fun modelListPrioritizesRoutersAndFiltersNonChat() {
        val raw = """
            {
              "data": [
                {"id": "fusion"},
                {"id": "auto:ultra"},
                {"id": "auto:smart"},
                {"id": "auto:fast"},
                {"id": "claude-3-5-sonnet-20241022"},
                {"id": "text-embedding-3-large"},
                {"id": "whisper-large-v3"},
                {"id": "tts-1-hd"},
                {"id": "dall-e-3"},
                {"id": "gpt-4o"},
                {"id": "gemini-2.5-flash"}
              ]
            }
        """.trimIndent()
        val curated = FreeLlmApiAdapter.buildModelList(raw)
        assertEquals("auto", curated.routers[0])
        assertEquals("auto:fast", curated.routers[1])
        assertEquals("auto:smart", curated.routers[2])
        assertTrue(curated.routers.contains("auto:ultra"))
        assertFalse(curated.allModels.contains("fusion"))
        assertFalse(curated.pinned.contains("claude-3-5-sonnet-20241022"))
        assertFalse(curated.pinned.contains("text-embedding-3-large"))
        assertFalse(curated.pinned.contains("whisper-large-v3"))
        assertFalse(curated.pinned.contains("tts-1-hd"))
        assertFalse(curated.pinned.contains("dall-e-3"))
        assertEquals(listOf("gemini-2.5-flash", "gpt-4o"), curated.pinned)
        assertEquals("freellmapi:auto:smart", curated.defaultPlanner)
        assertEquals("freellmapi:auto:fast", curated.defaultDecider)
    }

    @Test
    fun autoDetectsKeyPrefixesAndLocalPorts() {
        assertEquals("anthropic", ApiAutoDetector.detectHint(apiKey = "sk-ant-api03-123456789"))
        assertEquals("gemini", ApiAutoDetector.detectHint(apiKey = "AIzaSyExampleKey1234567890123456"))
        assertEquals("openrouter", ApiAutoDetector.detectHint(apiKey = "sk-or-v1-1234567890"))
        assertEquals("groq", ApiAutoDetector.detectHint(apiKey = "gsk_1234567890abcdef"))
        assertEquals("xai", ApiAutoDetector.detectHint(apiKey = "xai-1234567890abcdef"))
        assertEquals("huggingface", ApiAutoDetector.detectHint(apiKey = "hf_1234567890abcdef"))
        assertEquals("nvidia", ApiAutoDetector.detectHint(apiKey = "nvapi-1234567890abcdef"))
        assertEquals("freellmapi", ApiAutoDetector.detectHint(baseUrl = "http://192.168.1.50:31415/v1"))
        assertEquals("ollama", ApiAutoDetector.detectHint(baseUrl = "http://127.0.0.1:11434/v1"))
        assertEquals("lmstudio", ApiAutoDetector.detectHint(baseUrl = "http://localhost:1234/v1"))
    }

    @Test
    fun networkPolicyAllowsLocalLanAndBlocksPublicHttp() {
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("127.0.0.1"))
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("localhost"))
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("192.168.1.42"))
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("10.0.0.5"))
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("172.16.4.8"))
        assertTrue(SkyDiveNetworkPolicy.isLocalOrLanHost("my-pc.local"))
        assertFalse(SkyDiveNetworkPolicy.isLocalOrLanHost("api.openai.com"))
        assertFalse(SkyDiveNetworkPolicy.isLocalOrLanHost("8.8.8.8"))
    }

    @Test
    fun coordinateSpaceDetectionMatchesFreefallSpec() {
        assertTrue(LlmClient.usesNorm1000("gemini", "gemini-2.5-flash"))
        assertTrue(LlmClient.usesNorm1000("openrouter", "qwen/qwen2.5-vl-72b"))
        assertFalse(LlmClient.usesNorm1000("openai", "gpt-4o"))
        assertFalse(LlmClient.usesNorm1000("anthropic", "claude-sonnet-4-5"))
    }

    @Test
    fun secretRedactorScrubsKeysAndFormatsTypedSecrets() {
        val scrubbed = SecretRedactor.redact("Authorization: Bearer sk-proj-supersecretkey12345", listOf("supersecretkey12345"))
        assertFalse(scrubbed.contains("supersecretkey12345"))
        assertTrue(scrubbed.contains("[redacted]"))
        assertEquals("[typed 12 chars: password]", SecretRedactor.redactTypedText("myPassword!!", "password"))
    }
}
