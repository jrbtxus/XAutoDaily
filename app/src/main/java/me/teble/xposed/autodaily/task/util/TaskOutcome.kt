package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.request.model.TaskResponse
import me.teble.xposed.autodaily.ui.TaskStatus

internal enum class TaskOutcome(val message: String) {
    SUCCESS("执行成功"), FAILURE("执行失败"), UNKNOWN("执行结果未知")
}

/** 自定义断言优先；默认判定仅对已确认成功的回执计成功。 */
internal fun TaskResponse.outcome(assertion: Boolean? = null): TaskOutcome = when {
    assertion != null -> if (assertion) TaskOutcome.SUCCESS else TaskOutcome.FAILURE
    code == 200 -> TaskOutcome.SUCCESS
    code == -2 -> TaskOutcome.UNKNOWN
    else -> TaskOutcome.FAILURE
}

internal fun TaskStatus.record(outcome: TaskOutcome): TaskStatus = copy(
    reqCount = reqCount + 1,
    successCount = if (outcome == TaskOutcome.SUCCESS) successCount + 1 else successCount
)
