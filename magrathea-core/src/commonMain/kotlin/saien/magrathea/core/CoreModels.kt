@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package saien.magrathea.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

@Serializable
data class AgentSessionId(val value: String) {
    companion object {
        fun create(): AgentSessionId = create(SystemIdGenerator)

        fun create(idGenerator: IdGenerator): AgentSessionId = AgentSessionId(idGenerator.nextId())
    }
}

/** Stable identity for one logical run within a longer-lived Agent session. */
@Serializable
data class AgentRunId(val value: String) {
    init {
        require(value.isNotBlank()) { "Agent run ID must not be blank" }
    }

    companion object {
        fun create(): AgentRunId = create(SystemIdGenerator)

        fun create(idGenerator: IdGenerator): AgentRunId = AgentRunId(idGenerator.nextId())
    }
}

@Serializable
enum class ToolExecutionMode {
    SEQUENTIAL,
    PARALLEL,
}

/** Non-secret lookup identity resolved by a host-owned [CredentialProvider]. */
@Serializable
data class CredentialRef(
    val provider: String,
    val profile: String = "default",
) {
    init {
        require(provider.isNotBlank()) { "Credential provider must not be blank" }
        require(profile.isNotBlank()) { "Credential profile must not be blank" }
    }
}

/**
 * Transient Provider authentication material returned by a host-owned [CredentialProvider].
 *
 * Instances are never serializable and their string representation is always redacted.
 */
class ProviderCredential(
    val value: String,
    val endpoint: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    init {
        require(value.isNotBlank()) { "Provider credential must not be blank" }
    }

    override fun toString(): String = "ProviderCredential(<redacted>)"
}

/**
 * Non-secret Provider configuration persisted with an Agent request.
 *
 * Credential values are resolved separately through [CredentialRef]. Custom endpoint and header
 * values are runtime-only and are deliberately omitted from [toString].
 */
@Serializable
data class ProviderConfig(
    @Transient
    val endpoint: String? = null,
    val temperature: Double? = null,
    val maxTokens: Int? = null,
    @Transient
    val headers: Map<String, String> = emptyMap(),
    val options: ProviderOptions? = null,
    val credentialRef: CredentialRef? = null,
    val timeouts: ProviderTimeoutConfig = ProviderTimeoutConfig(),
) {
    override fun toString(): String =
        "ProviderConfig(" +
            "endpoint=${if (endpoint == null) "default" else "<custom>"}, " +
            "temperature=$temperature, " +
            "maxTokens=$maxTokens, " +
            "headerNames=${headers.keys.sorted()}, " +
            "optionsFamily=${options?.family}, " +
            "credentialRef=$credentialRef, " +
            "timeouts=$timeouts" +
            ")"
}

/** Deadlines for one Provider invocation, including streamed responses. */
@Serializable
data class ProviderTimeoutConfig(
    val connectTimeoutMillis: Long = 15_000,
    val firstEventTimeoutMillis: Long = 120_000,
    val streamIdleTimeoutMillis: Long = 90_000,
    val callTimeoutMillis: Long = 600_000,
) {
    init {
        require(connectTimeoutMillis > 0) { "connectTimeoutMillis must be greater than zero" }
        require(firstEventTimeoutMillis > 0) { "firstEventTimeoutMillis must be greater than zero" }
        require(streamIdleTimeoutMillis > 0) { "streamIdleTimeoutMillis must be greater than zero" }
        require(callTimeoutMillis > 0) { "callTimeoutMillis must be greater than zero" }
        require(connectTimeoutMillis <= callTimeoutMillis) {
            "connectTimeoutMillis must not exceed callTimeoutMillis"
        }
        require(firstEventTimeoutMillis <= callTimeoutMillis) {
            "firstEventTimeoutMillis must not exceed callTimeoutMillis"
        }
        require(streamIdleTimeoutMillis <= callTimeoutMillis) {
            "streamIdleTimeoutMillis must not exceed callTimeoutMillis"
        }
    }
}

@Serializable
data class ProviderOptions(
    val family: String,
    val values: JsonObject = buildJsonObject { },
) {
    init {
        require(family.isNotBlank()) { "Provider options family must not be blank" }
        val sensitiveKey = values.findSensitiveOptionKey()
        require(sensitiveKey == null) {
            "Provider options must not contain credential-like key '${sensitiveKey.orEmpty()}'"
        }
    }
}

private fun JsonElement.findSensitiveOptionKey(): String? {
    return when (this) {
        is JsonObject -> entries.firstNotNullOfOrNull { (key, value) ->
            key.takeIf(::isSensitiveProviderOptionKey) ?: value.findSensitiveOptionKey()
        }
        is JsonArray -> firstNotNullOfOrNull(JsonElement::findSensitiveOptionKey)
        else -> null
    }
}

private fun isSensitiveProviderOptionKey(key: String): Boolean {
    val normalized = key.lowercase().filter { it.isLetterOrDigit() }
    return normalized in setOf("authorization", "credential", "credentials", "headers") ||
        normalized.endsWith("apikey") ||
        normalized.endsWith("password") ||
        normalized.endsWith("secret") ||
        normalized.endsWith("token")
}

@Serializable
data class RuntimeConfig(
    val maxTurns: Int = 8,
    val contextManagement: ContextManagementConfig = ContextManagementConfig(),
    val maxProviderRetries: Int = 2,
    val maxToolResultChars: Int = 1_048_576,
    val maxToolResultContentItems: Int = 32,
    val maxInlineToolResultBytes: Int = 20 * 1_024 * 1_024,
    val maxInlineAttachmentBytes: Int = 20 * 1_024 * 1_024,
    val toolExecutionMode: ToolExecutionMode = ToolExecutionMode.PARALLEL,
    val defaultToolTimeoutMillis: Long = 120_000,
    val runTimeoutMillis: Long = 1_800_000,
    /** Session-owned background execution configuration; null keeps every Tool blocking. */
    val background: BackgroundExecutionConfig? = null,
) {
    init {
        require(maxTurns > 0) { "maxTurns must be greater than zero" }
        require(maxProviderRetries >= 0) { "maxProviderRetries must not be negative" }
        require(maxToolResultChars > 0) { "maxToolResultChars must be greater than zero" }
        require(maxToolResultContentItems > 0) {
            "maxToolResultContentItems must be greater than zero"
        }
        require(maxInlineToolResultBytes > 0) {
            "maxInlineToolResultBytes must be greater than zero"
        }
        require(maxInlineAttachmentBytes > 0) { "maxInlineAttachmentBytes must be greater than zero" }
        require(defaultToolTimeoutMillis > 0) { "defaultToolTimeoutMillis must be greater than zero" }
        require(runTimeoutMillis > 0) { "runTimeoutMillis must be greater than zero" }
    }

    /** Retains the constructor and default-argument signature published before background Tools. */
    constructor(
        maxTurns: Int = 8,
        contextManagement: ContextManagementConfig = ContextManagementConfig(),
        maxProviderRetries: Int = 2,
        maxToolResultChars: Int = 1_048_576,
        maxToolResultContentItems: Int = 32,
        maxInlineToolResultBytes: Int = 20 * 1_024 * 1_024,
        maxInlineAttachmentBytes: Int = 20 * 1_024 * 1_024,
        toolExecutionMode: ToolExecutionMode = ToolExecutionMode.PARALLEL,
        defaultToolTimeoutMillis: Long = 120_000,
        runTimeoutMillis: Long = 1_800_000,
    ) : this(
        maxTurns,
        contextManagement,
        maxProviderRetries,
        maxToolResultChars,
        maxToolResultContentItems,
        maxInlineToolResultBytes,
        maxInlineAttachmentBytes,
        toolExecutionMode,
        defaultToolTimeoutMillis,
        runTimeoutMillis,
        background = null,
    )

    /** Retains the published copy/default-copy signatures while preserving background Tools. */
    fun copy(
        maxTurns: Int = this.maxTurns,
        contextManagement: ContextManagementConfig = this.contextManagement,
        maxProviderRetries: Int = this.maxProviderRetries,
        maxToolResultChars: Int = this.maxToolResultChars,
        maxToolResultContentItems: Int = this.maxToolResultContentItems,
        maxInlineToolResultBytes: Int = this.maxInlineToolResultBytes,
        maxInlineAttachmentBytes: Int = this.maxInlineAttachmentBytes,
        toolExecutionMode: ToolExecutionMode = this.toolExecutionMode,
        defaultToolTimeoutMillis: Long = this.defaultToolTimeoutMillis,
        runTimeoutMillis: Long = this.runTimeoutMillis,
    ): RuntimeConfig = RuntimeConfig(
        maxTurns,
        contextManagement,
        maxProviderRetries,
        maxToolResultChars,
        maxToolResultContentItems,
        maxInlineToolResultBytes,
        maxInlineAttachmentBytes,
        toolExecutionMode,
        defaultToolTimeoutMillis,
        runTimeoutMillis,
        background,
    )
}

