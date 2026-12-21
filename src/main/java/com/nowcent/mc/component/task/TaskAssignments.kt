package com.nowcent.mc.component.task

import net.minecraft.server.MinecraftServer
import java.util.UUID

internal object TaskAssignments {
    fun assign(server: MinecraftServer, board: TaskBoard, id: Int, players: Set<UUID>, actor: String): BoardTask =
        update(server, board, id, actor) { board.assign(id, players) }

    fun unassign(server: MinecraftServer, board: TaskBoard, id: Int, players: Set<UUID>?, actor: String): BoardTask =
        update(server, board, id, actor) { board.unassign(id, players) }

    private fun update(server: MinecraftServer, board: TaskBoard, id: Int, actor: String, change: () -> BoardTask): BoardTask {
        val before = board.task(id).assignees
        val task = change()
        notify(server, task, task.assignees - before, "${actor}给你分配了一项任务：")
        notify(server, task, before - task.assignees, "${actor}取消了你的一项任务分配：")
        return task
    }

    private fun notify(server: MinecraftServer, task: BoardTask, recipients: Set<UUID>, prefix: String) {
        val online = recipients.mapNotNull(server.playerList::getPlayer)
        if (online.isEmpty()) return
        val message = TaskMessages.assignmentNotice(prefix, task)
        online.forEach { it.sendSystemMessage(message) }
    }
}
