package saien.magrathea.mcp

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRedirect
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.preparePost
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.URLParserException
import io.ktor.http.HttpMethod
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.http.auth.parseAuthorizationHeaders
import io.ktor.http.encodedPath
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** No raw response, response body, or error_description escapes this boundary. */
class McpOAuthChallenge(val status: Int, val metadataUrl: String?, val scope: String?) {
    init {
        require(status == 401 || status == 403)
        metadataUrl?.let(::httpsUrl)
        scope?.let(::checkedScope)
    }
}

internal val mcpRequestAuthorized = io.ktor.util.AttributeKey<() -> Unit>("MCP request authorized")

/** The host must supply an isolated client whose engine disables redirects and wire-level retries. */
fun HttpClient.mcpOAuthResourceClient(
    endpoint: String,
    accessToken: suspend () -> String?,
    rejected: suspend (McpOAuthChallenge, String?) -> Unit,
): HttpClient {
    val resource = httpsUrl(endpoint)
    val auth = createClientPlugin("McpOAuthResource") {
        onRequest { request, _ ->
            require(request.url.build() == resource && HttpHeaders.Authorization !in request.headers)
            accessToken()?.let { token ->
                require(validToken(token)) { "Invalid MCP access token" }
                request.headers.append(HttpHeaders.Authorization, "Bearer $token")
            }
            request.attributes.getOrNull(mcpRequestAuthorized)?.invoke()
        }
        onResponse { response ->
            val status = response.status.value
            if (response.call.request.method != HttpMethod.Delete && (status == 401 || status == 403)) {
                val fields = response.headers.getAll(HttpHeaders.WWWAuthenticate).orEmpty()
                val bearer = fields.takeIf { it.sumOf(String::length) <= 8192 }?.flatMap {
                    // Ktor's single-header parser does not handle multiple challenges in one field.
                    @OptIn(io.ktor.utils.io.InternalAPI::class)
                    try { parseAuthorizationHeaders(it) } catch (_: IllegalArgumentException) { emptyList() }
                }?.filterIsInstance<HttpAuthHeader.Parameterized>()?.firstOrNull { it.authScheme.equals("Bearer", true) }
                if (status == 401 || bearer?.parameter("error") == "insufficient_scope") {
                    val metadata = try { bearer?.parameter("resource_metadata")?.let { httpsUrl(it).toString() } } catch (_: McpOAuthException) { null }
                    val scope = try { bearer?.parameter("scope")?.let(::checkedScope) } catch (_: McpOAuthException) { null }
                    rejected(McpOAuthChallenge(status, metadata, scope), response.call.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer "))
                }
            }
        }
    }
    return config { followRedirects = false; expectSuccess = false; install(auth) }
}

class McpOAuthIssuer internal constructor(
    val issuer: String, val authorizationEndpoint: String, val tokenEndpoint: String,
    val supportsMetadataClientId: Boolean, val requiresCallbackIssuer: Boolean,
)

class McpOAuthResource internal constructor(val issuers: List<String>, val scope: String?)

/** Secret-bearing class intentionally has no generated toString/copy. */
class McpOAuthTokens internal constructor(
    val accessToken: String, val refreshToken: String?, val expiresInSeconds: Long?, val grantedScope: String?,
)

enum class McpOAuthFailure { METADATA, TOKEN, INVALID_GRANT, CALLBACK }
class McpOAuthException(val reason: McpOAuthFailure) : Exception("MCP OAuth operation failed: $reason")

/** Metadata and token calls must use a separate unauthenticated, bounded-time, public-HTTPS-only client. */
class McpOAuthProtocol(private val http: HttpClient, endpoint: String) {
    private val resource = httpsUrl(endpoint)
    init { require(http.pluginOrNull(HttpRedirect) == null) { "Disable redirects on the MCP OAuth client" } }

    suspend fun discoverResource(challenge: McpOAuthChallenge?): McpOAuthResource {
        val origin = origin(resource)
        val urls = challenge?.metadataUrl?.let(::listOf) ?: listOf(
            "$origin/.well-known/oauth-protected-resource${resource.encodedPath.trimEnd('/')}",
            "$origin/.well-known/oauth-protected-resource",
        ).distinct()
        val doc = metadata(urls)
        // Restrict v1 to an exact resource identifier; do not accept a sibling audience.
        if (doc.text("resource") != resource.toString()) invalidMetadata()
        val issuers = doc.strings("authorization_servers").distinct()
        if (issuers.isEmpty()) invalidMetadata()
        issuers.forEach { checkedIssuer(it) }
        val scopes = challenge?.scope ?: doc.strings("scopes_supported").takeIf { it.isNotEmpty() }?.joinToString(" ")
        return McpOAuthResource(issuers, scopes?.let(::checkedScope))
    }

    suspend fun discoverIssuer(resourceMetadata: McpOAuthResource, issuer: String): McpOAuthIssuer {
        if (issuer !in resourceMetadata.issuers) invalidMetadata()
        val url = checkedIssuer(issuer)
        val origin = origin(url)
        val path = url.encodedPath.trimEnd('/')
        val doc = metadata(listOf("$origin/.well-known/oauth-authorization-server$path",
            "$origin/.well-known/openid-configuration$path", "${issuer.trimEnd('/')}/.well-known/openid-configuration").distinct())
        if (doc.text("issuer") != issuer || "S256" !in doc.strings("code_challenge_methods_supported")) invalidMetadata()
        return McpOAuthIssuer(issuer, httpsUrl(doc.text("authorization_endpoint")).toString(),
            httpsUrl(doc.text("token_endpoint")).toString(), doc.flag("client_id_metadata_document_supported"),
            doc.flag("authorization_response_iss_parameter_supported"))
    }

    /** Host owns secure randomness, loopback listener lifetime and single use of each pending attempt. */
    fun authorizationUrl(asMetadata: McpOAuthIssuer, clientId: String, redirectUri: String, state: String,
        s256Challenge: String, scope: String?): String = URLBuilder(asMetadata.authorizationEndpoint).apply {
        val entries = mapOf("response_type" to "code", "client_id" to clientId, "redirect_uri" to redirectUri,
            "state" to state, "code_challenge" to s256Challenge, "code_challenge_method" to "S256", "resource" to resource.toString())
        require(entries.keys.none(parameters::contains) && !parameters.contains("scope"))
        entries.forEach { (key, value) -> parameters.append(key, value) }
        scope?.let { parameters.append("scope", checkedScope(it)) }
    }.buildString()

    suspend fun exchange(asMetadata: McpOAuthIssuer, clientId: String, redirectUri: String, expectedState: String,
        callback: String, verifier: String, requestedScope: String?): McpOAuthTokens {
        val url = parsedUrl(callback, McpOAuthFailure.CALLBACK)
        val query = url.parameters
        if (callback.substringBefore('?') != redirectUri || '#' in callback || query.getAll("state") != listOf(expectedState) ||
            query.contains("error") || query.getAll("code")?.size != 1 || query["code"].isNullOrBlank() ||
            ((query.contains("iss") || asMetadata.requiresCallbackIssuer) && query.getAll("iss") != listOf(asMetadata.issuer))) {
            throw McpOAuthException(McpOAuthFailure.CALLBACK)
        }
        return tokens(asMetadata, clientId, null, requestedScope, mapOf("grant_type" to "authorization_code",
            "redirect_uri" to redirectUri, "code" to query["code"]!!, "code_verifier" to verifier))
    }

    suspend fun refresh(asMetadata: McpOAuthIssuer, clientId: String, refreshToken: String, grantedScope: String?): McpOAuthTokens =
        tokens(asMetadata, clientId, refreshToken, grantedScope, mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken))

    private suspend fun tokens(asMetadata: McpOAuthIssuer, clientId: String, previousRefresh: String?, scope: String?,
        fields: Map<String, String>): McpOAuthTokens {
        val (status, doc) = http.preparePost(asMetadata.tokenEndpoint) {
            expectSuccess = false
            setBody(FormDataContent(Parameters.build {
                append("client_id", clientId); append("resource", resource.toString()); fields.forEach { (k, v) -> append(k, v) }
            }))
        }.execute { it.status.value to it.document(McpOAuthFailure.TOKEN) }
        if (status == 400 && doc.text("error") == "invalid_grant") throw McpOAuthException(McpOAuthFailure.INVALID_GRANT)
        val access = doc.text("access_token")
        val refresh = doc.text("refresh_token") ?: previousRefresh
        val expires = (doc["expires_in"] as? JsonPrimitive)?.longOrNull
        if (status != 200 || !doc.text("token_type").equals("Bearer", true) || access == null || !validToken(access) ||
            (refresh != null && !validToken(refresh)) || (doc.containsKey("expires_in") && (expires == null || expires < 0))) {
            throw McpOAuthException(McpOAuthFailure.TOKEN)
        }
        val granted = if ("scope" in doc) {
            val supplied = doc.text("scope") ?: throw McpOAuthException(McpOAuthFailure.TOKEN)
            try { checkedScope(supplied) } catch (_: McpOAuthException) { throw McpOAuthException(McpOAuthFailure.TOKEN) }
        } else scope
        return McpOAuthTokens(access, refresh, expires, granted)
    }

    private suspend fun metadata(urls: List<String>): JsonObject {
        for (url in urls) {
            val doc = http.prepareGet(httpsUrl(url)) { expectSuccess = false }.execute { response ->
                when (response.status.value) {
                    404 -> null
                    200 -> response.document(McpOAuthFailure.METADATA)
                    else -> invalidMetadata()
                }
            }
            if (doc != null) return doc
        }
        invalidMetadata()
    }
}

