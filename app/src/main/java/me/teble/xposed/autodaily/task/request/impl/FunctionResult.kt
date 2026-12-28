package me.teble.xposed.autodaily.task.request.impl

import me.teble.xposed.autodaily.task.request.model.TaskResponse

internal fun functionResult(code: Int, message: String = ""): TaskResponse {
    val body = message.ifEmpty { if (code == 200) "执行成功" else "执行失败" }
    return TaskResponse(null, body, code)
}

/** 业务结果未知时不能给默认断言返回成功码，也不伪装为已确认失败。 */
internal fun actionResult(action: () -> Boolean?): TaskResponse = when (action()) {
    true -> functionResult(200)
    false -> functionResult(-1)
    null -> functionResult(-2, "执行结果未知")
}
