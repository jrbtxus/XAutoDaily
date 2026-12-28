package me.teble.xposed.autodaily.task.request.impl

import org.junit.Assert.assertEquals
import org.junit.Test

class FunctionResultTest {
    @Test
    fun onlyConfirmedSuccessContributesToTheDefaultSuccessCount() {
        val failure = actionResult { false }
        val unknown = actionResult { null }
        assertEquals(-1, failure.code)
        assertEquals("执行失败", failure.body)
        assertEquals(-2, unknown.code)
        assertEquals("执行结果未知", unknown.body)
        assertEquals(0, listOf(failure, unknown).count { it.code == 200 })
        val success = actionResult { true }
        assertEquals(200, success.code)
        assertEquals("执行成功", success.body)
    }

    @Test
    fun keepsSpecificBodiesEvenForFailure() {
        val stats = "点赞成功: 2个, 失败: 1个"
        assertEquals(stats, functionResult(200, stats).body)
        assertEquals("失败详情", functionResult(-1, "失败详情").body)
        assertEquals("执行失败", functionResult(201).body)
    }
}
