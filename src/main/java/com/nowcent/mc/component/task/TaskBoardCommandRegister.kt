package com.nowcent.mc.component.task

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.nowcent.mc.ComponentCommandRegister
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands.argument
import net.minecraft.commands.Commands.literal
import net.minecraft.network.chat.Component

private typealias Source = CommandSourceStack
private typealias Context = CommandContext<Source>

internal class TaskBoardCommandRegister : ComponentCommandRegister {
    override fun buildCommand(): LiteralArgumentBuilder<Source> =
        literal("task").executes { showTasks(it, false, TaskFilter.OPEN, 1) }
            .then(taskList("list", false))
            .then(taskList("mine", true))
            .then(literal("show").then(paged(number("id")) { context, page ->
                run(context) { context.reply(TaskBoardViews.detail(this, task(context.number("id")), page)) }
            }))
            .then(literal("done").then(number("id").executes { changeStatus(it, TaskStatus.DONE) }))
            .then(admin("reopen").then(number("id").executes { changeStatus(it, TaskStatus.TODO) }))
            .then(admin("create").then(text("title").executes { context ->
                run(context) { context.saved("已创建", create(context.text("title"))) }
            }))
            .then(admin("subtask").then(number("id").then(text("title").executes { context ->
                run(context) { context.saved("已创建子任务", create(context.text("title"), context.number("id"))) }
            })))
            .then(admin("rename").then(number("id").then(text("title").executes { context ->
                run(context) { context.saved("已重命名", rename(context.number("id"), context.text("title"))) }
            })))
            .then(admin("describe").then(number("id")
                .then(literal("set").then(text("description").executes { describe(it, it.text("description")) }))
                .then(literal("clear").executes { describe(it, "") })))
            .then(admin("assign").then(number("id").then(targets("players", true).executes { context ->
                run(context) {
                    val players = TaskTargets.resolve(context.text("players"), context.source, this)
                    val task = TaskAssignments.assign(context.source.server, this, context.number("id"), players, context.actorName())
                    context.saved("已更新分配", task)
                }
            })))
            .then(admin("unassign").then(number("id")
                .executes { unassign(it, false) }
                .then(targets("players", true).executes { unassign(it, true) })))
            .then(admin("delete").then(number("id")
                .executes { delete(it, false) }
                .then(literal("recursive").executes { delete(it, true) })))
            .then(admin("remind")
                .then(literal("task").then(number("id").executes { context ->
                    run(context) { context.reply(TaskReminders.task(context.source.server, this, context.number("id"))) }
                }))
                .then(literal("player").then(targets("player", false).executes { context ->
                    run(context) {
                        val player = TaskTargets.resolveName(context.text("player").trim(), this)
                        context.reply(TaskReminders.player(context.source.server, this, player))
                    }
                })))
            .then(groups())

    private fun groups(): LiteralArgumentBuilder<Source> = literal("group")
        .then(paged(literal("list")) { context, page ->
            run(context) { context.reply(TaskBoardViews.groups(this, page)) }
        })
        .then(literal("show").then(filtered(number("group")) { context, filter, page ->
            run(context) {
                val group = group(context.number("group"))
                context.reply(TaskBoardViews.tree(this, groupTasks(group.id), "任务组", "/task group show ${group.id}", filter, page))
            }
        }))
        .then(admin("create").then(text("title").executes { context ->
            run(context) { context.savedGroup("已创建任务组", createGroup(context.text("title"))) }
        }))
        .then(admin("rename").then(number("group").then(text("title").executes { context ->
            run(context) { context.savedGroup("已重命名任务组", renameGroup(context.number("group"), context.text("title"))) }
        })))
        .then(admin("move").then(number("id").then(number("group").executes { context ->
            run(context) { context.saved("已移入任务组", moveToGroup(context.number("id"), context.number("group"))) }
        })))
        .then(admin("ungroup").then(number("id").executes { context ->
            run(context) { context.saved("已移出任务组", moveToGroup(context.number("id"), null)) }
        }))
        .then(admin("delete").then(number("group")
            .executes { deleteGroup(it, false) }
            .then(literal("recursive").executes { deleteGroup(it, true) })))

