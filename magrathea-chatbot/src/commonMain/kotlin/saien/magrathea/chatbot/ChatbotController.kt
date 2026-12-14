package saien.magrathea.chatbot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import saien.magrathea.core.AgentEvent
import saien.magrathea.core.AgentMessage
import saien.magrathea.core.AgentRequest
import saien.magrathea.core.MessageRole
import saien.magrathea.runtime.AgentSessionErrorCode
import saien.magrathea.runtime.AgentSessionException
import saien.magrathea.runtime.AgentSessionLease
import saien.magrathea.runtime.AgentSessionPhase
import saien.magrathea.runtime.AgentSessionRuntimeSnapshot

/** Chatbot projection and command adapter over one manager-owned Agent session lease. */
internal class ChatbotController(
    private val lease: AgentSessionLease,
    private val requestFactory: ChatbotRequestFactory,
    initialConfiguration: ChatbotSessionConfiguration,
    private val reducer: ChatbotEventReducer = ChatbotEventReducer(),
    scope: CoroutineScope,
) {
    private val commandMutex = Mutex()
    private val stateMutex = Mutex()
    private var closed = false
    private val projectionCache = ChatbotMessageProjectionCache()
    private val mutableState = MutableStateFlow(
        projectRuntime(
            runtime = lease.state.value,
            previous = ChatbotSnapshot(configuration = initialConfiguration),
            fallbackConfiguration = initialConfiguration,
            reducer = reducer,
            projectionCache = projectionCache,
        ),
    )
    private val projectionJob = scope.launch {
        lease.state.collect { runtime ->
            stateMutex.withLock {
                if (!closed) {
                    mutableState.value = projectRuntime(
                        runtime = runtime,
                        previous = mutableState.value,
                        fallbackConfiguration = mutableState.value.configuration,
                        reducer = reducer,
                        projectionCache = projectionCache,
                    )
                }
            }
        }
    }

    val state: StateFlow<ChatbotSnapshot> = mutableState.asStateFlow()
    val sessionId: String
        get() = lease.sessionId.value

    suspend fun sendMessage(
        text: String,
        attachments: List<ChatbotAttachment> = emptyList(),
        options: ChatbotSendOptions = ChatbotSendOptions(),
    ) = commandMutex.withLock {
        ensureOpen()
        require(text.isNotBlank() || attachments.isNotEmpty()) {
            "A chatbot message requires text or at least one attachment"
        }
        stopPendingExecution()
        startUserMessage(userChatbotMessage(text, attachments, options.metadata))
    }

    suspend fun prepareMessage(
        text: String,
        attachments: List<ChatbotAttachment>,
        options: ChatbotSendOptions,
    ): ChatbotPreparedMessage = commandMutex.withLock {
        ensureOpen()
        currentCoroutineContext().ensureActive()
        require(text.isNotBlank() || attachments.isNotEmpty()) {
            "A chatbot message requires text or at least one attachment"
        }
        ChatbotPreparedMessage(
            sessionId = lease.sessionId,
            owner = this,
            message = userChatbotMessage(text, attachments, options.metadata.copyPreparedMetadata()),
        )
    }

    suspend fun sendPreparedMessage(prepared: ChatbotPreparedMessage) = commandMutex.withLock {
        ensureOpen()
        currentCoroutineContext().ensureActive()
        prepared.validateUsable(this)
        stopPendingExecution()
        currentCoroutineContext().ensureActive()
        val message = prepared.claim(this)
        startUserMessage(message)
    }

    /** Caller holds [commandMutex] and has settled any previous execution. */
    private suspend fun startUserMessage(message: AgentMessage) {
        val messages = lease.state.value.authoritativeMessages() + message
        lease.start(buildRequest(messages))
        syncFromLease()
    }

    suspend fun regenerate(messageId: String) = commandMutex.withLock {
        ensureOpen()
        val currentMessages = lease.state.value.authoritativeMessages()
        val index = currentMessages.indexOfFirst { it.id == messageId }
        require(index >= 0) { "Message $messageId not found" }
        require(currentMessages[index].role == MessageRole.USER) {
            "Regenerate requires a user message"
        }
        val regeneratedMessages = currentMessages.take(index + 1)
        stopPendingExecution()
        lease.start(buildRequest(regeneratedMessages))
        syncFromLease()
    }

    suspend fun awaitIdle() {
        commandMutex.withLock {
            if (closed) throw ChatbotException(ChatbotFailure.CLOSED)
        }
        // Waiting must leave control commands available to settle the execution being joined.
        lease.awaitIdle()
        commandMutex.withLock {
            if (!closed) syncFromLease()
        }
    }

    suspend fun resume() = commandMutex.withLock {
        ensureOpen()
        lease.resume()
        syncFromLease()
    }

    suspend fun updateConfiguration(configuration: ChatbotSessionConfiguration): Boolean =
        commandMutex.withLock {
            ensureOpen()
            val runtime = lease.state.value
            val currentConfiguration = runtime.request?.toChatbotSessionConfiguration()
                ?: stateMutex.withLock { mutableState.value.configuration }
            if (currentConfiguration == configuration) return@withLock true
            if (runtime.phase.hasPendingExecution) return@withLock false

            runtime.request?.let {
                lease.replaceIdleRequest(buildRequest(runtime.authoritativeMessages(), configuration))
            }
            stateMutex.withLock {
                mutableState.value = mutableState.value.copy(configuration = configuration)
            }
            syncFromLease(fallbackConfiguration = configuration)
            true
        }

    suspend fun cancel() = commandMutex.withLock {
        if (closed) return@withLock
        if (lease.state.value.phase.hasPendingExecution) {
            lease.cancel()
            syncFromLease()
        }
    }

    suspend fun interrupt() = commandMutex.withLock {
        if (closed) return@withLock
        if (lease.state.value.phase == AgentSessionPhase.ACTIVE) {
            lease.interrupt()
            syncFromLease()
        }
    }

    /**
     * Starts the pending background activation through [ChatbotRequestFactory] without appending a
     * user message. Returns false when nothing is pending, a Run is executing, or the lease
     * rejects the command (a projection race with another start).
     */
    suspend fun continueWithBackgroundResults(): Boolean = commandMutex.withLock {
        if (closed) return@withLock false
        val runtime = lease.state.value
        if (runtime.background?.pendingActivation == null) return@withLock false
        if (runtime.phase.hasPendingExecution) return@withLock false
        try {
            lease.startContinuation(
                buildRequest(runtime.authoritativeMessages(), continuation = true),
            )
        } catch (failure: AgentSessionException) {
            if (failure.code == AgentSessionErrorCode.INVALID_STATE) return@withLock false
            throw failure
        }
        syncFromLease()
        true
    }

    suspend fun stopAll() = commandMutex.withLock {
        if (closed) return@withLock
        lease.stopAll()
        syncFromLease()
    }

    suspend fun cancelBackground(handles: List<String>): ChatbotBackgroundCancellation =
        commandMutex.withLock {
            if (closed) {
                return@withLock ChatbotBackgroundCancellation(
                    cancelled = emptyList(),
                    alreadyFinished = emptyList(),
                    unknown = emptyList(),
                )
            }
            val result = lease.cancelBackground(handles)
            syncFromLease()
            ChatbotBackgroundCancellation(
                cancelled = result.cancelled,
                alreadyFinished = result.alreadyFinished,
                unknown = result.unknown,
            )
        }

    suspend fun suspendBackground() = commandMutex.withLock {
        if (closed) return@withLock
        lease.suspendBackground()
        syncFromLease()
    }

    suspend fun resumeBackground() = commandMutex.withLock {
        if (closed) return@withLock
        lease.resumeBackground()
        syncFromLease()
    }

    suspend fun close() {
        val shouldClose = commandMutex.withLock {
            if (closed) false else {
                closed = true
                true
            }
        }
        if (!shouldClose) return
        withContext(NonCancellable) {
            projectionJob.cancelAndJoin()
            lease.release()
        }
    }

    private suspend fun stopPendingExecution() {
        if (lease.state.value.phase.hasPendingExecution) {
            lease.cancel()
            syncFromLease()
        }
        lease.awaitIdle()
    }

    private suspend fun buildRequest(
        messages: List<AgentMessage>,
        configuration: ChatbotSessionConfiguration? = null,
        continuation: Boolean = false,
    ): AgentRequest {
        val selectedConfiguration = configuration
            ?: lease.state.value.request?.toChatbotSessionConfiguration()
            ?: stateMutex.withLock { mutableState.value.configuration }
        val context = ChatbotRequestContext(
            sessionId = lease.sessionId,
            configuration = selectedConfiguration,
            messages = messages,
        )
        val request = if (continuation) requestFactory.createContinuation(context)
            else requestFactory.create(context)
        return request.copy(
            sessionId = lease.sessionId,
            messages = messages,
            model = selectedConfiguration.model,
            reasoningPreference = selectedConfiguration.reasoningPreference,
            engine = request.engine.copy(
                provider = request.engine.provider.copy(
                    credentialRef = selectedConfiguration.credentialRef,
                ),
            ),
        )
    }

    private suspend fun syncFromLease(
        fallbackConfiguration: ChatbotSessionConfiguration? = null,
    ) {
        stateMutex.withLock {
            mutableState.value = projectRuntime(
                runtime = lease.state.value,
                previous = mutableState.value,
                fallbackConfiguration = fallbackConfiguration ?: mutableState.value.configuration,
                reducer = reducer,
                projectionCache = projectionCache,
            )
        }
    }

    private fun ensureOpen() {
        check(!closed) { "ChatbotController is closed" }
    }
}

