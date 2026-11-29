package saien.magrathea.runtime

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import saien.magrathea.core.*

/** A currently authorized contract. The host changes version on contract or principal changes.
 * The captured executor must check that its authorization is still valid at dispatch time. */
class CatalogTool(val executor: ToolExecutor, val server: String, val title: String, val version: String, internal val sourceName: String) {
    constructor(executor: ToolExecutor, server: String, title: String, version: String) :
        this(executor, server, title, version, executor.definition.name)
    internal val definition get() = executor.definition
    internal val name get() = definition.name
}

/** The ordinary registry remains available for legacy requests; discovery never enumerates it.
 * A recoverable catalog read failure makes that lookup empty. Name conflicts are invalid configuration. */
class CatalogToolRegistry(registry: ToolRegistry, internal val diagnosticToolName: String?, internal val catalog: () -> List<CatalogTool>) : ToolRegistry by registry {
    constructor(registry: ToolRegistry, catalog: () -> List<CatalogTool>) : this(registry, null, catalog)

    companion object {
        const val REQUEST_KEY = "magrathea.useToolCatalog"
    }
}

internal const val CATALOG_STATE = "magrathea.toolCatalog"
internal const val SEARCH = "tool_search"
internal const val MATCHES = "magrathea.searchMatches"

private val wordBoundary = Regex("[^\\p{L}\\p{N}]+")
private fun String.catalogWords() = buildString {
    for ((i, c) in this@catalogWords.withIndex()) {
        val prev = this@catalogWords.getOrNull(i - 1)
        if (c.isUpperCase() && prev != null && (prev.isLowerCase() || prev.isDigit() ||
                prev.isUpperCase() && this@catalogWords.getOrNull(i + 1)?.isLowerCase() == true)) append(' ')
        append(c)
    }
}.lowercase().split(wordBoundary).filter { it.isNotEmpty() }

// Carry hints, never the previous run's admission list, search matches or call counts.
internal fun AgentStateSnapshot?.catalogCarry(): JsonObject = buildJsonObject {
    val record = this@catalogCarry?.metadata?.get(CATALOG_STATE) as? JsonObject ?: return@buildJsonObject
    if ("heat" in record) put(CATALOG_STATE, JsonObject(record.filterKeys { it == "task" || it == "heat" }))
}

internal class CatalogTurn(private val request: AgentRequest, private val registry: CatalogToolRegistry) {
    private val config = request.engine.runtime.contextManagement
    private val window = config.contextWindowTokensOverride ?: request.model.contextWindowTokens
    private val budget = minOf(8_000L, window?.div(20) ?: 8_000L)
    private val directBudget = minOf(2_000L, budget)
    private fun cost(tool: CatalogTool) = estimateInputTokens(emptyList(), "", listOf(tool.definition), null,
        request.model.inputModalities, config.charsPerTokenEstimate, config.estimationUnit)

    private fun entries(): Map<String, CatalogTool> {
        val reserved = request.tools.mapTo(mutableSetOf(SEARCH)) { it.name } + BackgroundToolInstructions.CONTROL_TOOL_NAMES
        require(request.tools.none { it.name == SEARCH }) { "Reserved catalog search name" }
        val snapshot = try {
            registry.catalog()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            cancelled.rethrowFatalError()
            throw cancelled
        } catch (failure: Exception) {
            failure.rethrowFatalError()
            return emptyMap()
        }
        return buildMap { for (tool in snapshot) {
            require(tool.name !in reserved && put(tool.name, tool) == null) { "Ambiguous catalog tool: ${tool.name}" }
        } }
    }