/**
 * Token-budgeted context management for long-running sessions.
 *
 * [contextWindowTokensOverride] is useful for compatible or dynamically discovered models whose
 * context window is not present in [ModelDescriptor]. Automatic compaction is skipped when both
 * values are unknown; an actual Provider context-limit response can still force one recovery
 * attempt.
 */
@Serializable
data class ContextManagementConfig(
    val enabled: Boolean = true,
    val reserveTokens: Long = 16_384,
    val keepRecentTokens: Long = 20_000,
    val summaryMaxTokens: Int = 4_096,
    val charsPerTokenEstimate: Int = 4,
    val toolResultSummaryMaxChars: Int = 2_000,
    val contextWindowTokensOverride: Long? = null,
    val overflowRetryLimit: Int = 1,
    /** Bounds and clears Tool results in the Provider projection before semantic compaction. */
    val toolResults: ToolResultContextConfig = ToolResultContextConfig(),
    /** Unit counted by the portable estimator; [charsPerTokenEstimate] is the units per token. */
    val estimationUnit: ContextEstimationUnit = ContextEstimationUnit.UTF8_BYTES,
) {
    init {
        require(reserveTokens > 0) { "reserveTokens must be greater than zero" }
        require(keepRecentTokens > 0) { "keepRecentTokens must be greater than zero" }
        require(summaryMaxTokens > 0) { "summaryMaxTokens must be greater than zero" }
        require(charsPerTokenEstimate > 0) { "charsPerTokenEstimate must be greater than zero" }
        require(toolResultSummaryMaxChars > 0) {
            "toolResultSummaryMaxChars must be greater than zero"
        }
        require(contextWindowTokensOverride == null || contextWindowTokensOverride > reserveTokens) {
            "contextWindowTokensOverride must exceed reserveTokens"
        }
        require(overflowRetryLimit >= 0) { "overflowRetryLimit must not be negative" }
    }

    /** Retains the constructor and default-argument signature published before Tool-result stages. */
    constructor(
        enabled: Boolean = true,
        reserveTokens: Long = 16_384,
        keepRecentTokens: Long = 20_000,
        summaryMaxTokens: Int = 4_096,
        charsPerTokenEstimate: Int = 4,
        toolResultSummaryMaxChars: Int = 2_000,
        contextWindowTokensOverride: Long? = null,
        overflowRetryLimit: Int = 1,
    ) : this(
        enabled,
        reserveTokens,
        keepRecentTokens,
        summaryMaxTokens,
        charsPerTokenEstimate,
        toolResultSummaryMaxChars,
        contextWindowTokensOverride,
        overflowRetryLimit,
        toolResults = ToolResultContextConfig(),
        estimationUnit = ContextEstimationUnit.UTF8_BYTES,
    )

    /** Retains the published copy/default-copy signatures while preserving the Tool-result stages. */
    fun copy(
        enabled: Boolean = this.enabled,
        reserveTokens: Long = this.reserveTokens,
        keepRecentTokens: Long = this.keepRecentTokens,
        summaryMaxTokens: Int = this.summaryMaxTokens,
        charsPerTokenEstimate: Int = this.charsPerTokenEstimate,
        toolResultSummaryMaxChars: Int = this.toolResultSummaryMaxChars,
        contextWindowTokensOverride: Long? = this.contextWindowTokensOverride,
        overflowRetryLimit: Int = this.overflowRetryLimit,
    ): ContextManagementConfig = ContextManagementConfig(
        enabled,
        reserveTokens,
        keepRecentTokens,
        summaryMaxTokens,
        charsPerTokenEstimate,
        toolResultSummaryMaxChars,
        contextWindowTokensOverride,
        overflowRetryLimit,
        toolResults = toolResults,
        estimationUnit = estimationUnit,
    )
}

/** Text unit counted by the portable token estimator. */
@Serializable
enum class ContextEstimationUnit {
    /** UTF-16 code units; undercounts CJK text. Retained for requests persisted before schema 8. */
    UTF16_CHARS,

    /** UTF-8 bytes, which approximates tokens for CJK and Latin text alike. */
    UTF8_BYTES,
}

/**
 * Token threshold relative to the resolved Provider input limit, optionally capped.
 *
 * It resolves to the smaller of [inputPercent] of the input limit and [maxTokens]. With an unknown
 * input limit it resolves to [maxTokens], or to nothing when no cap is set.
 */
@Serializable
data class ContextTokenThreshold(
    val inputPercent: Int? = null,
    val maxTokens: Long? = null,
) {
    init {
        require(inputPercent != null || maxTokens != null) {
            "A context threshold requires an input percentage or a maximum"
        }
        require(inputPercent == null || inputPercent in 1..100) {
            "Context threshold percentage must be between 1 and 100"
        }
        require(maxTokens == null || maxTokens > 0) { "Context threshold maximum must be positive" }
    }

    fun resolve(inputLimitTokens: Long?): Long? {
        val relative = if (inputLimitTokens != null && inputPercent != null) {
            (inputLimitTokens * inputPercent / 100).coerceAtLeast(1)
        } else {
            null
        }
        return listOfNotNull(relative, maxTokens).minOrNull()
    }
}

/**
 * Tool-result stages of the Provider projection. A null [budget] or [clearing] disables that stage.
 * Authoritative history is never changed by either stage.
 */
@Serializable
data class ToolResultContextConfig(
    /** Maximum model-visible size of one Tool result. */
    val budget: ContextTokenThreshold? = ContextTokenThreshold(inputPercent = 20, maxTokens = 12_000),
    val clearing: ToolResultClearingConfig? = ToolResultClearingConfig(),
    /** A Tool-supplied stub longer than this is ignored in favor of the generic stub. */
    val maxStubChars: Int = 2_000,
) {
    init {
        require(maxStubChars > 0) { "maxStubChars must be greater than zero" }
    }

    companion object {
        /** Projects every Tool result unchanged. */
        val DISABLED: ToolResultContextConfig = ToolResultContextConfig(budget = null, clearing = null)
    }
}

