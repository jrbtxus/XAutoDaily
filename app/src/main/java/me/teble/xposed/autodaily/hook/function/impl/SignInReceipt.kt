package me.teble.xposed.autodaily.hook.function.impl

import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.TaskGroupRunner
import java.util.concurrent.CancellationException

/** 只接收 sendAndAwait 匹配后的回包对象；正文为空与没有回包是两回事。 */
internal fun <T : Any> completeSignIn(
    groupUin: String,
    reply: T?,
    handleReply: (T) -> Unit,
    warn: (String) -> Unit
): Boolean {
    if (reply == null) throw TaskTimeoutException("执行群签到 $groupUin 超时")
    // 仍交给 QQ 处理，但宿主解包失败不改变已经收到回包的事实。
    try {
        handleReply(reply)
    } catch (e: Exception) {
        // 反射调用可能包装中断或取消，不能把它们当作普通的解包异常。
        var cause: Throwable? = e
        val seen = mutableSetOf<Throwable>()
        while (cause != null && seen.add(cause)) {
            if (cause is InterruptedException || cause is CancellationException || cause is Error) throw cause
            cause = cause.cause
        }
        warn("群签到已收到回包，QQ 处理异常：${e.javaClass.simpleName}")
    }
    TaskGroupRunner.checkCancelled()
    return true
}