    private fun taskList(name: String, mine: Boolean): LiteralArgumentBuilder<Source> =
        filtered(literal(name)) { context, filter, page -> showTasks(context, mine, filter, page) }

    private fun showTasks(context: Context, mine: Boolean, filter: TaskFilter, page: Int): Int = run(context) {
        val assignee = if (mine) context.source.playerOrException.uuid else null
        val title = if (mine) "我的任务" else "全服任务"
        val command = if (mine) "/task mine" else "/task list"
        context.reply(TaskBoardViews.tree(this, list(), title, command, filter, page, assignee))
    }

    private fun changeStatus(context: Context, status: TaskStatus): Int = run(context) {
        val task = setStatus(context.number("id"), status, context.source.player?.uuid, context.source.hasPermission(2))
        context.saved("任务${task.status.label}", task)
    }

    private fun describe(context: Context, description: String): Int = run(context) {
        context.saved("已更新说明", describe(context.number("id"), description))
    }

    private fun unassign(context: Context, selected: Boolean): Int = run(context) {
        val players = if (selected) TaskTargets.resolve(context.text("players"), context.source, this) else null
        val task = TaskAssignments.unassign(context.source.server, this, context.number("id"), players, context.actorName())
        context.saved("已更新分配", task)
    }

    private fun delete(context: Context, recursive: Boolean): Int = run(context) {
        context.reply("已删除 ${delete(context.number("id"), recursive)} 项任务。")
    }

    private fun deleteGroup(context: Context, recursive: Boolean): Int = run(context) {
        val id = context.number("group")
        val count = deleteGroup(id, recursive)
        context.reply("已删除任务组 #$id 和 $count 项任务。")
    }

    private fun <T : ArgumentBuilder<Source, T>> filtered(
        node: T,
        action: (Context, TaskFilter, Int) -> Int
    ): T = paged(node) { context, page -> action(context, TaskFilter.OPEN, page) }.apply {
        for (filter in TaskFilter.entries) {
            then(paged(literal(filter.command)) { context, page -> action(context, filter, page) })
        }
    }

    private fun <T : ArgumentBuilder<Source, T>> paged(node: T, action: (Context, Int) -> Int): T =
        node.executes { action(it, 1) }.then(number("page").executes { action(it, it.number("page")) })

    private fun admin(name: String) = literal(name).requires { it.hasPermission(2) }

    private fun targets(name: String, multiple: Boolean) = text(name).suggests { context, builder ->
        TaskTargets.suggest(context.source, builder, multiple)
    }

    private fun number(name: String) = argument(name, IntegerArgumentType.integer(1))

    private fun text(name: String) = argument(name, StringArgumentType.greedyString())

    private fun Context.number(name: String): Int = IntegerArgumentType.getInteger(this, name)

    private fun Context.text(name: String): String = StringArgumentType.getString(this, name)

    private fun Context.actorName(): String = source.player?.gameProfile?.name ?: "控制台"

    private fun Context.saved(action: String, task: BoardTask): Int =
        reply(Component.literal("$action ").append(TaskMessages.taskLink(task)).append(" ${task.title}"))

    private fun Context.savedGroup(action: String, group: TaskGroup): Int =
        reply(Component.literal("$action ").append(TaskMessages.groupLink(group)).append(" ${group.title}"))

    private fun Context.reply(message: String): Int = reply(Component.literal(message))

    private fun Context.reply(message: Component): Int {
        source.sendSuccess({ message }, false)
        return 1
    }

    private fun run(context: Context, action: TaskBoard.() -> Int): Int = try {
        TaskBoard.get(context.source.server).action()
    } catch (exception: TaskBoardException) {
        context.source.sendFailure(Component.literal(exception.message.orEmpty()))
        0
    }
}