/**
 * Reuse historical snapshots on streaming deltas. Checking and copying their references still
 * costs one pass over the history, but does not rebuild each message and its parts.
 */
private class ChatbotMessageProjectionCache {
    private var cachedBackgroundEnabled: Boolean = false
    private var cachedSource: List<AgentMessage> = emptyList()
    private var cachedCallIndex: ChatbotCallIndex = EmptyChatbotCallIndex
    private var cachedSnapshotsBySourceIndex: Array<ChatbotMessageSnapshot?> = emptyArray()
    private var cachedMessages: List<ChatbotMessageSnapshot> = emptyList()

    fun project(
        authoritative: List<AgentMessage>,
        backgroundEnabled: Boolean,
    ): Pair<List<ChatbotMessageSnapshot>, ChatbotCallIndex> {
        if (authoritative.isEmpty()) {
            cachedBackgroundEnabled = backgroundEnabled
            cachedSource = emptyList()
            cachedCallIndex = EmptyChatbotCallIndex
            cachedSnapshotsBySourceIndex = emptyArray()
            cachedMessages = emptyList()
            return emptyList<ChatbotMessageSnapshot>() to EmptyChatbotCallIndex
        }
        // Fast path 1: identical message list instance & same backgroundEnabled
        if (authoritative === cachedSource && backgroundEnabled == cachedBackgroundEnabled) {
            return cachedMessages to cachedCallIndex
        }
        // Fast path 2: streaming tail update (same size, prefix 0..M-2 reference-identical, tail has no tool parts)
        val size = authoritative.size
        if (
            backgroundEnabled == cachedBackgroundEnabled &&
            size == cachedSource.size &&
            size > 0 &&
            prefixReferenceEqual(cachedSource, authoritative, size - 1) &&
            !hasToolParts(cachedSource[size - 1]) &&
            !hasToolParts(authoritative[size - 1])
        ) {
            val tail = authoritative[size - 1]
            if (tail === cachedSource[size - 1]) {
                cachedSource = authoritative
                return cachedMessages to cachedCallIndex
            }
            val tailSnapshot = if (tail.role == MessageRole.RUNTIME) {
                null
            } else {
                val converted = tail.toChatbotMessageSnapshot(cachedCallIndex)
                if (shouldIncludeChatbotMessage(tail, converted, cachedCallIndex)) converted else null
            }
            val prevTailSnapshot = cachedSnapshotsBySourceIndex[size - 1]
            val updatedMessages = when {
                prevTailSnapshot != null && tailSnapshot != null -> {
                    ArrayList<ChatbotMessageSnapshot>(cachedMessages.size).apply {
                        addAll(cachedMessages)
                        this[lastIndex] = tailSnapshot
                    }
                }
                prevTailSnapshot == null && tailSnapshot != null -> {
                    ArrayList<ChatbotMessageSnapshot>(cachedMessages.size + 1).apply {
                        addAll(cachedMessages)
                        add(tailSnapshot)
                    }
                }
                prevTailSnapshot != null && tailSnapshot == null -> {
                    ArrayList<ChatbotMessageSnapshot>(maxOf(0, cachedMessages.size - 1)).apply {
                        for (i in 0 until cachedMessages.size - 1) add(cachedMessages[i])
                    }
                }
                else -> cachedMessages
            }
            cachedSnapshotsBySourceIndex[size - 1] = tailSnapshot
            cachedSource = authoritative
            cachedMessages = updatedMessages
            return updatedMessages to cachedCallIndex
        }

        // Full rebuild when history structure, tools, or backgroundEnabled changed;
        // still reuse cached snapshots for identical prefix messages when callIndex is unchanged.
        val callIndex = authoritative.chatbotCallIndex(backgroundEnabled)
        val canReusePrefix = backgroundEnabled == cachedBackgroundEnabled &&
            callIndex.calls.isEmpty() &&
            cachedCallIndex.calls.isEmpty()
        val byIndex = arrayOfNulls<ChatbotMessageSnapshot>(size)
        val out = ArrayList<ChatbotMessageSnapshot>(size)
        for (i in 0 until size) {
            val message = authoritative[i]
            if (message.role == MessageRole.RUNTIME) continue
            val reused = if (canReusePrefix && i < cachedSource.size && cachedSource[i] === message) {
                cachedSnapshotsBySourceIndex[i]
            } else {
                null
            }
            val snapshot = reused ?: message.toChatbotMessageSnapshot(callIndex)
            if (reused != null || shouldIncludeChatbotMessage(message, snapshot, callIndex)) {
                byIndex[i] = snapshot
                out.add(snapshot)
            }
        }
        cachedBackgroundEnabled = backgroundEnabled
        cachedSource = authoritative
        cachedCallIndex = callIndex
        cachedSnapshotsBySourceIndex = byIndex
        cachedMessages = out
        return out to callIndex
    }

