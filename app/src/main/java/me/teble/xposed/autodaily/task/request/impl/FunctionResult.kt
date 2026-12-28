package me.teble.xposed.autodaily.task.request.impl

import me.teble.xposed.autodaily.hook.function.proxy.FunctionUnavailableException
import me.teble.xposed.autodaily.task.request.model.TaskResponse

internal const val GROUP_SIGN_IN = "xa://GroupSignInManager/signIn"

internal inline fun executeFunctionRequest(
    url: String,
    log: (FunctionUnavailableException) -> Unit,
    execute: (String) -> TaskResponse
): TaskResponse = try {
    execute(url)
} catch (e: FunctionUnavailableException) {
    // 群签到代理创建或初始化失败时尚未发包，不能让普通回执路径消费当前群。
    if (url.startsWith(GROUP_SIGN_IN)) throw e
    log(e)
    functionResult(201, "功能暂不可用，详情请看日志")
}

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
