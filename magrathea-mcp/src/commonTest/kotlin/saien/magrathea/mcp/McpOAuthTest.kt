package saien.magrathea.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.JSONRPCRequest
import io.modelcontextprotocol.kotlin.sdk.types.McpException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class McpOAuthTest {
    @Test
    fun oneTransportUsesCurrentTokenAndReportsOnlyBearerChallengeFields() = runTest {
        val requests = mutableListOf<String?>()
        val engine = MockEngine { req ->
            requests += req.headers[HttpHeaders.Authorization]
            when (requests.size) {
                1 -> respond("", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.WWWAuthenticate,
                    "Basic realm=\"not-mcp\", Bearer resource_metadata=\"https://service.test/meta\", scope=\"read\""))
                2 -> respond("", HttpStatusCode.Forbidden, headersOf(HttpHeaders.WWWAuthenticate,
                    "Bearer error=\"insufficient_scope\", scope=\"read write\""))
                3 -> respond("", HttpStatusCode.Unauthorized, headersOf(HttpHeaders.WWWAuthenticate,
                    "Bearer resource_metadata=\"http://example.test/unsafe\", scope=\"\""))
                else -> respond("", HttpStatusCode.Accepted)
            }
        }
        val base = HttpClient(engine)
        val endpoint = "https://service.test/mcp"
        var token: String? = null
        val events = mutableListOf<Pair<McpOAuthChallenge, String?>>()
        val client = base.mcpOAuthResourceClient(endpoint, { token }) { challenge, used -> events += challenge to used }
        val transport = StreamableHttpClientTransport(client, endpoint)
        try {
            transport.start()
            assertFailsWith<McpException> { transport.send(JSONRPCRequest("1", "initialize")) }
            token = "first"
            assertFailsWith<McpException> { transport.send(JSONRPCRequest("2", "tools/call")) }
            token = "second"
            assertFailsWith<McpException> { transport.send(JSONRPCRequest("3", "tools/list")) }
            transport.send(JSONRPCRequest("4", "tools/list"))
            assertEquals(listOf(null, "Bearer first", "Bearer second", "Bearer second"), requests)
            assertEquals(listOf(401, 403, 401), events.map { it.first.status })
            assertNull(events.last().first.metadataUrl); assertNull(events.last().first.scope)
            assertEquals("https://service.test/meta", events[0].first.metadataUrl)
            assertNull(events[0].second)
            assertEquals("read write", events[1].first.scope)
            assertEquals("first", events[1].second)
        } finally { transport.close(); client.close(); base.close() }
    }

    @Test
    fun resourceAndIssuerDiscoveryBindExchangeAndRefreshToTheSameAudience() = runTest {
        val endpoint = "https://service.test/mcp"
        val issuer = "https://auth.test/tenant"
        val callback = "http://127.0.0.1:41971/callback"
        var tokens = 0
        val http = HttpClient(MockEngine { req ->
            assertNull(req.headers[HttpHeaders.Authorization])
            when (req.url.toString()) {
                "https://service.test/.well-known/oauth-protected-resource/mcp",
                "https://auth.test/.well-known/oauth-authorization-server/tenant" -> respond("", HttpStatusCode.NotFound)
                "https://service.test/.well-known/oauth-protected-resource" -> respond("""{"resource":"$endpoint","authorization_servers":["$issuer"],"scopes_supported":["read"]}""")
                "https://auth.test/.well-known/openid-configuration/tenant" -> respond("""{"issuer":"$issuer","authorization_endpoint":"$issuer/auth","token_endpoint":"$issuer/token","code_challenge_methods_supported":["S256"],"authorization_response_iss_parameter_supported":true}""")
                "$issuer/token" -> {
                    val form = (req.body as FormDataContent).formData
                    assertEquals(endpoint, form["resource"])
                    assertEquals("client", form["client_id"])
                    if (++tokens == 1) {
                        assertEquals(callback, form["redirect_uri"])
                        assertEquals("verifier", form["code_verifier"])
                        respond("""{"token_type":"Bearer","access_token":"one","refresh_token":"first"}""")
                    } else if (tokens == 2) {
                        assertEquals("first", form["refresh_token"])
                        respond("""{"token_type":"Bearer","access_token":"two","expires_in":60}""")
                    } else respond("""{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
                }
                else -> error("unexpected endpoint")
            }
        }) { followRedirects = false; expectSuccess = true }
        try {
            val flow = McpOAuthProtocol(http, endpoint)
            val resource = flow.discoverResource(null)
            val auth = flow.discoverIssuer(resource, resource.issuers.single())
            val request = Url(flow.authorizationUrl(auth, "client", callback, "state", "challenge", resource.scope))
            assertEquals(endpoint, request.parameters["resource"])
            assertEquals("S256", request.parameters["code_challenge_method"])
            for (query in listOf("state=wrong&iss=$issuer", "state=state", "state=state&iss=https://other.test")) {
                assertFailsWith<McpOAuthException> { flow.exchange(auth, "client", callback, "state", "$callback?code=code&$query", "verifier", resource.scope) }
            }
            assertEquals(0, tokens)
            val grant = flow.exchange(auth, "client", callback, "state", "$callback?code=code&state=state&iss=$issuer", "verifier", resource.scope)
            val next = flow.refresh(auth, "client", grant.refreshToken!!, grant.grantedScope)
            assertEquals("first", next.refreshToken)
            assertEquals("read", next.grantedScope)
            assertEquals("two", next.accessToken)
            assertEquals(2, tokens)
            assertEquals(McpOAuthFailure.INVALID_GRANT, assertFailsWith<McpOAuthException> {
                flow.refresh(auth, "client", "first", "read")
            }.reason)
            val malformed = assertFailsWith<McpOAuthException> {
                flow.exchange(auth, "client", callback, "state", "http://localhost:bad/?code=fixture", "verifier", null)
            }
            assertEquals(McpOAuthFailure.CALLBACK, malformed.reason); assertNull(malformed.cause)
            assertEquals(McpOAuthFailure.METADATA, assertFailsWith<McpOAuthException> {
                McpOAuthChallenge(401, "https://example.test:bad", null)
            }.reason)
        } finally { http.close() }
    }
}
