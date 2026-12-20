package saien.magrathea.provider.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout

actual fun createDefaultHttpTransport(config: DefaultHttpTransportConfig): HttpTransport =
    LazyHttpTransport {
        val client = HttpClient(Darwin) {
            expectSuccess = false
            followRedirects = config.followRedirects
            install(HttpTimeout) {
                requestTimeoutMillis = config.requestTimeoutMillis
                connectTimeoutMillis = config.connectTimeoutMillis
                socketTimeoutMillis = config.socketTimeoutMillis
            }
        }
        KtorHttpTransport(client, config.limits)
    }
