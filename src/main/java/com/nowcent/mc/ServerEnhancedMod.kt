package com.nowcent.mc

import com.mojang.logging.LogUtils
import com.nowcent.mc.component.http.HttpResponse
import com.nowcent.mc.component.http.ServerHttp
import com.nowcent.mc.component.livingdeath.LivingDeathManager
import com.nowcent.mc.component.locationcache.logic.LocationCacheManager
import com.nowcent.mc.component.players.OnlinePlayersEndpoint
import com.nowcent.mc.component.prometheus.PrometheusManager
import com.nowcent.mc.component.prometheus.PrometheusMetrics
import com.nowcent.mc.component.task.TaskBoardEvents
import com.nowcent.mc.component.task.TaskBoardHttp
import net.neoforged.bus.api.IEventBus
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.server.ServerStartedEvent
import net.neoforged.neoforge.event.server.ServerStartingEvent
import net.neoforged.neoforge.event.server.ServerStoppingEvent

/**
 * @author orangeboyChen
 * @version 1.0
 * @date 2026/1/2 20:16
 */
const val MOD_ID = "serverenhancedmod"

@Mod(MOD_ID)
class ServerEnhancedMod(modEventBus: IEventBus, modContainer: ModContainer) {

    private val logger = LogUtils.getLogger()

    init {
        NeoForge.EVENT_BUS.register(this)
        NeoForge.EVENT_BUS.register(LivingDeathManager)
        NeoForge.EVENT_BUS.register(CommandRegistry)
        NeoForge.EVENT_BUS.register(PrometheusManager)
        NeoForge.EVENT_BUS.register(TaskBoardEvents)
        modContainer.registerConfig(ModConfig.Type.SERVER, Config.spec)
    }

    @SubscribeEvent
    fun onServerStarting(event: ServerStartingEvent) {
        LocationCacheManager.init(event.server)
        logger.info("[ServerEnhancedMod] Mod loaded successfully.")
    }

    @SubscribeEvent
    fun onServerStarted(event: ServerStartedEvent) {
        val server = event.server
        ServerHttp.start(
            Config.httpPort,
            mapOf(
                "/metrics" to { HttpResponse(200, PrometheusMetrics.collect(), "text/plain; version=0.0.4; charset=utf-8") },
                "/players" to { OnlinePlayersEndpoint.get(server) }
            ) + TaskBoardHttp.pages(),
            TaskBoardHttp.routes(server)
        )
    }

    @SubscribeEvent
    fun onServerStopping(event: ServerStoppingEvent) {
        ServerHttp.stop()
        LocationCacheManager.cleanup()
    }
}
