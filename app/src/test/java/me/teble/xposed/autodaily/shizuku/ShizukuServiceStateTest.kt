package me.teble.xposed.autodaily.shizuku

import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuServiceStateTest {
    @Test
    fun nonNegativePeekResultMeansServiceIsRunning() {
        assertEquals(ShizukuServiceState.RUNNING, shizukuServiceState(0))
        assertEquals(ShizukuServiceState.RUNNING, shizukuServiceState(13))
    }

    @Test
    fun stoppedAndUnknownResultsStayDistinct() {
        assertEquals(ShizukuServiceState.STOPPED, shizukuServiceState(-1))
        assertEquals(ShizukuServiceState.UNKNOWN, shizukuServiceState(null))
        assertEquals(ShizukuServiceState.UNKNOWN, shizukuServiceState(-2))
    }
}
