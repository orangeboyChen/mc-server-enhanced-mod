package com.nowcent.mc.component.task

import com.mojang.brigadier.exceptions.CommandSyntaxException
import com.mojang.logging.LogUtils
import com.nowcent.mc.component.http.HttpResponse
import com.sun.net.httpserver.HttpExchange
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import net.minecraft.server.MinecraftServer
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.function.Supplier

internal object TaskBoardHttp {
    private const val MAX_ACTION_BYTES = 64 * 1024
    private const val JSON_TYPE = "application/json; charset=utf-8"
    private const val WEB_OPERATOR_NAME = "网页管理员"
    private val logger = LogUtils.getLogger()
    private val json = Json { encodeDefaults = true }

    fun pages(): Map<String, () -> HttpResponse> = mapOf(
        "/tasks" to asset("index.html", "text/html; charset=utf-8"),
        "/tasks/" to asset("index.html", "text/html; charset=utf-8"),
        "/tasks/board.css" to asset("board.css", "text/css; charset=utf-8"),
        "/tasks/board.js" to asset("board.js", "text/javascript; charset=utf-8")
    )

    fun routes(server: MinecraftServer): Map<String, (HttpExchange) -> HttpResponse> =
        mapOf("/tasks/api" to { exchange -> handle(server, exchange) })

    private fun asset(file: String, type: String): () -> HttpResponse {
        val body = requireNotNull(javaClass.getResourceAsStream("/taskboard/$file")).bufferedReader().use { it.readText() }
        return { HttpResponse(200, body, type) }
    }

    private fun handle(server: MinecraftServer, exchange: HttpExchange): HttpResponse {
        exchange.responseHeaders.set("Cache-Control", "no-store")
        if (exchange.requestMethod !in setOf("GET", "POST")) {
            exchange.responseHeaders.set("Allow", "GET, POST")
            return error(405, "仅支持 GET 和 POST。")
        }
        val action = if (exchange.requestMethod == "POST") {
            val contentType = exchange.requestHeaders.getFirst("Content-Type")?.substringBefore(';')?.trim()
            if (!"application/json".equals(contentType, ignoreCase = true)) return error(415, "请求必须使用 JSON。")
            val body = exchange.requestBody.readNBytes(MAX_ACTION_BYTES + 1)
            if (body.size > MAX_ACTION_BYTES) return error(413, "请求内容过长。")
            try {
                json.decodeFromString<Action>(body.toString(Charsets.UTF_8))
            } catch (_: SerializationException) {
                return error(400, "请求中的 JSON 无法解析。")
            }
        } else null

        return try {
            val result = server.submit(Supplier {
                val board = TaskBoard.get(server)
                val message = action?.let { apply(server, board, it) }
                snapshot(server, board, message)
            }).get()
            HttpResponse(200, json.encodeToString(result), JSON_TYPE)
        } catch (exception: ExecutionException) {
            when (val cause = exception.cause) {
                is TaskBoardConflict -> error(409, cause.message.orEmpty())
                is TaskBoardException, is CommandSyntaxException -> error(400, cause.message.orEmpty())
                else -> {
                    logger.error("Task board HTTP request failed", cause)
                    error(500, "服务端处理任务请求失败。")
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            error(503, "任务服务正在停止。")
        }
    }

    private fun apply(server: MinecraftServer, board: TaskBoard, action: Action): String {
        fun id(): Int = action.id ?: throw TaskBoardException("请指定编号。")
        return when (action.type) {
            "saveTask" -> {
                val task = if (action.id == null) {
                    board.create(action.title, action.parentId, action.description, action.groupId)
                } else {
                    board.edit(id(), action.title, action.description, action.groupId)
                }
                "已保存任务 #${task.id}。"
            }
            "saveGroup" -> {
                val group = if (action.id == null) board.createGroup(action.title) else board.renameGroup(id(), action.title)
                "已保存任务组 #${group.id}。"
            }
            "assign", "unassign" -> {
                val source = server.createCommandSourceStack()
                if (action.type == "assign") {
                    val players = TaskTargets.resolve(action.targets, source, board)
                    TaskAssignments.assign(server, board, id(), players, WEB_OPERATOR_NAME)
                } else {
                    val players = when {
                        action.assigneeId != null -> setOf(runCatching { UUID.fromString(action.assigneeId) }.getOrNull()
                            ?: throw TaskBoardException("负责人编号无效。"))
                        action.targets.isNotBlank() -> TaskTargets.resolve(action.targets, source, board)
                        else -> null
                    }
                    TaskAssignments.unassign(server, board, id(), players, WEB_OPERATOR_NAME)
                }
                "已更新任务 #${id()} 的负责人。"
            }
            "status" -> {
                val status = TaskStatus.entries.firstOrNull { it.name == action.status }
                    ?: throw TaskBoardException("请指定有效的任务状态。")
                board.setStatus(id(), status, null, true)
                "任务 #${id()} ${status.label}。"
            }
            "deleteTask" -> {
                val count = board.delete(id(), action.recursive, action.expectedTaskIds)
                "已删除 $count 项任务。"
            }
            "deleteGroup" -> {
                val count = board.deleteGroup(id(), action.recursive, action.expectedTaskIds)
                "已删除任务组 #${id()} 和 $count 项任务。"
            }
            "remindTask" -> TaskReminders.task(server, board, id())
            "remindPlayer" -> {
                val player = TaskTargets.resolveName(action.targets.trim(), board)
                TaskReminders.player(server, board, player)
            }
            else -> throw TaskBoardException("未知的任务操作。")
        }
    }

    private fun snapshot(server: MinecraftServer, board: TaskBoard, message: String?): Snapshot {
        val onlineIds = server.playerList.players.mapTo(mutableSetOf()) { it.uuid }
        val groups = board.groups().map { Group(it.id, it.title) }
        val tasks = board.list().flatMap { listOf(it) + board.children(it.id) }.map { task ->
            Task(
                task.id, task.parentId, task.groupId, task.title, task.description, board.status(task).name,
                task.assignees.map { Player(it.toString(), board.playerName(it), it in onlineIds) }
            )
        }
        val players = board.players().map { (id, name) -> Player(id.toString(), name, id in onlineIds) }.sortedBy { it.name.lowercase() }
        return Snapshot(groups, tasks, players, message)
    }

    private fun error(status: Int, message: String): HttpResponse =
        HttpResponse(status, json.encodeToString(ErrorResponse(message)), JSON_TYPE)

    @Serializable
    private data class Action(
        val type: String,
        val id: Int? = null,
        val parentId: Int? = null,
        val groupId: Int? = null,
        val title: String = "",
        val description: String = "",
        val targets: String = "",
        val assigneeId: String? = null,
        val status: String? = null,
        val recursive: Boolean = false,
        val expectedTaskIds: Set<Int>? = null
    )

    @Serializable private data class Group(val id: Int, val title: String)
    @Serializable private data class Player(val id: String, val name: String, val online: Boolean)
    @Serializable private data class ErrorResponse(val error: String)

    @Serializable
    private data class Task(
        val id: Int,
        val parentId: Int?,
        val groupId: Int?,
        val title: String,
        val description: String,
        val status: String,
        val assignees: List<Player>
    )

    @Serializable
    private data class Snapshot(
        val groups: List<Group>,
        val tasks: List<Task>,
        val players: List<Player>,
        val message: String?
    )
}
