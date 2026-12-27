package com.ikykalok.skydive

import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.HttpStatusException
import com.ikykalok.skydive.core.providers.LlmClient
import com.ikykalok.skydive.core.providers.SecretRedactor
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiAuthAndRoutingRegressionTest {

    @Test
    fun sanitizeApiKeyStripsWhitespaceQuotesZeroWidthAndBearerPrefix() {
        val dirty = "  \"Bearer \u200Bsk-or-v1-abc123456789\n\r\"  "
        assertEquals("sk-or-v1-abc123456789", SecretRedactor.sanitizeApiKey(dirty))

        val geminiDirty = "\n\t'AIzaSyTestKey123456789012345678'\uFEFF "
        assertEquals("AIzaSyTestKey123456789012345678", SecretRedactor.sanitizeApiKey(geminiDirty))
    }

    @Test
    fun deterministicPrefixesNeverRouteToOpenRouterUnlessOpenRouterKey() {
        assertEquals("gemini", ApiAutoDetector.detectHint("  Bearer AIzaSyTestKey1234567890123456  "))
        assertEquals("anthropic", ApiAutoDetector.detectHint("sk-ant-api03-1234567890"))
        assertEquals("nvidia", ApiAutoDetector.detectHint("nvapi-1234567890abcdef"))
        assertEquals("openai", ApiAutoDetector.detectHint("sk-proj-1234567890abcdef"))
        assertEquals("groq", ApiAutoDetector.detectHint("gsk_1234567890abcdef"))
        assertEquals("xai", ApiAutoDetector.detectHint("xai-1234567890abcdef"))
        assertEquals("openrouter", ApiAutoDetector.detectHint("sk-or-v1-1234567890abcdef"))
    }

    @Test
    fun formatHttpErrorDistinguishes401Vs402Vs403Vs404Vs429() {
        val e401 = LlmClient.formatHttpError(401, "openrouter", "google/gemini-2.5-flash", """{"error":{"message":"User not found."}}""", "sk-or-v1-secret123456")
        assertTrue(e401.contains("HTTP 401"))
        assertTrue(e401.contains("openrouter"))
        assertFalse(e401.contains("secret123456"))

        val e402 = LlmClient.formatHttpError(402, "openrouter", "openai/gpt-4o", "", "sk-or-v1-secret123456")
        assertTrue(e402.contains("Insufficient credits") && e402.contains("402"))

        val e404 = LlmClient.formatHttpError(404, "nvidia", "bad-model", "", null)
        assertTrue(e404.contains("HTTP 404") && e404.contains("bad-model"))

        val e429 = LlmClient.formatHttpError(429, "gemini", "gemini-2.5-flash", "", null)
        assertTrue(e429.contains("429"))
    }

    @Test
    fun missingKeyFailsCleanlyBeforeSendingNetworkRequest() = runBlocking {
        val client = LlmClient(OkHttpClient())
        val res = client.verifyCompletion("openrouter", "google/gemini-2.5-flash", "https://openrouter.ai/api/v1", "   ")
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as? HttpStatusException
        assertEquals(401, ex?.code)
    }
}
