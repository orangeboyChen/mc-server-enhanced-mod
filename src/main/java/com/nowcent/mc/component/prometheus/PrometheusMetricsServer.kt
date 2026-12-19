package com.nowcent.mc.component.prometheus

import com.mojang.logging.LogUtils
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.minecraft.server.MinecraftServer
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * @author orangeboyChen
 * @version 1.0
 * @date 2026/5/28 00:00
 */
object PrometheusMetricsServer {

    private val logger = LogUtils.getLogger()
    private var serverSocket: ServerSocket? = null
    private var serverThread: Thread? = null
    @Volatile
    private var minecraftServer: MinecraftServer? = null
    @Volatile
    private var running = false

    fun start(mcServer: MinecraftServer, port: Int) {
        minecraftServer = mcServer
        try {
            serverSocket = ServerSocket(port)
            running = true
            serverThread = Thread({
                while (running) {
                    try {
                        val client = serverSocket?.accept() ?: break
                        handleClient(client)
                    } catch (e: Exception) {
                        if (running) {
                            logger.debug("[PrometheusMetrics] Accept error: ${e.message}")
                        }
                    }
                }
            }, "PrometheusMetrics-Server").apply {
                isDaemon = true
                start()
            }
            logger.info("[PrometheusMetrics] Metrics server started on port $port")
        } catch (e: Exception) {
            logger.error("[PrometheusMetrics] Failed to start metrics server on port $port", e)
        }
    }

    fun stop() {
        running = false
        serverSocket?.close()
        serverSocket = null
        serverThread = null
        minecraftServer = null
        logger.info("[PrometheusMetrics] Metrics server stopped")
    }

    private fun handleClient(client: Socket) {
        Thread({
            client.use { socket ->
                try {
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val requestLine = reader.readLine() ?: return@use

                    // Consume remaining headers
                    while (reader.readLine()?.isNotEmpty() == true) { /* skip */ }

                    val output = socket.getOutputStream()

                    when {
                        requestLine.startsWith("GET /metrics") -> output.respond(
                            "200 OK",
                            buildString { appendLogisticsMetrics() },
                            "text/plain; version=0.0.4; charset=utf-8"
                        )
                        requestLine.substringBeforeLast(' ').substringBefore('?') == "GET /players" -> {
                            val players = getOnlinePlayers()
                            if (players == null) {
                                output.respond("503 Service Unavailable")
                            } else {
                                val body = Json.encodeToString(OnlinePlayers(players.size, players))
                                output.respond("200 OK", body, "application/json")
                            }
                        }
                        else -> output.respond("404 Not Found")
                    }
                    output.flush()
                } catch (e: Exception) {
                    logger.debug("[PrometheusMetrics] Error handling request: ${e.message}")
                }
            }
        }, "PrometheusMetrics-Handler").apply {
            isDaemon = true
            start()
        }
    }

    @Serializable
    private data class OnlinePlayers(val count: Int, val players: List<String>)

