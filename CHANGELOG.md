# Changelog

Notable changes to Magrathea are documented here. The project follows
[Semantic Versioning](https://semver.org/) for published releases.

## Unreleased

## [0.1.0-alpha.29](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.28...v0.1.0-alpha.29) (2026-12-20)


### Features

* support user-supplied keys in Kotlin JS and Wasm provider adapters ([#59](https://github.com/senseFy/magrathea/issues/59)) ([636e088](https://github.com/senseFy/magrathea/commit/636e0880cb456f7709fa13c0791a1e57091cc5eb))

## [0.1.0-alpha.28](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.27...v0.1.0-alpha.28) (2026-12-20)


### Performance Improvements

* reduce session restore, streaming, and HTTP startup overhead ([#54](https://github.com/senseFy/magrathea/issues/54)) ([79c155d](https://github.com/senseFy/magrathea/commit/79c155db3c644e008a44c7c08231b065df9140a0))

## [0.1.0-alpha.27](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.26...v0.1.0-alpha.27) (2026-12-05)


### Features

* **mcp:** expose tool list refresh state ([#52](https://github.com/senseFy/magrathea/issues/52)) ([d5ce854](https://github.com/senseFy/magrathea/commit/d5ce8543e74b7fc0d9babb0042f7c930d5013b35))

## [0.1.0-alpha.26](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.25...v0.1.0-alpha.26) (2026-11-29)


### Features

* support MCP OAuth and on-demand tool discovery ([#49](https://github.com/senseFy/magrathea/issues/49)) ([1ba515b](https://github.com/senseFy/magrathea/commit/1ba515b0a1354587b6b0d36ca58934a3390cebe1))


### Documentation

* check for private information before publishing ([#50](https://github.com/senseFy/magrathea/issues/50)) ([1a141f3](https://github.com/senseFy/magrathea/commit/1a141f39d992b21494ae9cb547e2247dbadd0646))

## [0.1.0-alpha.25](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.24...v0.1.0-alpha.25) (2026-11-08)


### Bug Fixes

* count magrathea-build-info in the Known Issues target inventory ([#44](https://github.com/senseFy/magrathea/issues/44)) ([60bddf3](https://github.com/senseFy/magrathea/commit/60bddf30f1158c74617627c1b8eca3a7c2bc7d5c))

## [0.1.0-alpha.24](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.23...v0.1.0-alpha.24) (2026-11-01)


### Bug Fixes

* count every published module in release notes ([#40](https://github.com/senseFy/magrathea/issues/40)) ([7a440a2](https://github.com/senseFy/magrathea/commit/7a440a25ab001a6bf75a7f716ae1939b40b2b65d))

## [0.1.0-alpha.23](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.22...v0.1.0-alpha.23) (2026-11-01)


### Features

* isolate the SDK version in magrathea-build-info ([#36](https://github.com/senseFy/magrathea/issues/36)) ([53b7362](https://github.com/senseFy/magrathea/commit/53b7362862de6cc2cc815546edfad72033662391))

## [0.1.0-alpha.22](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.21...v0.1.0-alpha.22) (2026-11-01)


### ⚠ BREAKING CHANGES

* SessionCatalog implementations must provide windowAroundCollection, and SessionCatalogState gains collectionsRevision; consumers must rebuild against consistent SDK module versions. Room upgrades 3 to 4 and IndexedDB upgrades 2 to 3 to exclude older writers. These upgrades only initialize existing control records; they add no tables or stores and never copy canonical payloads. Drain and close older native handles before upgrading; already-open SQLite handles cannot be revoked. Close or refresh old browser tabs when IndexedDB upgrade is blocked. Older SDKs cannot reopen upgraded databases; rollback requires a compatible pre-upgrade backup.

### Features

* add collection-specific catalog invalidation and anchored windows ([#33](https://github.com/senseFy/magrathea/issues/33)) ([b5d629a](https://github.com/senseFy/magrathea/commit/b5d629acb2595fc6828c964d443ee0db77d21c15))

## [0.1.0-alpha.21](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.20...v0.1.0-alpha.21) (2026-11-01)


### ⚠ BREAKING CHANGES

* Published Room schema 2 databases upgrade to physical schema 3; IndexedDB databases upgrade from schema 1 to 2. The Room upgrade adds columns, covering indexes, and catalog/backup tables without copying canonical payload tables; index creation scales with record count. Older SDKs cannot reopen upgraded databases. Downgrading requires a compatible pre-upgrade backup; canonical envelope schema 9 is unchanged. Hosts schedule bounded catalog maintenance and must fence/drain writers before policy replacement or canonical attachment-name migration. Room deleteSession and clear atomically remove session-owned background executions, origins, migration backups and derived catalog rows; clear retains collections. Direct persistence callers must fence and drain canonical and background writers before deletion. PREPARED activity mode is strict: missing preparation for a changed activity identity rejects the canonical commit atomically with ACTIVITY_NOT_PREPARED; unchanged identities need no new preparation. Shared projectors must be safe for concurrent calls. Room close rejects new work and waits for admitted operations even if its closing coroutine is cancelled.

### Features

* add durable session catalogs and prepared execution ([#31](https://github.com/senseFy/magrathea/issues/31)) ([5d6be72](https://github.com/senseFy/magrathea/commit/5d6be72be0bc6e79eb3253874840e7bb717f37ba))

## [0.1.0-alpha.20](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.19...v0.1.0-alpha.20) (2026-10-25)


### Features

* configure background continuations and harden session stop ([#29](https://github.com/senseFy/magrathea/issues/29)) ([5e62ab4](https://github.com/senseFy/magrathea/commit/5e62ab457fd73fe2d11ab06e3286dcff4c7d984e))

## [0.1.0-alpha.19](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.18...v0.1.0-alpha.19) (2026-10-24)


### ⚠ BREAKING CHANGES

* MessageRole gains RUNTIME and AgentEvent gains ToolHandedOff and BackgroundExecutionSettled, so exhaustive when expressions must handle them. Room and Web stores write sessions and checkpoints with storage schema 9 (schema 6 to 8 data migrates on load), and the Room database moves to version 2; earlier SDK versions cannot read either, so downgrades are not supported.

### Features

* run eligible Tools as session-owned background work ([#27](https://github.com/senseFy/magrathea/issues/27)) ([86489b6](https://github.com/senseFy/magrathea/commit/86489b683e201a693e07943e3b16c6c01697db45))

## [0.1.0-alpha.18](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.17...v0.1.0-alpha.18) (2026-10-19)


### ⚠ BREAKING CHANGES

* New requests bound each Tool result and clear stale results in the Provider projection by default, and estimate tokens from UTF-8 bytes. Set ContextManagementConfig.toolResults to ToolResultContextConfig.DISABLED and estimationUnit to UTF16_CHARS to keep the previous projection. Sessions and checkpoints are written with storage schema 8, which earlier SDK versions cannot read; schema 6 and 7 data migrates on load.

### Features

* bound and clear Tool results in the Provider projection ([#25](https://github.com/senseFy/magrathea/issues/25)) ([bb54184](https://github.com/senseFy/magrathea/commit/bb541846bc679a598e36cc09d1736ab7ddd7ccc9))


### Bug Fixes

* drop invalid Anthropic thinking blocks after prefix edits ([#24](https://github.com/senseFy/magrathea/issues/24)) ([00c043d](https://github.com/senseFy/magrathea/commit/00c043d46dfaa6c0a03914b2d9d55efb0c0efb68))

## [0.1.0-alpha.17](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.16...v0.1.0-alpha.17) (2026-10-18)


### Bug Fixes

* preserve Unicode boundaries in bounded text ([#22](https://github.com/senseFy/magrathea/issues/22)) ([ba6d1d3](https://github.com/senseFy/magrathea/commit/ba6d1d3c46bd96bd8218f7e9b3cc77bddd286b58))

## [0.1.0-alpha.16](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.15...v0.1.0-alpha.16) (2026-10-17)


### Bug Fixes

* omit empty replay messages and expose exclusions ([#20](https://github.com/senseFy/magrathea/issues/20)) ([983ff97](https://github.com/senseFy/magrathea/commit/983ff978905e5fd938ce436e7251fa906b9ec7df))

## [0.1.0-alpha.15](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.14...v0.1.0-alpha.15) (2026-09-28)


### ⚠ BREAKING CHANGES

* Parallel ToolCompleted events follow completion order instead of request order. Tool batches emit additional CheckpointSaved events, and Chatbot Tool activities waiting on approval, permission, or a shared execution permit report PENDING instead of RUNNING.

### Features

* report parallel Tool progress per call ([#18](https://github.com/senseFy/magrathea/issues/18)) ([9a80100](https://github.com/senseFy/magrathea/commit/9a801007c85f5d625accd52c432281b7a8c8dd2e))

## [0.1.0-alpha.14](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.13...v0.1.0-alpha.14) (2026-09-26)


### Features

* expose history records with stored snapshots ([#15](https://github.com/senseFy/magrathea/issues/15)) ([ffc3eab](https://github.com/senseFy/magrathea/commit/ffc3eabfe211a9e3cc650b9439c90a7f6d76a123))

## [0.1.0-alpha.13](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.12...v0.1.0-alpha.13) (2026-09-19)


### ⚠ BREAKING CHANGES

* Exhaustive switches over McpConnectionFailure must handle the new RATE_LIMITED case for HTTP 429 responses.

### Features

* expose search origins and run stop reasons ([#13](https://github.com/senseFy/magrathea/issues/13)) ([732328a](https://github.com/senseFy/magrathea/commit/732328a28cde08c2a8c5a10692c0f18477ac67ed))

## [0.1.0-alpha.12](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.11...v0.1.0-alpha.12) (2026-09-06)


### Bug Fixes

* simplify Responses parsing and preserve protocol diagnostics ([#10](https://github.com/senseFy/magrathea/issues/10)) ([7209aca](https://github.com/senseFy/magrathea/commit/7209aca83ba1438d742e8f2d4b9999955e0e4808))

## [0.1.0-alpha.11](https://github.com/senseFy/magrathea/compare/v0.1.0-alpha.9...v0.1.0-alpha.11) (2026-09-05)


### Features

* automate SDK releases through Release Please ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Removed the debug recorder API and per-chunk debug path. Provider spans contain fixed incremental request summaries, first-text timing and typed failures without retaining message histories. Execution outcomes distinguish completed, failed, cancelled, interrupted and recovery blocked. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Runtime propagates direct and wrapped fatal errors to the host instead of converting them into Agent failures, retries, or fail-open results. Ordinary exceptions retain their typed failure behavior, while cancellation remains cooperative control flow, including in tracing integrations. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Trace recording now bounds active spans, admission rate, attributes, events and retained text at construction. Completed handles release their event/attribute graphs; sink cancellation and direct or wrapped fatal errors propagate. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))


### Bug Fixes

* Chatbot follow-up sends and regenerations wait for prior execution cleanup after a terminal update instead of intermittently failing with `BUSY`.
* Failed managed-session shutdown prevents destructive persistence deletion or clearing; manager close still attempts every independent cleanup and replays the same result to later callers. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Managed sessions no longer remain falsely active after a fatal error or cancellation ends their collector without a terminal event. Late `ACTIVE` recovery observations cannot revive a settled execution or prevent its cleanup. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Presentation-only session events no longer discard otherwise valid recovery observations; changes to execution results still invalidate older observations even if their values later match. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Tool permit release and Runtime cleanup failures no longer mask an earlier fatal error or cancellation. Independent cleanup steps are attempted, with fatal failures taking priority and other failures preserved as suppressed context. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))
* Unavailable or inconsistent managed-session recovery reads block fresh execution instead of treating an existing checkpoint as absent. Hosts can retry `inspectRecovery` or explicitly cancel; failed cancellation commits also keep pending recovery fenced until it can be resolved. ([9844198](https://github.com/senseFy/magrathea/commit/98441988836e1f6d4281b28971dc0f1552bab966))

## 0.1.0-alpha.10 — 2026-09-05

Not published. Candidate verification failed before publication; its reviewed changes are carried
into the next release.

## 0.1.0-alpha.9 — 2026-09-04

### Added

- Models can declare a catalog-provided maximum output-token capability, including through the
  browser facade, while an explicit request budget can replace stale or unknown catalog metadata.
- `AgentSessionManager` and independently releasable session leases provide process-local canonical
  execution ownership, replay-one live state, restore-only attachment, and fenced catalog mutation.
- Managed-session suspend APIs declare typed manager and cancellation failures for Kotlin/Native
  callers.
- Chatbot hosts can restore persisted or manager-owned live sessions without implicitly starting
  Provider work; repeated restores create independent facades over the canonical runtime.

### Changed

- Runtime now resolves one output-token bound for both normal and context-summary Provider calls,
  clamps known bounds to the final Provider projection's remaining context, and preserves an
  unknown bound when neither request policy nor model metadata supplies one.
- Stored sessions and checkpoints advance to schema 7 with an additive migration from schema 6;
  existing models migrate with an unknown output-token capability and are rewritten atomically
  after successful validation.
- Chatbot controllers are state projections over managed Agent leases. Closing a session detaches
  without stopping work; closing an owning client interrupts the manager root, while a borrowed
  client leaves that root running.
- Chatbot facade delivery is fenced against concurrent client close, and concurrent close callers
  now await one cleanup result instead of returning early or hiding the owning caller's failure.

### Fixed

- Managed lease and Chatbot facade handoffs now remain inside destructive-operation fences through
  cancellation-safe delivery, so concurrent delete, clear, or close cannot overtake an admitted
  attachment.
- Managed cancellation now preserves a completed or failed result that won the same-run terminal
  race, including when persistence committed before the terminal event reached the manager.
- Historical storage migrations no longer inherit behavior from live serializers, so later schema
  revisions cannot invalidate the supported schema-6 migration baseline.
- Default Runtime tracing preserves synchronous run admission, so a managed session can be
  interrupted or cancelled immediately after `start` or `resume`, before any business event or
  dispatcher advance. Successful control also drains the manager-owned collector before a later
  command is admitted.
- Failed managed-session delete or clear operations now report whether canonical runtimes were
  already invalidated, and Chatbot clients close the affected facades even when persistence
  removal fails.

## 0.1.0-alpha.8 — 2026-08-29

### Added

- Core tracing primitives, coroutine context propagation, and Runtime spans for executions, turns,
  context preparation, Provider requests, Tools, and persistence.
- A default-disabled `MagratheaDebugRecorder` port for bounded, content-free Runtime diagnostics
  with session, run, turn, Provider-attempt, and optional trace correlation.

### Changed

- The Web package gate reports the production bundle size and uses a 2,000,000-byte Alpha ceiling
  so normal runtime growth remains visible without requiring per-feature budget changes.
- The Alpha telemetry API and `DefaultAgentRunner.telemetry` parameter are replaced by one
  content-free `MagratheaTracer` integration; no compatibility or dual-write layer is retained.
- Debug diagnostics are removed from `AgentEvent`; hosts receive them only through the dedicated
  recorder port.

### Security

- The Web artifact pins patched `ws` and Webpack releases for known advisory fixes, and Nightly
  failures now list affected packages and advisories directly in the job log and summary.

## 0.1.0-alpha.6 — 2026-08-24

### Added

- Hosts can share request-aware execution permits across Tools and Web Search backends to cap
  concurrent calls while keeping admission queue time outside each Tool's execution timeout.

### Changed

- Release status watching now refreshes every ten seconds to reduce authenticated GitHub API
  traffic without changing the guarded release sequence.

## 0.1.0-alpha.5 — 2026-08-22

### Added

- Maintainers can finish a prepared release through one guarded command that pushes the exact
  commit, waits for its CI result, and starts or resumes the version-and-commit-bound release
  workflow.

### Changed

- Ordinary pull-request merges no longer repeat the full cross-platform CI matrix on `main`, while
  version-changing release commits retain exact-SHA verification before publication.

## 0.1.0-alpha.4 — 2026-08-19

### Added

- Provider failures now distinguish accepted credentials with denied resource access from
  authentication failures across HTTP transport, reference adapters, Runtime failure codes, and
  the Chatbot facade.

### Fixed

- Interrupted OpenAI Responses and Anthropic recovery replays now omit non-portable reasoning
  blocks while preserving replayable answer text and Tool calls instead of rejecting the request.

## 0.1.0-alpha.3 — 2026-08-09

### Added

- Provider-neutral reasoning preferences and model-declared reasoning capabilities across Core,
  Chatbot, Gateway, the reference Provider adapters, and the JavaScript/TypeScript facade.
- SDK-owned logical storage schema evolution with payload-free failure classification, an
  append-only schema ledger, frozen schema-v6 adapters and fixtures, and atomic Room/IndexedDB
  rewrite boundaries for validated migrations.

### Changed

- Gateway protocol and HTTP paths advance to exact-v3 so browsers send only neutral reasoning
  intent and servers resolve trusted model capabilities and Provider wire values.
- Session and checkpoint envelopes advance to schema v6. Shipped schema-v5 data remains an
  intentional Alpha clean break; future readable revisions require contiguous adjacent migrations.
- The browser facade exposes reasoning capabilities and per-session preferences; its model
  constructor and generated TypeScript surface change accordingly.
- Published archives now carry the canonical project license, while the aggregate SBOM and license
  report include npm and generated runtime code bundled into the standalone Web SDK.

## 0.1.0-alpha.2 — 2026-08-02

### Added

- Typed multimodal Tool results with explicit model/user audiences, Provider-native image mapping,
  MCP image mapping, Chatbot image projection, and strict Runtime/Gateway limits.
- Typed, bounded Tool origin projected through Core, MCP, and the Chatbot facade without exposing
  protocol metadata.
- A Provider-neutral Image Search Tool with an injectable host backend, bounded HTTPS results,
  attribution, license metadata, Safe Search, and stable failure codes.
- Typed, durable Provider interruptions with stable failure codes, stream phase, and optional
  `Retry-After` recovery timing across Runtime and the Chatbot facade.
- Durable Provider invocation identities with explicit create, reattach, interruption, and
  terminal-abandonment contracts.

### Changed

- Gateway protocol and HTTP paths advance to v2 for typed Tool attachment references.
- Session and checkpoint envelopes advance to schema v5 for typed Tool result content, Tool origin,
  and interruption metadata.
- Runtime retries only transient failures before the first canonical event, enforces bounded
  error-aware backoff and `Retry-After`, and resumes post-output failures from a safe checkpoint.
- Direct Provider adapters classify a clean stream end before semantic completion as recoverable;
  a semantic `Completed` remains authoritative over a later transport disconnect.
- Telemetry distinguishes interrupted sessions and records whether a Provider event was observed.
- Runtime commits terminal state before bounded remote abandonment; failed commits preserve the
  recovery checkpoint and pending invocation.

## 0.1.0-alpha.1 — 2026-07-26

### Added

- Provider-neutral Kotlin Multiplatform Core and Runtime for Android, JVM/Desktop, iOS, browser JS,
  and experimental browser Wasm.
- Streaming Agent turns, canonical Provider events, tools, retry, cancellation, checkpoints,
  resume, history, hard resource limits, and optional content-free telemetry.
- Token-aware semantic context management with full-history preservation, persisted incremental
  summaries, Provider-usage anchoring, Tool-boundary safety, and one typed overflow-recovery retry.
- Layered connection, first-event, stream-idle, Provider-call, Tool-execution, and whole-run
  timeouts with typed failures and portable defaults.
- A Provider-neutral Web Search Tool with an injectable host backend, run-level call limits,
  bounded/domain-filtered HTTPS sources, structured policy, stable failure codes, and canonical
  citation metadata.
- An optional Model Context Protocol Tool adapter based on the official Kotlin SDK, with portable
  Streamable HTTP, JVM stdio, dynamic discovery/list-change handling, policy-controlled Tool
  exposure, secure credential injection, and official client conformance coverage.
- Gemini Interactions, OpenAI Responses, and Anthropic Messages reference adapters with one explicit
  wire contract each, canonical defaults, and explicit compatible-endpoint configuration.
- A Provider-neutral Chatbot facade with immutable snapshots, text and attachment input,
  regeneration, cancellation, resume, history, deletion, and deterministic resource ownership.
- Explicit session-level Provider/model selection, persisted configuration switching between runs,
  model-aware history and resume, and multi-Provider routing through one browser Gateway client.
- Room persistence on Android/JVM/iOS, IndexedDB persistence in browsers, Android Keystore and iOS
  Keychain credential stores, and explicit JVM credential injection.
- A strict Gateway v1 protocol, JVM Gateway server ports, bounded SSE replay, quota/audit hooks, and
  a Gateway-only browser Provider adapter.
- A browser Chatbot composition, JavaScript/TypeScript archive, Wasm preview, and authenticated
  real-HTTP sample.
- Isolated Android, JVM, Apple, JS, Wasm, and TypeScript consumers that resolve build-local published
  artifacts.
- ABI baselines, serialization fixtures, provider transcripts, platform contract tests, and an
  explicitly invoked remote Provider live harness.
- Gradle Wrapper validation, fixed dependency versions, pinned CI actions, CycloneDX SBOM and
  license checks, supply-chain mutation tests, PGP signing guards, immutable-coordinate preflight,
  and release-bundle checksums.
- Verification workflows for JVM/Android, Apple, Web, dependency review, nightly advisory scanning,
  and manually authorized release-candidate assembly.

Current limitations and uncompleted external validation are maintained in
[Known Issues and External Gates](docs/known-issues.md).
