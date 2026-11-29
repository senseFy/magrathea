package saien.magrathea.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.*
import kotlinx.serialization.json.*
import saien.magrathea.core.*
import saien.magrathea.provider.api.*
import saien.magrathea.runtime.*

class McpHttpFailureContractTest {
    @Test fun disconnectDuringOAuthToolCallDoesNotCancelRunOrReplayPost() = runBlocking {
        val posted = CompletableDeferred<Unit>()
        var posts = 0
        var deletes = 0
        var rejected = 0
        var authorized = true
        val http = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Get) return@MockEngine respond("", HttpStatusCode.MethodNotAllowed)
            if (req.method == HttpMethod.Delete) { deletes++; return@MockEngine respond("", HttpStatusCode.Unauthorized) }
            val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
            val result = when (body.getValue("method").jsonPrimitive.content) {
                "initialize" -> """{"protocolVersion":"2025-11-25","capabilities":{"tools":{}},"serverInfo":{"name":"fixture","version":"1"}}"""
                "tools/list" -> """{"tools":[{"name":"lookup","inputSchema":{"type":"object"}}]}"""
                "tools/call" -> { posts++; posted.complete(Unit); awaitCancellation() }
                else -> return@MockEngine respond("", HttpStatusCode.Accepted)
            }
            respond("""{"jsonrpc":"2.0","id":${body["id"]},"result":$result}""", headers = headersOf(
                "Content-Type" to listOf("application/json"), "Mcp-Session-Id" to listOf("fixture")))
        })
        val connection = McpServerConnection(McpServer("fixture", "Fixture"), mcpOAuthTransportFactory(http,
            "https://service.test/mcp", { check(authorized); "fixture" }, {}) { _, _ -> rejected++ }, McpToolPolicyProvider { McpToolPolicy(requiresApproval = false) })
        try {
            connection.connect()
            val provider = object : ProviderAdapter {
                override val key = "fixture"
                override suspend fun generate(request: ProviderRequest) = flow {
                    if (request.messages.none { it.role == MessageRole.TOOL }) {
                        val call = ToolCallPart("one", request.tools.single().name, buildJsonObject {})
                        emit(ProviderChunk(listOf(ProviderEvent.ToolCallStart(call.copy(partial = true)), ProviderEvent.ToolCallEnd(call),
                            ProviderEvent.Completed(stopReason = StopReason.TOOL_CALLS))))
                    } else emit(ProviderChunk(listOf(ProviderEvent.TextStart(), ProviderEvent.TextDelta("done"), ProviderEvent.TextEnd(),
                        ProviderEvent.Completed(stopReason = StopReason.COMPLETED))))
                }
            }
            val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(provider)), connection, InMemoryAgentPersistence())
            val req = AgentRequest(model = ModelDescriptor(provider.key, "fixture"), tools = connection.definitions(),
                messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("lookup")))))
            authorized = false
            val unsent = runner.run(req).toList().filterIsInstance<AgentEvent.ToolCompleted>().single().result
            assertEquals("not_sent", unsent.result.jsonObject.getValue("delivery").jsonPrimitive.content)
            assertEquals("fixture", unsent.origin?.sourceId)
            assertEquals("lookup", unsent.origin?.toolId)
            assertEquals(0, posts)
            authorized = true
            withTimeout(10_000) {
                val run = async { runner.run(AgentRequest(model = ModelDescriptor(provider.key, "fixture"), tools = connection.definitions(),
                    messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("lookup")))))).toList() }
                posted.await(); connection.disconnect()
                val events = run.await()
                kotlin.test.assertIs<AgentEvent.Completed>(events.last())
                val result = events.filterIsInstance<AgentEvent.ToolCompleted>().single().result
                assertTrue(result.isError)
                assertEquals(unsent.origin, result.origin)
                assertEquals("outcome_unknown", result.result.jsonObject.getValue("delivery").jsonPrimitive.content)
            }
            assertEquals(1, posts); assertEquals(1, deletes); assertEquals(0, rejected)
        } finally { connection.close(); http.close() }
    }

    @Test
    fun officialHttpTransportPreservesNetworkFailureClassification() = runBlocking {
        val client = HttpClient(MockEngine { throw IOException("network-canary") })
        val connection = McpServerConnection(
            McpServer("http", "HTTP"),
            streamableHttpMcpTransportFactory(client, "https://mcp.example.com/mcp"),
        )
        try {
            val failure = assertFailsWith<McpOperationException> { connection.connect() }
            assertEquals(McpConnectionFailure.TRANSPORT, failure.reason)
            assertNull(failure.cause)
            assertTrue(failure.suppressedExceptions.isEmpty())
            assertTrue("canary" !in failure.toString())
        } finally {
            connection.close()
            client.close()
        }
    }

    @Test
    fun officialHttpTransportPreservesStatusThroughItsExceptionWrapping() = runBlocking {
        for ((status, expected) in listOf(
            429 to McpConnectionFailure.RATE_LIMITED,
            401 to McpConnectionFailure.AUTHENTICATION,
            403 to McpConnectionFailure.AUTHENTICATION,
            503 to McpConnectionFailure.TRANSPORT,
        )) {
            val client = HttpClient(MockEngine { respond("raw-body-canary", HttpStatusCode.fromValue(status)) })
            val connection = McpServerConnection(
                McpServer("http", "HTTP"),
                streamableHttpMcpTransportFactory(client, "https://mcp.example.com/mcp"),
            )
            try {
                val failure = assertFailsWith<McpOperationException> { connection.connect() }
                assertEquals(expected, failure.reason)
                assertNull(failure.cause)
                assertTrue(failure.suppressedExceptions.isEmpty())
                assertTrue("canary" !in failure.toString())
            } finally {
                connection.close()
                client.close()
            }
        }
    }
}