/** When and how stale Tool results are replaced by stubs in the Provider projection. */
@Serializable
data class ToolResultClearingConfig(
    /** Projected input size that triggers a clearing pass. */
    val trigger: ContextTokenThreshold = ContextTokenThreshold(inputPercent = 50, maxTokens = 100_000),
    /** Most recent clearable results that always stay intact. */
    val keepRecentResults: Int = 3,
    /** A pass that frees less than this is skipped, so each cache restart is worthwhile. */
    val clearAtLeast: ContextTokenThreshold = ContextTokenThreshold(inputPercent = 10, maxTokens = 10_000),
    /** Clears after this much inactivity, when the Provider prompt cache is likely cold. */
    val idleAfterMillis: Long? = null,
    /** Keeps every result of the current run intact, preserving in-flight reasoning continuity. */
    val protectActiveRun: Boolean = true,
) {
    init {
        require(keepRecentResults >= 0) { "keepRecentResults must not be negative" }
        require(idleAfterMillis == null || idleAfterMillis > 0) { "idleAfterMillis must be positive" }
    }
}

/** Provider and Runtime configuration applied to one Agent request. */
@Serializable
data class AgentEngineConfig(
    val provider: ProviderConfig = ProviderConfig(),
    val runtime: RuntimeConfig = RuntimeConfig(),
)

/** Complete input for a new Agent run. Credential values are resolved separately at call time. */
@Serializable
data class AgentRequest(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val sessionId: AgentSessionId = AgentSessionId.create(),
    val systemPrompt: String = "",
    val messages: List<AgentMessage>,
    val model: ModelDescriptor,
    val reasoningPreference: ReasoningPreference = ReasoningPreference.Auto,
    val tools: List<ToolDefinition> = emptyList(),
    val metadata: JsonObject = buildJsonObject { },
    val engine: AgentEngineConfig = AgentEngineConfig(),
    /** Why this Run exists; null is user input. */
    val activation: RunActivation? = null,
) {
    init {
        model.requireSupports(reasoningPreference)
    }

    /** Retains the constructor and default-argument signature published before Run activations. */
    constructor(
        sessionId: AgentSessionId = AgentSessionId.create(),
        systemPrompt: String = "",
        messages: List<AgentMessage>,
        model: ModelDescriptor,
        reasoningPreference: ReasoningPreference = ReasoningPreference.Auto,
        tools: List<ToolDefinition> = emptyList(),
        metadata: JsonObject = buildJsonObject { },
        engine: AgentEngineConfig = AgentEngineConfig(),
    ) : this(
        sessionId,
        systemPrompt,
        messages,
        model,
        reasoningPreference,
        tools,
        metadata,
        engine,
        activation = null,
    )

    /** Retains the published copy/default-copy signatures while preserving the Run activation. */
    fun copy(
        sessionId: AgentSessionId = this.sessionId,
        systemPrompt: String = this.systemPrompt,
        messages: List<AgentMessage> = this.messages,
        model: ModelDescriptor = this.model,
        reasoningPreference: ReasoningPreference = this.reasoningPreference,
        tools: List<ToolDefinition> = this.tools,
        metadata: JsonObject = this.metadata,
        engine: AgentEngineConfig = this.engine,
    ): AgentRequest = AgentRequest(
        sessionId,
        systemPrompt,
        messages,
        model,
        reasoningPreference,
        tools,
        metadata,
        engine,
        activation,
    )
}

/** Input modalities accepted by a concrete model, independently from its Provider wire protocol. */
@Serializable
enum class ModelInputModality {
    TEXT,
    IMAGE,
    AUDIO,
    VIDEO,
    DOCUMENT,
}

/** Provider-neutral reasoning effort selected by a host or product. */
@Serializable
enum class ReasoningEffort {
    @SerialName("minimal")
    MINIMAL,

    @SerialName("low")
    LOW,

    @SerialName("medium")
    MEDIUM,

    @SerialName("high")
    HIGH,

    @SerialName("xhigh")
    XHIGH,

    @SerialName("max")
    MAX,
}

/** Provider-neutral reasoning intent for one Agent request. */
@Serializable
sealed interface ReasoningPreference {
    /** Leave reasoning behavior entirely to the selected model and Provider. */
    @Serializable
    @SerialName("auto")
    data object Auto : ReasoningPreference

    /** Explicitly disable reasoning when the selected model declares that capability. */
    @Serializable
    @SerialName("disabled")
    data object Disabled : ReasoningPreference

    /** Request one supported semantic effort level. */
    @Serializable
    @SerialName("effort")
    data class Effort(val level: ReasoningEffort) : ReasoningPreference
}

/** Provider-neutral reasoning controls supported by one model. */
@Serializable
data class ReasoningCapabilities(
    val supportedEfforts: Set<ReasoningEffort> = emptySet(),
    val supportsDisabled: Boolean = false,
) {
    fun supports(preference: ReasoningPreference): Boolean = when (preference) {
        ReasoningPreference.Auto -> true
        ReasoningPreference.Disabled -> supportsDisabled
        is ReasoningPreference.Effort -> preference.level in supportedEfforts
    }
}

/** Provider and model capability identity used for routing and request validation. */
@Serializable
data class ModelDescriptor(
    val provider: String,
    val model: String,
    val displayName: String = model,
    val supportsToolCalls: Boolean = true,
    val reasoningCapabilities: ReasoningCapabilities? = null,
    val supportsStreaming: Boolean = false,
    val contextWindowTokens: Long? = null,
    val inputModalities: Set<ModelInputModality> = setOf(ModelInputModality.TEXT),
    /** Catalog-declared output capability/default; a request may replace stale or unknown metadata. */
    val maxOutputTokens: Int? = null,
) {
    val supportsReasoning: Boolean
        get() = reasoningCapabilities != null

    init {
        require(inputModalities.isNotEmpty()) { "Model input modalities must not be empty" }
        require(maxOutputTokens == null || maxOutputTokens > 0) {
            "Model maximum output tokens must be positive"
        }
    }
}

/** Fails before execution when a request contradicts the selected model capability declaration. */
fun ModelDescriptor.requireSupports(preference: ReasoningPreference) {
    if (preference == ReasoningPreference.Auto) return
    val capabilities = reasoningCapabilities
        ?: throw IllegalArgumentException("Model $model does not declare configurable reasoning")
    require(capabilities.supports(preference)) {
        when (preference) {
            ReasoningPreference.Auto -> error("Auto reasoning is always supported")
            ReasoningPreference.Disabled -> "Model $model does not support disabling reasoning"
            is ReasoningPreference.Effort ->
                "Model $model does not support reasoning effort ${preference.level}"
        }
    }
}

@Serializable
data class AgentCheckpoint(
    val sessionId: AgentSessionId,
    val runId: AgentRunId,
    val cursor: AgentResumeCursor,
    val state: AgentStateSnapshot,
    val toolExecutions: List<ToolExecutionRecord> = emptyList(),
) {
    val turn: Int
        get() = cursor.turn

    init {
        require(state.turn == cursor.turn) {
            "Checkpoint state turn must match its resume cursor"
        }
        require(toolExecutions.map(ToolExecutionRecord::executionId).distinct().size == toolExecutions.size) {
            "Checkpoint Tool execution IDs must be unique"
        }
        require(
            toolExecutions
                .map { Triple(it.toolCallId, it.toolName, it.callOrdinal) }
                .distinct()
                .size == toolExecutions.size,
        ) {
            "Checkpoint Tool execution identities must be unique"
        }
    }
}

/** Exact durable boundary from which a logical run can be recovered. */
@Serializable
data class AgentResumeCursor(
    val turn: Int,
    val phase: AgentResumePhase,
    val provider: AgentProviderInvocationCursor = AgentProviderInvocationCursor(),
) {
    init {
        require(turn >= 0) { "Resume cursor turn must not be negative" }
        require(provider.pending == null || phase == AgentResumePhase.MODEL_PENDING) {
            "A pending Provider invocation requires the MODEL_PENDING phase"
        }
    }
}

