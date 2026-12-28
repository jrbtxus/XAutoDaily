package me.teble.xposed.autodaily.hook.inject

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PendingResponsesTest {
    private val responses = PendingResponses<String>()

    @Test
    fun earlyResponseStaysWithItsRequestAndPollingDoesNotConsumeAnotherReply() {
        responses.withRequest { first ->
            assertNull(responses.await(first, 0))
            assertTrue(responses.receive(first, "第一条"))
            assertFalse(responses.receive(first, "重复"))
            responses.withRequest { second ->
                assertNull(responses.await(second, 0))
                assertTrue(responses.receive(second, "第二条"))
                assertEquals("第二条", responses.await(second, 0))
            }
            assertEquals("第一条", responses.await(first, 0))
        }
    }

    @Test
    fun responseFromOtherThreadWakesWaiterAndCannotBeReinserted() {
        val ready = CountDownLatch(1)
        var seq = -1
        var result: String? = null
        val waiter = thread {
            result = responses.withRequest {
                seq = it
                ready.countDown()
                responses.await(it, 3_000)
            }
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        assertTrue(responses.receive(seq, "已收到"))
        waiter.join(2_000)
        assertEquals("已收到", result)
        assertFalse(responses.receive(seq, "迟到"))
    }

    @Test
    fun timeoutAndSendFailureDropLateResponses() {
        val expired = responses.withRequest {
            assertNull(responses.await(it, 1))
            it
        }
        assertFalse(responses.receive(expired, "迟到"))
        var failed = -1
        val send = runCatching {
            responses.withRequest {
                failed = it
                error("发送失败")
            }
        }
        assertEquals("发送失败", send.exceptionOrNull()?.message)
        assertFalse(responses.receive(failed, "迟到"))
    }

    @Test
    fun interruptIsPropagatedWithFlagAndDropsLateResponse() {
        val ready = CountDownLatch(1)
        var seq = -1
        var interrupted = false
        val waiter = thread {
            try {
                responses.withRequest {
                    seq = it
                    ready.countDown()
                    responses.await(it, 3_000)
                }
            } catch (_: InterruptedException) {
                interrupted = Thread.currentThread().isInterrupted
            }
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        waiter.interrupt()
        waiter.join(2_000)
        assertTrue(interrupted)
        assertFalse(responses.receive(seq, "迟到"))
    }
}
