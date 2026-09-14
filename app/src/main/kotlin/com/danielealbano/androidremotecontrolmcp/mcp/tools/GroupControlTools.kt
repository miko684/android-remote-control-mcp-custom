package com.danielealbano.androidremotecontrolmcp.mcp.tools

import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import com.danielealbano.androidremotecontrolmcp.data.repository.SettingsRepository
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.p2p.P2pCandidate
import com.danielealbano.androidremotecontrolmcp.services.p2p.P2pConnectivityService
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.util.UUID
import javax.inject.Inject

/**
 * Broadcasts deterministic touch sequences to several Android Remote Control MCP devices.
 *
 * The tool first asks each peer for its authenticated STUN candidate and tries direct UDP. If the
 * candidate is unavailable or the punch fails, it falls back to the peer's authenticated HTTP
 * endpoint. Targets are processed concurrently so one offline phone does not serialize the group.
 */
class GroupBroadcastTouchTool
    @Inject
    constructor(
        private val p2pConnectivityService: P2pConnectivityService,
        private val settingsRepository: SettingsRepository,
    ) {
        suspend fun execute(arguments: JsonObject?): CallToolResult {
            val targets =
                arguments?.get("targets") as? JsonArray
                    ?: buildJsonArray {
                        settingsRepository.getServerConfig().groupPeers.forEach { peer ->
                            add(
                                buildJsonObject {
                                    put("id", peer.id)
                                    put("url", peer.url)
                                    put("token", peer.token)
                                },
                            )
                        }
                    }
            val actions =
                arguments?.get("actions") as? JsonArray
                    ?: throw McpToolException.InvalidParams("Missing required parameter 'actions'")
            if (targets.isEmpty() || targets.size > MAX_TARGETS) {
                throw McpToolException.InvalidParams("targets must contain between 1 and $MAX_TARGETS devices")
            }
            if (actions.isEmpty() || actions.size > MAX_ACTIONS) {
                throw McpToolException.InvalidParams("actions must contain between 1 and $MAX_ACTIONS items")
            }

            val results =
                coroutineScope {
                    targets
                        .mapIndexed { index, element ->
                            async(Dispatchers.IO) {
                                val target =
                                    element as? JsonObject
                                        ?: throw McpToolException.InvalidParams(
                                            "targets[$index] must be an object",
                                        )
                                executeTarget(index, target, actions)
                            }
                        }.awaitAll()
                }

            return McpToolUtils.textResult(
                buildJsonObject {
                    put("count", results.size)
                    put("results", buildJsonArray { results.forEach { add(it) } })
                }.toString(),
            )
        }

        private suspend fun executeTarget(
            index: Int,
            target: JsonObject,
            actions: JsonArray,
        ): JsonObject {
            val id = target["id"]?.jsonPrimitive?.contentOrNull ?: "device-$index"
            val url =
                target["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return failure(id, "missing url")
            val token =
                target["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return failure(id, "missing token")
            val requestId = "group-${UUID.randomUUID()}"

            val endpoint = fetchEndpoint(url, token)
            if (endpoint != null) {
                val directCandidates =
                    buildList {
                        endpoint.publicIp?.let { add(InetSocketAddress(it, endpoint.publicPort ?: 0)) }
                        endpoint.localPort?.let { localHost(url)?.let { host -> add(InetSocketAddress(host, it)) } }
                    }.filter { it.port > 0 }

                val candidates = directCandidates.distinct()
                if (candidates.isNotEmpty()) {
                    // The authenticated HTTP request is the rendezvous channel. It tells the peer
                    // to send probes back to this device before we send the command, which turns the
                    // old one-sided UDP attempt into a real best-effort hole-punch handshake.
                    val controllerCandidates =
                        buildList {
                            val local = p2pConnectivityService.endpoint()
                            if (!local.publicIp.isNullOrBlank() && local.publicPort != null) {
                                add(P2pCandidate(local.publicIp, local.publicPort))
                            }
                        }
                    if (controllerCandidates.isNotEmpty()) {
                        requestPunch(url, token, controllerCandidates)
                    }

                    val direct = p2pConnectivityService.sendCommand(candidates, token, requestId, actions)
                    if (direct.success) return success(id, "p2p", direct.message)
                }
            }

            val fallback = postHttpBatchTouch(url, token, requestId, actions)
            return if (fallback) success(id, "http", "HTTP fallback") else failure(id, "P2P and HTTP fallback failed")
        }

        private suspend fun fetchEndpoint(
            rawUrl: String,
            token: String,
        ): PeerEndpoint? =
            withContext(Dispatchers.IO) {
                runCatching {
                    val connection =
                        URL(baseUrl(rawUrl) + "/p2p/endpoint").openConnection() as HttpURLConnection
                    connection.requestMethod = "GET"
                    connection.connectTimeout = HTTP_TIMEOUT_MS
                    connection.readTimeout = HTTP_TIMEOUT_MS
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.connect()
                    if (connection.responseCode !in 200..299) return@runCatching null
                    val json = Json.parseToJsonElement(connection.inputStream.bufferedReader().use { it.readText() }).jsonObject
                    PeerEndpoint(
                        publicIp = json["publicIp"]?.jsonPrimitive?.contentOrNull,
                        publicPort = json["publicPort"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
                        localPort = json["localPort"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
                    )
                }.getOrNull()
            }

        private suspend fun postHttpBatchTouch(
            rawUrl: String,
            token: String,
            requestId: String,
            actions: JsonArray,
        ): Boolean =
            withContext(Dispatchers.IO) {
                runCatching {
                    val connection =
                        URL(baseUrl(rawUrl) + "/group/batch-touch").openConnection() as HttpURLConnection
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.connectTimeout = HTTP_TIMEOUT_MS
                    connection.readTimeout = HTTP_TIMEOUT_MS
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Content-Type", "application/json")
                    val body =
                        buildJsonObject {
                            put("request_id", requestId)
                            put("actions", actions)
                        }.toString().toByteArray(Charsets.UTF_8)
                    connection.outputStream.use { it.write(body) }
                    connection.responseCode in 200..299
                }.getOrDefault(false)
            }

        private suspend fun requestPunch(
            rawUrl: String,
            token: String,
            candidates: List<P2pCandidate>,
        ): Boolean =
            withContext(Dispatchers.IO) {
                runCatching {
                    val connection =
                        URL(baseUrl(rawUrl) + "/p2p/punch").openConnection() as HttpURLConnection
                    connection.requestMethod = "POST"
                    connection.doOutput = true
                    connection.connectTimeout = HTTP_TIMEOUT_MS
                    connection.readTimeout = HTTP_TIMEOUT_MS
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Content-Type", "application/json")
                    val body =
                        buildJsonObject {
                            put(
                                "candidates",
                                buildJsonArray {
                                    candidates.forEach { candidate ->
                                        add(
                                            buildJsonObject {
                                                put("host", candidate.host)
                                                put("port", candidate.port)
                                            },
                                        )
                                    }
                                },
                            )
                        }.toString().toByteArray(Charsets.UTF_8)
                    connection.outputStream.use { it.write(body) }
                    connection.responseCode in 200..299
                }.getOrDefault(false)
            }

        private fun baseUrl(rawUrl: String): String = rawUrl.trimEnd('/').removeSuffix("/mcp")

        private fun localHost(rawUrl: String): String? = runCatching { URI(baseUrl(rawUrl)).host }.getOrNull()

        private fun success(
            id: String,
            mode: String,
            message: String,
        ): JsonObject =
            buildJsonObject {
                put("id", id)
                put("ok", true)
                put("mode", mode)
                put("message", message)
            }

        private fun failure(
            id: String,
            message: String,
        ): JsonObject =
            buildJsonObject {
                put("id", id)
                put("ok", false)
                put("message", message)
            }

        fun register(
            registrar: LoggedToolRegistrar,
            toolNamePrefix: String,
        ) {
            registrar.addTool(
                toolName = TOOL_NAME,
                name = "$toolNamePrefix$TOOL_NAME",
                description =
                    "Broadcasts the same deterministic touch sequence to multiple phones. " +
                        "Tries authenticated STUN-discovered UDP P2P first, then authenticated HTTP fallback. " +
                        "Targets may contain id, url, and bearer token. If omitted, saved peers from the Network & P2P screen are used.",
                inputSchema =
                    ToolSchema(
                        properties =
                            buildJsonObject {
                                putJsonObject("targets") {
                                    put("type", "array")
                                    put("description", "Peer devices: [{id, url, token}]")
                                    putJsonObject("items") { put("type", "object") }
                                }
                                putJsonObject("actions") {
                                    put("type", "array")
                                    put("description", "The same batch_touch actions sent to every peer")
                                    putJsonObject("items") { put("type", "object") }
                                }
                            },
                        required = listOf("actions"),
                    ),
            ) { request -> execute(request.arguments) }
        }

        private data class PeerEndpoint(
            val publicIp: String?,
            val publicPort: Int?,
            val localPort: Int?,
        )

        companion object {
            const val TOOL_NAME = "group_broadcast_touch"
            private const val MAX_TARGETS = 32
            private const val MAX_ACTIONS = 20
            private const val HTTP_TIMEOUT_MS = 1800
        }
    }

fun registerGroupControlTools(
    registrar: LoggedToolRegistrar,
    p2pConnectivityService: P2pConnectivityService,
    settingsRepository: SettingsRepository,
    toolNamePrefix: String,
    perms: ToolPermissionsConfig,
) {
    if (perms.isToolEnabled(GroupBroadcastTouchTool.TOOL_NAME)) {
        GroupBroadcastTouchTool(p2pConnectivityService, settingsRepository).register(registrar, toolNamePrefix)
    }
}