/** Durable allocation state for physical Provider invocations in one logical Agent run. */
@Serializable
data class AgentProviderInvocationCursor(
    /** The next physical-attempt ordinal that has not yet been allocated. */
    val nextPhysicalAttempt: Int = 0,
    val pending: AgentPendingProviderInvocation? = null,
) {
    init {
        require(nextPhysicalAttempt >= 0) { "Next physical Provider attempt must not be negative" }
        require(pending == null || nextPhysicalAttempt > 0) {
            "A pending Provider invocation requires an allocated physical attempt"
        }
    }
}

enum class ProviderRequestPurpose {
    MODEL,
    CONTEXT_SUMMARY,
}

/** Durable identity for one claimed Provider invocation. */
@Serializable
data class AgentPendingProviderInvocation(
    val requestId: String,
    val purpose: ProviderRequestPurpose,
    val inputIdentity: String,
) {
    init {
        require(requestId.isNotBlank()) { "Pending Provider request ID must not be blank" }
        require(inputIdentity.isNotBlank()) { "Pending Provider input identity must not be blank" }
    }
}

@Serializable
enum class AgentResumePhase {
    TURN_PREPARING,
    MODEL_PENDING,
    TOOLS_PENDING,
    TURN_COMMITTED,
}

@Serializable
enum class ToolExecutionState {
    PENDING,
    STARTED,
    COMPLETED,
}

/**
 * Durable evidence for one Tool execution. A persisted `STARTED` record has an unknown outcome
 * after process death and is replayed only when the registered executor explicitly permits it.
 */
@Serializable
data class ToolExecutionRecord(
    val executionId: String,
    val toolCallId: String,
    val toolName: String,
    val callOrdinal: Int,
    val state: ToolExecutionState,
    val result: ToolExecutionResult? = null,
) {
    init {
        require(executionId.isNotBlank()) { "Tool execution ID must not be blank" }
        require(callOrdinal > 0) { "Tool call ordinal must be positive" }
        require((state == ToolExecutionState.COMPLETED) == (result != null)) {
            "Completed Tool executions require a result and incomplete executions must not carry one"
        }
        require(result == null || (result.toolCallId == toolCallId && result.toolName == toolName)) {
            "Tool execution result identity must match its journal record"
        }
    }
}

/**
 * Authoritative state persisted for one logical Agent run.
 *
 * Conversation history is never replaced by the compacted Provider projection. [toolCallCounts]
 * preserves run-level execution budgets across checkpoints and resume.
 */
@Serializable
data class AgentStateSnapshot(
    val messages: List<AgentMessage>,
    val pendingToolCalls: List<ToolCallPart> = emptyList(),
    /** Finalized Tool calls attempted in the current logical Agent run, keyed by Tool name. */
    val toolCallCounts: Map<String, Int> = emptyMap(),
    val metadata: JsonObject = buildJsonObject { },
    val turn: Int = 0,
    val status: AgentStatus = AgentStatus.IDLE,
    /** Transient pre-output retries actually started by RetryPolicy in this logical Agent run. */
    val retryCount: Int = 0,
    val stopReason: StopReason? = null,
    val usage: TokenUsage = TokenUsage(),
    val latestRequestUsage: TokenUsage = TokenUsage(),
    val contextManagement: ContextManagementState = ContextManagementState(),
    /** Cumulative foreground Tool handoff wait spent in this logical Run. */
    val foregroundToolWaitMillis: Long = 0,
    /** Cumulative explicit-wait allowance spent in this logical Run. */
    val explicitWaitMillis: Long = 0,
) {
    init {
        require(retryCount >= 0) { "Retry count must not be negative" }
        require(foregroundToolWaitMillis >= 0) { "Foreground Tool wait must not be negative" }
        require(explicitWaitMillis >= 0) { "Explicit wait must not be negative" }
    }

    /** Retains the constructor and default-argument signature published before background Tools. */
    constructor(
        messages: List<AgentMessage>,
        pendingToolCalls: List<ToolCallPart> = emptyList(),
        toolCallCounts: Map<String, Int> = emptyMap(),
        metadata: JsonObject = buildJsonObject { },
        turn: Int = 0,
        status: AgentStatus = AgentStatus.IDLE,
        retryCount: Int = 0,
        stopReason: StopReason? = null,
        usage: TokenUsage = TokenUsage(),
        latestRequestUsage: TokenUsage = TokenUsage(),
        contextManagement: ContextManagementState = ContextManagementState(),
    ) : this(
        messages,
        pendingToolCalls,
        toolCallCounts,
        metadata,
        turn,
        status,
        retryCount,
        stopReason,
        usage,
        latestRequestUsage,
        contextManagement,
        foregroundToolWaitMillis = 0,
        explicitWaitMillis = 0,
    )

    /** Retains the published copy/default-copy signatures while preserving the wait counters. */
    fun copy(
        messages: List<AgentMessage> = this.messages,
        pendingToolCalls: List<ToolCallPart> = this.pendingToolCalls,
        toolCallCounts: Map<String, Int> = this.toolCallCounts,
        metadata: JsonObject = this.metadata,
        turn: Int = this.turn,
        status: AgentStatus = this.status,
        retryCount: Int = this.retryCount,
        stopReason: StopReason? = this.stopReason,
        usage: TokenUsage = this.usage,
        latestRequestUsage: TokenUsage = this.latestRequestUsage,
        contextManagement: ContextManagementState = this.contextManagement,
    ): AgentStateSnapshot = AgentStateSnapshot(
        messages,
        pendingToolCalls,
        toolCallCounts,
        metadata,
        turn,
        status,
        retryCount,
        stopReason,
        usage,
        latestRequestUsage,
        contextManagement,
        foregroundToolWaitMillis,
        explicitWaitMillis,
    )
}

/** Persistent Provider-context projection state; authoritative conversation messages remain intact. */
@Serializable
data class ContextManagementState(
    val compaction: ContextCompaction? = null,
    val usageObservation: ContextUsageObservation? = null,
    val toolResultClearing: ToolResultClearing? = null,
) {
    /** Retains the constructor and default-argument signature published before clearing. */
    constructor(
        compaction: ContextCompaction? = null,
        usageObservation: ContextUsageObservation? = null,
    ) : this(compaction, usageObservation, toolResultClearing = null)

    /** Retains the published copy/default-copy signatures while preserving the clearing state. */
    fun copy(
        compaction: ContextCompaction? = this.compaction,
        usageObservation: ContextUsageObservation? = this.usageObservation,
    ): ContextManagementState = ContextManagementState(compaction, usageObservation, toolResultClearing)
}

/** Why a Tool-result clearing pass ran. */
@Serializable
enum class ToolResultClearingTrigger {
    PRESSURE,
    IDLE,
    OVERFLOW_RECOVERY,
}

/**
 * Monotonic Tool-result clearing watermark. Every eligible result in messages up to and including
 * [clearedThroughMessageId] is replaced by its stub in the Provider projection. [sourcePrefixDigest]
 * invalidates the watermark when that message prefix is edited or regenerated.
 */
@Serializable
data class ToolResultClearing(
    val clearedThroughMessageId: String,
    val sourcePrefixDigest: String,
    val generation: Long,
    val clearedResults: Int,
    val freedTokens: Long,
    val trigger: ToolResultClearingTrigger,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val createdAtEpochMs: Long = SystemEpochClock.nowEpochMs(),
) {
    init {
        require(clearedThroughMessageId.isNotBlank()) { "clearedThroughMessageId must not be blank" }
        require(sourcePrefixDigest.isNotBlank()) { "sourcePrefixDigest must not be blank" }
        require(generation > 0) { "Clearing generation must be greater than zero" }
        require(clearedResults >= 0) { "clearedResults must not be negative" }
        require(freedTokens >= 0) { "freedTokens must not be negative" }
    }
}

