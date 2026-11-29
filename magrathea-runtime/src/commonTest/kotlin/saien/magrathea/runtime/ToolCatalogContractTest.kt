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
    private fun entry(name: String, chars: Int = 3000, version: String = "v1") = CatalogTool(object : ToolExecutor {
        override val definition = ToolDefinition(name, "x".repeat(chars), buildJsonObject {})
        override suspend fun execute(request: ToolExecutionRequest) = ToolExecutionResult(request.toolCall.toolCallId, name, JsonPrimitive(version))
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
        val registry = CatalogToolRegistry(InMemoryToolRegistry()) { listOf(target) }
        val req = request()
        val disk = InMemoryAgentPersistence()
        var calls = 0
        val adapter = provider { when (++calls) { 1 -> search("target"); 2 -> invoke("target"); else -> null } }
        val checkpoints = mutableMapOf<AgentResumePhase, Pair<String, String>>()
        val recording = object : AgentPersistence by disk {
            override suspend fun commit(snapshot: AgentSessionSnapshot, checkpoint: AgentCheckpoint?) {
                disk.commit(snapshot, checkpoint)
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
            println("catalog replay needsTool=$needsTool direct=$direct deferred=$deferred")
            assertEquals(direct.size + if (needsTool) 1 else 0, deferred.size)
            kotlin.test.assertTrue(deferred.sum() < direct.sum())
        }
        assertEquals(replay(false, true, 1), replay(true, true, 1))
    }
}
