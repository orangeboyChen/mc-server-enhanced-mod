package com.nowcent.mc.component.task

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.saveddata.SavedData
import java.util.Locale
import java.util.UUID

internal enum class TaskStatus(val label: String) {
    TODO("待办"),
    IN_PROGRESS("进行中"),
    DONE("已完成")
}

internal data class BoardTask(
    val id: Int,
    val title: String,
    val parentId: Int? = null,
    val description: String = "",
    val status: TaskStatus = TaskStatus.TODO,
    val assignees: Set<UUID> = emptySet(),
    val groupId: Int? = null
)

internal data class TaskGroup(val id: Int, val title: String)

internal class TaskBoardException(message: String) : IllegalArgumentException(message)

internal class TaskBoard private constructor(
    private var nextId: Int = 1,
    private val tasks: MutableMap<Int, BoardTask> = mutableMapOf(),
    private val playerNames: MutableMap<UUID, String> = mutableMapOf(),
    private var nextGroupId: Int = 1,
    private val groups: MutableMap<Int, TaskGroup> = mutableMapOf()
) : SavedData() {
    fun task(id: Int): BoardTask = tasks[id] ?: throw TaskBoardException("找不到任务 #$id。")

    fun children(id: Int): List<BoardTask> = tasks.values.filter { it.parentId == id }.sortedBy { it.id }

    fun list(assignee: UUID? = null): List<BoardTask> =
        tasks.values.filter { if (assignee == null) it.parentId == null else assignee in it.assignees }
            .sortedByDescending { it.id }

    fun openTasks(assignee: UUID): List<BoardTask> = list(assignee).filter { status(it) != TaskStatus.DONE }

    fun status(task: BoardTask): TaskStatus {
        val children = children(task.id)
        return when {
            children.isEmpty() -> task.status
            children.all { it.status == TaskStatus.DONE } -> TaskStatus.DONE
            children.any { it.status != TaskStatus.TODO } -> TaskStatus.IN_PROGRESS
            else -> TaskStatus.TODO
        }
    }

    fun create(
        title: String,
        parentId: Int? = null,
        description: String = "",
        groupId: Int? = null
    ): BoardTask {
        val parent = parentId?.let(::task)
        if (parent?.parentId != null) throw TaskBoardException("子任务只能建在主任务下。")
        if (parent != null && groupId != null) throw TaskBoardException("子任务跟随主任务所在的任务组。")
        groupId?.let(::group)
        val cleanTitle = taskTitle(title)
        if (nextId == Int.MAX_VALUE) throw TaskBoardException("任务编号已用尽。")
        if (parent != null && parent.status != TaskStatus.TODO) update(parent.copy(status = TaskStatus.TODO))
        return update(BoardTask(nextId++, cleanTitle, parentId, description.trim(), groupId = groupId))
    }

    fun edit(id: Int, title: String, description: String, groupId: Int?): BoardTask {
        val task = task(id)
        if (task.parentId != null && groupId != null) throw TaskBoardException("子任务跟随主任务所在的任务组。")
        groupId?.let(::group)
        return update(task.copy(title = taskTitle(title), description = description.trim(), groupId = groupId))
    }

    fun rename(id: Int, title: String): BoardTask = update(task(id).copy(title = taskTitle(title)))

    fun describe(id: Int, description: String): BoardTask = update(task(id).copy(description = description.trim()))

    fun assign(id: Int, players: Set<UUID>): BoardTask {
        val task = task(id)
        return update(task.copy(assignees = task.assignees + players))
    }

    fun unassign(id: Int, players: Set<UUID>?): BoardTask {
        val task = task(id)
        return update(task.copy(assignees = players?.let { task.assignees - it } ?: emptySet()))
    }

    fun setStatus(id: Int, status: TaskStatus, actor: UUID?, isAdmin: Boolean): BoardTask {
        val task = task(id)
        if (!isAdmin && (actor !in task.assignees || status == TaskStatus.TODO)) {
            throw TaskBoardException("只有任务负责人或管理员可以更新任务进度，重开需要管理员权限。")
        }
        if (children(id).isNotEmpty()) {
            throw TaskBoardException("任务 #$id 的进度由子任务决定，请更新对应的子任务。")
        }
        if (status == task.status) return task
        if (task.status == TaskStatus.DONE && status != TaskStatus.TODO) {
            throw TaskBoardException("任务已完成，请先由管理员重开。")
        }
        return update(task.copy(status = status))
    }

    fun delete(id: Int, recursive: Boolean): Int {
        val task = task(id)
        val children = children(id)
        if (!recursive && children.isNotEmpty()) {
            throw TaskBoardException("任务 #$id 有 ${children.size} 个子任务。整组删除请用 /task delete $id recursive。")
        }
        tasks.remove(task.id)
        children.forEach { tasks.remove(it.id) }
        setDirty()
        return 1 + children.size
    }

    fun group(id: Int): TaskGroup = groups[id] ?: throw TaskBoardException("找不到任务组 #$id。")

    fun groups(): List<TaskGroup> = groups.values.sortedByDescending { it.id }

    fun groupTasks(id: Int): List<BoardTask> = list().filter { it.groupId == id }

    fun createGroup(title: String): TaskGroup {
        val cleanTitle = title.trim().ifEmpty { throw TaskBoardException("任务组名称不能为空。") }
        if (nextGroupId == Int.MAX_VALUE) throw TaskBoardException("任务组编号已用尽。")
        val group = TaskGroup(nextGroupId++, cleanTitle)
        groups[group.id] = group
        setDirty()
        return group
    }

    fun renameGroup(id: Int, title: String): TaskGroup {
        val group = group(id).copy(title = title.trim().ifEmpty { throw TaskBoardException("任务组名称不能为空。") })
        if (groups.put(id, group) != group) setDirty()
        return group
    }

    fun moveToGroup(id: Int, groupId: Int?): BoardTask {
        val task = task(id)
        if (task.parentId != null) throw TaskBoardException("子任务跟随主任务所在的任务组。")
        groupId?.let(::group)
        return update(task.copy(groupId = groupId))
    }

    fun deleteGroup(id: Int, recursive: Boolean): Int {
        group(id)
        val roots = groupTasks(id).mapTo(mutableSetOf()) { it.id }
        if (!recursive && roots.isNotEmpty()) {
            throw TaskBoardException("任务组 #$id 有 ${roots.size} 项主任务。整组删除请用 /task group delete $id recursive。")
        }
        val before = tasks.size
        tasks.values.removeIf { it.id in roots || it.parentId in roots }
        groups.remove(id)
        setDirty()
        return before - tasks.size
    }

    fun playerId(name: String): UUID? =
        playerNames.entries.firstOrNull { it.value.equals(name, ignoreCase = true) }?.key

    fun playerName(id: UUID): String = playerNames[id] ?: id.toString()

    fun knownPlayerNames(): Collection<String> = playerNames.values

    fun players(): Map<UUID, String> = playerNames.toMap()

    fun recordLogin(id: UUID, name: String) {
        if (playerNames[id] == name) return
        playerId(name)?.let(playerNames::remove)
        playerNames[id] = name
        setDirty()
    }

    fun importPlayerNames(profiles: Map<UUID, String>) {
        val uniqueNames = profiles.entries.groupBy { it.value.lowercase(Locale.ROOT) }
        for (entries in uniqueNames.values) {
            val (id, name) = entries.singleOrNull() ?: continue
            if (id !in playerNames && playerId(name) == null) recordLogin(id, name)
        }
    }

    private fun update(task: BoardTask): BoardTask {
        if (tasks.put(task.id, task) != task) setDirty()
        return task
    }

    private fun taskTitle(title: String): String =
        title.trim().ifEmpty { throw TaskBoardException("任务标题不能为空。") }

    override fun save(tag: CompoundTag, registries: HolderLookup.Provider): CompoundTag {
        tag.putInt("nextId", nextId)
        tag.putInt("nextGroupId", nextGroupId)
        tag.put("tasks", ListTag().apply {
            for (task in tasks.values) {
                add(CompoundTag().apply {
                    putInt("id", task.id)
                    task.parentId?.let { putInt("parentId", it) }
                    task.groupId?.let { putInt("groupId", it) }
                    putString("title", task.title)
                    putString("description", task.description)
                    putString("status", task.status.name)
                    put("assignees", ListTag().apply {
                        for (uuid in task.assignees) add(CompoundTag().apply { putUUID("uuid", uuid) })
                    })
                })
            }
        })
        tag.put("players", CompoundTag().apply {
            playerNames.forEach { (uuid, name) -> putString(uuid.toString(), name) }
        })
        tag.put("groups", ListTag().apply {
            for (group in groups.values) {
                add(CompoundTag().apply {
                    putInt("id", group.id)
                    putString("title", group.title)
                })
            }
        })
        return tag
    }

    companion object {
        private const val DATA_NAME = "serverenhancedmod_tasks"
        private val factory: Factory<TaskBoard> = Factory({ TaskBoard() }, { tag, _ -> load(tag) }, null)

        fun get(server: MinecraftServer): TaskBoard = server.overworld().dataStorage.computeIfAbsent(factory, DATA_NAME)

        private fun load(tag: CompoundTag): TaskBoard {
            val taskList = tag.getList("tasks", Tag.TAG_COMPOUND.toInt())
            val tasks = (0 until taskList.size).associate { index ->
                val entry = taskList.getCompound(index)
                val id = entry.getInt("id")
                val assignees = entry.getList("assignees", Tag.TAG_COMPOUND.toInt())
                id to BoardTask(
                    id = id,
                    title = entry.getString("title"),
                    parentId = entry.getInt("parentId").takeIf { it != 0 },
                    description = entry.getString("description"),
                    status = TaskStatus.valueOf(entry.getString("status")),
                    assignees = (0 until assignees.size).mapTo(mutableSetOf()) { assignees.getCompound(it).getUUID("uuid") },
                    groupId = entry.getInt("groupId").takeIf { it != 0 }
                )
            }.toMutableMap()
            val groupList = tag.getList("groups", Tag.TAG_COMPOUND.toInt())
            val groups = (0 until groupList.size).associate { index ->
                val entry = groupList.getCompound(index)
                val id = entry.getInt("id")
                id to TaskGroup(id, entry.getString("title"))
            }.toMutableMap()
            val names = tag.getCompound("players")
            return TaskBoard(
                nextId = maxOf(tag.getInt("nextId"), (tasks.keys.maxOrNull() ?: 0) + 1),
                tasks = tasks,
                playerNames = names.allKeys.associate { UUID.fromString(it) to names.getString(it) }.toMutableMap(),
                nextGroupId = maxOf(tag.getInt("nextGroupId"), (groups.keys.maxOrNull() ?: 0) + 1),
                groups = groups
            )
        }
    }
}
