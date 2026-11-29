package saien.magrathea.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class McpOAuthTransportTest {
    @Test fun distinguishesCredentialFailureFromUnansweredPost() = runTest {
        var posts = 0
        var ready = false
        val http = HttpClient(MockEngine { posts++; respond("", HttpStatusCode.ServiceUnavailable) })
        val handle = mcpOAuthTransportFactory(http, "https://resource.test/mcp", { check(ready); "fixture" }, {}) { _, _ -> }.create()
        try {
            val call = JSONRPCRequest("a", "tools/call")
            assertFailsWith<McpToolNotSent> { handle.transport.send(call) }
            assertEquals(0, posts)
            ready = true
            assertFailsWith<McpToolOutcomeUnknown> { handle.transport.send(call) }
            assertEquals(1, posts)
        } finally { handle.transport.close(); handle.release(); http.close() }
    }

    @Test fun notificationStreamReconnectsWithoutRepeatingInitialization() = runTest {
        var gets = 0
        var posts = 0
        val received = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Post) { posts++; respond("", HttpStatusCode.Accepted) }
            else {
                gets++
                if (gets == 1) return@MockEngine respond("", HttpStatusCode.ServiceUnavailable)
                val body = if (gets == 2) "" else "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}\n\n"
                respond(body, headers = headersOf("Content-Type", "text/event-stream"))
            }
        })
        val handle = mcpOAuthTransportFactory(http, "https://resource.test/mcp", { "fixture" }, {}) { _, _ -> }.create()
        try {
            handle.transport.onMessage { if (it is JSONRPCNotification && it.method == "notifications/tools/list_changed") received.complete(Unit) }
            handle.transport.send(JSONRPCNotification("notifications/initialized"))
            withContext(Dispatchers.Default) { withTimeout(8000) { received.await() } }
            assertEquals(3, gets); assertEquals(1, posts)
        } finally { handle.transport.close(); handle.release(); http.close() }
    }

    @Test fun eachPendingRequestResumesItsOwnCursorOnce() = runTest {
        val posts = mutableListOf<String>()
        val gets = mutableListOf<String>()
        val lock = Mutex()
        val bothPosted = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Post) {
                val id = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject.getValue("id").jsonPrimitive.content
                if (id == "init") return@MockEngine respond("""{"jsonrpc":"2.0","id":"init","result":{"protocolVersion":"2025-11-25","capabilities":{},"serverInfo":{"name":"fixture","version":"1"}}}""",
                    headers = headersOf("Content-Type" to listOf("application/json"), "Mcp-Session-Id" to listOf("original")))
                lock.withLock { posts.add(id); if (posts.size == 2) bothPosted.complete(Unit) }
                bothPosted.await()
                respond("id: cursor-$id\n\n", headers = headersOf("Content-Type", "text/event-stream"))
            } else {
                assertEquals("original", req.headers["Mcp-Session-Id"])
                val cursor = req.headers["Last-Event-ID"]!!
                lock.withLock { gets.add(cursor) }
                val id = cursor.removePrefix("cursor-")
                // The peer tries to answer b with a's result. Never rewrite it to b.
                respond("data: {\"jsonrpc\":\"2.0\",\"id\":\"a\",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"$id\"}]}}\n\n",
                    headers = headersOf("Content-Type", "text/event-stream"))
            }
        })
        val handle = mcpOAuthTransportFactory(http, "https://resource.test/mcp", { "fixture" }, {}) { _, _ -> }.create()
        val received = mutableListOf<JSONRPCMessage>()
        try {
            val t = handle.transport
            t.onMessage { received.add(it) }; t.start()
            t.send(JSONRPCRequest("init", "initialize"))
            val a = async { t.send(JSONRPCRequest("a", "tools/call")) }
            val b = async { assertFailsWith<McpToolOutcomeUnknown> { t.send(JSONRPCRequest("b", "tools/call")) } }
            a.await(); b.await()
            assertEquals(listOf("a", "b"), posts.sorted())
            assertEquals(listOf("cursor-a", "cursor-b"), gets.sorted())
            assertEquals(2, received.size) // init and a, never b's mismatched result
        } finally { handle.transport.close(); handle.release(); http.close() }
    }
}