    private fun fit(tools: List<CatalogTool>, state: AgentStateSnapshot, all: List<CatalogTool>, oversized: String? = tools.firstOrNull()?.name,
                    observe: ((CatalogTool, Long, Long) -> Unit)? = null): List<CatalogTool> {
        val oversizedAllowance by lazy {
            val limit = inputLimitTokens(request) ?: return@lazy budget
            val messages = if (!config.enabled) state.messages else {
                val projected = ToolResultProjector(config.toolResults, limit, config.textEstimator(), request.model.inputModalities)
                    .project(state.messages, state.contextManagement.toolResultClearing)
                projectMessages(projected.messages, state.contextManagement.compaction)
            }
            limit - estimateInputTokens(messages, request.systemPrompt, request.tools + searchDefinition(all),
                request.engine.provider.options, request.model.inputModalities, config.charsPerTokenEstimate, config.estimationUnit)
        }
        var left = budget
        return tools.filterIndexed { index, tool ->
            val tokens = cost(tool)
            observe?.invoke(tool, tokens, left)
            (tokens <= left || index == 0 && tool.name == oversized && tokens <= oversizedAllowance).also { if (it) left -= tokens }
        }
    }

    fun project(state: AgentStateSnapshot): Pair<List<ToolDefinition>, JsonObject> {
        val current = entries()
        val all = current.values.filter { (state.toolCallCounts[it.name] ?: 0) < (it.definition.maxCallsPerRun ?: Int.MAX_VALUE) }
        val task = state.messages.lastOrNull { it.role == MessageRole.USER }?.id.orEmpty()
        val record = state.metadata[CATALOG_STATE] as? JsonObject
        val prior = record?.takeIf { it["task"] == JsonPrimitive(task) }
        val oldTask = (record?.get("task") as? JsonPrimitive)?.content
        val anchor = state.messages.indexOfLast { it.role == MessageRole.USER && it.id == oldTask }
        val elapsed = when { prior != null -> 0; anchor < 0 -> 1; else -> state.messages.drop(anchor + 1).count { it.role == MessageRole.USER } }
        val heat = buildJsonObject {
            (record?.get("heat") as? JsonObject)?.forEach { (name, raw) ->
                val item = raw as? JsonObject ?: return@forEach
                val tool = current[name] ?: return@forEach
                if (item["version"] != JsonPrimitive(tool.version)) return@forEach
                val score = ((item["score"] as? JsonPrimitive)?.doubleOrNull ?: return@forEach) / (1 shl elapsed.coerceAtMost(12))
                if (score >= 1.0 / 1024) put(name, JsonObject(item + ("score" to JsonPrimitive(score))))
            }
        }
        // A connecting server can grow an initially empty catalog. Never flood a running task.
        val deferred = prior?.get("deferred") == JsonPrimitive(true) || all.sumOf(::cost) > directBudget
        val recent = prior?.get("loaded") as? JsonObject ?: JsonObject(emptyMap())
        val loaded = recent.mapNotNull { (name, version) ->
            all.find { it.name == name && version == JsonPrimitive(it.version) }
        }
        // Stable sort: equal scores retain most-recent-success order from afterCatalogCalls.
        val warm = heat.keys.sortedByDescending { heat.getValue(it).jsonObject.getValue("score").jsonPrimitive.double }
            .mapNotNull { name -> all.find { it.name == name } }
        val selected = if (!deferred) all else fit((loaded + warm).distinctBy { it.name }, state, all, loaded.firstOrNull()?.name)
        val search = deferred && all.isNotEmpty()
        val defs = selected.map { it.definition } + if (search) listOf(searchDefinition(all)) else emptyList()
        val next = buildJsonObject {
            put("task", task); put("deferred", deferred); put("search", search)
            put("heat", heat)
            put("shown", versions(selected)); put("loaded", versions(selected))
            val selectedNames = selected.mapTo(mutableSetOf()) { it.name }
            val used = prior?.get("used") as? JsonArray ?: JsonArray(emptyList())
            put("used", JsonArray(used.filter { it.jsonPrimitive.content in selectedNames }))
            (state.metadata[CATALOG_STATE] as? JsonObject)?.get("counted")?.let { put("counted", it) }
        }
        return defs to JsonObject(state.metadata + (CATALOG_STATE to next))
    }

