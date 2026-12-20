# Behavior Contracts

This ledger summarizes the invariants enforced by executable tests. It is a navigation aid, not a
substitute for the public API or the tests themselves.

## Core and Provider

| ID | Invariant | Nearest verification boundary |
|---|---|---|
| C-001 | `ProviderChunk` contains canonical events; `Completed` is unique and last | Provider API common contracts |
| C-002 | Runtime resolves credential references at call time; reference adapters receive only the transient value, while persisted and diagnostic state contains none | Runtime, adapter-auth, serialization, and secret-canary tests |
| C-003 | HTTP/SSE applies body, line, and event limits, requires HTTPS except on exact loopback hosts, rejects URL userinfo/fragments, and distinguishes protocol terminal state from transport completion | Transport common tests and JVM loopback server |
| C-004 | HTTP, authentication, rate-limit, context-limit, server, network, and protocol errors map to typed failures without exposing Provider payloads | Transport and Provider codec contracts |
| C-005 | Gemini, OpenAI-family, and Anthropic preserve authoritative request/replay metadata; OpenAI-family profiles bind Provider identity, wire protocol, endpoint defaults, and dialect | Provider profile, request/codec, and adapter transport fixtures |
| C-006 | A custom Provider needs only the public `ProviderAdapter` boundary | Isolated JVM sample and consumer |
| C-007 | Each adapter's declared attachment MIME capability is an encodable wire upper bound; unsupported or mismatched MIME/data-URL input fails closed without exposing payload data | Provider capability and request-codec contracts |
| C-008 | Visible reasoning is classified as Provider-defined, summary, or explicitly exposed text and follows independent start/delta/end block lifecycles; signatures, encrypted content, and redacted state remain opaque and never enter product-visible text | Provider codec, canonical assembler, Chatbot projection, and serialization contracts |
| C-009 | Provider-neutral reasoning is validated against trusted model capabilities, `Auto` omits control, explicit choices map at the adapter boundary, and conflicting native controls fail before transport | Core capability, Chatbot, Gateway, and reference-adapter request contracts |

## Runtime and tools

