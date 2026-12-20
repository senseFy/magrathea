# Magrathea

English | [简体中文](README.zh-CN.md)

Magrathea is a Kotlin Multiplatform agent runtime for building stateful chatbot and agent
applications on Android, JVM/Desktop, iOS, and Web.

It provides the agent loop, Provider contracts, tools, persistence, and lifecycle APIs. Applications
bring their own UI and choose only the integrations they need.

> [!NOTE]
> This checkout targets `0.1.0-alpha.29`. Check GitHub Releases for available artifacts; APIs and <!-- x-release-please-version -->
> persisted formats may evolve before the stable line.

## Modules

| Layer | Modules |
|---|---|
| Kernel | `magrathea-core`, `magrathea-provider-api`, `magrathea-build-info` |
| Runtime | `magrathea-runtime` |
| Agent APIs | `magrathea-chatbot`, `magrathea-policy`, `magrathea-mcp` |
| Providers | `magrathea-provider-gemini`, `magrathea-provider-openai`, `magrathea-provider-anthropic` |
| Data and credentials | `magrathea-session-catalog`, `magrathea-storage-room`, `magrathea-storage-web`, `magrathea-credentials` |
| Browser Gateway | `magrathea-gateway-protocol`, `magrathea-provider-gateway`, `magrathea-gateway-server`, `magrathea-web-client` |

These are 18 logical modules. Kotlin Multiplatform publication variants are generated from them,
and consumers declare the logical module coordinates they need. `magrathea-build-info` only carries
the SDK version and arrives transitively through `magrathea-core`.

## Capabilities

- Streaming agent turns with tools, retry, cancellation, checkpoints, resume, and hard limits.
- Recoverable interruption across backgrounding and process loss, with fail-closed Tool replay by
  default.
- Token-aware semantic context compaction while preserving authoritative full history.
- Gemini Interactions, OpenAI Responses/Chat Completions, and Anthropic Messages reference
  adapters, plus a public custom Provider SPI.
- Provider-neutral reasoning preferences validated against model-declared capabilities and mapped
  to exact Provider controls only at the adapter boundary.
- Provider-neutral chatbot sessions with per-session Provider/model selection and attachments.
- Optional MCP, portable Web/Image Search, and cross-model X Search tools.
- Room and IndexedDB persistence, protected mobile credentials, and a browser-safe Backend Gateway.

Public protocols and persisted formats are strict, versioned contracts. Unsupported shapes fail
closed.

## Try it

Run the deterministic, fully offline JVM sample with JDK 17:

```bash
git clone https://github.com/senseFy/magrathea.git
cd magrathea
./gradlew verifyJvmChatSample
```

Configure the authenticated [GitHub Packages repository](docs/publishing.md#consume), then add only
the modules your application needs:

```kotlin
dependencies {
    implementation("saien.magrathea:magrathea-runtime:0.1.0-alpha.29") // x-release-please-version
    implementation("saien.magrathea:magrathea-chatbot:0.1.0-alpha.29") // x-release-please-version
    implementation("saien.magrathea:magrathea-provider-openai:0.1.0-alpha.29") // x-release-please-version
}
```

See the [Provider-neutral composition guide](docs/architecture.md#provider-neutral-runtime-and-chatbot-facade)
and the [samples](samples). Release artifacts and supply-chain evidence:
[Release](https://github.com/senseFy/magrathea/releases/tag/v0.1.0-alpha.29). <!-- x-release-please-version -->

## Platforms

| Platform | Support |
|---|---|
| Android | KMP artifacts, minSdk 24 |
| JVM/Desktop | JVM embedding; the host owns UI, packaging, updates, and credentials |
| iOS | Device and Simulator KMP artifacts |
| Browser JS | Gateway client or [direct Kotlin adapters with user-supplied keys](docs/providers.md#browser-byok) |
| Browser Wasm | Experimental support for both paths |

Desktop support is delivered through JVM embedding. Platform limitations and external validation
gaps are tracked in [Known Issues](docs/known-issues.md).

## Documentation

- [Architecture](docs/architecture.md)
- [Providers](docs/providers.md)
- [Public API overview](docs/api-overview.md)
- [Interruption and recovery](docs/recovery.md)
- [Samples](samples)
- [Documentation index](docs/README.md)

## Development

```bash
make help
./gradlew verifySdkQuick
./gradlew clean verifySdkRelease
```

Platform-specific gates and contribution requirements are documented in
[CONTRIBUTING.md](CONTRIBUTING.md).

## Security and license

Never report credentials, private conversation data, or vulnerability details in a public issue.
Follow [SECURITY.md](SECURITY.md) and the [Code of Conduct](CODE_OF_CONDUCT.md).

Magrathea is licensed under the [MIT License](LICENSE).