    fun admitted(state: AgentStateSnapshot, journal: List<ToolExecutionRecord> = emptyList()): Map<String, ToolExecutor> {
        val record = state.metadata[CATALOG_STATE] as? JsonObject ?: return emptyMap()
        val all = entries()
        return buildMap {
            (record["shown"] as? JsonObject)?.forEach { (name, version) ->
                all[name]?.takeIf { version == JsonPrimitive(it.version) }?.let { put(name, it.executor) }
            }
            if (record["search"] == JsonPrimitive(true)) {
                val nextCounts = state.toolCallCounts.incrementedBy(state.pendingToolCalls, keys)
                put(SEARCH, Search(state.copy(toolCallCounts = nextCounts), journal))
            }
        }
    }

    private fun versions(tools: List<CatalogTool>) = buildJsonObject { tools.forEach { put(it.name, it.version) } }

    private fun searchDefinition(tools: List<CatalogTool>) = ToolDefinition(SEARCH,
        "Find up to three candidate tools by action or name. Use English action words for English catalogs. Call a match only when it appears in your current tool list. Services: " +
            tools.map { it.server }.distinct().sorted().joinToString(", ").let { if (it.length > 256) it.take(255) + "…" else it },
        Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"},"server":{"type":"string"}},"required":["query"],"additionalProperties":false}""").jsonObject)

    internal inner class Search(private val state: AgentStateSnapshot, journal: List<ToolExecutionRecord>) : ToolExecutor {
        private val lock = Mutex()
        // One executor per pending batch. Completed searches retain their reservations across resume.
        private val reserved = mutableMapOf<String, JsonElement>().apply {
            journal.filter { it.toolName == SEARCH }.forEach { record ->
                (record.result?.metadata?.get(MATCHES) as? JsonObject)?.let(::putAll)
            }
        }
        override val definition = searchDefinition(emptyList())
        override val recoveryPolicy = ToolRecoveryPolicy.REPLAY_SAFE
        override suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult = lock.withLock {
            val args = request.toolCall.arguments as? JsonObject
            val query = (args?.get("query") as? JsonPrimitive)?.contentOrNull.orEmpty().trim().take(256)
            val server = (args?.get("server") as? JsonPrimitive)?.contentOrNull
            val words = query.catalogWords()
            val directory = entries()
            val all = directory.values.filter { (state.toolCallCounts[it.name] ?: 0) < (it.definition.maxCallsPerRun ?: Int.MAX_VALUE) }
            val services = all.map { it.server }.distinct().associateWith { it.catalogWords() }
            val namedServices = services.filterValues { it.isNotEmpty() && words.windowed(it.size).contains(it) }
            val terms = (words - namedServices.values.flatten().toSet()).distinct()
            val scored = all.filter { server == null || it.server.equals(server, true) }.map { tool ->
                val name = (tool.sourceName.catalogWords() - services.getValue(tool.server).toSet()).distinct()
                val title = tool.title.catalogWords()
                val score = when {
                    query.equals(tool.name, true) -> Int.MAX_VALUE
                    query.equals(tool.sourceName, true) -> Int.MAX_VALUE - 1
                    terms.isEmpty() -> if (tool.server in namedServices) 1 else 0
                    else -> {
                        // A specific operation name is stronger evidence than incidental words in prose.
                        val matched = name.count { it in terms }
                        val coverage = 12 * matched / name.size.coerceAtLeast(1)
                        val leading = if (name.firstOrNull() == terms.first()) 8 else 0
                        coverage + leading + terms.sumOf { word ->
                            (if (word in name || word in title) 4L else 0L) +
                                (if (tool.definition.description.contains(word, true)) 1L else 0L)
                        }.toInt()
                    }
                }
                tool to score
            }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<CatalogTool, Int>> { it.second == Int.MAX_VALUE }
                .thenByDescending { it.first.server in namedServices }.thenByDescending { it.second }.thenBy { it.first.name })
            val exact = scored.firstOrNull()?.first?.takeIf { it.name.equals(query, true) ||
                (it.sourceName.equals(query, true) && scored.getOrNull(1)?.second != Int.MAX_VALUE - 1) }
            val target = registry.diagnosticToolName
            var remaining: Long? = null
            val candidates = exact?.let(::listOf) ?: scored.map { it.first }
            val prior = reserved.mapNotNull { (name, version) -> directory[name]?.takeIf { JsonPrimitive(it.version) == version } }
            val fitted = fit((prior + candidates).distinctBy { it.name }, state, all, observe = target?.let {
                { tool, _, left -> if (tool.name == target) remaining = left }
            }).toSet()
            val hits = candidates.filter { it in fitted }.take(3)
            reserved.putAll(versions(hits))
            if (target != null) {
                val tool = directory[target]
                val rank = scored.indexOfFirst { it.first === tool }.takeIf { it >= 0 }?.plus(1)
                val stage = when {
                    tool == null -> "not_in_catalog"
                    tool !in all -> "call_limit"
                    server != null && !tool.server.equals(server, true) -> "server_filter"
                    rank == null -> "no_match"
                    remaining == null -> "exact_name_filter"
                    tool !in fitted -> "budget"
                    tool !in hits -> "result_limit"
                    else -> "reserved"
                }
                // Local opt-in only. Never include identifiers, query text, schema, or call data.
                println("[tool-search-diagnostic] inCatalog=${tool != null} rank=$rank cost=${tool?.let(::cost)} budget=$budget remaining=$remaining stage=$stage")
            }
            ToolExecutionResult(request.toolCall.toolCallId, SEARCH, buildJsonObject {
                put("matches", buildJsonArray { hits.forEach { add(buildJsonObject { put("name", it.name); put("summary", it.title.take(100)) }) } })
                if (hits.isEmpty()) put("hint", if (scored.isEmpty()) "Try another action word, tool name, or server."
                    else "Matching definitions exceed the available context budget.")
            }, metadata = buildJsonObject { put(MATCHES, versions(hits)) })
        }
    }
}

