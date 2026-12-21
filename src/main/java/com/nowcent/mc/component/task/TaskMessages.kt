package com.nowcent.mc.component.task

import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

internal object TaskMessages {
    // Chat width and font are client settings. Budget space conservatively for vanilla chat.
    private const val ROW_COLUMNS = 48
    private const val MIN_TITLE_COLUMNS = 12
    private const val MAX_NAME_COLUMNS = 16
    private val separators = Regex("[\\p{Z}\\s]+")

    fun link(label: String, command: String): MutableComponent =
        Component.literal(label).withStyle {
            it.withColor(ChatFormatting.AQUA).withClickEvent(ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
        }

    fun taskLink(task: BoardTask): MutableComponent = link("[#${task.id}]", "/task show ${task.id}")

    fun groupLink(group: TaskGroup): MutableComponent =
        link("[组 #${group.id}]", "/task group show ${group.id}")

    fun clickHint(): Component = Component.literal("蓝色文字可点击").withStyle(ChatFormatting.GRAY)

    fun groupRow(group: TaskGroup, command: String, count: Int? = null): MutableComponent {
        val id = "[组 #${group.id}] "
        val countLabel = count?.let { " [$it 项]" }.orEmpty()
        val title = clip(singleLine(group.title), ROW_COLUMNS - columns(id) - columns(countLabel))
        return link(id + title, command).append(countLabel)
    }

    fun taskRow(
        board: TaskBoard,
        task: BoardTask,
        indent: String = "",
        contextOnly: Boolean = false,
        showAssignees: Boolean = true
    ): MutableComponent {
        val status = board.status(task)
        val (marker, color) = when (status) {
            TaskStatus.TODO -> "[ ]" to ChatFormatting.GRAY
            TaskStatus.DONE -> "[x]" to ChatFormatting.GREEN
        }
        val taskId = "[#${task.id}] "
        val progress = progress(board.children(task.id))
        val flags = if (contextOnly) " [上级]" else ""
        val remaining = ROW_COLUMNS - columns("$indent$marker $taskId$progress$flags")
        val title = singleLine(task.title)
        val owner = if (showAssignees) {
            val spaceForName = remaining - minOf(MIN_TITLE_COLUMNS, columns(title))
            assigneeSummary(board, task, spaceForName)
        } else ""
        return Component.literal(indent)
            .append(Component.literal("$marker ").withStyle(color))
            .append(link(taskId + clip(title, remaining - columns(owner)), "/task show ${task.id}"))
            .append(progress).append(owner).append(flags)
    }

    fun progress(children: List<BoardTask>): String = if (children.isEmpty()) "" else {
        " [${children.count { it.status == TaskStatus.DONE }}/${children.size}]"
    }

    fun taskNotice(heading: String, board: TaskBoard, task: BoardTask): Component =
        Component.literal(heading).withStyle(ChatFormatting.GOLD)
            .append("\n").append(taskRow(board, task, showAssignees = false))
            .append("\n").append(clickHint())

    fun assignmentNotice(prefix: String, task: BoardTask): Component =
        Component.literal(prefix).append(singleLine(task.title)).append("。")
            .append(link("[点击查看]", "/task show ${task.id}"))
            .append("\n").append(clickHint())

    fun summary(heading: String, board: TaskBoard, tasks: List<BoardTask>): Component =
        Component.literal("$heading：你有 ${tasks.size} 项未完成任务。")
            .apply {
                for (task in tasks.take(5)) {
                    append("\n").append(taskRow(board, task, showAssignees = false))
                }
            }
            .append("\n").append(link("[我的任务]", "/task mine"))
            .append(" ").append(clickHint())

    private fun assigneeSummary(board: TaskBoard, task: BoardTask, available: Int): String {
        val first = task.assignees.firstOrNull() ?: return " [未分配]"
        val extra = if (task.assignees.size > 1) " +${task.assignees.size - 1}" else ""
        val nameColumns = (available - columns(" @$extra")).coerceIn(1, MAX_NAME_COLUMNS)
        return " @${clip(singleLine(board.playerName(first)), nameColumns)}$extra"
    }

    private fun singleLine(text: String): String = text.replace(separators, " ").trim()

    private fun columns(text: String): Int = text.codePoints().map(::columnWidth).sum()

    private fun columnWidth(codePoint: Int): Int = if (codePoint < 0x80 || codePoint == 0x2026) 1 else 2

    private fun clip(text: String, limit: Int): String {
        if (limit <= 0) return ""
        if (columns(text) <= limit) return text
        val widthBeforeEllipsis = limit - 1
        var offset = 0
        var width = 0
        while (offset < text.length) {
            val codePoint = text.codePointAt(offset)
            width += columnWidth(codePoint)
            if (width > widthBeforeEllipsis) break
            offset += Character.charCount(codePoint)
        }
        return text.substring(0, offset).trimEnd() + "…"
    }
}
