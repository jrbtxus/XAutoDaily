package me.teble.xposed.autodaily.task.filter

import me.teble.xposed.autodaily.hook.function.proxy.FunctionUnavailableException
import me.teble.xposed.autodaily.hook.notification.XANotification
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.task.filter.chain.GroupTaskCheckExecuteFilter
import me.teble.xposed.autodaily.task.filter.chain.GroupTaskExecuteBasicFilter
import me.teble.xposed.autodaily.task.filter.chain.GroupTaskPreFilter
import me.teble.xposed.autodaily.task.filter.chain.GroupTaskRelayBuilderFilter
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskGroup
import me.teble.xposed.autodaily.task.request.enum.ReqType
import me.teble.xposed.autodaily.task.util.TaskUtil
import me.teble.xposed.autodaily.task.util.formatDate
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.errInfo
import me.teble.xposed.autodaily.ui.lastExecMsg
import me.teble.xposed.autodaily.ui.refreshErrors
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskGroupRunner
import me.teble.xposed.autodaily.utils.TimeUtil
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class GroupTaskFilterChain(
    val taskGroup: TaskGroup
) : FilterChain {

    private var pos = 0
    private val filters: MutableList<GroupTaskFilter> = ArrayList()

    companion object {
        fun build(taskGroup: TaskGroup): FilterChain {
            val chain = GroupTaskFilterChain(taskGroup)
            chain.add(GroupTaskCheckExecuteFilter())
            chain.add(GroupTaskPreFilter())
            chain.add(GroupTaskRelayBuilderFilter())
            chain.add(GroupTaskExecuteBasicFilter())
            return chain
        }
    }

    fun add(groupTaskFilter: GroupTaskFilter) {
        filters.add(groupTaskFilter)
    }

    override fun doFilter(
        relayTaskMap: MutableMap<String, Task>,
        taskList: MutableList<Task>,
        env: MutableMap<String, Any>
    ) {
        TaskGroupRunner.checkCancelled()
        if (pos < filters.size) {
            val filter = filters[pos++]
            LogUtil.d("当前filter -> ${filter.TAG}")
            filter.doFilter(relayTaskMap, taskList, env, this)
        } else {
            val reqType = ReqType.getType(taskGroup.type.split("|").first())
            runGroupTasks(taskList, ::handleError) { task ->
                if (task.refreshErrors(TimeUtil.getCNDate().formatDate()).isPaused) {
                    LogUtil.i("任务${task.id}执行错误次数超过3次，本次启动暂停执行")
                    return@runGroupTasks
                }
                XANotification.setContent("正在执行任务${task.id}")
                TaskUtil.execute(reqType, task, relayTaskMap, env)
            }
        }
    }

    private fun handleError(task: Task, e: Throwable) {
        when (e) {
            is ConnectException, is SocketException, is SocketTimeoutException,
            is UnknownHostException, is InterruptedIOException, is SSLHandshakeException,
            is TaskTimeoutException -> LogUtil.e(e, "执行任务 ${task.id} 出现网络异常，等待重试: ")
            else -> {
                LogUtil.e(e, "执行任务 ${task.id} 异常: ")
                // 请求可能跨过午夜，按异常发生时的北京日期重新取计数。
                val today = TimeUtil.getCNDate().formatDate()
                val taskException = task.refreshErrors(today)
                taskException.count++
                taskException.dateStr = today
                task.errInfo = taskException
                if (e is FunctionUnavailableException) {
                    task.lastExecMsg = if (taskException.isPaused) "群打卡未发送，已暂停重试" else "群打卡未发送，等待重试"
                }
                if (taskException.isPaused && ConfUnit.enableTaskExceptionNotification) {
                    XANotification.notify("任务${task.id}执行异常，本次启动跳过执行")
                }
            }
        }
    }
}

internal inline fun <T> runGroupTasks(
    tasks: List<T>,
    onError: (T, Throwable) -> Unit,
    execute: (T) -> Unit
) {
    var firstFailure: Throwable? = null
    for (task in tasks) {
        TaskGroupRunner.checkCancelled()
        try {
            execute(task)
        } catch (e: Throwable) {
            if (e is InterruptedException) throw e
            TaskGroupRunner.checkCancelled()
            onError(task, e)
            if (firstFailure == null) firstFailure = e
        }
    }
    // 同组其余任务仍可执行，但有异常的这一轮不能被执行器报告为正常完成。
    firstFailure?.let { throw it }
}
