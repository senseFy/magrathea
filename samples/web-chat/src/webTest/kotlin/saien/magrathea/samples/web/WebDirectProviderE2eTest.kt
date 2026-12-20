@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class, kotlin.uuid.ExperimentalUuidApi::class)

package saien.magrathea.samples.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import saien.magrathea.core.AgentMessage
import saien.magrathea.core.CredentialRef
import saien.magrathea.core.MessageRole
import saien.magrathea.core.ModelDescriptor
import saien.magrathea.core.ProviderCredential
import saien.magrathea.core.TextPart
import saien.magrathea.provider.anthropic.AnthropicProviderAdapter
import saien.magrathea.provider.api.ProviderAuthException
import saien.magrathea.provider.api.ProviderEvent
import saien.magrathea.provider.api.ProviderNetworkException
import saien.magrathea.provider.api.ProviderRequest
import saien.magrathea.provider.gemini.GeminiProviderAdapter
import saien.magrathea.provider.openai.OpenAiProviderAdapter
import saien.magrathea.provider.openai.OpenAiProviderProfile

private const val BASE_URL = "http://127.0.0.1:18081/e2e/direct"

class WebDirectProviderE2eTest {
    @Test
    fun deniedCorsPreflightIsRecoverableWithoutAFatalCause() = runTest {
        val adapter = OpenAiProviderAdapter(OpenAiProviderProfile.openRouter())
        try {
            // Only /direct/{provider} has a CORS preflight route on the fixture server.
            val blocked = request(adapter.key, streaming = true).copy(endpoint = "$BASE_URL/blocked/preflight")
            val failure = assertFailsWith<ProviderNetworkException> { adapter.generate(blocked).toList() }
            assertNull(failure.cause)
            assertFalse("fixture-openrouter-key" in failure.toString())
        } finally {
            adapter.close()
        }
    }

    @Test
    fun chatCompletionsDeliversTheFirstDeltaBeforeTheResponseEnds() = runTest {
        val adapter = OpenAiProviderAdapter(OpenAiProviderProfile.openRouter())
        val id = Uuid.random().toString()
        try {
            val request = request(adapter.key, streaming = true).copy(endpoint = "$BASE_URL/openrouter?id=$id")
            val events = adapter.generate(request).onEach { chunk ->
                if (chunk.events.any { it is ProviderEvent.TextDelta && it.delta == "你" }) {
                    fetchText("$BASE_URL/ack/$id").await()
                }
            }.toList().flatMap { it.events }
            assertEquals(listOf("你", "好"), events.filterIsInstance<ProviderEvent.TextDelta>().map { it.delta })
            assertTrue(events.last() is ProviderEvent.Completed)
        } finally {
            adapter.close()
        }
    }

    @Test
    fun stoppingCollectionDoesNotReuseThePreviousKeyOrExposeTheRejectedOne() = runTest {
        val adapter = OpenAiProviderAdapter(OpenAiProviderProfile.openRouter())
        try {
            val request = request(adapter.key, streaming = true)
            adapter.generate(request).first { chunk -> chunk.events.any { it is ProviderEvent.TextDelta } }
            val invalid = request.copy(credential = ProviderCredential("fixture-invalid-key"))
            val failure = assertFailsWith<ProviderAuthException> { adapter.generate(invalid).toList() }
            assertEquals(401, failure.statusCode)
            assertFalse("fixture-invalid-key" in failure.toString())
            assertFalse("fixture-invalid-key" in invalid.toString())
        } finally {
            adapter.close()
        }
    }

    @Test
    fun geminiAndAnthropicUseTheirOwnHeadersAcrossOrigins() = runTest {
        for (adapter in listOf(GeminiProviderAdapter(), AnthropicProviderAdapter())) {
            try {
                val events = adapter.generate(request(adapter.key)).toList().flatMap { it.events }
                assertEquals(adapter.key, events.filterIsInstance<ProviderEvent.TextDelta>().single().delta)
                assertTrue(events.last() is ProviderEvent.Completed)
            } finally {
                adapter.close()
            }
        }
    }

    private fun request(provider: String, streaming: Boolean = false) = ProviderRequest(
        model = ModelDescriptor(provider, "test", supportsStreaming = streaming),
        messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("browser prompt")))),
        endpoint = "$BASE_URL/$provider",
        credentialRef = CredentialRef(provider),
        credential = ProviderCredential(
            value = "fixture-$provider-key",
            headers = if (provider == "anthropic") {
                mapOf("anthropic-dangerous-direct-browser-access" to "true")
            } else {
                emptyMap()
            },
        ),
    )
}
