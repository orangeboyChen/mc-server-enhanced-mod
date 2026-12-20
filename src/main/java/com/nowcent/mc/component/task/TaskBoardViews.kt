package com.nowcent.mc.component.task

import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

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

    fun list(
        board: TaskBoard,
        tasks: List<BoardTask>,
        title: String,
        command: String,
        filter: TaskFilter,
        page: Int
    ): Component {
        val filtered = tasks.filter { filter.matches(board.status(it)) }
        return Component.literal("$title · ${filter.label}")
            .append("\n")
            .append(TaskMessages.link("[全服任务]", "/task list"))
            .append(" ")
            .append(TaskMessages.link("[我的任务]", "/task mine"))
            .append(" ")
            .append(TaskMessages.link("[任务组]", "/task group list"))
            .append("\n")
            .apply {
                for (choice in TaskFilter.entries) {
                    append(TaskMessages.link("[${choice.label}]", "$command ${choice.command}")).append(" ")
                }
                appendPage(filtered, page, "$command ${filter.command}") { row(board, it) }
            }
    }

    fun detail(board: TaskBoard, task: BoardTask, page: Int): Component {
        val children = board.children(task.id)
        return row(board, task)
            .apply {
                val parent = task.parentId?.let(board::task)
                if (parent != null) append("\n主任务 ").append(TaskMessages.taskLink(parent)).append(" ${parent.title}")
                val group = (task.groupId ?: parent?.groupId)?.let(board::group)
                if (group != null) append("\n任务组 ").append(TaskMessages.groupLink(group)).append(" ${group.title}")
                if (task.description.isNotEmpty()) append("\n${task.description}")
                if (children.isNotEmpty() || page != 1) {
                    append("\n子任务")
                    appendPage(children, page, "/task show ${task.id}") { row(board, it) }
                }
            }
    }

    fun groups(board: TaskBoard, page: Int): Component =
        Component.literal("任务组")
            .append("\n").append(TaskMessages.link("[全服任务]", "/task list"))
            .apply {
                appendPage(board.groups(), page, "/task group list") { group ->
                    TaskMessages.groupLink(group).append(" ${group.title} · ${board.groupTasks(group.id).size} 项任务")
                }
            }

    private fun row(board: TaskBoard, task: BoardTask): MutableComponent {
        val children = board.children(task.id)
        val assignees = task.assignees.joinToString("、", transform = board::playerName).ifEmpty { "未分配" }
        return TaskMessages.taskLink(task)
            .append(" ${task.title} · ${board.status(task).label} · $assignees")
            .apply {
                if (children.isNotEmpty()) append(" · 子任务 ${children.count { it.status == TaskStatus.DONE }}/${children.size}")
            }
    }

    private fun <T> MutableComponent.appendPage(items: List<T>, page: Int, command: String, render: (T) -> Component) {
        val pages = ((items.size - 1) / PAGE_SIZE + 1).coerceAtLeast(1)
        if (page > pages) throw TaskBoardException("只有 $pages 页。")
        if (items.isEmpty()) {
            append("\n当前列表为空。")
            return
        }
        items.drop((page - 1) * PAGE_SIZE).take(PAGE_SIZE).forEach { append("\n").append(render(it)) }
        if (pages > 1) {
            append("\n第 $page / $pages 页 ")
            if (page > 1) append(TaskMessages.link("[上一页]", "$command ${page - 1}")).append(" ")
            if (page < pages) append(TaskMessages.link("[下一页]", "$command ${page + 1}"))
        }
    }
}