/**
 * One cumulative semantic compaction. The summary covers the immutable message prefix ending at
 * [summarizedThroughMessageId], while raw messages resume at [firstKeptMessageId].
 */
@Serializable
data class ContextCompaction(
    val summary: String,
    val firstKeptMessageId: String,
    val summarizedThroughMessageId: String,
    val sourcePrefixDigest: String,
    val tokensBefore: Long,
    val generation: Long,
    val summaryModel: ModelDescriptor,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val createdAtEpochMs: Long = SystemEpochClock.nowEpochMs(),
) {
    init {
        require(summary.isNotBlank()) { "Context compaction summary must not be blank" }
        require(firstKeptMessageId.isNotBlank()) { "firstKeptMessageId must not be blank" }
        require(summarizedThroughMessageId.isNotBlank()) {
            "summarizedThroughMessageId must not be blank"
        }
        require(sourcePrefixDigest.isNotBlank()) { "sourcePrefixDigest must not be blank" }
        require(tokensBefore >= 0) { "tokensBefore must not be negative" }
        require(generation > 0) { "generation must be greater than zero" }
    }
}

/**
 * Provider-reported prompt usage anchored to one canonical history prefix and compaction
 * generation. The digest prevents stale usage from surviving regeneration or history edits.
 */
@Serializable
data class ContextUsageObservation(
    val inputTokens: Long,
    val throughMessageId: String?,
    val historyPrefixDigest: String,
    val compactionGeneration: Long,
    val provider: String,
    val model: String,
    val requestFingerprint: String,
    val clearingGeneration: Long = 0,
    val resultBudgetTokens: Long? = null,
) {
    init {
        require(inputTokens >= 0) { "Context usage inputTokens must not be negative" }
        require(clearingGeneration >= 0) { "clearingGeneration must not be negative" }
        require(resultBudgetTokens == null || resultBudgetTokens > 0) {
            "resultBudgetTokens must be positive when known"
        }
        require(historyPrefixDigest.isNotBlank()) { "historyPrefixDigest must not be blank" }
        require(compactionGeneration >= 0) { "compactionGeneration must not be negative" }
        require(provider.isNotBlank()) { "Context usage provider must not be blank" }
        require(model.isNotBlank()) { "Context usage model must not be blank" }
        require(requestFingerprint.isNotBlank()) { "requestFingerprint must not be blank" }
    }

    /** Retains the constructor published before clearing generations and result budgets. */
    constructor(
        inputTokens: Long,
        throughMessageId: String?,
        historyPrefixDigest: String,
        compactionGeneration: Long,
        provider: String,
        model: String,
        requestFingerprint: String,
    ) : this(
        inputTokens,
        throughMessageId,
        historyPrefixDigest,
        compactionGeneration,
        provider,
        model,
        requestFingerprint,
        clearingGeneration = 0,
        resultBudgetTokens = null,
    )

    /** Retains the published copy/default-copy signatures while preserving the newer fields. */
    fun copy(
        inputTokens: Long = this.inputTokens,
        throughMessageId: String? = this.throughMessageId,
        historyPrefixDigest: String = this.historyPrefixDigest,
        compactionGeneration: Long = this.compactionGeneration,
        provider: String = this.provider,
        model: String = this.model,
        requestFingerprint: String = this.requestFingerprint,
    ): ContextUsageObservation = ContextUsageObservation(
        inputTokens,
        throughMessageId,
        historyPrefixDigest,
        compactionGeneration,
        provider,
        model,
        requestFingerprint,
        clearingGeneration,
        resultBudgetTokens,
    )
}

@Serializable
data class TokenUsage(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val reasoningTokens: Long? = null,
)

operator fun TokenUsage.plus(other: TokenUsage): TokenUsage = TokenUsage(
    inputTokens = addKnownTokenCounts(inputTokens, other.inputTokens),
    outputTokens = addKnownTokenCounts(outputTokens, other.outputTokens),
    reasoningTokens = addKnownTokenCounts(reasoningTokens, other.reasoningTokens),
)

private fun addKnownTokenCounts(first: Long?, second: Long?): Long? {
    return if (first == null && second == null) null else (first ?: 0L) + (second ?: 0L)
}

@Serializable
enum class AgentStatus {
    IDLE,
    RUNNING,
    WAITING_FOR_TOOLS,
    INTERRUPTED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/** Canonical conversation message shared by Runtime, Provider adapters, and persistence. */
@Serializable
data class AgentMessage(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val id: String = SystemIdGenerator.nextId(),
    val role: MessageRole,
    val parts: List<MessagePart>,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val createdAtEpochMs: Long = SystemEpochClock.nowEpochMs(),
    val metadata: JsonObject = buildJsonObject { },
    val stopReason: StopReason? = null,
)

@Serializable
enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,

    /**
     * Runtime-authored boundary content such as background-result notices. It projects to
     * Providers like a [USER] text message, but it is not conversation content and must never
     * take the place of the last user message.
     */
    RUNTIME,
}

@Serializable
enum class StopReason {
    COMPLETED,
    TOOL_CALLS,
    INTERRUPTED,
    CANCELLED,
    ERROR,
    MAX_TURNS,
    MAX_TOKENS,
    RETRY,
}

@Serializable
enum class MessageBlockPhase {
    COMMENTARY,
    FINAL,
}

/**
 * The visible reasoning representation selected by a Provider.
 *
 * This is independent from opaque continuity data such as signatures or encrypted reasoning.
 * [SUMMARY] is a Provider-authored digest of hidden reasoning, [TEXT] is reasoning text the
 * Provider explicitly exposed, and [PROVIDER_DEFINED] is used when the wire protocol does not
 * distinguish the two.
 */
@Serializable
enum class ReasoningContentKind {
    PROVIDER_DEFINED,
    SUMMARY,
    TEXT,
}

@Serializable
sealed interface MessagePart {
    val providerMetadata: JsonObject?
}

@Serializable
@SerialName("text")
data class TextPart(
    val text: String,
    val signature: String? = null,
    val phase: MessageBlockPhase? = null,
    override val providerMetadata: JsonObject? = null,
) : MessagePart

@Serializable
@SerialName("reasoning")
data class ReasoningPart(
    /** Provider-approved visible reasoning representation; it may be a summary rather than raw thoughts. */
    val text: String,
    /** Opaque Provider continuity data. Consumers must never render, parse, or modify it. */
    val signature: String? = null,
    val redacted: Boolean = false,
    val kind: ReasoningContentKind = ReasoningContentKind.PROVIDER_DEFINED,
    val phase: MessageBlockPhase? = null,
    override val providerMetadata: JsonObject? = null,
) : MessagePart

@Serializable
@SerialName("json")
data class JsonPart(val value: JsonElement, override val providerMetadata: JsonObject? = null) : MessagePart

@Serializable
@SerialName("tool_call")
data class ToolCallPart(
    val toolCallId: String,
    val toolName: String,
    val arguments: JsonElement,
    val partial: Boolean = false,
    val thoughtSignature: String? = null,
    val providerCallId: String? = null,
    override val providerMetadata: JsonObject? = null,
) : MessagePart

/**
 * Stable identity for media owned by a canonical Tool result.
 *
 * The value is opaque to products. [toUri] is the text-safe representation a model may echo;
 * [parseUri] accepts only Magrathea's canonical encoding.
 */