| ID | Invariant | Nearest verification boundary |
|---|---|---|
| R-001 | Tools execute only after finalization and once per call identity | Provider → Runtime → Tool → follow-up request |
| R-002 | Unknown tools, permission denial, and approval denial fail closed | Runtime and Policy contracts |
| R-003 | Cancellation remains cancellation and is not converted to retry or a generic failure | Runtime, socket, and Chatbot contracts |
| R-004 | Before the first canonical event, retry handles only stable transient Provider failures and is bounded by attempts, error-aware backoff, and `Retry-After`; after the first event Runtime checkpoints instead of starting a fresh attempt | Retry and recovery contracts |
| R-005 | Snapshot and checkpoint commit atomically with matching session/run identity; resume starts from an exact phase, creating a new direct-Provider attempt or reattaching through an adapter that explicitly supports durable replay | Persistence, checkpoint, and resume contracts |
| R-006 | Turns, messages, queues, attachments, tool results, and backpressure have hard limits | Limit and stress contracts |
| R-007 | Tracing and debug recording are disabled by default, preserve execution and attempt correlation, cannot affect Runtime behavior, and accept no prompt, message, reasoning, Tool payload, credential, endpoint, or exception text | Core tracing and Runtime tracing/debug contracts |
| R-008 | Per-turn Tool-call limits use the stricter registered/request definition; independent per-run counters persist across turns, injected user messages, checkpoints, and resume; excess parallel or sequential calls are rejected without execution | Runtime Tool-limit contracts |
| R-009 | Portable Web Search validates structured policy and queries, bounds and domain-filters HTTPS sources, emits citations, redacts failures, and preserves cancellation | Web Search common contracts |
| R-010 | Provider-neutral X Search prevents host-policy widening, bounds untrusted evidence and citations, and keeps hosted `x_search_call` activity out of the local Tool executor path | X Search Runtime and OpenAI Responses contracts |
| R-011 | MCP initialization, paginated Tool discovery, list-change refresh, and Tool calls use the official Kotlin SDK while remaining behind the ordinary Core `ToolRegistry`; public operation failures never retain raw server/transport messages | MCP linked-transport and official conformance harness |
| R-012 | MCP Tool names are deterministic and Provider-portable; duplicate remote names/cursors, stale contracts after list-change, configured size/count limits, and incompatible required-Task Tools fail closed | MCP naming, pagination, refresh, result-limit, and compatibility contracts |
| R-013 | MCP annotation values remain untrusted hints; host policy controls enablement, permissions, approval, timeout, and call budgets | MCP policy contracts |
| R-014 | Remote MCP endpoints require HTTPS except for loopback, reject URL userinfo credentials and transport-owned headers, and resolve credential headers only when connecting | MCP transport security contracts |
| R-015 | JVM MCP stdio starts only an explicitly configured process shape, passes only explicitly supplied environment entries, and completes initialization/discovery/call over real child-process streams | MCP stdio process and integration contracts |
| R-016 | Connection, first Provider event, canonical stream idle, Provider call, Tool execution, and complete Agent run have independent deadlines; Provider timeout is a typed recoverable interruption, while Tool and whole-run deadlines retain their own terminal semantics | Transport and Runtime timeout contracts |
| R-017 | Provider, host, and orphaned interruptions retain a replay-safe checkpoint; Tool recovery reuses completed results, executes pending calls, and blocks unknown started side effects unless the executor declares replay safety | Runtime recovery contracts |
| R-018 | Full history remains authoritative while the Provider receives a token-budgeted projection: each Tool result bounded to its budget, stale results replaced by restorable stubs at a monotonic watermark that spares pinned results, the most recent results, and by default the active run, then a cumulative summary plus recent raw messages; Provider usage is preferred over estimation, Tool call/result boundaries are atomic, history edits invalidate stale state, and only a pre-output context-limit failure may force one retry | Context-management unit and Runtime integration contracts |
| R-019 | Typed Tool result text/images carry explicit model/user audiences; user-only content never reaches a Provider, model images require declared input capability, inline media is bounded by decoded bytes, and external Tool identity reaches products only through typed origin | Core, Runtime, Provider request, MCP, and Chatbot contracts |
| R-020 | Portable Image Search validates policy, HTTPS media/source URLs, attribution, MIME types, deduplication, result limits, failure redaction, replay-stable media references, and user-only image projection | Image Search common and Runtime contracts |
| R-021 | Runtime detaches Provider collection locally; terminal cancellation or failure removes the checkpoint before bounded remote abandonment, while a failed terminal commit preserves the pending invocation for recovery | Runtime recovery and Gateway contracts |
| R-022 | Starting or resuming a managed run makes it addressable by interrupt and cancel before returning; successful control drains the manager-owned collector before the next command, including through tracing decorators and without a dispatcher advance or business event | Runtime recovery and managed-session contracts |
| R-023 | Ordinary exceptions may become typed Agent failures, cancellation remains cancellation, and a direct or wrapped `Error` escapes unchanged only after owned execution and cleanup settle; cancellation or fatal failure without a terminal event cannot leave an unowned active projection; independent cleanup continues and a fatal cleanup failure has priority | Runtime fatal-failure, cancellation, and managed-session contracts |
| R-024 | Managed execution ownership settles independently of recovery-read success; unavailable or inconsistent recovery and failed checkpoint-removal commits cannot authorize fresh work, and delayed ACTIVE observations cannot resurrect ownership | Managed-session state-machine and fatal-failure contracts |
| R-025 | Managed-session snapshots are one-way projections of explicit result knowledge; equal-value copies and presentation-only events do not invalidate recovery observations, while changed-then-restored facts and old execution plans remain fenced | Pure managed-session state tests |
| R-026 | Parallel Tool calls emit `ToolRequested` in request order and each `ToolCompleted` as soon as that call finishes, while the committed Tool result message keeps request order; every durable Tool journal transition is announced by `CheckpointSaved`, and managed-session snapshots expose the active execution's journal only while `ACTIVE` | Runtime behavior, Tool permit, and pure managed-session state contracts |
| R-027 | Replay omits empty transformed assistants without mutating raw history; whole-message exclusions are reported with reasons, retained as the latest process-local managed/Chatbot snapshot, and never drive admission, recovery, or persistence | Replay, request-builder, managed-session, Chatbot, and binary compatibility contracts |
| R-028 | Each surviving Tool call closes with exactly one result on Send preemption: a receipt for handed-off work, cancelled for running work, not_executed for unadmitted calls, and never an orphan repair | `BackgroundToolRuntimeContractTest.cancelDuringForegroundWaitClosesCallsInOrder`, `ChatbotBackgroundContractTest.sendWhileWaitingPreemptsCallsWithCancelledActivities` |
| R-029 | Runtime notices carry only runtime-owned facts (handle, Tool name, terminal state, allowed control, restriction) and never external result text, titles, URLs, citations, or model-authored arguments | `BackgroundToolRuntimeContractTest.continuationRunNoticesRestrictsAndFinishes`, `coalescedDeliveryLandsOnceAtTurnPreparing` |
| R-030 | The explicit-wait allowance is cumulative per Run and overlapping awaits are charged once; awaits after exhaustion are refused and the consuming await reports it | `BackgroundToolRuntimeContractTest.parallelAwaitsChargeTheSharedWindowOnce`, `parallelAwaitsExhaustTheAllowanceOnce`, `sequentialAwaitsChargeTheSum` |
| R-031 | Continuation Runs reject business Tool calls unless explicitly allowed | `BackgroundToolRuntimeContractTest.continuationRunNoticesRestrictsAndFinishes` |
| R-032 | A nonterminal background record without a live job is host loss: REPLAY_SAFE records return to QUEUED and resume only on `resumeBackground`; others settle as interrupted, and a stored STARTED record answers without re-executing | `BackgroundToolRuntimeContractTest.restartRequeuesReplaySafeWorkForResume`, `restartInterruptsFailClosedWork`, `resumeWithStartedJournalAndStoredRecordReusesTheReceipt` |
| R-033 | Runtime notices project in the adapter's chronological user-input envelope on all four request builders, never as SYSTEM or fabricated assistant output | `RuntimeNoticeChatCompletionsWireContractTest`, `RuntimeNoticeResponsesWireContractTest` (OpenAI), `RuntimeNoticeWireContractTest` (Anthropic and Gemini) |
| R-034 | A failed or interrupted Run cancels and releases every admitted-but-not-handed-off execution; no orphaned job blocks re-admission on resume | `BackgroundToolRuntimeContractTest.runTimeoutDuringHandoffWaitReleasesTheAdmission`, `interruptDuringHandoffWaitReleasesAndResumeReAdmits`, `storageFailureDuringHandoffReleasesTheAdmission` |
| R-035 | A `lateFinalize` failure still settles the record TERMINAL ERROR and frees the admission; a business `isError` result settles ERROR and stays readable | `BackgroundToolRuntimeContractTest.lateFinalizationFailureSettlesTerminalError`, `errorResultSettlesBackgroundExecutionAsFailed` |
| R-036 | The four control names are reserved only while a request enables background execution, and Chatbot hides control traffic by the runtime result marker — a feature-off business Tool with the same name stays fully visible | `BackgroundToolRuntimeContractTest.reservedControlNamesRejectTheRequest`, `ChatbotBackgroundContractTest.featureOffBusinessToolNamedLikeAControlStaysVisible` |
| R-037 | A BUSY-rejected start never runs the regeneration fence; Session registration failure releases the admitted operation and slot | `BackgroundToolRuntimeContractTest.busyStartLeavesBackgroundRecordsUntouched`, `registerBackgroundFailureReleasesTheSessionOperation` |

