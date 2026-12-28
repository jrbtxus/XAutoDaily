package me.teble.xposed.autodaily.ui

import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskEnv
import me.teble.xposed.autodaily.task.util.Const.ENV_VARIABLE
import me.teble.xposed.autodaily.task.util.Const.NEXT_SHOULD_EXEC_TIME
import me.teble.xposed.autodaily.task.util.Const.TASK_EXEC_STATUS
import me.teble.xposed.autodaily.task.util.nextCronTime
import java.util.Date

internal data class SelectionTarget(val uin: String, val name: String, val remark: String? = null) {
    fun matches(keyword: String): Boolean = uin.contains(keyword) ||
        name.contains(keyword, ignoreCase = true) || remark?.contains(keyword, ignoreCase = true) == true
}

/** 保留隐藏项及原有顺序，避免重新打开弹窗确认时改变续跑位置。 */
internal fun selectVisible(
    selected: Set<String>, visible: List<SelectionTarget>, invert: Boolean
): Set<String> = selected.toMutableSet().apply {
    for (target in visible) {
        if (invert && target.uin in selected) remove(target.uin) else add(target.uin)
    }
}

/** 手输、弹窗确认及最终保存共用同一套上限；空文本代表恢复默认值。 */
internal fun TaskEnv.withinLimit(value: String): Boolean {
    if (limit <= 0 || value.isEmpty()) return true
    return when (type) {
        "string" -> value.length <= limit
        "randString" -> value.split('|').all { it.length <= limit }
        "num" -> value.all { it.isDigit() } && value.toIntOrNull()?.let { it <= limit } == true
        else -> value.split(',').size <= limit
    }
}

/** 先根据本次输入构造完整写集，校验、解析或计算失败时不落盘。 */
internal fun saveTaskEdit(
    task: Task, draft: Map<String, String>, defaults: Map<String, String>, now: Date,
    read: (String) -> String?, write: (String, String?) -> Unit,
    resolveCron: (Map<String, String>) -> String
) {
    val before = mutableMapOf<String, String>()
    val after = mutableMapOf<String, String>()
    val changes = mutableMapOf<String, String?>()
    var targetsChanged = false
    for (env in task.envs.orEmpty()) {
        if (!env.isEditable) continue
        val key = "${task.id}#$ENV_VARIABLE#${env.name}"
        val stored = read(key)
        val default = defaults.getValue(env.name)
        val input = draft.getValue(env.name).ifEmpty { null }
        val old = stored ?: default
        val value = input ?: default
        require(env.withinLimit(value)) { "${env.name} 超出限制" }
        before[env.name] = old
        after[env.name] = value
        // 打开时显示了默认值，原样保存不能把它固化为手动覆盖值。
        if (stored != input && (stored != null || value != default)) changes[key] = input
        if (old != value && env.type in listOf("list", "friend", "group", "guild")) targetsChanged = true
    }
    if (changes.isEmpty()) return
    if (task.isCronTask) {
        // 只改文案和目标时不重新求值，避免动态默认值或非调度字段挪动到期时间。
        fun normalized(value: String?) = value?.toIntOrNull()?.toString() ?: value
        val timeChanged = listOf("hour", "minute").any { normalized(before[it]) != normalized(after[it]) }
        val newCron = if (timeChanged) resolveCron(after).takeIf { it != resolveCron(before) } else null
        if (newCron != null) {
            changes["${task.id}#$NEXT_SHOULD_EXEC_TIME"] = checkNotNull(nextCronTime(newCron, now))
        }
        // 续跑下标只在目标顺序不变时有效；改时后当天还要允许再次执行。
        if (newCron != null || targetsChanged) changes["${task.id}#$TASK_EXEC_STATUS"] = TaskStatus().toString()
    }

    // 配置代理没有批量事务；写入异常或读回不符时仅回滚本次尝试过的键。
    val originals = mutableMapOf<String, String?>()
    try {
        for ((key, value) in changes) {
            originals[key] = read(key)
            write(key, value)
            check(read(key) == value) { "任务配置写入失败" }
        }
    } catch (e: Exception) {
        for ((key, value) in originals.entries.reversed()) {
            runCatching {
                write(key, value)
                check(read(key) == value) { "任务配置回滚失败" }
            }.onFailure { e.addSuppressed(it) }
        }
        throw e
    }
}
