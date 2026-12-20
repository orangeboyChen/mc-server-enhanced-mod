package com.nowcent.mc.component.task

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import java.util.UUID

internal object TaskReminders {
    fun task(server: MinecraftServer, board: TaskBoard, id: Int): String {
        val task = board.task(id)
        if (board.status(task) == TaskStatus.DONE) throw TaskBoardException("任务 #$id 已完成。")
        if (task.assignees.isEmpty()) throw TaskBoardException("任务 #$id 尚未分配。")
        val online = task.assignees.mapNotNull(server.playerList::getPlayer)
        if (online.isEmpty()) throw TaskBoardException("任务 #$id 的 ${task.assignees.size} 位负责人均离线。")
        for (player in online) {
            player.sendSystemMessage(
                Component.literal("任务催办 ").withStyle(ChatFormatting.GOLD)
                    .append(TaskMessages.taskLink(task))
                    .append(" ${task.title} · ${board.status(task).label}")
            )
        }
        return "任务 #$id 已催办 ${online.size} 位负责人，${task.assignees.size - online.size} 位离线。"
    }

    fun player(server: MinecraftServer, board: TaskBoard, id: UUID): String {
        val name = board.playerName(id)
        val player = server.playerList.getPlayer(id) ?: throw TaskBoardException("玩家 $name 当前离线。")
        val tasks = board.openTasks(id)
        if (tasks.isEmpty()) throw TaskBoardException("玩家 $name 没有未完成任务。")
        player.sendSystemMessage(TaskMessages.summary("任务催办", board, tasks))
        return "已催办 $name 的 ${tasks.size} 项任务。"
    }
}
