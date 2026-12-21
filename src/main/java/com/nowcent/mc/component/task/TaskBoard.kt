package com.nowcent.mc.component.task

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.saveddata.SavedData
import java.nio.file.attribute.FileTime
import java.util.UUID

internal enum class TaskStatus(val label: String) {
    TODO("待办"),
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

internal data class SavedPlayerName(val id: UUID, val name: String, val lastSaved: FileTime)

internal class TaskBoardException(message: String) : IllegalArgumentException(message)

internal class TaskBoardConflict(message: String) : IllegalStateException(message)

internal class TaskBoard private constructor(
    private var nextId: Int = 1,
    private val tasks: MutableMap<Int, BoardTask> = mutableMapOf(),
    private val playerNames: MutableMap<UUID, String> = mutableMapOf(),
    private val historicalPlayerNames: MutableMap<UUID, String> = mutableMapOf(),
    private var nextGroupId: Int = 1,
    private val groups: MutableMap<Int, TaskGroup> = mutableMapOf()
) : SavedData() {
    private val childrenByParent = mutableMapOf<Int, MutableSet<Int>>()

    init {
        tasks.values.forEach(::indexChild)
    }

    fun task(id: Int): BoardTask = tasks[id] ?: throw TaskBoardException("找不到任务 #$id。")

    fun children(id: Int): List<BoardTask> = childIds(id).sorted().map(tasks::getValue)

    fun list(assignee: UUID? = null): List<BoardTask> =
        tasks.values.filter { if (assignee == null) it.parentId == null else assignee in it.assignees }
            .sortedByDescending { it.id }

    fun openTasks(assignee: UUID): List<BoardTask> = list(assignee).filter { status(it) != TaskStatus.DONE }

    fun status(task: BoardTask): TaskStatus {
        val children = childIds(task.id)
        if (children.isEmpty()) return task.status
        return if (children.all { tasks.getValue(it).status == TaskStatus.DONE }) TaskStatus.DONE else TaskStatus.TODO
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
        val cleanDescription = storedText(description, "任务说明")
        if (nextId == Int.MAX_VALUE) throw TaskBoardException("任务编号已用尽。")
        if (parent != null && parent.status != TaskStatus.TODO) update(parent.copy(status = TaskStatus.TODO))
        return update(BoardTask(nextId++, cleanTitle, parentId, cleanDescription, groupId = groupId))
    }

    fun edit(id: Int, title: String, description: String, groupId: Int?): BoardTask {
        val task = task(id)
        if (task.parentId != null && groupId != null) throw TaskBoardException("子任务跟随主任务所在的任务组。")
        groupId?.let(::group)
        return update(task.copy(title = taskTitle(title), description = storedText(description, "任务说明"), groupId = groupId))
    }

    fun rename(id: Int, title: String): BoardTask = update(task(id).copy(title = taskTitle(title)))

    fun describe(id: Int, description: String): BoardTask =
        update(task(id).copy(description = storedText(description, "任务说明")))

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
        if (childIds(id).isNotEmpty()) {
            throw TaskBoardException("任务 #$id 的进度由子任务决定，请更新对应的子任务。")
        }
        if (status == task.status) return task
        return update(task.copy(status = status))
    }

    fun delete(id: Int, recursive: Boolean, expectedTaskIds: Set<Int>? = null): Int {
        task(id)
        val children = childIds(id)
        if (!recursive && children.isNotEmpty()) {
            throw TaskBoardException("任务 #$id 有 ${children.size} 个子任务。整组删除请用 /task delete $id recursive。")
        }
        return removeTasks(children + id, expectedTaskIds)
    }

    fun group(id: Int): TaskGroup = groups[id] ?: throw TaskBoardException("找不到任务组 #$id。")

    fun groups(): List<TaskGroup> = groups.values.sortedByDescending { it.id }

    fun groupTasks(id: Int): List<BoardTask> = list().filter { it.groupId == id }

    fun createGroup(title: String): TaskGroup {
        val cleanTitle = requiredText(title, "任务组名称")
        if (nextGroupId == Int.MAX_VALUE) throw TaskBoardException("任务组编号已用尽。")
        val group = TaskGroup(nextGroupId++, cleanTitle)
        groups[group.id] = group
        setDirty()
        return group
    }

    fun renameGroup(id: Int, title: String): TaskGroup {
        val group = group(id).copy(title = requiredText(title, "任务组名称"))
        if (groups.put(id, group) != group) setDirty()
        return group
    }

    fun moveToGroup(id: Int, groupId: Int?): BoardTask {
        val task = task(id)
        if (task.parentId != null) throw TaskBoardException("子任务跟随主任务所在的任务组。")
        groupId?.let(::group)
        return update(task.copy(groupId = groupId))
    }