    private fun prefixReferenceEqual(a: List<AgentMessage>, b: List<AgentMessage>, count: Int): Boolean {
        for (i in count - 1 downTo 0) {
            if (a[i] !== b[i]) return false
        }
        return true
    }

    private fun hasToolParts(message: AgentMessage): Boolean {
        for (part in message.parts) {
            if (part is saien.magrathea.core.ToolCallPart || part is saien.magrathea.core.ToolResultPart) {
                return true
            }
        }
        return false
    }
}

private fun projectRuntime(
    runtime: AgentSessionRuntimeSnapshot,
    previous: ChatbotSnapshot,
    fallbackConfiguration: ChatbotSessionConfiguration,
    reducer: ChatbotEventReducer,
    projectionCache: ChatbotMessageProjectionCache,
): ChatbotSnapshot {
    val backgroundEnabled = runtime.request?.engine?.runtime?.background != null
    val authoritative = runtime.authoritativeMessages()
    val lastEvent = runtime.lastEvent
    val state = runtime.state
    // Without authoritative state a custom manager relies on the reducer for the run status.
    val isPlainMessageDelta = state != null && lastEvent is AgentEvent.MessageEmitted &&
        lastEvent.message.parts.none { it is saien.magrathea.core.ToolCallPart || it is saien.magrathea.core.ToolResultPart }
    val eventProjection = if (isPlainMessageDelta) {
        previous
    } else {
        lastEvent?.let { reducer.reduce(previous, it, backgroundEnabled) } ?: previous
    }
    val runtimeFailure = runtime.failure
    val (messages, callIndex) = projectionCache.project(authoritative, backgroundEnabled)
    val status = runtime.toChatbotStatus(eventProjection.status)
    var toolActivities = if (
        isPlainMessageDelta &&
        callIndex.calls.isEmpty() &&
        eventProjection.toolActivities.isEmpty() &&
        state.pendingToolCalls.isEmpty() &&
        runtime.toolExecutions.isEmpty() &&
        runtime.background == null
    ) {
        eventProjection.toolActivities
    } else {
        var activities = reconcileToolActivities(messages, eventProjection.toolActivities)
        state?.pendingToolCalls
            ?.filterNot { backgroundEnabled && isBackgroundControlTool(it.toolName) }
            ?.forEach { toolCall ->
                activities = activities.withToolRequested(toolCall)
            }
        (lastEvent as? AgentEvent.ToolCompleted)?.let { event ->
            if (!event.result.isBackgroundControlResult()) {
                activities = activities.withToolCompleted(event.result)
            }
        }
        activities = activities.withToolExecutions(messages, runtime.toolExecutions)
        val terminalToolStatus = when (status) {
            ChatbotStatus.CANCELLED -> ChatbotToolActivityStatus.CANCELLED
            ChatbotStatus.COMPLETED,
            ChatbotStatus.FAILED,
            ChatbotStatus.INTERRUPTED,
            ChatbotStatus.RECOVERY_BLOCKED,
            -> ChatbotToolActivityStatus.INTERRUPTED
            ChatbotStatus.IDLE,
            ChatbotStatus.RUNNING,
            ChatbotStatus.WAITING_FOR_TOOL,
            -> null
        }
        if (terminalToolStatus != null) {
            activities = activities.withUnresolvedToolActivities(terminalToolStatus)
        }
        activities.applyBackgroundProjection(
            buildBackgroundProjection(
                background = runtime.background,
                messages = authoritative,
                toolExecutions = runtime.toolExecutions,
                backgroundEnabled = backgroundEnabled,
            ),
        )
    }

    return eventProjection.copy(
        configuration = runtime.request?.toChatbotSessionConfiguration() ?: fallbackConfiguration,
        sessionId = if (runtime.phase == AgentSessionPhase.NEW) null else runtime.sessionId.value,
        messages = messages,
        status = status,
        stopReason = if (state != null) state.stopReason?.toChatbotStopReason() else eventProjection.stopReason,
        failure = when {
            runtime.phase == AgentSessionPhase.RECOVERY_BLOCKED -> ChatbotFailure.RECOVERY_BLOCKED
            runtimeFailure != null -> runtimeFailure.toChatbotFailure()
            status == ChatbotStatus.FAILED -> eventProjection.failure
            else -> null
        },
        interruption = runtime.recovery?.interruption?.toChatbotInterruption()
            ?: if (status == ChatbotStatus.INTERRUPTED) eventProjection.interruption else null,
        usage = state?.usage?.toChatbotUsage() ?: eventProjection.usage,
        latestRequestUsage = state?.latestRequestUsage?.toChatbotUsage()
            ?: eventProjection.latestRequestUsage,
        contextManagement = state?.contextManagement?.toChatbotContextManagementSnapshot()
            ?: eventProjection.contextManagement,
        toolActivities = toolActivities,
        replay = runtime.replay,
        background = runtime.background?.toChatbotBackgroundSnapshot(),
    )
}

