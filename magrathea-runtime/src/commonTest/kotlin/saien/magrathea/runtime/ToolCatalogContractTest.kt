package saien.magrathea.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import saien.magrathea.core.*
import saien.magrathea.provider.api.*

class ToolCatalogContractTest {
    private fun entry(name: String, chars: Int = 3000, version: String = "v1", limit: Int? = null, payload: String = version) = CatalogTool(object : ToolExecutor {
        override val definition = ToolDefinition(name, "x".repeat(chars), buildJsonObject {}, maxCallsPerRun = limit)
        override suspend fun execute(request: ToolExecutionRequest) = ToolExecutionResult(request.toolCall.toolCallId, name, JsonPrimitive(payload))
    }, "Fixture", name, version)

    private fun request(task: String = "test", direct: List<ToolDefinition> = emptyList()) = AgentRequest(
        model = ModelDescriptor("fixture", "model", contextWindowTokens = 40_000), tools = direct,
        messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart(task)))),
        metadata = buildJsonObject { put(CatalogToolRegistry.REQUEST_KEY, true) },
    )

    private fun provider(reply: suspend (ProviderRequest) -> ToolCallPart?) = object : ProviderAdapter {
        override val key = "fixture"
        override suspend fun generate(request: ProviderRequest) = flow {
            val call = reply(request)
            emit(providerChunk(text = "done".takeIf { call == null }, toolCalls = listOfNotNull(call), completed = true))
        }
    }

    private fun search(name: String) = ToolCallPart("search_$name", "tool_search", buildJsonObject { put("query", name) })
    private fun invoke(name: String) = ToolCallPart("run_$name", name, buildJsonObject {})

    @Test fun simultaneousSearchesOnlyPromiseToolsThatFitTogether() = runTest {
        val tools = listOf(entry("alpha", 19_900), entry("beta", 19_900))
        val offered = mutableListOf<List<String>>()
        val adapter = object : ProviderAdapter {
            override val key = "fixture"
            override suspend fun generate(request: ProviderRequest) = flow {
                offered += request.tools.map { it.name }
                val calls = if (request.messages.none { it.role == MessageRole.TOOL }) tools.map { search(it.name) } else emptyList()
                emit(providerChunk(text = "done".takeIf { calls.isEmpty() }, toolCalls = calls, completed = true))
            }
        }
        val registry = CatalogToolRegistry(InMemoryToolRegistry()) { tools }
        val disk = InMemoryAgentPersistence()
        lateinit var partial: Pair<String, String>
        val recording = object : AgentPersistence by disk {
            override suspend fun commit(snapshot: AgentSessionSnapshot, checkpoint: AgentCheckpoint?) {
                disk.commit(snapshot, checkpoint)
                if (checkpoint != null && checkpoint.toolExecutions.map { it.state } == listOf(ToolExecutionState.COMPLETED, ToolExecutionState.PENDING)) {
                    partial = Json.encodeToString(snapshot) to AgentCheckpointCodec().encode(checkpoint)
                }
            }
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), registry, recording)
        val req = request().copy(model = ModelDescriptor("fixture", "model", contextWindowTokens = 1_048_576))
        val events = runner.run(req).toList()
        assertIs<AgentEvent.Completed>(events.last())
        val results = events.filterIsInstance<AgentEvent.ToolCompleted>().map { it.result.result.jsonObject }
        assertEquals(2, results.size)
        assertEquals(1, results.count { "hint" in it })
        val promised = results.flatMap { it.getValue("matches").jsonArray }.single().jsonObject.getValue("name").jsonPrimitive.content
        assertEquals(listOf(promised, SEARCH), offered.last())
        // Capture a real sequential journal boundary, then resume with a fresh runner and store.
        val sequential = req.copy(engine = req.engine.copy(runtime = req.engine.runtime.copy(toolExecutionMode = ToolExecutionMode.SEQUENTIAL)))
        offered.clear()
        assertIs<AgentEvent.Completed>(runner.run(sequential.copy(sessionId = request().sessionId)).toList().last())
        val snapshot = Json.decodeFromString<AgentSessionSnapshot>(partial.first)
        val restored = InMemoryAgentPersistence().apply { commit(snapshot, AgentCheckpointCodec().decode(partial.second)) }
        offered.clear()
        val resumed = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), registry, restored).resume(snapshot.sessionId).toList()
        assertIs<AgentEvent.Completed>(resumed.last())
        assertEquals(listOf("alpha", SEARCH), offered.single())
        val second = resumed.filterIsInstance<AgentEvent.ToolCompleted>().single { it.result.toolCallId == "search_beta" }.result
        assertEquals(0, second.result.jsonObject.getValue("matches").jsonArray.size)
        assertEquals(true, "hint" in second.result.jsonObject)
    }

    @Test fun serviceMentionAndIdentifierWordsDisambiguateTools() = runTest {
        fun tool(name: String, server: String, source: String, description: String) = CatalogTool(object : ToolExecutor {
            override val definition = ToolDefinition(name, description.padEnd(4_000), buildJsonObject {})
            override suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult = error("discovery only")
        }, server, source, "v1", source)
        val tools = listOf(tool("a", "Other", "search", "Import from Drive"), tool("b", "Google Drive", "search", "Locate records"),
            tool("c", "Other", "getHTTPStatus", "Inspect response"), tool("d", "Other", "getÜberblick", "Inspect response"),
            tool("e", "Search", "unrelated", "Locate records"))
        val calls = listOf(search("drive search Google Drive"), search("get http status"), search("getHTTPStatus"), search("Überblick"), search("search"))
        var step = 0
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(provider { calls.getOrNull(step++) })),
            CatalogToolRegistry(InMemoryToolRegistry()) { tools }, InMemoryAgentPersistence())
        val events = runner.run(request()).toList()
        assertIs<AgentEvent.Completed>(events.last())
        assertEquals(listOf("b", "c", "c", "d", "a"), events.filterIsInstance<AgentEvent.ToolCompleted>().map {
            it.result.result.jsonObject.getValue("matches").jsonArray.first().jsonObject.getValue("name").jsonPrimitive.content
        })
    }

    @Test fun discoveryCompletesBeforeSlowSiblingAndAdmissionUsesTheCompletedContext() = runTest {
        for (largeSibling in listOf(false, true)) {
            val once = entry("once", 40, limit = 1, payload = if (largeSibling) "y".repeat(20_000) else "ok")
            val huge = entry("huge", 84_000) // ~21k: fits the ~23.6k input limit only without a large sibling.
            val offered = mutableListOf<List<String>>()
            val adapter = object : ProviderAdapter {
                override val key = "fixture"
                override suspend fun generate(request: ProviderRequest) = flow {
                    offered += request.tools.map { it.name }
                    val calls = when (offered.size) {
                        1 -> listOf(search("once"))
                        2 -> listOf(invoke("once"), search("once").copy(toolCallId = "again"), search("huge"))
                        else -> emptyList()
                    }
                    emit(providerChunk(text = "done".takeIf { calls.isEmpty() }, toolCalls = calls, completed = true))
                }
            }
            val req = request()
            val interceptor = object : AgentInterceptor {
                override suspend fun afterToolCall(context: ToolRuntimeContext, result: ToolExecutionResult): ToolExecutionResult {
                    if (result.toolCallId == "run_once") kotlinx.coroutines.delay(50)
                    return if (result.toolCallId == "search_huge") result.copy(result = JsonPrimitive("redacted")) else result
                }
            }
            val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), CatalogToolRegistry(InMemoryToolRegistry()) { listOf(once, huge) }, InMemoryAgentPersistence(),
                interceptors = listOf(interceptor), dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
            val events = runner.run(req.copy(engine = req.engine.copy(runtime = req.engine.runtime.copy(contextManagement = ContextManagementConfig(enabled = false))))).toList()
            assertIs<AgentEvent.Completed>(events.last())
            val completions = events.filterIsInstance<AgentEvent.ToolCompleted>().map { it.result }
            val ids = completions.map { it.toolCallId }
            assertEquals(4, ids.distinct().size)
            assertEquals(4, ids.size)
            assertEquals(true, ids.indexOf("search_huge") < ids.indexOf("run_once"))
            val results = completions.associateBy { it.toolCallId }
            assertEquals(false, results.getValue("run_once").isError)
            assertEquals(0, results.getValue("again").result.jsonObject.getValue("matches").jsonArray.size)
            val hit = results.getValue("search_huge")
            assertEquals(JsonPrimitive("redacted"), hit.result)
            val committed = events.filterIsInstance<AgentEvent.CheckpointSaved>().map { it.checkpoint }
                .last { it.cursor.phase == AgentResumePhase.TURN_COMMITTED && it.toolExecutions.any { e -> e.toolCallId == "search_huge" } }
            assertEquals(hit, committed.toolExecutions.single { it.toolCallId == "search_huge" }.result)
            assertEquals(hit.toMessagePart(), committed.state.messages.last().parts.filterIsInstance<ToolResultPart>().single { it.toolCallId == "search_huge" })
            assertEquals(if (largeSibling) listOf(SEARCH) else listOf("huge", SEARCH), offered.last())
        }
    }

    @Test fun discoveryRanksOperationsAndKeepsReadbackCallableAfterUpdate() = runTest {
        var page = "before"
        fun operation(short: String, title: String, description: String, size: Int): CatalogTool {
            val executor = object : ToolExecutor {
                override val definition = ToolDefinition("mcp__fixture__$short", description.padEnd(size), buildJsonObject {})
                override suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult {
                    if (short == "notion-update-page") page = "after" else check(short == "notion-fetch")
                    return ToolExecutionResult(request.toolCall.toolCallId, definition.name, JsonPrimitive(page))
                }
            }
            return CatalogTool(executor, "Notion", title, "fixture", short)
        }
        val tools = listOf(
            operation("notion-create-pages", "Create Notion pages", "Create pages by title and query a database", 12_600),
            operation("notion-search", "Search", "Locate records", 7_200),
            operation("notion-search-agents", "Search agents", "Locate agents", 500),
            operation("notion-fetch", "Fetch", "Read a page", 3_000),
            operation("notion-update-page", "Update page", "Edit a page", 13_000),
        )
        val fetch = tools[3].name
        val update = tools[4].name
        val calls = listOf(search("search Notion pages and query database"), search("notion search pages by title"),
            search("create notion pages by title"), search("notion-fetch"), invoke(fetch), search("notion-update-page"),
            invoke(update), invoke(fetch).copy(toolCallId = "readback"))
        val offered = mutableListOf<List<String>>()
        val adapter = provider { req -> offered += req.tools.map { it.name }; calls.getOrNull(offered.lastIndex) }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), CatalogToolRegistry(InMemoryToolRegistry()) { tools }, InMemoryAgentPersistence())
        val req = request().copy(model = ModelDescriptor("fixture", "model", contextWindowTokens = 1_048_576))
        val events = runner.run(req).toList()
        assertIs<AgentEvent.Completed>(events.last())
        val results = events.filterIsInstance<AgentEvent.ToolCompleted>().map { it.result }
        assertEquals(emptyList(), results.filter { it.isError })
        val matches = results.filter { it.toolName == SEARCH }.map { r ->
            r.result.jsonObject.getValue("matches").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        }
        assertEquals(listOf(tools[1].name, tools[1].name, tools[0].name), matches.take(3).map { it.first() })
        assertEquals(listOf(listOf(fetch), listOf(update)), matches.drop(3))
        assertEquals(true, listOf(fetch, update).all { it in offered[7] })
        assertEquals(listOf(fetch to "before", update to "after", fetch to "after"),
            results.filter { it.toolName != SEARCH }.map { it.toolName to it.result.jsonPrimitive.content })
    }

    @Test fun discoveryLoadsLargeMatchesWithoutDeclaringTheWholeCatalogUpFront() = runTest {
        val tools = listOf(entry("pages_create", 12_600), entry("pages_search", 7_200))
        val seen = mutableListOf<List<String>>()
        val adapter = provider { req ->
            seen += req.tools.map { it.name }
            if (seen.size == 1) search("pages") else null
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)),
            CatalogToolRegistry(InMemoryToolRegistry()) { tools }, InMemoryAgentPersistence())
        val req = request().copy(model = ModelDescriptor("fixture", "model", contextWindowTokens = 1_048_576))
        assertIs<AgentEvent.Completed>(runner.run(req).toList().last())
        assertEquals(listOf(listOf("tool_search"), listOf("pages_create", "pages_search", "tool_search")), seen)
    }

    @Test fun warmCatalogSurvivesSeparateRunsWithinBudgetAndExpiresAfterTenUnusedMessages() = runTest {
        val disk = InMemoryAgentPersistence()
        var alpha = entry("alpha", 5000)
        val beta = entry("beta", 5000)
        var offline = false
        val registry = CatalogToolRegistry(InMemoryToolRegistry()) { check(!offline); listOf(alpha, beta) }
        val session = request().sessionId
        suspend fun answer(vararg calls: ToolCallPart, id: AgentSessionId = session): List<List<String>> {
            val seen = mutableListOf<List<String>>()
            val adapter = provider { req -> seen += req.tools.map { it.name }; calls.getOrNull(seen.lastIndex) }
            val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), registry, disk)
            val events = runner.run(request().copy(sessionId = id)).toList()
            assertIs<AgentEvent.Completed>(events.last())
            assertEquals(calls.size, events.filterIsInstance<AgentEvent.ToolCompleted>().count { !it.result.isError })
            return seen
        }
        val cold = listOf("tool_search")
        val a = listOf("alpha", "tool_search"); val b = listOf("beta", "tool_search")
        assertEquals(cold, answer(search("alpha"), invoke("alpha")).first())
        assertEquals(cold, answer(id = request().sessionId).single())
        // Fresh searches outrank history; on the next user message frequency beats recency.
        assertEquals(listOf(a, a, b, b, b), answer(invoke("alpha"), search("beta"), invoke("beta"), invoke("beta").copy(toolCallId = "again")))
        offline = true
        assertEquals(emptyList(), answer().single())
        offline = false
        assertEquals(a, answer().single())
        alpha = entry("alpha", 5000, "different-principal")
        // Beta retained its score while out of budget; two calls in one message counted once.
        repeat(8) { assertEquals(b, answer().single()) }
        assertEquals(cold, answer().single())
    }

    @Test
    fun catalogOutageLeavesDirectToolsUsableButNameConflictsFailClosed() = runTest {
        val builtin = entry("builtin")
        var outage = false
        var collision = false
        val registry = CatalogToolRegistry(InMemoryToolRegistry(listOf(builtin.executor))) {
            if (outage) throw IllegalStateException("directory offline")
            listOf(if (collision) builtin else entry("remote"))
        }
        val snapshots = mutableListOf<List<String>>()
        val adapter = provider { req ->
            snapshots += req.tools.map { it.name }
            when (snapshots.size) {
                1 -> { outage = true; invoke("remote") }
                2 -> invoke("builtin")
                else -> null
            }
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), registry, InMemoryAgentPersistence())
        val events = runner.run(request(direct = listOf(builtin.definition))).toList()
        assertIs<AgentEvent.Completed>(events.last())
        assertEquals(listOf(listOf("builtin", "remote"), listOf("builtin"), listOf("builtin")), snapshots)
        assertEquals(listOf(true, false), events.filterIsInstance<AgentEvent.ToolCompleted>().map { it.result.isError })
        outage = false
        collision = true
        val invalid = runner.run(request(direct = listOf(builtin.definition))).toList()
        assertIs<AgentEvent.Failed>(invalid.last())
        assertEquals(3, snapshots.size)
    }

    @Test
    fun newMatchEvictsTheUnusedToolBeforeTheRecentlyCalledTool() = runTest {
        val entries = listOf(entry("alpha"), entry("beta"), entry("gamma")) // Two definitions fit, three do not.
        val calls = listOf(search("alpha"), invoke("alpha"), search("beta"), search("gamma"))
        val seen = mutableListOf<Set<String>>()
        val adapter = provider { req -> seen += req.tools.map { it.name }.toSet(); calls.getOrNull(seen.lastIndex) }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), CatalogToolRegistry(InMemoryToolRegistry()) { entries }, InMemoryAgentPersistence())
        assertIs<AgentEvent.Completed>(runner.run(request()).toList().last())
        assertEquals(setOf("tool_search", "alpha", "beta"), seen[3])
        assertEquals(setOf("tool_search", "gamma", "alpha"), seen[4])
    }

    @Test
    fun serializedCheckpointRestoresSearchButNotAReplacementContract() = runTest {
        var target = entry("target", 9000)
        val legacy = object : ToolExecutor by target.executor { override val recoveryPolicy = ToolRecoveryPolicy.REPLAY_SAFE }
        var offline = false
        val registry = CatalogToolRegistry(InMemoryToolRegistry(listOf(legacy))) { check(!offline); listOf(target) }
        val req = request()
        val disk = InMemoryAgentPersistence()
        var calls = 0
        val adapter = provider { when (++calls) { 1 -> search("target"); 2 -> invoke("target"); else -> null } }
        val checkpoints = mutableMapOf<AgentResumePhase, Pair<String, String>>()
        lateinit var started: Pair<String, String>
        val searches = mutableMapOf<ToolExecutionState, Pair<String, String>>()
        val recording = object : AgentPersistence by disk {
            override suspend fun commit(snapshot: AgentSessionSnapshot, checkpoint: AgentCheckpoint?) {
                disk.commit(snapshot, checkpoint)
                checkpoint?.toolExecutions?.singleOrNull()?.takeIf { it.toolName == SEARCH && checkpoint.cursor.phase == AgentResumePhase.TOOLS_PENDING }?.let {
                    searches[it.state] = Json.encodeToString(snapshot) to AgentCheckpointCodec().encode(checkpoint)
                }
                if (checkpoint?.toolExecutions?.any { it.toolName == "target" && it.state == ToolExecutionState.STARTED } == true) {
                    started = Json.encodeToString(snapshot) to AgentCheckpointCodec().encode(checkpoint)
                }
                if (checkpoint?.turn == 1 && checkpoint.toolExecutions.all { it.state == ToolExecutionState.PENDING }) {
                    checkpoints[checkpoint.cursor.phase] = Json.encodeToString(snapshot) to AgentCheckpointCodec().encode(checkpoint)
                }
            }
        }
        val first = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), registry, recording)
        assertIs<AgentEvent.Completed>(first.run(req).toList().last())
        suspend fun restart(phase: AgentResumePhase, next: ProviderAdapter): List<AgentEvent> {
            val (snapshot, checkpoint) = checkpoints.getValue(phase)
            val restored = InMemoryAgentPersistence().apply {
                commit(Json.decodeFromString<AgentSessionSnapshot>(snapshot), AgentCheckpointCodec().decode(checkpoint))
            }
            return DefaultAgentRunner(InMemoryProviderRegistry(listOf(next)), registry, restored).resume(req.sessionId).toList()
        }
        val advertised = mutableListOf<String>()
        val next = provider { advertised += it.tools.map { d -> d.name }; null }
        assertIs<AgentEvent.Completed>(restart(AgentResumePhase.TURN_PREPARING, next).last())
        assertEquals(listOf("target", "tool_search"), advertised)
        target = entry("target", 9100, "v2")
        advertised.clear()
        val resumed = restart(AgentResumePhase.TOOLS_PENDING, next)
        assertIs<AgentEvent.Completed>(resumed.last())
        assertEquals(true, resumed.filterIsInstance<AgentEvent.ToolCompleted>().single().result.isError)
        assertEquals(listOf("tool_search"), advertised)
        checkpoints[AgentResumePhase.TOOLS_PENDING] = started
        val blocked = assertIs<AgentEvent.RecoveryBlocked>(restart(AgentResumePhase.TOOLS_PENDING, next).last())
        assertEquals(AgentRecoveryBlockReason.TOOL_OUTCOME_UNKNOWN, blocked.reason)
        offline = true
        for (phase in listOf(ToolExecutionState.STARTED, ToolExecutionState.PENDING)) {
            advertised.clear()
            checkpoints[AgentResumePhase.TOOLS_PENDING] = searches.getValue(phase)
            val replay = restart(AgentResumePhase.TOOLS_PENDING, next)
            assertIs<AgentEvent.Completed>(replay.last())
            val result = replay.filterIsInstance<AgentEvent.ToolCompleted>().single().result
            assertEquals(false, result.isError)
            assertEquals(0, result.result.jsonObject.getValue("matches").jsonArray.size)
            assertEquals(emptyList<String>(), advertised)
        }
    }

    @Test fun discoveryDoesNotApproveTheDiscoveredTool() = runTest {
        val target = entry("target", 9000)
        val calls = listOf(search("target"), invoke("target"))
        var turn = 0
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(provider { calls.getOrNull(turn++) })),
            CatalogToolRegistry(InMemoryToolRegistry()) { listOf(target) }, InMemoryAgentPersistence(),
            approvalGateway = object : ToolApprovalGateway {
                override suspend fun requestApproval(request: ToolApprovalRequest) = ToolApprovalDecision.Deny()
            })
        val events = runner.run(request()).toList()
        assertIs<AgentEvent.Completed>(events.last())
        val results = events.filterIsInstance<AgentEvent.ToolCompleted>().map { it.result }
        assertEquals(listOf(false, true), results.map { it.isError })
        assertEquals("target", results.first().result.jsonObject.getValue("matches").jsonArray.single().jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals("Tool denied", results.last().displayText)
    }

    @Test
    fun largeDefinitionFitsAfterHistoryIsCompacted() = runTest {
        val target = entry("target", 9000)
        val req = request()
        val history = (1..10).map { AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("a".repeat(16000)))) } + req.messages
        val offered = mutableListOf<List<String>>()
        val adapter = provider { turn ->
            offered += turn.tools.map { it.name }
            if (offered.size == 1) search("target") else null
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)),
            CatalogToolRegistry(InMemoryToolRegistry()) { listOf(target) }, InMemoryAgentPersistence(),
            contextManager = TokenAwareContextManager { ContextSummaryResult("Prior conversation") })
        val events = runner.run(req.copy(messages = history)).toList()
        assertIs<AgentEvent.Completed>(events.last())
        assertEquals(listOf(listOf("tool_search"), listOf("target", "tool_search")), offered)
    }

    @Test
    fun simultaneousSessionsDoNotShareSearchResultsOrOversizedDefinitions() = runTest {
        val catalog = listOf(entry("fits", 9000), entry("small", 40), entry("too_large", 180_000))
        val barrier = CompletableDeferred<Unit>()
        var arrived = 0
        val offered = mutableMapOf<String, List<String>>()
        val adapter = provider { req ->
            val name = req.messages.first { it.role == MessageRole.USER }.text()
            if (req.messages.none { it.role == MessageRole.TOOL }) {
                if (++arrived == catalog.size) barrier.complete(Unit)
                barrier.await()
                search(name)
            } else {
                offered[name] = req.tools.map { it.name }
                null
            }
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(adapter)), CatalogToolRegistry(InMemoryToolRegistry()) { catalog }, InMemoryAgentPersistence(), dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val runs = catalog.map { tool -> async { runner.run(request(tool.name)).toList() } }
        runs.forEach { assertIs<AgentEvent.Completed>(it.await().last()) }
        assertEquals(listOf("fits", "tool_search"), offered["fits"])
        assertEquals(listOf("small", "tool_search"), offered["small"])
        assertEquals(listOf("tool_search"), offered["too_large"])
    }

    @Test
    fun searchOnlyOpensMatchesOnNextCallAndNextUserMessageClosesThem() = runTest {
        val executed = mutableListOf<String>()
        val catalog = (1..77).map { n ->
            CatalogTool(object : ToolExecutor {
                override val definition = ToolDefinition("fixture_$n", "Description ".repeat(20), buildJsonObject {})
                override suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult {
                    executed += definition.name
                    return ToolExecutionResult(request.toolCall.toolCallId, definition.name, JsonPrimitive("done"))
                }
            }, "Fixture", "Tool $n", "v1")
        }.toMutableList()
        val seen = mutableListOf<List<String>>()
        fun call(name: String, id: String, vararg args: Pair<String, String>) = ToolCallPart(id, name,
            buildJsonObject { args.forEach { (k, v) -> put(k, v) } })
        val provider = object : ProviderAdapter {
            override val key = "fixture"
            override suspend fun generate(request: ProviderRequest) = flow {
                seen += request.tools.map { it.name }
                val calls = when (seen.size) {
                    1 -> listOf(call("tool_search", "s", "query" to "Tool 77"), call("fixture_77", "guess"))
                    2 -> listOf(call("fixture_77", "authorized"))
                    3 -> {
                        catalog.removeAt(76)
                        listOf(call("fixture_77", "revoked"))
                    }
                    else -> emptyList()
                }
                emit(providerChunk(text = "done".takeIf { calls.isEmpty() }, toolCalls = calls, completed = true))
            }
        }
        val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(provider)),
            CatalogToolRegistry(InMemoryToolRegistry()) { catalog }, InMemoryAgentPersistence(),
            followUpMessageProvider = FollowUpMessageProvider { context ->
                if (context.turn == 3) listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("another task")))) else emptyList()
            })
        val events = runner.run(AgentRequest(model = ModelDescriptor(provider.key, "model"),
            messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart("find tool 77")))),
            metadata = buildJsonObject { put(CatalogToolRegistry.REQUEST_KEY, true) })).toList()
        assertIs<AgentEvent.Completed>(events.last())
        assertEquals(listOf("tool_search"), seen.first())
        assertEquals(listOf("fixture_77", "fixture_1", "fixture_10", "tool_search"), seen[1])
        assertEquals(seen[1], seen[2])
        assertEquals(listOf("fixture_1", "fixture_10", "tool_search"), seen[3])
        assertEquals(5, seen.size)
        assertEquals(listOf("tool_search"), seen.last())
        assertEquals(listOf("fixture_77"), executed)
        assertEquals(mapOf("guess" to true, "authorized" to false, "revoked" to true), events.filterIsInstance<AgentEvent.ToolCompleted>()
            .map { it.result }.filter { it.toolName == "fixture_77" }.associate { it.toolCallId to it.isError })
    }

    @Test
    fun largeCatalogReducesTotalInputEvenWithTheDiscoveryRoundTrip() = runTest {
        val tools = (1..77).map { n -> object : ToolExecutor {
            override val definition = ToolDefinition("page_$n", "Search fixture records. ".repeat(10), buildJsonObject {})
            override suspend fun execute(request: ToolExecutionRequest) = ToolExecutionResult(
                request.toolCall.toolCallId, definition.name, JsonPrimitive("matched record"))
        } }
        suspend fun replay(discover: Boolean, needsTool: Boolean, size: Int): List<Long> {
            val estimates = mutableListOf<Long>()
            val fixture = tools.take(size)
            val provider = object : ProviderAdapter {
                override val key = "replay"
                override suspend fun generate(request: ProviderRequest) = flow {
                    estimates += estimateInputTokens(request.messages, "", request.tools, null, request.model.inputModalities, 4)
                    val results = request.messages.flatMap { it.parts }.filterIsInstance<ToolResultPart>()
                    val calls = when {
                        !needsTool || results.any { it.toolName == "page_1" && !it.isError } -> emptyList()
                        request.tools.any { it.name == "page_1" } -> listOf(ToolCallPart("read", "page_1", buildJsonObject {}))
                        else -> listOf(ToolCallPart("search", "tool_search", buildJsonObject { put("query", "page_1") }))
                    }
                    emit(providerChunk(text = "done".takeIf { calls.isEmpty() }, toolCalls = calls, completed = true))
                }
            }
            val registry = InMemoryToolRegistry(fixture)
            val runner = DefaultAgentRunner(InMemoryProviderRegistry(listOf(provider)),
                CatalogToolRegistry(registry) { fixture.map { CatalogTool(it, "Fixture", it.definition.name, "v1") } },
                InMemoryAgentPersistence())
            val events = runner.run(AgentRequest(model = ModelDescriptor(provider.key, "model"),
                messages = listOf(AgentMessage(role = MessageRole.USER, parts = listOf(TextPart(if (needsTool) "查记录" else "润色一句话")))),
                tools = if (discover) emptyList() else registry.definitions(),
                metadata = buildJsonObject { put(CatalogToolRegistry.REQUEST_KEY, discover) })).toList()
            assertIs<AgentEvent.Completed>(events.last())
            assertEquals(if (needsTool) 1 else 0, events.filterIsInstance<AgentEvent.ToolCompleted>().count { it.result.toolName == "page_1" && !it.result.isError })
            return estimates
        }
        for (needsTool in listOf(false, true)) {
            val direct = replay(false, needsTool, 77)
            val deferred = replay(true, needsTool, 77)
            assertEquals(direct.size + if (needsTool) 1 else 0, deferred.size)
            kotlin.test.assertTrue(deferred.sum() < direct.sum())
        }
        assertEquals(replay(false, true, 1), replay(true, true, 1))
    }
}
