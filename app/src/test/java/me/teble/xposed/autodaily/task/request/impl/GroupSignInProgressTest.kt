package me.teble.xposed.autodaily.task.request.impl

import me.teble.xposed.autodaily.hook.function.proxy.FunctionUnavailableException
import me.teble.xposed.autodaily.task.filter.runGroupTasks
import me.teble.xposed.autodaily.task.util.outcome
import me.teble.xposed.autodaily.task.util.record
import me.teble.xposed.autodaily.ui.TaskErrorInfo
import me.teble.xposed.autodaily.ui.TaskStatus
import me.teble.xposed.autodaily.utils.TaskGroupRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupSignInProgressTest {
    private val url = "xa://GroupSignInManager/signIn?uin=2"

    @Test
    fun unavailableBeforeSendingDoesNotConsumeTheNextGroupOrFinishTheSchedule() {
        val today = "2026-12-28"
        var progress = TaskStatus(1, 1, today)
        var due = true
        var ready = false
        var sent = 0
        var otherTasks = 0
        val errors = TaskErrorInfo(today)
        val runner = TaskGroupRunner<String>({ it }, { due && !errors.isPaused }, {}) {
            runGroupTasks(listOf("群打卡", "其他"), { _, _ -> errors.count++ }) { task ->
                if (task == "其他") {
                    otherTasks++
                    return@runGroupTasks
                }
                val response = executeFunctionRequest(url, {}) {
                    if (!ready) throw FunctionUnavailableException("初始化失败")
                    actionResult { sent++; true }
                }
                progress = progress.record(response.outcome())
                due = false
            }
        }
        val first = runner.run(listOf("任务组"), 1)
        assertEquals(TaskStatus(1, 1, today), progress)
        assertEquals(0, sent)
        assertTrue(due)
        assertEquals(TaskGroupRunner.Result.FAILED, first)
        assertEquals(1, otherTasks)
        assertEquals(1, errors.count)
        ready = true
        assertEquals(TaskGroupRunner.Result.COMPLETED, runner.run(listOf("任务组"), 1))
        assertEquals(TaskStatus(2, 2, today), progress)
        assertEquals(1, sent)
        assertEquals(TaskGroupRunner.Result.EMPTY, runner.run(listOf("任务组"), 1))
    }

    @Test
    fun repeatedUnavailabilityPausesAfterThreeScans() {
        val errors = TaskErrorInfo("2026-12-28")
        val runner = TaskGroupRunner<String>({ it }, { !errors.isPaused }, {}) {
            runGroupTasks(listOf(url), { _, _ -> errors.count++ }) { request ->
                executeFunctionRequest(request, {}) { throw FunctionUnavailableException("代理创建失败") }
            }
        }
        repeat(3) { assertEquals(TaskGroupRunner.Result.FAILED, runner.run(listOf("任务组"), 1)) }
        assertEquals(TaskGroupRunner.Result.EMPTY, runner.run(listOf("任务组"), 1))
        assertEquals(3, errors.count)
    }

    @Test
    fun sentFailureAndOtherFunctionsRetainTheirResponseSemantics() {
        val unavailable = executeFunctionRequest("xa://FavoriteManager/favorite?uin=3", {}) {
            throw FunctionUnavailableException("初始化失败")
        }
        assertEquals(201, unavailable.code)
        var progress = TaskStatus()
        for (result in listOf(false, null, true)) {
            val response = executeFunctionRequest(url, {}) { actionResult { result } }
            progress = progress.record(response.outcome())
        }
        assertEquals(TaskStatus(1, 3, ""), progress)
    }
}