private fun AgentSessionRuntimeSnapshot.toChatbotStatus(fallback: ChatbotStatus): ChatbotStatus =
    when (phase) {
        AgentSessionPhase.NEW -> ChatbotStatus.IDLE
        AgentSessionPhase.RESUMABLE -> ChatbotStatus.INTERRUPTED
        AgentSessionPhase.RECOVERY_BLOCKED -> ChatbotStatus.RECOVERY_BLOCKED
        AgentSessionPhase.ACTIVE,
        AgentSessionPhase.INACTIVE,
        AgentSessionPhase.TERMINAL,
        AgentSessionPhase.CLOSED,
        AgentSessionPhase.DELETED,
        -> state?.status?.toChatbotStatus() ?: fallback
    }

private val AgentSessionPhase.hasPendingExecution: Boolean
    get() = this == AgentSessionPhase.ACTIVE ||
        this == AgentSessionPhase.RESUMABLE ||
        this == AgentSessionPhase.RECOVERY_BLOCKED

private fun AgentSessionRuntimeSnapshot.authoritativeMessages(): List<AgentMessage> =
    state?.messages ?: request?.messages.orEmpty()

internal fun AgentRequest.toChatbotSessionConfiguration(): ChatbotSessionConfiguration =
    ChatbotSessionConfiguration(
        model = model,
        credentialRef = engine.provider.credentialRef,
        reasoningPreference = reasoningPreference,
    )
