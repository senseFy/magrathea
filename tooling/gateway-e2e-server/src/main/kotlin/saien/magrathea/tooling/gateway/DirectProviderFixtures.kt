package saien.magrathea.tooling.gateway

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.utils.io.writeStringUtf8
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

internal fun Route.directProviderFixtures(allowedOrigins: Set<String>) {
    val acknowledgments = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    options("/e2e/direct/{provider}") {
        if (!call.applyE2eCors(allowedOrigins)) return@options
        call.response.headers.append(HttpHeaders.AccessControlAllowMethods, "POST,OPTIONS")
        call.response.headers.append(
            HttpHeaders.AccessControlAllowHeaders,
            "content-type,authorization,x-goog-api-key,x-api-key,anthropic-version,anthropic-dangerous-direct-browser-access",
        )
        call.respond(HttpStatusCode.NoContent)
    }
    get("/e2e/direct/ack/{id}") {
        if (!call.applyE2eCors(allowedOrigins)) return@get
        val id = requireNotNull(call.parameters["id"])
        val ack = acknowledgments[id] ?: return@get call.respond(HttpStatusCode.NotFound)
        ack.complete(Unit)
        call.respondText("ok")
    }
    post("/e2e/direct/{provider}") {
        if (!call.applyE2eCors(allowedOrigins)) return@post
        val headers = call.request.headers
        val provider = call.parameters["provider"]
        val authorized = when (provider) {
            "openrouter" -> headers[HttpHeaders.Authorization] == "Bearer fixture-openrouter-key"
            "gemini" -> headers["x-goog-api-key"] == "fixture-gemini-key"
            "anthropic" -> headers["x-api-key"] == "fixture-anthropic-key" &&
                headers["anthropic-version"] == "2023-06-01" &&
                headers["anthropic-dangerous-direct-browser-access"] == "true"
            else -> false
        }
        if (!authorized) {
            call.respondText("rejected fixture-invalid-key", status = HttpStatusCode.Unauthorized)
            return@post
        }
        val body = call.receiveText()
        check("browser prompt" in body && "fixture-" !in body)
        when (provider) {
            "gemini" -> call.respondText(
                """{"id":"i1","model":"test","status":"completed","steps":[{"type":"model_output","content":[{"type":"text","text":"gemini"}]}]}""",
                ContentType.Application.Json,
            )
            "anthropic" -> call.respondText(
                """{"id":"m1","role":"assistant","model":"test","content":[{"type":"text","text":"anthropic"}],"stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1}}""",
                ContentType.Application.Json,
            )
            "openrouter" -> {
                val id = call.request.queryParameters["id"]
                call.respondBytesWriter(ContentType.parse("text/event-stream")) {
                    val ack = CompletableDeferred<Unit>()
                    if (id != null) acknowledgments[id] = ack
                    try {
                        writeStringUtf8("""data: {"id":"c1","choices":[{"index":0,"delta":{"content":"你"}}]}""" + "\n\n")
                        flush()
                        // A buffering client cannot acknowledge the first delta before EOF.
                        if (id != null) withTimeout(8_000) { ack.await() }
                        writeStringUtf8("""data: {"id":"c1","choices":[{"index":0,"delta":{"content":"好"},"finish_reason":"stop"}]}""" + "\n\n")
                        writeStringUtf8("data: [DONE]\n\n")
                    } finally {
                        if (id != null) acknowledgments.remove(id)
                    }
                }
            }
        }
    }
}
