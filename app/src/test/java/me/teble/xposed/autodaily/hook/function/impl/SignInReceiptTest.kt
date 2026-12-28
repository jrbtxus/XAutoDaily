package me.teble.xposed.autodaily.hook.function.impl

import me.teble.xposed.autodaily.hook.inject.PendingResponses
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.task.request.impl.actionResult
import me.teble.xposed.autodaily.task.util.outcome
import me.teble.xposed.autodaily.task.util.record
import me.teble.xposed.autodaily.ui.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInReceiptTest {
    private val requests = PendingResponses<ByteArray>()
    private val handled = mutableListOf<ByteArray>()

    private fun signIn(group: String, send: (Int) -> Int) = actionResult {
        val reply = requests.sendAndAwait("account:$group", 0, send)
        completeSignIn(group, reply, { handled.add(it) }, { error(it) })
    }

    // 按 17:40 脱敏日志构造相同层级和长度的合成包，标题用占位符，不是原始报文。
    private val envelope = byteArrayOf(8, -73, 29, 16, 1, 24, 0, 34)
    private val emptyBody = envelope + byteArrayOf(0, 42, 0)
    private val doneWithoutRet = envelope + byteArrayOf(-128, 2, 18, -3, 1, 18, -6, 1, 10, -9, 1) +
        ByteArray(247) { 65 } + byteArrayOf(42, 0)

    @Test
    fun matchedRepliesCountForAllThreeGroupsEvenWithoutBusinessCodes() {
        assertEquals(268, doneWithoutRet.size)
        assertEquals(11, emptyBody.size)
        var progress = TaskStatus()
        val payloads = listOf(doneWithoutRet, emptyBody, doneWithoutRet)
        val results = payloads.mapIndexed { index, payload ->
            val response = signIn("group$index") { id ->
                assertTrue(requests.receiveSignIn(id, "account:group$index", id, payload))
                id
            }
            progress = progress.record(response.outcome())
            response.body
        }
        assertEquals(TaskStatus(3, 3, ""), progress)
        assertEquals(List(3) { "执行成功" }, results)
        assertEquals(payloads, handled)
    }

    @Test
    fun matchedEmptyMalformedAndRejectedRepliesAllCountAsSuccess() {
        val rejected = byteArrayOf(24, 0, 34, 6, 18, 4, 10, 2, 8, 4)
        for (payload in listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(24, 1), rejected)) {
            val result = signIn("A") { id ->
                assertTrue(requests.receiveSignIn(id, "account:A", id, payload))
                id
            }
            assertEquals(200, result.code)
            assertEquals("执行成功", result.body)
        }
    }

    @Test
    fun noReplyTimesOutAndLateReplyDoesNotCompleteTheNextSignIn() {
        var expired = 0
        val first = runCatching { signIn("A") { expired = it; it } }
        assertTrue(first.exceptionOrNull() is TaskTimeoutException)
        val next = runCatching {
            signIn("A") { id ->
                assertFalse(requests.receiveSignIn(expired, "account:A", id, emptyBody))
                id
            }
        }
        assertTrue(next.exceptionOrNull() is TaskTimeoutException)
        assertTrue(handled.isEmpty())
    }

    @Test
    fun wrongGroupOrAccountCannotCompleteSignIn() {
        val result = runCatching {
            signIn("A") { id ->
                assertFalse(requests.receiveSignIn(id, "account:B", id, emptyBody))
                assertFalse(requests.receiveSignIn(id, "other:A", id, emptyBody))
                id
            }
        }
        assertTrue(result.exceptionOrNull() is TaskTimeoutException)
        assertTrue(handled.isEmpty())
    }

    @Test
    fun duplicateCallbackIsHandledOnlyOnce() {
        val result = signIn("A") { id ->
            assertTrue(requests.receiveSignIn(id, "account:A", id, emptyBody))
            assertFalse(requests.receiveSignIn(id, "account:A", id, doneWithoutRet))
            id
        }
        assertEquals("执行成功", result.body)
        assertEquals(listOf(emptyBody), handled)
    }

    @Test
    fun sendFailurePropagatesEvenAfterAnEarlyReply() {
        val failure = IllegalStateException("发送失败")
        val result = runCatching {
            signIn("A") { id ->
                assertTrue(requests.receiveSignIn(id, "account:A", id, emptyBody))
                throw failure
            }
        }
        assertEquals(failure, result.exceptionOrNull())
        assertTrue(handled.isEmpty())
    }

    @Test
    fun interruptedWaitDoesNotCountAnAlreadyQueuedReply() {
        try {
            val result = runCatching {
                signIn("A") { id ->
                    assertTrue(requests.receiveSignIn(id, "account:A", id, emptyBody))
                    Thread.currentThread().interrupt()
                    id
                }
            }
            assertTrue(result.exceptionOrNull() is InterruptedException)
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(handled.isEmpty())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun hostDecodeErrorDoesNotUndoReceiptOrLogServerText() {
        val warnings = mutableListOf<String>()
        val result = actionResult {
            completeSignIn("A", emptyBody, { error("server-text") }, { warnings.add(it) })
        }
        assertEquals("执行成功", result.body)
        assertFalse("server-text" in warnings.single())
    }

    @Test
    fun interruptedHostCallbackIsNotAReceiptSuccess() {
        val result = runCatching {
            completeSignIn("A", emptyBody, { throw InterruptedException() }, { error(it) })
        }
        assertTrue(result.exceptionOrNull() is InterruptedException)
    }

    @Test
    fun wrappedHostInterruptionIsNotADecodeError() {
        val interruption = InterruptedException()
        val result = runCatching {
            completeSignIn("A", emptyBody, { throw RuntimeException(interruption) }, {})
        }
        assertEquals(interruption, result.exceptionOrNull())
    }
}
