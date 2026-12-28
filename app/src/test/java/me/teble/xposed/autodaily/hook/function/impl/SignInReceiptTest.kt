package me.teble.xposed.autodaily.hook.function.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignInReceiptTest {
    @Test
    fun acceptsOnlyExplicitSuccessIncludingMessageField() {
        // 外层结果 0，签到写入结果 0，业务附言为 A。
        val bytes = byteArrayOf(24, 0, 34, 9, 18, 7, 10, 5, 8, 0, 18, 1, 65)
        assertEquals(true, parseSignInReceipt(bytes))
        bytes[11] = 2 // 已读到零码，但附言声明两个字节、实际只有一个。
        assertNull(parseSignInReceipt(bytes))
    }

    @Test
    fun explicitErrorCodesReturnFailure() {
        assertEquals(false, parseSignInReceipt(byteArrayOf(24, 1)))
        assertEquals(false, parseSignInReceipt(byteArrayOf(24, 0, 34, 6, 18, 4, 10, 2, 8, 1)))
    }

    @Test
    fun absentCodesAreUnknownEvenWhenFieldsDefaultToZero() {
        assertNull(parseSignInReceipt(null))
        assertNull(parseSignInReceipt(byteArrayOf()))
        assertNull(parseSignInReceipt(byteArrayOf(34, 6, 18, 4, 10, 2, 8, 0)))
        assertNull(parseSignInReceipt(byteArrayOf(24, 0, 34, 4, 18, 2, 10, 0)))
    }
}