    fun deleteGroup(id: Int, recursive: Boolean, expectedTaskIds: Set<Int>? = null): Int {
        group(id)
        val roots = tasks.values.filter { it.groupId == id }.mapTo(mutableSetOf()) { it.id }
        if (!recursive && roots.isNotEmpty()) {
            throw TaskBoardException("任务组 #$id 有 ${roots.size} 项主任务。整组删除请用 /task group delete $id recursive。")
        }
        val ids = roots.flatMapTo(roots.toMutableSet(), ::childIds)
        val deleted = removeTasks(ids, expectedTaskIds)
        groups.remove(id)
        setDirty()
        return deleted
    }

    fun playerId(name: String): UUID? {
        playerNames.entries.firstOrNull { it.value == name }?.let { return it.key }
        val matches = playerNames.entries.filter { it.value.equals(name, ignoreCase = true) }
        if (matches.size > 1) throw TaskBoardException("玩家名 $name 有多个匹配，请按原样输入大小写。")
        return matches.singleOrNull()?.key
    }

    fun playerName(id: UUID): String = playerNames[id] ?: historicalPlayerNames[id] ?: "未知玩家"

    fun knownPlayerNames(): Collection<String> = playerNames.values

    fun players(): Map<UUID, String> = playerNames.toMap()

    fun recordLogin(id: UUID, name: String) {
        if (playerNames[id] == name) return
        playerNames.entries.firstOrNull { it.value == name }?.key?.let { previousId ->
            historicalPlayerNames[previousId] = name
            playerNames.remove(previousId)
        }
        historicalPlayerNames.remove(id)
        playerNames[id] = name
        setDirty()
    }

    fun importPlayerNames(profiles: List<SavedPlayerName>) {
        for ((name, entries) in profiles.groupBy { it.name }) {
            if (name !in playerNames.values) {
                val latest = entries.maxBy { it.lastSaved }
                if (latest.id !in playerNames && entries.count { it.lastSaved == latest.lastSaved } == 1) {
                    recordLogin(latest.id, name)
                }
            }
            for (entry in entries) {
                if (entry.id !in playerNames && historicalPlayerNames.putIfAbsent(entry.id, name) == null) setDirty()
            }
        }
    }

    private fun update(task: BoardTask): BoardTask {
        val previous = tasks.put(task.id, task)
        if (previous == null) indexChild(task)
        if (previous != task) setDirty()
        return task
    }

    private fun indexChild(task: BoardTask) {
        task.parentId?.let { childrenByParent.getOrPut(it, ::mutableSetOf).add(task.id) }
    }

    private fun childIds(id: Int): Set<Int> = childrenByParent[id].orEmpty()

    private fun removeTasks(ids: Set<Int>, expectedTaskIds: Set<Int>?): Int {
        if (expectedTaskIds != null && ids != expectedTaskIds) {
            throw TaskBoardConflict("删除范围已变化，请刷新任务板后重试。")
        }
        for (id in ids) {
            val parentId = tasks.remove(id)?.parentId ?: continue
            val siblings = childrenByParent.getValue(parentId)
            siblings.remove(id)
            if (siblings.isEmpty()) childrenByParent.remove(parentId)
        }
        if (ids.isNotEmpty()) setDirty()
        return ids.size
    }

    private fun taskTitle(title: String): String = requiredText(title, "任务标题")

    private fun requiredText(value: String, label: String): String =
        storedText(value, label).ifEmpty { throw TaskBoardException("${label}不能为空。") }

    private fun storedText(value: String, label: String): String {
        val trimmed = value.trim()
        // NBT writes Java's modified UTF-8. A supplementary character takes six bytes.
        val bytes = trimmed.sumOf { char ->
            when (char.code) {
                in 1..0x7f -> 1L
                in 0..0x7ff -> 2L
                else -> 3L
            }
        }
        if (bytes > 0xffff) throw TaskBoardException("${label}超过 Minecraft 存档的文本长度上限，请缩短后重试。")
        return trimmed
    }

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
        tag.put("players", saveNames(playerNames))
        tag.put("historicalPlayerNames", saveNames(historicalPlayerNames))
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

    private fun saveNames(names: Map<UUID, String>): CompoundTag = CompoundTag().apply {
        names.forEach { (uuid, name) -> putString(uuid.toString(), name) }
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
            return TaskBoard(
                nextId = maxOf(tag.getInt("nextId"), (tasks.keys.maxOrNull() ?: 0) + 1),
                tasks = tasks,
                playerNames = loadNames(tag.getCompound("players")),
                historicalPlayerNames = loadNames(tag.getCompound("historicalPlayerNames")),
                nextGroupId = maxOf(tag.getInt("nextGroupId"), (groups.keys.maxOrNull() ?: 0) + 1),
                groups = groups
            )
        }

        private fun loadNames(tag: CompoundTag): MutableMap<UUID, String> =
            tag.allKeys.associate { UUID.fromString(it) to tag.getString(it) }.toMutableMap()
    }
}