@Serializable
data class MediaReference(val value: String) {
    init {
        require(value.isNotBlank()) { "Media reference must not be blank" }
    }

    fun toUri(): String = MEDIA_REFERENCE_URI_PREFIX + value.encodeMediaReferenceComponent()

    companion object {
        fun forToolResult(executionId: String, contentIndex: Int): MediaReference {
            require(executionId.isNotBlank()) { "Tool execution ID must not be blank" }
            require(contentIndex >= 0) { "Tool result content index must not be negative" }
            return MediaReference("tool-result:$executionId:$contentIndex")
        }

        fun parseUri(uri: String): MediaReference? {
            if (!uri.startsWith(MEDIA_REFERENCE_URI_PREFIX)) return null
            val encoded = uri.removePrefix(MEDIA_REFERENCE_URI_PREFIX)
            val value = encoded.decodeMediaReferenceComponent() ?: return null
            val reference = runCatching { MediaReference(value) }.getOrNull() ?: return null
            return reference.takeIf { it.toUri() == uri }
        }
    }
}

/** Intended consumer of one unstructured Tool result content block. */
@Serializable
enum class ToolResultAudience {
    MODEL,
    USER,
}

/**
 * Bounded presentation identity of the external source that produced a Tool result.
 *
 * This is presentation metadata, not a routing or authorization contract. IDs let products match
 * the result to host-owned configuration; labels are bounded, untrusted display text. Protocol
 * adapters may populate this without exposing transport configuration or arbitrary remote
 * metadata.
 */
@Serializable
data class ToolOrigin(
    val sourceId: String,
    val sourceLabel: String,
    val toolId: String,
    val toolLabel: String,
) {
    init {
        requireValidToolOriginValue(sourceId, "sourceId")
        requireValidToolOriginValue(sourceLabel, "sourceLabel")
        requireValidToolOriginValue(toolId, "toolId")
        requireValidToolOriginValue(toolLabel, "toolLabel")
    }
}

/** One typed, unstructured content block returned by a Tool. */
@Serializable
sealed interface ToolResultContent {
    val audiences: Set<ToolResultAudience>
}

@Serializable
@SerialName("text")
data class ToolResultTextContent(
    val text: String,
    override val audiences: Set<ToolResultAudience>,
) : ToolResultContent {
    init {
        require(text.isNotBlank()) { "Tool result text must not be blank" }
        require(audiences.isNotEmpty()) { "Tool result audiences must not be empty" }
    }
}

@Serializable
sealed interface ToolImageSource

@Serializable
@SerialName("remote_https")
data class RemoteToolImageSource(
    val uri: String,
) : ToolImageSource {
    init {
        require(uri.isHttpsToolMediaUrl()) {
            "Remote Tool image URI must use valid HTTPS syntax"
        }
    }
}

@Serializable
@SerialName("inline_base64")
data class InlineToolImageSource(
    val data: String,
) : ToolImageSource {
    init {
        require(data.isNotBlank()) { "Inline Tool image data must not be blank" }
    }
}

@Serializable
@SerialName("attachment_reference")
data class ToolImageAttachmentReference(
    val uri: String,
) : ToolImageSource {
    init {
        require(uri.isNotBlank()) { "Tool image attachment reference must not be blank" }
    }
}

@Serializable
data class ToolMediaAttribution(
    val title: String? = null,
    val url: String,
    val license: String? = null,
    val licenseUrl: String? = null,
) {
    init {
        require(url.isHttpsToolMediaUrl()) {
            "Tool media attribution URL must use valid HTTPS syntax"
        }
        require(licenseUrl == null || licenseUrl.isHttpsToolMediaUrl()) {
            "Tool media license URL must use valid HTTPS syntax"
        }
    }
}

@Serializable
@SerialName("image")
data class ToolResultImageContent(
    val source: ToolImageSource,
    val previewSource: ToolImageSource? = null,
    val previewMimeType: String? = null,
    val mimeType: String? = null,
    val title: String? = null,
    val altText: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val attribution: ToolMediaAttribution? = null,
    override val audiences: Set<ToolResultAudience>,
    /** Runtime-owned identity used by products to resolve model-authored media references. */
    val reference: MediaReference? = null,
) : ToolResultContent {
    init {
        require(audiences.isNotEmpty()) { "Tool result audiences must not be empty" }
        require(mimeType == null || mimeType.isCanonicalImageMimeType()) {
            "Tool result image MIME type must be canonical"
        }
        require(previewSource != null || previewMimeType == null) {
            "Tool result preview MIME type requires a preview source"
        }
        require(previewMimeType == null || previewMimeType.isCanonicalImageMimeType()) {
            "Tool result preview image MIME type must be canonical"
        }
        require(width == null || width > 0) { "Tool result image width must be positive" }
        require(height == null || height > 0) { "Tool result image height must be positive" }
    }
}

private const val MEDIA_REFERENCE_URI_PREFIX = "magrathea://media/"
private const val MEDIA_REFERENCE_HEX = "0123456789ABCDEF"

private fun String.encodeMediaReferenceComponent(): String = buildString {
    encodeToByteArray().forEach { byte ->
        val value = byte.toInt() and 0xff
        val character = value.toChar()
        if (character.isMediaReferenceUnreserved()) {
            append(character)
        } else {
            append('%')
            append(MEDIA_REFERENCE_HEX[value ushr 4])
            append(MEDIA_REFERENCE_HEX[value and 0x0f])
        }
    }
}

private fun String.decodeMediaReferenceComponent(): String? {
    if (isEmpty()) return null
    val bytes = ByteArray(length)
    var byteCount = 0
    var index = 0
    while (index < length) {
        val character = this[index]
        when {
            character == '%' -> {
                if (index + 2 >= length) return null
                val high = this[index + 1].mediaReferenceHexValue() ?: return null
                val low = this[index + 2].mediaReferenceHexValue() ?: return null
                bytes[byteCount++] = ((high shl 4) or low).toByte()
                index += 3
            }
            character.isMediaReferenceUnreserved() -> {
                bytes[byteCount++] = character.code.toByte()
                index += 1
            }
            else -> return null
        }
    }
    return runCatching {
        bytes.copyOf(byteCount).decodeToString(throwOnInvalidSequence = true)
    }.getOrNull()
}

