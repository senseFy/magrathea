package saien.magrathea.provider.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.HttpTimeout

actual fun createDefaultHttpTransport(config: DefaultHttpTransportConfig): HttpTransport =
    LazyHttpTransport {
        val client = HttpClient(Js) {
            expectSuccess = false
            followRedirects = config.followRedirects
            HttpResponseValidator {
                handleResponseExceptionWithRequest { failure, _ ->
                    // Ktor 3.5 wraps rejected fetch promises (including CORS) in a Kotlin Error.
                    // Keeping that wrapper as a cause makes Runtime treat a network outage as fatal.
                    if (failure::class == Error::class && failure.message == "Fail to fetch") {
                        throw ProviderNetworkException("Browser request failed")
                    }
                }
            }
            install(HttpTimeout) {
                requestTimeoutMillis = config.requestTimeoutMillis
                connectTimeoutMillis = config.connectTimeoutMillis
                socketTimeoutMillis = config.socketTimeoutMillis
            }
        }
        KtorHttpTransport(client, config.limits)
    }
