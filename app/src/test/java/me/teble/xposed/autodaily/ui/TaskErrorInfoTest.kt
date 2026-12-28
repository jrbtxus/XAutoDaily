package me.teble.xposed.autodaily.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskErrorInfoTest {
    private val today = "2026-12-28"

    @Test
    fun previousDayClearsEvenWhenNoRetriesWereUsed() {
        val previous = TaskErrorInfo.valueOf("2026-12-27|3")
        assertTrue(previous.isPaused)
        for (retries in listOf(0, 1, 3)) {
            for (limit in listOf(0, 2, 3)) {
                val (info, remaining) = checkNotNull(previous.resetIfNeeded(today, retries, limit))
                assertFalse(info.isPaused)
                assertEquals(TaskErrorInfo(), info)
                assertEquals(0, remaining)
            }
        }
    }

    @Test
    fun sameDayScanNeverConsumesRetryAndStartupHonorsLimits() {
        val paused = TaskErrorInfo(today, 3)
        assertNull(TaskErrorInfo(today, 2).resetIfNeeded(today, 0, 3))
        assertNull(paused.resetIfNeeded(today, 0))
        assertNull(paused.resetIfNeeded(today, 2, 2))
        assertNull(paused.resetIfNeeded(today, 3, 3))
        assertEquals(TaskErrorInfo(today) to 2, paused.resetIfNeeded(today, 1, 2))
        assertEquals(TaskErrorInfo(today) to 3, paused.resetIfNeeded(today, 2, 3))
    }

    @Test
    fun retryBudgetStillExpiresIfNoMoreErrorsOccurAfterRecovery() {
        val (cleared, retries) = checkNotNull(TaskErrorInfo(today, 3).resetIfNeeded(today, 2, 3))
        val reloaded = TaskErrorInfo.valueOf(cleared.toString())
        assertNull(reloaded.resetIfNeeded(today, retries, 3))
        assertEquals(TaskErrorInfo() to 0, reloaded.resetIfNeeded("2026-12-29", retries))
    }
}