private fun Char.isMediaReferenceUnreserved(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' ||
        this == '-' || this == '.' || this == '_' || this == '~'

private fun Char.mediaReferenceHexValue(): Int? = when (this) {
    in '0'..'9' -> code - '0'.code
    in 'A'..'F' -> code - 'A'.code + 10
    else -> null
}

@Serializable
@SerialName("tool_result")
data class ToolResultPart(
    val toolCallId: String,
    val toolName: String,
    val result: JsonElement,
    val isError: Boolean = false,
    val displayText: String? = null,
    /** Optional stable, user-safe failure code for product projections. */
    val userErrorCode: String? = null,
    val metadata: JsonObject = buildJsonObject { },
    val content: List<ToolResultContent> = emptyList(),
    override val providerMetadata: JsonObject? = null,
    /** Whether canonical [result] is model-visible; typed [content] uses its own audiences. */
    val modelResultVisible: Boolean = true,
    /** Optional bounded presentation identity of the external Tool source. */
    val origin: ToolOrigin? = null,
    /** Runtime-only context hints; never sent to a Provider. */
    val contextHints: ToolResultContextHints? = null,
    /** Runtime-only background handoff receipt; never sent to a Provider. */
    val backgroundReceipt: ToolBackgroundReceipt? = null,
) : MessagePart {
    init {
        requireValidUserErrorCode(userErrorCode, isError)
    }

    /** Retains the constructor and default-argument signature published before background Tools. */
    constructor(
        toolCallId: String,
        toolName: String,
        result: JsonElement,
        isError: Boolean = false,
        displayText: String? = null,
        userErrorCode: String? = null,
        metadata: JsonObject = buildJsonObject { },
        content: List<ToolResultContent> = emptyList(),
        providerMetadata: JsonObject? = null,
        modelResultVisible: Boolean = true,
        origin: ToolOrigin? = null,
        contextHints: ToolResultContextHints? = null,
    ) : this(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        providerMetadata,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt = null,
    )

    /** Retains the constructor and default-argument signature published before context hints. */
    constructor(
        toolCallId: String,
        toolName: String,
        result: JsonElement,
        isError: Boolean = false,
        displayText: String? = null,
        userErrorCode: String? = null,
        metadata: JsonObject = buildJsonObject { },
        content: List<ToolResultContent> = emptyList(),
        providerMetadata: JsonObject? = null,
        modelResultVisible: Boolean = true,
        origin: ToolOrigin? = null,
    ) : this(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        providerMetadata,
        modelResultVisible,
        origin,
        contextHints = null,
        backgroundReceipt = null,
    )

    /** Retains the published copy/default-copy signatures while preserving the receipt. */
    fun copy(
        toolCallId: String = this.toolCallId,
        toolName: String = this.toolName,
        result: JsonElement = this.result,
        isError: Boolean = this.isError,
        displayText: String? = this.displayText,
        userErrorCode: String? = this.userErrorCode,
        metadata: JsonObject = this.metadata,
        content: List<ToolResultContent> = this.content,
        providerMetadata: JsonObject? = this.providerMetadata,
        modelResultVisible: Boolean = this.modelResultVisible,
        origin: ToolOrigin? = this.origin,
        contextHints: ToolResultContextHints? = this.contextHints,
    ): ToolResultPart = ToolResultPart(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        providerMetadata,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt,
    )

    /** Retains the published copy/default-copy signatures while preserving context hints. */
    fun copy(
        toolCallId: String = this.toolCallId,
        toolName: String = this.toolName,
        result: JsonElement = this.result,
        isError: Boolean = this.isError,
        displayText: String? = this.displayText,
        userErrorCode: String? = this.userErrorCode,
        metadata: JsonObject = this.metadata,
        content: List<ToolResultContent> = this.content,
        providerMetadata: JsonObject? = this.providerMetadata,
        modelResultVisible: Boolean = this.modelResultVisible,
        origin: ToolOrigin? = this.origin,
    ): ToolResultPart = ToolResultPart(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        providerMetadata,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt,
    )
}

/** Whether a Tool result may be cleared from the Provider projection. */
@Serializable
enum class ToolResultRetention {
    STANDARD,

    /** Never cleared: instructions, memory, or outcomes of irreversible actions. */
    PINNED,
}

/**
 * How a Tool result may be degraded in the Provider projection. [stub] is the model-visible,
 * restorable summary kept when the result is cleared, such as a query and the URLs it found.
 */
@Serializable
data class ToolResultContextHints(
    val retention: ToolResultRetention = ToolResultRetention.STANDARD,
    val stub: JsonElement? = null,
)

@Serializable
@SerialName("attachment")
data class AttachmentPart(
    val uri: String,
    val mimeType: String,
    val fileName: String? = null,
    override val providerMetadata: JsonObject? = null,
) : MessagePart

data class AttachmentDataUrl(
    val mediaType: String?,
    val data: String,
)

private val supportedImageMimeTypes = setOf(
    "image/jpeg",
    "image/png",
    "image/webp",
    "image/gif",
)

fun AttachmentPart.normalizedMimeType(): String {
    return mimeType.substringBefore(';').trim().lowercase()
}

fun AttachmentPart.dataUrlPayload(): AttachmentDataUrl? {
    if (!uri.startsWith("data:", ignoreCase = true)) return null
    val headerEnd = uri.indexOf(',')
    if (headerEnd <= "data:".length) return null
    val header = uri.substring("data:".length, headerEnd)
    if (header.split(';').none { it.equals("base64", ignoreCase = true) }) return null
    val data = uri.substring(headerEnd + 1).takeIf { it.isNotBlank() } ?: return null
    val mediaType = header.substringBefore(';').trim().lowercase().takeIf { it.isNotBlank() }
    return AttachmentDataUrl(mediaType = mediaType, data = data)
}

fun AttachmentPart.imageMimeTypeOrNull(): String? {
    return sequenceOf(
        normalizedMimeType(),
        dataUrlPayload()?.mediaType,
        inferImageMimeTypeFromUri(uri),
    )
        .filterNotNull()
        .firstOrNull { it in supportedImageMimeTypes }
}

fun AttachmentPart.isHttpsUrl(): Boolean {
    return uri.startsWith("https://", ignoreCase = true)
}

fun AttachmentPart.textReference(): String {
    if (!uri.startsWith("data:", ignoreCase = true)) return uri
    val mediaType = normalizedMimeType()
        .ifBlank { dataUrlPayload()?.mediaType.orEmpty() }
        .ifBlank { "application/octet-stream" }
    return "[attachment: $mediaType data-url]"
}

private fun inferImageMimeTypeFromUri(uri: String): String? {
    val path = uri.substringBefore('?').substringBefore('#').lowercase()
    return when {
        path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
        path.endsWith(".png") -> "image/png"
        path.endsWith(".webp") -> "image/webp"
        path.endsWith(".gif") -> "image/gif"
        else -> null
    }
}

private fun String.isCanonicalImageMimeType(): Boolean =
    startsWith("image/") &&
        this == lowercase() &&
        this == trim() &&
        count { it == '/' } == 1 &&
        substringAfter('/').isNotEmpty() &&
        none(Char::isWhitespace)

private fun String.isHttpsToolMediaUrl(): Boolean {
    if (
        length !in 1..MAX_TOOL_MEDIA_URL_CHARS ||
        any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }
    ) {
        return false
    }
    val separator = indexOf("://")
    if (separator <= 0 || substring(0, separator).lowercase() != "https") return false
    val authorityStart = separator + 3
    val authorityEnd = indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
        .let { if (it < 0) length else it }
    val authority = substring(authorityStart, authorityEnd)
    return authority.isNotBlank() && '@' !in authority
}

private const val MAX_TOOL_MEDIA_URL_CHARS = 2_048

/**
 * Immutable Tool contract advertised to a model and enforced again at execution time.
 *
 * [maxCallsPerTurn] bounds calls within one model response. [maxCallsPerRun] spans the complete
 * logical run, including later model turns, injected steering/follow-up messages, and resume.
 */
@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    val schema: JsonObject,
    val requiresPermission: String? = null,
    val requiresApproval: Boolean = false,
    val timeoutMs: Long? = null,
    val maxCallsPerTurn: Int? = null,
    val maxCallsPerRun: Int? = null,
) {
    init {
        require(maxCallsPerTurn == null || maxCallsPerTurn > 0) {
            "Tool maxCallsPerTurn must be greater than zero"
        }
        require(maxCallsPerRun == null || maxCallsPerRun > 0) {
            "Tool maxCallsPerRun must be greater than zero"
        }
    }
}

