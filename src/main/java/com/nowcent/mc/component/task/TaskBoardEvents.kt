package com.nowcent.mc.component.task

import com.mojang.logging.LogUtils
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.storage.LevelResource
import net.neoforged.neoforge.common.UsernameCache
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.server.ServerStartedEvent
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.util.UUID

internal object TaskBoardEvents {
    private val logger = LogUtils.getLogger()

    @SubscribeEvent
    fun onServerStarted(event: ServerStartedEvent) {
        val server = event.server
        val cache = server.profileCache
        val playerData = server.getWorldPath(LevelResource.PLAYER_DATA_DIR)
        if (!Files.isDirectory(playerData)) return
        try {
            val profiles = Files.newDirectoryStream(playerData, "*.dat").use { files ->
                files.mapNotNull { path ->
                    val uuid = runCatching { UUID.fromString(path.fileName.toString().removeSuffix(".dat")) }.getOrNull()
                        ?: return@mapNotNull null
                    // A UUID lookup only consults the existing cache and never calls Mojang.
                    val name = UsernameCache.getLastKnownUsername(uuid) ?: cache?.get(uuid)?.orElse(null)?.name
                    name?.let { uuid to it }
                }.toMap()
            }
            TaskBoard.get(server).importPlayerNames(profiles)
        } catch (exception: IOException) {
            logger.warn("Could not read existing profiles for the task board", exception)
        } catch (exception: DirectoryIteratorException) {
            logger.warn("Could not read existing profiles for the task board", exception.cause)
        }
    }

    @SubscribeEvent
    fun onPlayerLogin(event: PlayerEvent.PlayerLoggedInEvent) {
        val player = event.entity as? ServerPlayer ?: return
        val server = player.server ?: return
        val board = TaskBoard.get(server)
        board.recordLogin(player.uuid, player.gameProfile.name)
        val openTasks = board.openTasks(player.uuid)
        if (openTasks.isNotEmpty()) {
            player.sendSystemMessage(TaskMessages.summary("上线提醒", board, openTasks))
        }
    }
}

internal object TaskMessages {
    fun link(label: String, command: String): MutableComponent =
        Component.literal(label).withStyle {
            it.withColor(ChatFormatting.AQUA).withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
        }

    fun taskLink(task: BoardTask): MutableComponent = link("[#${task.id}]", "/task show ${task.id}")

    fun groupLink(group: TaskGroup): MutableComponent =
        link("[组 #${group.id}]", "/task group show ${group.id}")

    fun summary(heading: String, board: TaskBoard, tasks: List<BoardTask>): Component =
        Component.literal("$heading：你有 ${tasks.size} 项未完成任务。")
            .apply {
                for (task in tasks.take(5)) {
                    append("\n").append(taskLink(task)).append(" ${task.title} · ${board.status(task).label}")
                }
            }
            .append("\n").append(link("[我的任务]", "/task mine"))
}