private fun validToken(value: String) = value.length in 1..16384 && value.all { it.code in 33..126 }
private fun checkedScope(scope: String): String {
    if (scope.length !in 1..4096 || scope.split(' ').any { it.isEmpty() || it.any { c -> c.code !in 33..126 || c == '"' || c == '\\' } }) invalidMetadata()
    return scope
}
private fun invalidMetadata(): Nothing = throw McpOAuthException(McpOAuthFailure.METADATA)
private fun parsedUrl(value: String, reason: McpOAuthFailure): Url = try { Url(value) }
catch (_: URLParserException) { throw McpOAuthException(reason) }
catch (_: IllegalArgumentException) { throw McpOAuthException(reason) }
private fun httpsUrl(value: String?): Url {
    if (value == null || value.length > 4096 || !value.startsWith("https://") || value.any { it.code <= 32 || it == '\\' } || '#' in value) invalidMetadata()
    val url = parsedUrl(value, McpOAuthFailure.METADATA)
    if (url.protocol != URLProtocol.HTTPS || url.user != null || url.password != null || url.host.isBlank()) invalidMetadata()
    return url
}
private fun origin(url: Url) = "https://" + url.toString().substringAfter("://").substringBefore('/').substringBefore('?')
private fun checkedIssuer(value: String) = httpsUrl(value).also { if ('?' in value) invalidMetadata() }
private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true
private fun JsonObject.strings(key: String) = if (key !in this) emptyList() else (get(key) as? JsonArray)?.map {
    (it as? JsonPrimitive)?.takeIf { s -> s.isString }?.content ?: invalidMetadata()
} ?: invalidMetadata()
private suspend fun HttpResponse.document(reason: McpOAuthFailure): JsonObject {
    val bytes = bodyAsChannel().readRemaining(65537).readByteArray()
    if (bytes.size > 65536) throw McpOAuthException(reason)
    return try { Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject ?: throw McpOAuthException(reason) }
    catch (_: IllegalArgumentException) { throw McpOAuthException(reason) }
}