## Chatbot, storage, and credentials

| ID | Invariant | Nearest verification boundary |
|---|---|---|
| S-001 | Chatbot snapshots project the canonical managed-session state and terminal state matches persistence | Managed-session and Chatbot contracts |
| S-002 | Session and checkpoint codecs accept the strict schema-v8 envelope and migrate the supported schema-v6 and schema-v7 envelopes, including run identity, exact resume cursor, interruption metadata, context state, Tool journal, typed Tool content, Tool origin, reasoning preference, and model output limits | Serialization fixtures |
| S-003 | A corrupt Room row is isolated and produces a content-free report | Room JVM, Android, and iOS contracts |
| S-004 | Store handles and facade close operations are idempotent; closed resources reject further use | Ownership contracts |
| S-005 | Android credentials use Keystore AES-GCM and no-backup ciphertext | Android host and device fixture |
| S-006 | iOS credentials use device-only Keychain items | iOS Simulator consumer |
| S-007 | JVM credentials are explicitly supplied by the host | JVM facade and sample |
| S-008 | IndexedDB stores strict envelopes and no Gateway or vendor credential | JS/Wasm browser contracts |
| S-009 | Session Provider profile/model selection drives requests, history, persistence, switching, and resume; profile Provider identity must match the model, and active generation rejects switching without cancellation | Chatbot facade and browser contracts |
| S-010 | Same-ID leases share one process-local runtime; releasing a lease never stops active work, while delete, clear, and root close fence old leases; committed destructive invalidation survives persistence failure and is reported as typed scope metadata | Managed-session and Chatbot destructive-failure contracts |
| S-011 | Envelope schema is classified before current-payload decoding; schema 6 is the migration baseline, every later revision requires a contiguous adjacent migration, and incompatible records are surfaced without filtering or rewriting their stored bytes | Core migration registry, Room integration, and browser storage contracts |
| S-012 | Chatbot Tool activities follow the active execution's journal: a call is `PENDING` until execution is admitted, `RUNNING` once started, and terminal as soon as it completes, while canonical Tool result messages always take precedence and older turns are never rewritten | Chatbot Tool journal contracts |
| S-013 | The optional catalog and its storage adapters depend on Core contracts, never Runtime, Chatbot, Providers or host UI; Core/Runtime do not depend on the catalog | `verifySessionCatalogLayering` |
| S-014 | Canonical persistence, initial organization, prepared activity order and derived Room indexes commit or roll back together; ordinary pages read no canonical payloads | `JvmRoomSessionCatalogTest`, `JvmRoomCatalogPagingTest`, `ChatbotCatalogPreparationIntegrationTest` |
| S-015 | Bounded maintenance retains source bytes and authority, resumes from durable progress, compares canonical/checkpoint versions, and rejects stale generations; failures remain explicit partial coverage | `SessionCatalogContractTest`, `JvmRoomCatalogMaintenanceTest` |
| S-016 | Recovery discovery reads lightweight facts without restoring or executing; both snapshot and independent background writes update acknowledgement, and regeneration may revoke it | `JvmRoomRecoveryIndexTest` |
| S-017 | Organization import binds only existing legacy incarnations; typed batch writes and receipts are atomic, completed sources never reimport, and clear invalidates unfinished jobs | `SessionCatalogMigrationContractTest`, `JvmRoomCatalogDataMigrationTest`, `WebCatalogDataMigrationBrowserTest` |
| S-018 | Attachment-name patches compare incarnation, rowVersion and checkpoint; original envelopes and their references survive normal commits and rebuild, and URI pages have bounded continuation | `SessionCatalogMigrationContractTest`, `JvmRoomCatalogDataMigrationTest`, `WebCatalogDataMigrationBrowserTest` |
| S-019 | Independent background sources replace only their own references; bounded backfill retains unknown bytes, source coverage prevents unsafe completeness, and source writes/references roll back together | `JvmRoomAttachmentReferenceIndexTest` |
| S-020 | Attachment-name scan receipts resume bounded physical cursors across reopen, survive catalog rebuild, and reject stale lifecycle/attempt/incarnation/version writes; managed skips allow later versions, unreadable keys remain untouched, and completion atomically verifies the tail | `SessionCatalogMigrationContractTest`, `JvmRoomCatalogDataMigrationTest`, `WebCatalogDataMigrationBrowserTest` |

