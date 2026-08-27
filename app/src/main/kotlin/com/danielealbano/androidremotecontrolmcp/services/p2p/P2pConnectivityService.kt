package com.danielealbano.androidremotecontrolmcp.services.p2p

import android.util.Log
import com.danielealbano.androidremotecontrolmcp.data.model.ServerConfig
import com.danielealbano.androidremotecontrolmcp.data.repository.SettingsRepository
import com.danielealbano.androidremotecontrolmcp.mcp.tools.BatchTouchTool
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ActionExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/** Public and local candidates discovered for this device's UDP socket. */
data class P2pEndpoint(
    val localPort: Int,
    val publicIp: String? = null,
    val publicPort: Int? = null,
    val stunServer: String? = null,
    val ready: Boolean = false,
)

/** Result of a direct UDP command attempt. */
data class P2pCommandResult(
    val success: Boolean,
    val message: String,
)

/**
 * Small, dependency-free STUN/UDP hole-punching component.
 *
 * It deliberately does not implement a VPN or replace the MCP HTTP server. The UDP path carries
 * only authenticated batch-touch commands. HTTP remains the fallback when UDP cannot be opened.
 */
@Singleton
class P2pConnectivityService
    @Inject
    constructor(
        private val actionExecutor: ActionExecutor,
        private val settingsRepository: SettingsRepository,
    ) {
        @Volatile private var endpoint = P2pEndpoint(localPort = 0)
        private val _endpointState = MutableStateFlow(P2pEndpoint(localPort = 0))
        val endpointState: StateFlow<P2pEndpoint> = _endpointState.asStateFlow()
        @Volatile private var bearerToken: String = ""
        @Volatile private var socket: DatagramSocket? = null
        private var receiveScope: CoroutineScope? = null
        private val pending = ConcurrentHashMap<String, PendingCommand>()
        private val seenCommandNonces = ConcurrentHashMap<String, Long>()
        private val random = SecureRandom()

        suspend fun start(token: String) {
            val config = settingsRepository.getServerConfig()
            if (token.isBlank() || !config.p2pEnabled) {
                stop()
                return
            }

            stop()
            withContext(Dispatchers.IO) {
                val udpSocket = DatagramSocket(0).apply { soTimeout = RECEIVE_TIMEOUT_MS }
                bearerToken = token
                socket = udpSocket
                val candidate = discoverPublicEndpoint(udpSocket, configuredStunServers(config))
                endpoint =
                    P2pEndpoint(
                        localPort = udpSocket.localPort,
                        publicIp = candidate?.first?.hostAddress,
                        publicPort = candidate?.second,
                        stunServer = candidate?.third,
                        ready = true,
                    )
                _endpointState.value = endpoint
                receiveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope ->
                    scope.launchReceiveLoop(udpSocket)
                }
                Log.i(TAG, "P2P UDP ready on port ${udpSocket.localPort}, public=${endpoint.publicIp}:${endpoint.publicPort}")
            }
        }

        fun stop() {
            receiveScope?.cancel()
            receiveScope = null
            socket?.close()
            socket = null
            bearerToken = ""
            endpoint = P2pEndpoint(localPort = 0)
            _endpointState.value = endpoint
            pending.values.forEach { it.result.complete(false) }
            pending.clear()
            seenCommandNonces.clear()
        }

        fun endpoint(): P2pEndpoint = endpoint

        /** Reloads P2P settings without restarting the HTTP MCP server. */
        suspend fun reloadFromSettings() {
            val config = settingsRepository.getServerConfig()
            if (config.bearerTokenEnabled && config.bearerToken.isNotBlank()) {
                start(config.bearerToken)
            } else {
                stop()
            }
        }

        suspend fun sendCommand(
            target: InetSocketAddress,
            targetToken: String,
            actions: JsonArray,
        ): P2pCommandResult =
            withContext(Dispatchers.IO) {
                val udpSocket = socket
                    ?: return@withContext P2pCommandResult(false, "local UDP socket is not running")
                if (targetToken.isBlank()) {
                    return@withContext P2pCommandResult(false, "target bearer token is empty")
                }

                val nonce = randomNonce()
                val deferred = CompletableDeferred<Boolean>()
                pending[nonce] = PendingCommand(targetToken, deferred)
                try {
                    val body = buildJsonObject { put("actions", actions) }.toString()
                    val packet = encodePacket(KIND_COMMAND, targetToken, nonce, body)
                    udpSocket.send(DatagramPacket(packet, packet.size, target))
                    val success =
                        try {
                            withTimeout(COMMAND_TIMEOUT_MS) { deferred.await() }
                        } catch (_: TimeoutCancellationException) {
                            false
                        }
                    P2pCommandResult(success, if (success) "direct UDP" else "UDP acknowledgement timeout")
                } catch (e: IOException) {
                    P2pCommandResult(false, "UDP send failed: ${e.message ?: "I/O error"}")
                } finally {
                    pending.remove(nonce)
                }
            }

        private fun CoroutineScope.launchReceiveLoop(udpSocket: DatagramSocket) =
            launch {
                val buffer = ByteArray(MAX_PACKET_SIZE)
                while (!udpSocket.isClosed) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        udpSocket.receive(packet)
                        handlePacket(udpSocket, packet)
                    } catch (_: java.net.SocketTimeoutException) {
                        // Keep the loop responsive to stop() and continue listening.
                    } catch (e: IOException) {
                        if (!udpSocket.isClosed) Log.w(TAG, "P2P receive loop stopped", e)
                        break
                    } catch (e: Exception) {
                        Log.w(TAG, "Invalid P2P packet ignored", e)
                    }
                }
            }

        private suspend fun handlePacket(
            udpSocket: DatagramSocket,
            packet: DatagramPacket,
        ) {
            val decoded = decodePacket(packet.data.copyOfRange(packet.offset, packet.offset + packet.length))
            if (decoded == null) return

            if (decoded.kind == KIND_ACK) {
                val pendingCommand = pending[decoded.nonce] ?: return
                if (verifyPacket(decoded, pendingCommand.targetToken)) {
                    val ok = Json.parseToJsonElement(decoded.body).jsonObject["ok"]?.jsonPrimitive?.content == "true"
                    pendingCommand.result.complete(ok)
                }
                return
            }

            if (!verifyPacket(decoded, bearerToken)) return
            if (!rememberFreshNonce(decoded.nonce)) return
            val actions =
                Json.parseToJsonElement(decoded.body).jsonObject["actions"] as? JsonArray
                    ?: return sendAck(udpSocket, packet.socketAddress as InetSocketAddress, decoded.nonce, false)
            val success =
                try {
                    BatchTouchTool(actionExecutor).execute(buildJsonObject { put("actions", actions) })
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "Remote batch action failed", e)
                    false
                }
            sendAck(udpSocket, packet.socketAddress as InetSocketAddress, decoded.nonce, success)
        }

        private fun rememberFreshNonce(nonce: String): Boolean {
            val now = System.currentTimeMillis()
            seenCommandNonces.entries.removeIf { now - it.value > MAX_CLOCK_SKEW_MS }
            return seenCommandNonces.putIfAbsent(nonce, now) == null
        }

        private fun sendAck(
            udpSocket: DatagramSocket,
            target: InetSocketAddress,
            nonce: String,
            success: Boolean,
        ) {
            val body = buildJsonObject { put("ok", success) }.toString()
            val bytes = encodePacket(KIND_ACK, bearerToken, nonce, body)
            udpSocket.send(DatagramPacket(bytes, bytes.size, target))
        }

        private fun discoverPublicEndpoint(
            socket: DatagramSocket,
            servers: List<StunServer>,
        ): Triple<InetAddress, Int, String>? {
            for (server in servers) {
                val address = runCatching { InetAddress.getByName(server.host) }.getOrNull() ?: continue
                val request = createStunRequest()
                val expectedTransaction = request.copyOfRange(8, 20)
                socket.soTimeout = STUN_TIMEOUT_MS
                socket.send(DatagramPacket(request, request.size, InetSocketAddress(address, server.port)))
                val response = ByteArray(1500)
                val received = DatagramPacket(response, response.size)
                try {
                    socket.receive(received)
                    val mapped = parseStunResponse(response, received.length, expectedTransaction)
                    if (mapped != null) {
                        socket.soTimeout = RECEIVE_TIMEOUT_MS
                        return Triple(mapped.first, mapped.second, server.host)
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    // Try the next STUN server.
                }
            }
            socket.soTimeout = RECEIVE_TIMEOUT_MS
            return null
        }

        private fun configuredStunServers(config: ServerConfig): List<StunServer> =
            config.stunServers.mapNotNull { raw ->
                val separator = raw.lastIndexOf(':')
                if (separator <= 0 || separator == raw.lastIndex) return@mapNotNull null
                val host = raw.substring(0, separator).trim()
                val port = raw.substring(separator + 1).trim().toIntOrNull()
                if (host.isBlank() || port == null || port !in 1..65535) null else StunServer(host, port)
            }.ifEmpty {
                ServerConfig.DEFAULT_STUN_SERVERS.mapNotNull { raw ->
                    val separator = raw.lastIndexOf(':')
                    if (separator <= 0) return@mapNotNull null
                    StunServer(raw.substring(0, separator), raw.substring(separator + 1).toInt())
                }
            }

        private fun createStunRequest(): ByteArray {
            val request = ByteArray(20)
            ByteBuffer.wrap(request).apply {
                putShort(STUN_BINDING_REQUEST.toShort())
                putShort(0)
                putInt(STUN_MAGIC_COOKIE)
                val transaction = ByteArray(12)
                random.nextBytes(transaction)
                put(transaction)
            }
            return request
        }

        private fun parseStunResponse(
            bytes: ByteArray,
            length: Int,
            expectedTransaction: ByteArray,
        ): Pair<InetAddress, Int>? {
            if (length < 20 || !bytes.copyOfRange(8, 20).contentEquals(expectedTransaction)) return null
            val attrsLength = ((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)
            var offset = 20
            val end = minOf(length, 20 + attrsLength)
            while (offset + 4 <= end) {
                val type = ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
                val attrLength = ((bytes[offset + 2].toInt() and 0xff) shl 8) or (bytes[offset + 3].toInt() and 0xff)
                val valueStart = offset + 4
                if (valueStart + attrLength > end) break
                if ((type == XOR_MAPPED_ADDRESS || type == MAPPED_ADDRESS) && attrLength >= 8 && bytes[valueStart + 1].toInt() == 1) {
                    val xor = type == XOR_MAPPED_ADDRESS
                    val portRaw = ((bytes[valueStart + 2].toInt() and 0xff) shl 8) or (bytes[valueStart + 3].toInt() and 0xff)
                    val port = if (xor) portRaw xor (STUN_MAGIC_COOKIE ushr 16) else portRaw
                    val ip = ByteArray(4)
                    for (i in 0 until 4) {
                        val value = bytes[valueStart + 4 + i]
                        ip[i] = if (xor) (value.toInt() xor (STUN_MAGIC_COOKIE ushr (24 - i * 8))).toByte() else value
                    }
                    return InetAddress.getByAddress(ip) to port
                }
                offset += 4 + ((attrLength + 3) / 4) * 4
            }
            return null
        }

        private fun encodePacket(
            kind: String,
            token: String,
            nonce: String,
            body: String,
        ): ByteArray {
            val timestamp = System.currentTimeMillis().toString()
            val signingInput = signingInput(kind, timestamp, nonce, body)
            val hmac = hmac(token, signingInput)
            return "${PACKET_MAGIC}\n$kind\n$timestamp\n$nonce\n$body\n$hmac".toByteArray(Charsets.UTF_8)
        }

        private fun decodePacket(bytes: ByteArray): DecodedPacket? {
            val parts = bytes.toString(Charsets.UTF_8).split('\n', limit = 6)
            if (parts.size != 6 || parts[0] != PACKET_MAGIC) return null
            return DecodedPacket(parts[1], parts[2], parts[3], parts[4], parts[5])
        }

        private fun verifyPacket(packet: DecodedPacket, token: String): Boolean {
            val timestamp = packet.timestamp.toLongOrNull() ?: return false
            if (kotlin.math.abs(System.currentTimeMillis() - timestamp) > MAX_CLOCK_SKEW_MS) return false
            val expected = hmac(token, signingInput(packet.kind, packet.timestamp, packet.nonce, packet.body))
            return MessageDigest.isEqual(expected.toByteArray(), packet.hmac.toByteArray())
        }

        private fun signingInput(
            kind: String,
            timestamp: String,
            nonce: String,
            body: String,
        ): String = "$PACKET_MAGIC|$kind|$timestamp|$nonce|$body"

        private fun hmac(
            token: String,
            input: String,
        ): String =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
                doFinal(input.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            }

        private fun randomNonce(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        private data class PendingCommand(
            val targetToken: String,
            val result: CompletableDeferred<Boolean>,
        )

        private data class DecodedPacket(
            val kind: String,
            val timestamp: String,
            val nonce: String,
            val body: String,
            val hmac: String,
        )

        private data class StunServer(val host: String, val port: Int)

        companion object {
            private const val TAG = "MCP:P2P"
            private const val PACKET_MAGIC = "MCP-P2P-1"
            private const val KIND_COMMAND = "CMD"
            private const val KIND_ACK = "ACK"
            private const val STUN_BINDING_REQUEST = 0x0001
            private const val STUN_MAGIC_COOKIE = 0x2112A442
            private const val XOR_MAPPED_ADDRESS = 0x0020
            private const val MAPPED_ADDRESS = 0x0001
            private const val STUN_TIMEOUT_MS = 1200
            private const val RECEIVE_TIMEOUT_MS = 500
            private const val COMMAND_TIMEOUT_MS = 1800L
            private const val MAX_CLOCK_SKEW_MS = 60_000L
            private const val MAX_PACKET_SIZE = 60_000
        }
    }
