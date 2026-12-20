# Known Issues and External Gates

Magrathea is Alpha. Its APIs and persisted formats may change before the stable line.

## Product scope

- `magrathea-web-client` uses only model identities authorized by the Gateway server. Kotlin browser
  hosts can instead [register direct adapters](providers.md#browser-byok) with a user's key.
  Loopback tests do not establish vendor CORS support or permission to make direct requests.
- The direct KMP facade supports text, attachments, metadata, and regenerate. The JavaScript/
  TypeScript convenience wrapper currently exposes text send only; attachment upload UX and host
  tool registration remain composition-level work.
- The minified browser entry point exceeds Webpack's default performance recommendation. During
  Alpha, the package gate reports its measured size and enforces a 2,000,000-byte ceiling. Browser
  hosts should load the client on demand, and the budget should be reviewed before a stable release.
- 15 mobile KMP modules publish Android, JVM, `iosArm64`, and `iosSimulatorArm64`; 13 also
  publish JS/Wasm, and 2 additional modules are Web-only. Wasm is experimental. macOS Native,
  watchOS, and tvOS are not published targets.
- The optional Session Catalog has Room and IndexedDB implementations with bounded backfill,
  typed organization import, canonical attachment-name migration and recovery-fact queries. Hosts own
  Worker scheduling and runtime fence/drain barriers. Unreadable persisted sources keep reference
  coverage incomplete; file deletion additionally requires the host's live/draft/submission protection.
- Room's 2-to-3 structural upgrade builds scalar indexes synchronously before bounded maintenance begins.
  It avoids copying canonical payloads, but index creation still scales with record count and can delay
  the first store access on large histories. See the [migration contract](api-overview.md#session-catalog).
- Room 3-to-4 and IndexedDB 2-to-3 initialize only the collection invalidation protocol in existing
  control records. Older SDKs cannot reopen these versions. Close/drain old native handles before
  upgrading; already-open SQLite handles cannot be revoked by a physical version change.
- Desktop means the JVM artifact, not a Kotlin/Native desktop target or an official UI/application
  shell. Recorded evidence includes a macOS-hosted JVM run and a defined Ubuntu CI gate, but no
  Windows host gate; Linux/Windows remain JVM-compatible rather than equally validated environments.
- Backend Gateway v3 is defined and build-locally verified, but no Gateway has been deployed or
  subjected to a production penetration/operations review.
- Portable Web Search requires a host-provided `WebSearchBackend`; Magrathea does not ship a search
  account or default vendor. OpenAI, Gemini, and Anthropic hosted search/grounding formats are not
  implemented as aliases for the portable function Tool. Browser hosts must execute credentialed
  search behind an application server boundary.
- Portable Image Search likewise requires a host-provided `ImageSearchBackend`. Products own media
  loading, caching, presentation, and attribution.
- MCP support is an optional Tool adapter, not an automatic import of every server capability.
  Resources, Prompts, Sampling, Roots, Elicitation, and experimental Tasks are not enabled by the
  Agent composition. Streamable HTTP supports static headers and an opt-in OAuth transport;
  browser interaction, registration, consent and grant storage are host responsibilities. JVM stdio is available only
  when the host explicitly approves and launches the local process.

## Validation gaps

- Gemini has controlled JVM live evidence. OpenAI Responses and Anthropic Messages have controlled
  compatible-service JVM evidence through OpenRouter, including Responses `input_file` and Messages
  PDF document runs; neither protocol has been exercised directly against its vendor endpoint.
  OpenAI Chat Completions currently has deterministic request, codec, transport, and Runtime
  coverage but no controlled remote run.
- The recorded 2026-07-12 SM-S9180/API 36 Android physical-device fixture covers Keystore,
  force-stop/new-process Room restore and corruption, default Android HTTP, Gemini official-shape
  fixture parsing, and socket-level cancellation. Current instrumentation compilation was
  reverified on 2026-07-26, but this tree has not been rerun on the device. The fixture is not a
  live-provider request and does not replace
  a broader OEM/API, cold-reboot/backup, network-transition, or production sign-off matrix. iOS
  physical-device Keychain/ARC/Instruments evidence remains external.
- Automated browser evidence uses Playwright Chromium, Firefox, and WebKit. WebKit is a useful engine
  proxy but is not the Safari application; actual Chrome/Safari application and mobile-browser runs
  remain manual/external gates.
- The production SBOM, fixed-version policy, license/mutation gates, wrapper checksum, action pins,
  and a local OSV scan have build-local evidence. The committed
  workflows do not by themselves prove a successful remote run; a local advisory result is not a
  vulnerability certification.
- Deterministic JVM and one-run Android baselines exist in `docs/performance-baseline.md` and
  `docs/android-device-baseline.md`. The Android run records force-stop/new-process restore,
  socket-observed cancellation, Room latency, PSS, and heap on one device. OS-initiated process death,
  reboot/backup, iOS ARC, device breadth, statistically controlled performance, penetration review,
  and production security sign-off remain external gates.
- Session-owned background Tools (ADR-019) are strictly opt-in: a Session without a background
  configuration, an eligible Tool, a managed session, and a `BackgroundExecutionStore` keeps
  every Tool blocking, and direct `AgentRunner` use is always blocking. Gemini Interactions has
  only offline fixture evidence for the receipt/notice/read projection, `magrathea-storage-web`
  ships no background store so browser sessions stay blocking, admission is FIFO rather than
  priority-ordered, and terminal records are retained for the Session's lifetime.

## Distribution gaps

- Signed Maven artifacts are published to GitHub Packages. GitHub requires authenticated package
  reads, including for public repositories; anonymous Maven consumption remains a Maven Central
  release concern.
- The 108-coordinate rollback contract is a loopback rehearsal. An actual rollback still requires a
  release owner and a verified previous application pin.
- The JS/TypeScript Web archive is build-local and no task publishes it to npm.
- Merging a reviewed [Release PR](release-process.md) authorizes publication. The workflow creates
  the GitHub Release after it verifies the signed Maven artifacts and a remote consumer. Gateway
  deployment remains a separate maintainer action.

## Alpha stability policy

Alpha releases may change public APIs, persistence formats, or Gateway contracts. Every intentional
change must update the relevant ABI dump, format version and fixtures, release notes, samples, and
cross-platform tests. Upgrade guarantees apply only when they are explicitly documented for a
published version.