/** One Tool invocation; [executionId] remains stable when a replay-safe call is recovered. */
@Serializable
data class ToolExecutionRequest(
    val sessionId: AgentSessionId,
    val runId: AgentRunId,
    val executionId: String,
    val assistantMessage: AgentMessage,
    val toolCall: ToolCallPart,
    /** Model-visible size this result will be reduced to, so a Tool can shape its output. */
    val resultBudgetTokens: Long? = null,
) {
    init {
        require(executionId.isNotBlank()) { "Tool execution ID must not be blank" }
        require(resultBudgetTokens == null || resultBudgetTokens > 0) {
            "Tool result budget must be positive when known"
        }
    }

    /** Retains the constructor published before result budgets. */
    constructor(
        sessionId: AgentSessionId,
        runId: AgentRunId,
        executionId: String,
        assistantMessage: AgentMessage,
        toolCall: ToolCallPart,
    ) : this(sessionId, runId, executionId, assistantMessage, toolCall, resultBudgetTokens = null)

    /** Retains the published copy/default-copy signatures while preserving the result budget. */
    fun copy(
        sessionId: AgentSessionId = this.sessionId,
        runId: AgentRunId = this.runId,
        executionId: String = this.executionId,
        assistantMessage: AgentMessage = this.assistantMessage,
        toolCall: ToolCallPart = this.toolCall,
    ): ToolExecutionRequest = ToolExecutionRequest(
        sessionId,
        runId,
        executionId,
        assistantMessage,
        toolCall,
        resultBudgetTokens,
    )
}

/** Host-owned assertion about replaying a Tool whose previous outcome is unknown. */
enum class ToolRecoveryPolicy {
    FAIL_CLOSED,
    REPLAY_SAFE,
}

@Serializable
data class ToolExecutionResult(
    val toolCallId: String,
    val toolName: String,
    val result: JsonElement,
    val isError: Boolean = false,
    val displayText: String? = null,
    /** Optional stable, user-safe failure code for product projections. */
    val userErrorCode: String? = null,
    val metadata: JsonObject = buildJsonObject { },
    val content: List<ToolResultContent> = emptyList(),
    /** Whether canonical [result] is model-visible; typed [content] uses its own audiences. */
    val modelResultVisible: Boolean = true,
    /** Optional bounded presentation identity of the external Tool source. */
    val origin: ToolOrigin? = null,
    /** Runtime-only context hints; never sent to a Provider. */
    val contextHints: ToolResultContextHints? = null,
    /** Runtime-only background handoff receipt; never sent to a Provider. */
    val backgroundReceipt: ToolBackgroundReceipt? = null,
) {
    init {
        requireValidUserErrorCode(userErrorCode, isError)
    }

    /** Retains the constructor and default-argument signature published before background Tools. */
    constructor(
        toolCallId: String,
        toolName: String,
        result: JsonElement,
        isError: Boolean = false,
        displayText: String? = null,
        userErrorCode: String? = null,
        metadata: JsonObject = buildJsonObject { },
        content: List<ToolResultContent> = emptyList(),
        modelResultVisible: Boolean = true,
        origin: ToolOrigin? = null,
        contextHints: ToolResultContextHints? = null,
    ) : this(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt = null,
    )

    /** Retains the constructor and default-argument signature published before context hints. */
    constructor(
        toolCallId: String,
        toolName: String,
        result: JsonElement,
        isError: Boolean = false,
        displayText: String? = null,
        userErrorCode: String? = null,
        metadata: JsonObject = buildJsonObject { },
        content: List<ToolResultContent> = emptyList(),
        modelResultVisible: Boolean = true,
        origin: ToolOrigin? = null,
    ) : this(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        modelResultVisible,
        origin,
        contextHints = null,
        backgroundReceipt = null,
    )

    /** Retains the published copy/default-copy signatures while preserving the receipt. */
    fun copy(
        toolCallId: String = this.toolCallId,
        toolName: String = this.toolName,
        result: JsonElement = this.result,
        isError: Boolean = this.isError,
        displayText: String? = this.displayText,
        userErrorCode: String? = this.userErrorCode,
        metadata: JsonObject = this.metadata,
        content: List<ToolResultContent> = this.content,
        modelResultVisible: Boolean = this.modelResultVisible,
        origin: ToolOrigin? = this.origin,
        contextHints: ToolResultContextHints? = this.contextHints,
    ): ToolExecutionResult = ToolExecutionResult(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt,
    )

    /** Retains the published copy/default-copy signatures while preserving context hints. */
    fun copy(
        toolCallId: String = this.toolCallId,
        toolName: String = this.toolName,
        result: JsonElement = this.result,
        isError: Boolean = this.isError,
        displayText: String? = this.displayText,
        userErrorCode: String? = this.userErrorCode,
        metadata: JsonObject = this.metadata,
        content: List<ToolResultContent> = this.content,
        modelResultVisible: Boolean = this.modelResultVisible,
        origin: ToolOrigin? = this.origin,
    ): ToolExecutionResult = ToolExecutionResult(
        toolCallId,
        toolName,
        result,
        isError,
        displayText,
        userErrorCode,
        metadata,
        content,
        modelResultVisible,
        origin,
        contextHints,
        backgroundReceipt,
    )
}

@Serializable
data class Citation(
    val title: String,
    val url: String,
    val snippet: String,
)

fun ToolExecutionResult.toMessagePart(providerMetadata: JsonObject? = null): ToolResultPart {
    return ToolResultPart(
        toolCallId = toolCallId,
        toolName = toolName,
        result = result,
        isError = isError,
        displayText = displayText,
        userErrorCode = userErrorCode,
        metadata = metadata,
        content = content,
        providerMetadata = providerMetadata,
        modelResultVisible = modelResultVisible,
        origin = origin,
        contextHints = contextHints,
        backgroundReceipt = backgroundReceipt,
    )
}

private fun requireValidToolOriginValue(value: String, field: String) {
    require(
        value.length in 1..MAX_TOOL_ORIGIN_VALUE_CHARS &&
            value == value.trim() &&
            value.none { it.code in 0..31 || it.code == 127 },
    ) {
        "Tool origin $field must be bounded, trimmed, and free of control characters"
    }
}

private fun requireValidUserErrorCode(code: String?, isError: Boolean) {
    if (code == null) return
    require(isError) { "A user error code requires an error Tool result" }
    require(
        code.length in 1..MAX_USER_ERROR_CODE_CHARS &&
            code.all { character ->
                character in 'a'..'z' ||
                    character in 'A'..'Z' ||
                    character in '0'..'9' ||
                    character == '-' ||
                    character == '_' ||
                    character == '.' ||
                    character == ':'
            },
    ) {
        "User error code must use 1-$MAX_USER_ERROR_CODE_CHARS ASCII code characters"
    }
}

private const val MAX_USER_ERROR_CODE_CHARS = 128
private const val MAX_TOOL_ORIGIN_VALUE_CHARS = 256

fun ToolExecutionResult.citations(): List<Citation> {
    return metadata.citations()
}

fun ToolResultPart.citations(): List<Citation> {
    return metadata.citations()
}

private fun JsonObject.citations(): List<Citation> {
    return (this["citations"] as? JsonArray)?.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        Citation(
            title = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            url = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            snippet = (obj["snippet"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        )
    }.orEmpty()
}

@Serializable
data class ToolApprovalRequest(
    val sessionId: AgentSessionId,
    val toolCall: ToolCallPart,
)

@Serializable
sealed interface ToolApprovalDecision {
    @Serializable
    @SerialName("approve")
    data object Approve : ToolApprovalDecision

    @Serializable
    @SerialName("deny")
    data class Deny(val reason: String? = null) : ToolApprovalDecision
}

fun AgentMessage.text(): String {
    // A streaming snapshot usually has one text block. Share its immutable string with the UI.
    var first: String? = null
    var joined: StringBuilder? = null
    for (part in parts) {
        if (part !is TextPart) continue
        if (first == null) {
            first = part.text
        } else {
            if (joined == null) joined = StringBuilder(first)
            joined.append(part.text)
        }
    }
    return joined?.toString() ?: first.orEmpty()
}
