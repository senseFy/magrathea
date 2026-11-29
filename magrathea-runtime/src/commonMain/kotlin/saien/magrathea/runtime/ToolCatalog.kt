package saien.magrathea.runtime

import kotlinx.serialization.json.*
import saien.magrathea.core.*

/** A currently authorized contract. The host changes version on contract or principal changes.
 * The captured executor must check that its authorization is still valid at dispatch time. */
class CatalogTool(val executor: ToolExecutor, val server: String, val title: String, val version: String) {
    internal val definition get() = executor.definition
    internal val name get() = definition.name
}

/** The ordinary registry remains available for legacy requests; discovery never enumerates it.
 * A recoverable catalog read failure makes that lookup empty. Name conflicts are invalid configuration. */
class CatalogToolRegistry(registry: ToolRegistry, internal val catalog: () -> List<CatalogTool>) : ToolRegistry by registry {
    companion object {
        const val REQUEST_KEY = "magrathea.useToolCatalog"
    }
}

internal const val CATALOG_STATE = "magrathea.toolCatalog"
internal const val SEARCH = "tool_search"
internal const val MATCHES = "magrathea.searchMatches"

internal class CatalogTurn(private val request: AgentRequest, private val registry: CatalogToolRegistry) {
    private val config = request.engine.runtime.contextManagement
    private val window = config.contextWindowTokensOverride ?: request.model.contextWindowTokens
    private val budget = minOf(2000L, window?.div(20) ?: 2000L)
    private val oversizedAllowance by lazy {
        inputLimitTokens(request)?.minus(estimateInputTokens(request.messages, request.systemPrompt,
            request.tools + searchDefinition(entries().values.toList()), request.engine.provider.options,
            request.model.inputModalities, config.charsPerTokenEstimate, config.estimationUnit)) ?: budget
    }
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

    private fun fit(tools: List<CatalogTool>): List<CatalogTool> {
        var left = budget
        return tools.filterIndexed { index, tool ->
            val tokens = cost(tool)
            (tokens <= left || index == 0 && tokens <= oversizedAllowance).also { if (it) left -= tokens }
        }
    }

    fun project(state: AgentStateSnapshot): Pair<List<ToolDefinition>, JsonObject> {
        val all = entries().values.filter { (state.toolCallCounts[it.name] ?: 0) < (it.definition.maxCallsPerRun ?: Int.MAX_VALUE) }
        val task = state.messages.lastOrNull { it.role == MessageRole.USER }?.id.orEmpty()
        val prior = (state.metadata[CATALOG_STATE] as? JsonObject)?.takeIf { it["task"] == JsonPrimitive(task) }
        // A connecting server can grow an initially empty catalog. Never flood a running task.
        val deferred = prior?.get("deferred") == JsonPrimitive(true) || all.sumOf(::cost) > budget
        val recent = prior?.get("loaded") as? JsonObject ?: JsonObject(emptyMap())
        val selected = if (!deferred) all else fit(recent.mapNotNull { (name, version) ->
            all.find { it.name == name && version == JsonPrimitive(it.version) }
        })
        val search = deferred && all.isNotEmpty()
        val defs = selected.map { it.definition } + if (search) listOf(searchDefinition(all)) else emptyList()
        val next = buildJsonObject {
            put("task", task); put("deferred", deferred); put("search", search)
            put("shown", versions(selected)); put("loaded", versions(selected))
            val selectedNames = selected.mapTo(mutableSetOf()) { it.name }
            val used = prior?.get("used") as? JsonArray ?: JsonArray(emptyList())
            put("used", JsonArray(used.filter { it.jsonPrimitive.content in selectedNames }))
            (state.metadata[CATALOG_STATE] as? JsonObject)?.get("counted")?.let { put("counted", it) }
        }
        return defs to JsonObject(state.metadata + (CATALOG_STATE to next))
    }

    fun admitted(state: AgentStateSnapshot): Map<String, ToolExecutor> {
        val record = state.metadata[CATALOG_STATE] as? JsonObject ?: return emptyMap()
        val all = entries()
        return buildMap {
            (record["shown"] as? JsonObject)?.forEach { (name, version) ->
                all[name]?.takeIf { version == JsonPrimitive(it.version) }?.let { put(name, it.executor) }
            }
            if (record["search"] == JsonPrimitive(true)) put(SEARCH, searchExecutor(state.toolCallCounts))
        }
    }

    private fun versions(tools: List<CatalogTool>) = buildJsonObject { tools.forEach { put(it.name, it.version) } }

    private fun searchDefinition(tools: List<CatalogTool>) = ToolDefinition(SEARCH,
        "Find up to three authorized tools by action or name. Use English action words for English catalogs. Matches become callable on the next step. Services: " +
            tools.map { it.server }.distinct().sorted().joinToString(", ").let { if (it.length > 256) it.take(255) + "…" else it },
        Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string"},"server":{"type":"string"}},"required":["query"],"additionalProperties":false}""").jsonObject)

    private fun searchExecutor(counts: Map<String, Int>) = object : ToolExecutor {
        override val definition = searchDefinition(emptyList())
        override val recoveryPolicy = ToolRecoveryPolicy.REPLAY_SAFE
        override suspend fun execute(request: ToolExecutionRequest): ToolExecutionResult {
            val args = request.toolCall.arguments as? JsonObject
            val query = (args?.get("query") as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase().trim().take(256)
            val server = (args?.get("server") as? JsonPrimitive)?.contentOrNull
            val words = query.split(Regex("[^\\p{L}\\p{N}]+" )).filter { it.isNotEmpty() }.distinct()
            val scored = entries().values.filter { (server == null || it.server.equals(server, true)) &&
                (counts[it.name] ?: 0) < (it.definition.maxCallsPerRun ?: Int.MAX_VALUE) }.map { tool ->
                val score = if (query == tool.name.lowercase()) Int.MAX_VALUE else words.sumOf { word ->
                    (if (tool.name.contains(word, true) || tool.title.contains(word, true)) 4L else 0L) +
                        (if (tool.definition.description.contains(word, true) || tool.server.contains(word, true)) 1L else 0L)
                }.toInt()
                tool to score
            }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<CatalogTool, Int>> { it.second }.thenBy { it.first.name })
            val exact = scored.firstOrNull()?.first?.takeIf { it.name.equals(query, true) }
            val hits = fit(exact?.let(::listOf) ?: scored.map { it.first }).take(3)
            return ToolExecutionResult(request.toolCall.toolCallId, SEARCH, buildJsonObject {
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
        "loaded" to loaded, "used" to JsonArray(used.map(::JsonPrimitive)), "counted" to JsonArray(counted.map(::JsonPrimitive)),
    ))))
}