## Gateway and Web

| ID | Invariant | Nearest verification boundary |
|---|---|---|
| W-001 | Gateway requests cannot carry vendor credentials, upstream endpoints, or arbitrary Provider headers | Gateway Provider negative contracts |
| W-002 | Gateway `exact-v3` validates version, owner, tenant, request, session, stream, idempotency identity, model-directed Tool attachment references, and reasoning intent | Protocol and server contracts |
| W-003 | SSE sequence is continuous, replay is bounded, disconnect and Runtime resume reattach by stable invocation identity, and terminal streams are immutable | Server, Provider, and browser E2E |
| W-004 | Client cancellation performs best-effort remote cancellation while preserving local cancellation | Real-HTTP JS/Wasm sample |
| W-005 | Attachments use pre-uploaded, re-authorized references | Gateway attachment contracts |
| W-006 | Cookie/bearer authentication, CSRF, quota, and audit execute through injected server ports | Gateway server security contracts |
| W-007 | A Provider context-limit failure remains typed across Gateway server, exact protocol, browser Provider, Runtime, and Chatbot facade boundaries | Gateway server and Provider contracts |
| W-008 | Direct Kotlin browser adapters use per-request credentials, preserve incremental SSE, and redact authentication failures | `WebDirectProviderE2eTest` |