internal fun AgentStateSnapshot.afterCatalogCalls(results: List<ToolExecutionResult>, admitted: Set<String>): JsonObject {
    val record = metadata[CATALOG_STATE] as? JsonObject ?: return metadata
    val hits = results.filter { it.toolName == SEARCH && !it.isError }.mapNotNull { it.metadata[MATCHES] as? JsonObject }
    val counted = buildSet {
        (record["counted"] as? JsonArray)?.forEach { add(it.jsonPrimitive.content) }
        results.filter { it.toolName in admitted }.forEach { add(it.toolName) }
    }
    val previous = record["loaded"] as? JsonObject ?: JsonObject(emptyMap())
    val oldHeat = record["heat"] as? JsonObject ?: JsonObject(emptyMap())
    val heat = JsonObject(buildMap {
        // Results are in model call order even when the executors finish in parallel.
        for (result in results.asReversed()) {
            val name = result.toolName
            if (result.isError || name !in admitted || name in this) continue
            val version = previous[name] ?: continue
            val old = (oldHeat[name] as? JsonObject)?.takeIf { it["version"] == version }
            val score = (old?.get("score") as? JsonPrimitive)?.doubleOrNull ?: 0.0
            put(name, buildJsonObject {
                put("version", version); put("last", record.getValue("task"))
                put("score", score + if (old?.get("last") == record["task"]) 0 else 1)
            })
        }
        oldHeat.forEach { (name, value) -> if (name !in this) put(name, value) }
    })
    val used = buildSet {
        results.asReversed().filter { !it.isError && it.toolName in admitted && it.toolName in previous }
            .forEach { add(it.toolName) }
        (record["used"] as? JsonArray)?.forEach { add(it.jsonPrimitive.content) }
    }
    val loaded = buildJsonObject {
        val ordered = linkedMapOf<String, JsonElement>()
        hits.asReversed().forEach { matches -> matches.forEach { (k, v) -> if (k !in ordered) ordered[k] = v } }
        used.forEach { k -> if (k !in ordered) previous[k]?.let { ordered[k] = it } }
        previous.forEach { (k, v) -> if (k !in ordered) ordered[k] = v }
        ordered.forEach { (k, v) -> put(k, v) }
    }
    return JsonObject(metadata + (CATALOG_STATE to JsonObject(record + mapOf(
        "heat" to heat, "loaded" to loaded, "used" to JsonArray(used.map(::JsonPrimitive)), "counted" to JsonArray(counted.map(::JsonPrimitive)),
    ))))
}
