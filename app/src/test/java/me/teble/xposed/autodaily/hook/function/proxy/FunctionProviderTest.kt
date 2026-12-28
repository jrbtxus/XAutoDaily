package me.teble.xposed.autodaily.hook.function.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FunctionProviderTest {
    @Test
    fun failedCreationIsRetriedIndependentlyAndSuccessIsCached() {
        var now = 0L
        var attempts = 0
        val first = FunctionProvider("甲", { now }) {
            if (++attempts == 1) error("暂时无法创建")
            Any()
        }
        val second = FunctionProvider("乙", { now }) { Any() }
        val failure = runCatching { first.get() }.exceptionOrNull()
        assertTrue(failure is FunctionUnavailableException)
        assertEquals("暂时无法创建", failure?.cause?.message)
        val unaffected = second.get()
        now = 4_999_999_999L
        assertTrue(runCatching { first.get() }.exceptionOrNull() is FunctionUnavailableException)
        assertEquals(1, attempts)
        now++
        assertSame(first.get(), first.get())
        assertSame(unaffected, second.get())
        assertEquals(2, attempts)
    }
}
