package me.teble.xposed.autodaily.task.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.util.Date
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class TimeFormatTest {
    @Test
    fun concurrentFormattingKeepsEachTasksDateAndTime() {
        val inputs = listOf(
            Date.from(Instant.parse("2026-12-27T23:10:00Z")) to "2026-12-28 07:10:00",
            Date.from(Instant.parse("2026-12-28T23:03:00Z")) to "2026-12-29 07:03:00"
        )
        val start = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val workers = inputs.map { (date, expected) ->
                val day = expected.substringBefore(' ')
                assertEquals(expected, date.format())
                assertEquals(day, date.formatDate())
                pool.submit {
                    start.await(10, TimeUnit.SECONDS)
                    repeat(10_000) {
                        assertEquals(expected, date.format())
                        assertEquals(day, date.formatDate())
                    }
                }
            }
            // 传播工作线程的断言失败，不能仅验证线程已结束。
            workers.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}
