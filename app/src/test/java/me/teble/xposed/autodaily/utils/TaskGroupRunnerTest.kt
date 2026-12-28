package me.teble.xposed.autodaily.utils

import me.teble.xposed.autodaily.utils.TaskGroupRunner.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class TaskGroupRunnerTest {
    @Test
    fun skipsNotDueAndReleasesOnStartFailure() {
        val seen = mutableListOf<String>()
        val runner = TaskGroupRunner<String>({ it }, { it != "明天" }, { throw it }) { seen.add(it) }
        assertEquals(Result.EMPTY, runner.run(listOf("明天"), 1))
        val start = runCatching { runner.run(listOf("甲"), 1) { error("通知初始化失败") } }
        assertEquals("通知初始化失败", start.exceptionOrNull()?.message)
        assertEquals(Result.COMPLETED, runner.run(listOf("甲", "甲"), 1))
        assertEquals(listOf("甲"), seen)
    }

    @Test
    fun parallelDispatchCannotEnterBeforeFirstSubmission() {
        val admitted = CountDownLatch(1)
        val submit = CountDownLatch(1)
        val calls = AtomicInteger()
        val runner = TaskGroupRunner<String>({ it.substringBefore(':') }, { true }, { throw it }) {
            calls.incrementAndGet()
        }
        var result: Result? = null
        val first = thread {
            result = runner.run(listOf("甲:旧配置"), 1) {
                admitted.countDown()
                submit.await(5, TimeUnit.SECONDS)
            }
        }
        try {
            assertTrue(admitted.await(2, TimeUnit.SECONDS))
            assertEquals(Result.EMPTY, runner.run(listOf("甲:新配置"), 1))
        } finally {
            submit.countDown()
            first.join(2_000)
        }
        assertEquals(Result.COMPLETED, result)
        assertEquals(1, calls.get())
    }

    @Test
    fun timeoutReleasesOnlyQueuedWorkUntilRunningWorkerExits() {
        val interrupted = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val calls = AtomicInteger()
        var worker: Thread? = null
        var continued = false
        val runner = TaskGroupRunner<String>({ it }, { true }, { throw it }) {
            if (it == "甲" && calls.incrementAndGet() == 1) {
                worker = Thread.currentThread()
                try {
                    finish.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // 模拟旧请求消费了中断，但尚未退出。
                    interrupted.countDown()
                    finish.await(5, TimeUnit.SECONDS)
                }
                TaskGroupRunner.checkCancelled()
                continued = true
            }
        }
        try {
            assertEquals(Result.TIMED_OUT, runner.run(listOf("甲", "乙"), 1, 500))
            assertTrue(interrupted.await(2, TimeUnit.SECONDS))
            assertEquals(Result.EMPTY, runner.run(listOf("甲"), 1))
            assertEquals(Result.COMPLETED, runner.run(listOf("乙"), 1))
        } finally {
            finish.countDown()
            worker?.join(2_000)
        }
        assertFalse(continued)
        assertEquals(Result.COMPLETED, runner.run(listOf("甲"), 1))
        assertEquals(2, calls.get())
    }

    @Test
    fun interruptionAndExecutionFailureAreNotCompletion() {
        var failure: Throwable? = null
        val runner = TaskGroupRunner<String>({ it }, { true }, { failure = it }) {
            if (it == "甲") throw InterruptedException()
            error("任务执行失败")
        }
        assertEquals(Result.INTERRUPTED, runner.run(listOf("甲"), 1))
        assertEquals(Result.FAILED, runner.run(listOf("乙"), 1))
        assertEquals("任务执行失败", failure?.message)
    }
}
