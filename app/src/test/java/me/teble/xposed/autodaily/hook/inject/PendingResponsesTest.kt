package me.teble.xposed.autodaily.hook.inject

import me.teble.xposed.autodaily.hook.inject.servlets.FavoriteServlet
import me.teble.xposed.autodaily.hook.inject.servlets.TroopClockInServlet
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
    fun earlyReplyWithRewrittenSequenceStaysWithTheLocalId() {
        val result = responses.sendAndAwait("甲", 0) { id ->
            responses.receiveSignIn(id, "甲", id + 77, "已收到")
            id + 77
        }
        assertEquals("已收到", result)
    }

    @Test
    fun collidingSequenceDoesNotDeliverToAnotherRequestOrReviveExpiredIds() {
        var expired = 0
        responses.sendAndAwait("甲", 0) { expired = it; it }
        val first = responses.sendAndAwait("甲", 0) { a ->
            val second = responses.sendAndAwait("乙", 0) { b ->
                assertFalse(responses.receiveSignIn(expired, "甲", b, "迟到"))
                assertTrue(responses.receiveSignIn(a, "甲", b, "第一条"))
                assertTrue(responses.receiveSignIn(b, "乙", b, "第二条"))
                b
            }
            assertEquals("第二条", second)
            a + 1
        }
        assertEquals("第一条", first)
        assertFalse(responses.receiveSignIn(null, "甲", expired, "迟到"))
    }

    @Test
    fun untaggedEarlyCallbackRequiresMatchingTargetAndActualSequence() {
        fun replay(target: String?, actual: Int) = responses.sendAndAwait("甲", 0) { id ->
            responses.receiveSignIn(null, target, id + 77, "回执")
            id + actual
        }
        assertEquals("回执", replay("甲", 77))
        assertNull(replay("甲", 88))
        assertNull(replay("乙", 77))
        assertNull(replay(null, 77))
    }

    @Test
    fun onlySignInServletInstancesShareTheirRegistrationTable() {
        val first = TroopClockInServlet().responses
        assertTrue(first === TroopClockInServlet().responses)
        assertFalse(first === FavoriteServlet().responses)
    }

    @Test
    fun ambiguousTargetIsNotGuessedAndTaggedRepliesDoNotCrossGroups() {
        val first = responses.sendAndAwait("甲", 0) { a ->
            val second = responses.sendAndAwait("甲", 0) { b ->
                assertFalse(responses.receiveSignIn(null, "甲", 7, "无法区分"))
                assertFalse(responses.receiveSignIn(a, "乙", 7, "目标不符"))
                assertTrue(responses.receiveSignIn(a, "甲", 7, "第一条"))
                assertFalse(responses.receiveSignIn(a, "甲", 7, "重复"))
                assertTrue(responses.receiveSignIn(b, "甲", 7, "第二条"))
                7
            }
            assertEquals("第二条", second)
            7
        }
        assertEquals("第一条", first)
    }

    @Test
    fun rewrittenSequenceFromCallbackThreadIsConsumedOnceAndCleanedUp() {
        val sending = CountDownLatch(1)
        var id = 0
        var result: String? = null
        val waiter = thread {
            result = responses.sendAndAwait("甲", 3_000) {
                id = it
                sending.countDown()
                77
            }
        }
        assertTrue(sending.await(2, TimeUnit.SECONDS))
        assertTrue(responses.receiveSignIn(null, "甲", 77, "无标识回执"))
        waiter.join(2_000)
        assertEquals("无标识回执", result)
        assertFalse(responses.receiveSignIn(id, "甲", 77, "迟到"))
        assertFalse(responses.receiveSignIn(null, "甲", 77, "迟到"))
    }

    @Test
    fun failedSendDiscardsEvenAnEarlySignInCallback() {
        var failed = 0
        val result = runCatching {
            responses.sendAndAwait("甲", 0) {
                failed = it
                responses.receiveSignIn(null, "甲", 9, "提前到达")
                error("发送失败")
            }
        }
        assertEquals("发送失败", result.exceptionOrNull()?.message)
        assertFalse(responses.receiveSignIn(failed, "甲", 9, "迟到"))
        assertNull(responses.sendAndAwait("甲", 0) { 9 })
    }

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
