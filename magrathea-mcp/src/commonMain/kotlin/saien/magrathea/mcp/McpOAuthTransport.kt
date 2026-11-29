package saien.magrathea.mcp

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.readUTF8Line
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.shared.AbstractTransport
import io.modelcontextprotocol.kotlin.sdk.shared.TransportSendOptions
import io.modelcontextprotocol.kotlin.sdk.types.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.serialization.json.*

/** The token supplier is bound to one profile, resource and grant generation. It must fail
 * closed if that binding or its scopes change, including when called for the continuation GET. */
fun mcpOAuthTransportFactory(client: HttpClient, endpoint: String, accessToken: suspend () -> String,
    validateGrant: suspend () -> Unit,
    rejected: suspend (McpOAuthChallenge, String?) -> Unit): McpTransportFactory = McpTransportFactory {
    val authorized = client.mcpOAuthResourceClient(endpoint, accessToken, rejected)
    val transport = OAuthTransport(authorized, endpoint, validateGrant)
    McpTransportHandle(transport, transport::terminate, authorized::close)
}

/** Do not use the SDK's automatic SSE resumption: it rewrites the peer's response ID. */
private class OAuthTransport(val http: HttpClient, val endpoint: String, val validateGrant: suspend () -> Unit) : AbstractTransport() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lifetime = Job()
    private val session = MutableStateFlow<String?>(null)
    private val initialized = MutableStateFlow(false)
    private val listening = MutableStateFlow(false)

    override suspend fun start() = Unit
    override suspend fun close() { lifetime.cancel(); scope.cancel(); invokeOnCloseCallback() }
    suspend fun terminate() {
        lifetime.cancel()
        scope.cancel()
        session.value?.let { id -> http.prepareDelete(endpoint) { bind(id) }.execute { } }
    }

    private fun HttpRequestBuilder.bind(id: String?) {
        id?.let { header("Mcp-Session-Id", it) }
        if (initialized.value) header("Mcp-Protocol-Version", "2025-11-25")
    }

    override suspend fun send(message: JSONRPCMessage, options: TransportSendOptions?) {
        var authorized = false
        try {
            coroutineScope {
                val active = coroutineContext.job
                val stop = lifetime.invokeOnCompletion { active.cancel() }
                try {
                    ensureActive()
                    exchange(message) { authorized = true }
                } finally { stop.dispose() }
            }
        } catch (failure: Exception) {
            failure.rethrowMcpFatalError()
            currentCoroutineContext().ensureActive()
            if (failure is CancellationException && lifetime.isActive) throw failure
            if (message is JSONRPCRequest && message.method == "tools/call") {
                if (!authorized) throw McpToolNotSent()
                throw McpToolOutcomeUnknown()
            }
            if (failure is CancellationException) error("MCP transport closed")
            throw failure
        }
    }

    private suspend fun exchange(message: JSONRPCMessage, authorized: () -> Unit) {
        val request = message as? JSONRPCRequest
        val originalSession = session.value
        var cursor: String? = null
        var answered = false
        suspend fun receive(raw: String) {
            currentCoroutineContext().ensureActive()
            val frame = McpJson.decodeFromString<JSONRPCMessage>(raw)
            when (frame) {
                is JSONRPCResponse, is JSONRPCError -> {
                    val id = if (frame is JSONRPCResponse) frame.id else (frame as JSONRPCError).id
                    check(request != null && request.id == id && !answered) { "MCP response ID mismatch" }
                    if (request.method == "tools/call") validateGrant()
                    if (request.method == "initialize" && frame is JSONRPCResponse) {
                        check(Json.parseToJsonElement(raw).jsonObject["result"]?.jsonObject?.get("protocolVersion") == JsonPrimitive("2025-11-25"))
                        initialized.value = true
                    }
                    answered = true
                }
                else -> Unit
            }
            _onMessage(frame)
        }
        http.preparePost(endpoint) {
            attributes.put(mcpRequestAuthorized, authorized)
            bind(originalSession)
            header(HttpHeaders.Accept, "application/json, text/event-stream")
            contentType(ContentType.Application.Json)
            setBody(McpJson.encodeToString(message))
        }.execute { response ->
            response.requireSuccess()
            val assigned = response.headers["Mcp-Session-Id"]
            if (assigned != null) {
                check(assigned.length in 1..1024 && assigned.all { it.code in 33..126 })
                if (request?.method == "initialize") session.value = assigned else check(originalSession == assigned)
            }
            if (request != null) when (response.contentType()?.withoutParameters()) {
                ContentType.Application.Json -> {
                    val bytes = response.bodyAsChannel().readRemaining(FRAME_LIMIT + 1L).readByteArray()
                    require(bytes.size <= FRAME_LIMIT)
                    receive(bytes.decodeToString())
                }
                ContentType.Text.EventStream -> try {
                    response.readEvents { id, data ->
                        if (id != null) cursor = id.takeIf { it.isNotEmpty() }
                        data?.let { receive(it) }
                        answered
                    }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    if (cursor == null || answered) throw e
                }
                else -> error("MCP response type not supported")
            }
        }
        if (request != null && !answered) {
            val id = cursor
            if (request.method == "tools/call" && initialized.value && id != null && originalSession != null && session.value == originalSession) {
                currentCoroutineContext().ensureActive()
                scope.coroutineContext.ensureActive()
                http.prepareGet(endpoint) {
                    bind(originalSession); accept(ContentType.Text.EventStream); header("Last-Event-ID", id)
                }.execute { response ->
                    response.requireSuccess()
                    check(response.headers["Mcp-Session-Id"]?.let { it == originalSession } != false)
                    response.readEvents { _, data -> data?.let { receive(it) }; answered }
                }
            }
            check(answered) { "MCP response stream ended without a result" }
        }
        if (message is JSONRPCNotification && message.method == "notifications/initialized" && listening.compareAndSet(false, true)) {
            scope.launch {
                var backoff = 1000L
                while (isActive) {
                    try {
                        val reconnect = http.prepareGet(endpoint) {
                            bind(session.value); accept(ContentType.Text.EventStream)
                            timeout {
                                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                                socketTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                            }
                        }.execute { response ->
                            if (response.status == HttpStatusCode.MethodNotAllowed) return@execute false
                            if (response.status.value in setOf(502, 503, 504)) return@execute true
                            response.requireSuccess()
                            backoff = 1000L
                            response.readEvents { _, data ->
                                data?.let {
                                    val frame = McpJson.decodeFromString<JSONRPCMessage>(it)
                                    check(frame !is JSONRPCResponse && frame !is JSONRPCError)
                                    _onMessage(frame)
                                }
                                false
                            }
                            true
                        }
                        if (!reconnect) break
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        e.rethrowMcpFatalError()
                        if (e !is IOException) { _onError(IllegalStateException("MCP notification stream unavailable")); break }
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                }
            }
        }
    }
}

private const val FRAME_LIMIT = 4 * 1024 * 1024
internal class McpToolOutcomeUnknown : Exception("MCP tool outcome unknown; check the server before trying again")
internal class McpToolNotSent : Exception("MCP tool request not sent; check authorization before trying again")
private fun HttpResponse.requireSuccess() {
    if (!status.isSuccess()) throw StreamableHttpError(status.value, "MCP request rejected")
}

private suspend fun HttpResponse.readEvents(dispatch: suspend (String?, String?) -> Boolean) {
    check(contentType()?.withoutParameters() == ContentType.Text.EventStream)
    val stream = bodyAsChannel()
    var id: String? = null
    var type = ""
    val data = StringBuilder()
    while (true) {
        val line = stream.readUTF8Line(FRAME_LIMIT) ?: return
        if (line.isEmpty()) {
            if (dispatch(id, data.takeIf { it.isNotBlank() && (type.isEmpty() || type == "message") }?.toString())) return
            id = null; type = ""; data.clear(); continue
        }
        val value = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "data" -> { require(data.length + value.length < FRAME_LIMIT); data.append(value).append('\n') }
            "id" -> { require(value.length <= 1024 && value.all { it.code in 32..126 }); id = value }
            "event" -> type = value
        }
    }
}
