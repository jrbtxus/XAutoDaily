package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.request.impl.actionResult
import me.teble.xposed.autodaily.ui.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskOutcomeTest {
    @Test
    fun failedUnknownAndSuccessfulActionsUseProductionCounters() {
        var status = TaskStatus(0, 0, "2026-12-28")
        val failed = actionResult { false }.outcome()
        assertEquals("执行失败", failed.message)
        status = status.record(failed)
        assertEquals(TaskStatus(0, 1, "2026-12-28"), status)

        val unknown = actionResult { null }.outcome()
        assertEquals("执行结果未知", unknown.message)
        status = status.record(unknown)
        assertEquals(TaskStatus(0, 2, "2026-12-28"), status)

        val success = actionResult { true }.outcome()
        assertEquals("执行成功", success.message)
        status = status.record(success)
        assertEquals(TaskStatus(1, 3, "2026-12-28"), status)
        assertEquals("1|3|2026-12-28", status.toString())
    }

    @Test
    fun customAssertionsStillTakePrecedence() {
        assertEquals(TaskOutcome.FAILURE, actionResult { true }.outcome(assertion = false))
        assertEquals(TaskOutcome.SUCCESS, actionResult { false }.outcome(assertion = true))
        assertEquals(TaskOutcome.SUCCESS, actionResult { null }.outcome(assertion = true))
        assertEquals(TaskOutcome.FAILURE, actionResult { null }.outcome(assertion = false))
    }
}
