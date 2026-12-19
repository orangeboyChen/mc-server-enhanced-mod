package com.nowcent.mc.component.players

import com.mojang.logging.LogUtils
import com.nowcent.mc.component.http.HttpResponse
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.minecraft.server.MinecraftServer
import java.util.concurrent.TimeUnit

object OnlinePlayersEndpoint {
    private val logger = LogUtils.getLogger()

    fun get(server: MinecraftServer): HttpResponse {
        val snapshot = server.submit<List<String>> {
            server.playerList.players.map { it.gameProfile.name }
        }
        val players = try {
            snapshot.get(1, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return HttpResponse(503)
        } catch (e: Exception) {
            logger.debug("[OnlinePlayers] Could not read online players", e)
            return HttpResponse(503)
        }
        return HttpResponse(200, Json.encodeToString(OnlinePlayers(players.size, players)), "application/json")
    }

    @Serializable
    private data class OnlinePlayers(val count: Int, val players: List<String>)
}
