package com.nowcent.mc.component.task

import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent
import java.util.UUID

internal enum class TaskFilter(val label: String) {
    OPEN("未完成"),
    DONE("已完成"),
    ALL("全部");

    val command: String get() = name.lowercase()

    fun matches(status: TaskStatus): Boolean = when (this) {
        OPEN -> status != TaskStatus.DONE
        DONE -> status == TaskStatus.DONE
        ALL -> true
    }
}

internal object TaskBoardViews {
    private const val PAGE_SIZE = 8

    private data class TreeEntry(val root: BoardTask, val task: BoardTask)

    fun tree(
        board: TaskBoard,
        roots: List<BoardTask>,
        title: String,
        command: String,
        filter: TaskFilter,
        page: Int,
        assignee: UUID? = null
    ): Component {
        val entries = roots.groupBy { it.groupId }.entries.sortedByDescending { it.key ?: 0 }
            .flatMap { (_, groupedRoots) ->
                groupedRoots.flatMap { root ->
                    (listOf(root) + board.children(root.id))
                        .filter { (assignee == null || assignee in it.assignees) && filter.matches(board.status(it)) }
                        .map { TreeEntry(root, it) }
                }
            }
        return Component.literal("$title [${filter.label}]")
            .append(" ").append(TaskMessages.clickHint())
            .append("\n")
            .append(TaskMessages.link("[全服任务]", "/task list ${filter.command}"))
            .append(" ")
            .append(TaskMessages.link("[我的任务]", "/task mine ${filter.command}"))
            .append(" ")
            .append(TaskMessages.link("[任务组]", "/task group list"))
            .append("\n")
            .apply {
                for (choice in TaskFilter.entries) {
                    append(TaskMessages.link("[${choice.label}]", "$command ${choice.command}")).append(" ")
                }
                appendPage(entries, page, "$command ${filter.command}") { visible ->
                    for ((groupId, groupEntries) in visible.groupBy { it.root.groupId }) {
                        val group = groupId?.let(board::group)
                        append("\n")
                        if (group == null) append("未分组")
                        else append(TaskMessages.groupRow(group, "/task group show ${group.id} ${filter.command}"))
                        val branches = groupEntries.groupBy { it.root }.entries.toList()
                        branches.forEachIndexed { index, (root, branch) ->
                            val lastRoot = index == branches.lastIndex
                            append("\n").append(
                                TaskMessages.taskRow(board, root, branchPrefix(lastRoot), branch.none { it.task.id == root.id })
                            )
                            val childIndent = if (lastRoot) "   " else "│  "
                            val children = branch.map { it.task }.filter { it.id != root.id }
                            children.forEachIndexed { childIndex, child ->
                                val indent = childIndent + branchPrefix(childIndex == children.lastIndex)
                                append("\n").append(TaskMessages.taskRow(board, child, indent))
                            }
                        }
                    }
                }
            }
    }

    fun detail(board: TaskBoard, task: BoardTask, page: Int): Component {
        val children = board.children(task.id)
        return TaskMessages.taskLink(task).append(" ").append(task.title)
            .append("\n状态 ${board.status(task).label}").append(TaskMessages.progress(children))
            .append("\n负责人")
            .apply {
                if (task.assignees.isEmpty()) append(" 未分配")
                else for (id in task.assignees) append(" @${board.playerName(id)}")
                val parent = task.parentId?.let(board::task)
                if (parent != null) append("\n主任务 ").append(TaskMessages.taskLink(parent)).append(" ").append(parent.title)
                val group = (task.groupId ?: parent?.groupId)?.let(board::group)
                if (group != null) append("\n任务组 ").append(TaskMessages.groupLink(group)).append(" ").append(group.title)
                if (task.description.isNotEmpty()) append("\n").append(task.description)
                if (children.isNotEmpty() || page != 1) {
                    append("\n子任务")
                    appendPage(children, page, "/task show ${task.id}") { visible ->
                        visible.forEachIndexed { index, child ->
                            append("\n").append(TaskMessages.taskRow(board, child, branchPrefix(index == visible.lastIndex)))
                        }
                    }
                }
            }
            .append("\n").append(TaskMessages.clickHint())
    }

    fun groups(board: TaskBoard, page: Int): Component =
        Component.literal("任务组")
            .append(" ").append(TaskMessages.clickHint())
            .append("\n").append(TaskMessages.link("[全服任务]", "/task list"))
            .apply {
                appendPage(board.groups(), page, "/task group list") { visible ->
                    for (group in visible) {
                        append("\n").append(
                            TaskMessages.groupRow(group, "/task group show ${group.id}", board.groupTasks(group.id).size)
                        )
                    }
                }
            }

    private fun branchPrefix(last: Boolean): String = if (last) "└─ " else "├─ "

    private fun <T> MutableComponent.appendPage(
        items: List<T>,
        page: Int,
        command: String,
        render: MutableComponent.(List<T>) -> Unit
    ) {
        val pages = ((items.size - 1) / PAGE_SIZE + 1).coerceAtLeast(1)
        if (page > pages) throw TaskBoardException("只有 $pages 页。")
        if (items.isEmpty()) {
            append("\n当前列表为空。")
            return
        }
        render(items.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE))
        if (pages > 1) {
            append("\n第 $page / $pages 页 ")
            if (page > 1) append(TaskMessages.link("[上一页]", "$command ${page - 1}")).append(" ")
            if (page < pages) append(TaskMessages.link("[下一页]", "$command ${page + 1}"))
        }
    }
}