## Distribution and release

| ID | Invariant | Nearest verification boundary |
|---|---|---|
| D-001 | 18 logical SDK modules generate 108 build-local Maven coordinates; only `magrathea-build-info` binaries embed the SDK version | Distribution verifier |
| D-002 | An isolated consumer resolves all 15 mobile KMP modules and links the graph into device and Simulator frameworks | Published-consumer Apple gate |
| D-003 | Public JVM-bearing ABI and serialization fixtures are release gates | API/schema verifier |
| D-004 | Isolated consumers resolve published JVM, Android, iOS, JS, and Wasm variants | Published-consumer gates |
| D-005 | Remote Maven publication requires in-memory PGP signing, publication-isolated signature outputs, and immutable coordinates | Publisher and rollback contracts |
| D-006 | The production SBOM has the exact internal-module set, recognized licenses, and no test dependencies | Supply-chain mutation gate |
| D-007 | The release bundle contains Maven, Web, release notes/key, SBOM/license, and SHA-256 artifacts | Release-bundle verifier |
| D-008 | A reviewed Release PR merge authorizes publication after complete CI of the same file tree; the receipt binds tested and released commits to a CI run/attempt, and the tag and attested Candidate remain immutable across retries | Tag, Candidate, and workflow contracts |
| D-009 | Remote publication uses the candidate's signed, manifest-bound bytes; reruns reject mismatches and fill only absent files | Exact-publication contract |
| D-010 | Every remote coordinate and an isolated JVM/Android consumer are verified before the GitHub Release | Remote-resolution contract |

## Repository gates

| Command | Coverage |
|---|---|
| `./gradlew verifySdkQuick` | Core, Provider, Runtime, Chatbot, ABI, Android host, and focused JS/Wasm contracts |
| `./gradlew verifySdkLinux` | JVM/Android graph, published consumers, samples, and Maven distribution |
| `./gradlew verifySdkApple` | Published Apple graph linkage and Simulator composition tests |
| `./gradlew verifySdkWeb` | JS/Wasm tests, Gateway real HTTP, TypeScript, and browser engines |
| `./gradlew clean verifySdkRelease` | Complete clean release verification graph and bundle |
| `./gradlew clean prepareSdkRelease` | Signed evidence assembly after the release file tree passed CI |
| `./gradlew verifyAndroidDevice` | Keystore/no-backup, Room process/corruption, HTTP/cancel, and device baseline |
| `make verify-mcp-conformance` | Official MCP client initialize and Tool-call scenarios over real loopback Streamable HTTP |

Remote credentials, physical devices, deployed infrastructure, and publication permissions are
always explicit external inputs; normal deterministic gates do not contact a paid Provider.