    private fun getOnlinePlayers(): List<String>? {
        val server = minecraftServer ?: return null
        val snapshot = server.submit<List<String>> {
            server.playerList.players.map { it.gameProfile.name }
        }
        return try {
            snapshot.get(1, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (e: Exception) {
            logger.debug("[PrometheusMetrics] Could not read online players", e)
            null
        }
    }

    private fun OutputStream.respond(status: String, body: String = "", contentType: String? = null) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            if (contentType != null) append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        write(headers.toByteArray(Charsets.UTF_8))
        write(bodyBytes)
    }

    private fun StringBuilder.appendLogisticsMetrics() {
        try {
            val logisticsManagerClass = Class.forName(
                "com.simibubi.create.content.logistics.packagerLink.LogisticsManager"
            )

            val getSummaryMethod = logisticsManagerClass.getMethod(
                "getSummaryOfNetwork",
                java.util.UUID::class.java,
                Boolean::class.javaPrimitiveType
            )

            val networkIds = getActiveNetworkIds()
            if (networkIds.isEmpty()) {
                logger.debug("[PrometheusMetrics] No active logistics networks found")
                return
            }

            appendLine("# HELP minecraft_create_storage_item_count Total count of items in a Create mod logistics storage network")
            appendLine("# TYPE minecraft_create_storage_item_count gauge")

            for (networkId in networkIds) {
                try {
                    val summary = getSummaryMethod.invoke(null, networkId, false) ?: continue
                    val summaryClass = summary.javaClass

                    // Use getStacksByCount() for sorted results
                    val getStacksMethod = summaryClass.getMethod("getStacksByCount")
                    val stacks = getStacksMethod.invoke(summary) as? List<*> ?: continue

                    for (bigItemStack in stacks) {
                        if (bigItemStack == null) continue
                        val bigItemStackClass = bigItemStack.javaClass

                        val stackField = bigItemStackClass.getField("stack")
                        val countField = bigItemStackClass.getField("count")

                        val itemStack = stackField.get(bigItemStack)
                        val count = countField.getInt(bigItemStack)

                        val itemId = getItemRegistryName(itemStack) ?: continue
                        val itemName = getItemDisplayName(itemStack) ?: itemId

                        appendLine("minecraft_create_storage_item_count{network=\"$networkId\",item_id=\"$itemId\",item_name=\"$itemName\"} $count")
                    }
                } catch (e: Exception) {
                    logger.warn("[PrometheusMetrics] Error processing network $networkId: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        } catch (e: ClassNotFoundException) {
            logger.warn("[PrometheusMetrics] Create mod not found, skipping logistics metrics")
        } catch (e: Exception) {
            logger.warn("[PrometheusMetrics] Error collecting logistics metrics: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getActiveNetworkIds(): Set<java.util.UUID> {
        return try {
            // Access Create.LOGISTICS.logisticsNetworks (public field)
            val createClass = Class.forName("com.simibubi.create.Create")
            val logisticsField = createClass.getField("LOGISTICS")
            val globalLogisticsManager = logisticsField.get(null)
                ?: run {
                    logger.warn("[PrometheusMetrics] LOGISTICS field is null")
                    return emptySet()
                }

            val networksField = globalLogisticsManager.javaClass.getField("logisticsNetworks")
            val networks = networksField.get(globalLogisticsManager) as? Map<java.util.UUID, *>
            if (networks == null) {
                logger.warn("[PrometheusMetrics] logisticsNetworks field is null")
                return emptySet()
            }
            logger.debug("[PrometheusMetrics] Found ${networks.size} logistics networks")
            networks.keys
        } catch (e: Exception) {
            logger.warn("[PrometheusMetrics] Error getting network IDs: ${e.javaClass.simpleName}: ${e.message}")
            emptySet()
        }
    }

    private fun getItemRegistryName(itemStack: Any): String? {
        return try {
            val getItemMethod = itemStack.javaClass.getMethod("getItem")
            val item = getItemMethod.invoke(itemStack)

            val builtInRegistriesClass = Class.forName("net.minecraft.core.registries.BuiltInRegistries")
            val itemRegistryField = builtInRegistriesClass.getField("ITEM")
            val itemRegistry = itemRegistryField.get(null)

            val getKeyMethod = itemRegistry.javaClass.getMethod("getKey", Any::class.java)
            val resourceLocation = getKeyMethod.invoke(itemRegistry, item)
            resourceLocation?.toString()
        } catch (e: Exception) {
            null
        }
    }

    private fun getItemDisplayName(itemStack: Any): String? {
        return try {
            // ItemStack.getHoverName() returns Component, then .getString() for plain text
            val getHoverNameMethod = itemStack.javaClass.getMethod("getHoverName")
            val component = getHoverNameMethod.invoke(itemStack)
            val getStringMethod = component.javaClass.getMethod("getString")
            getStringMethod.invoke(component)?.toString()
        } catch (e: Exception) {
            null
        }
    }
}
