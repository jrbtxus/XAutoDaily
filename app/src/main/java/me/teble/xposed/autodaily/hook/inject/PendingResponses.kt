package me.teble.xposed.autodaily.hook.inject

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 发送前登记，发送失败、超时、中断、正常返回都撤销。回调只能投递，不能创建等待记录。 */
internal class PendingResponses<T : Any> {
    private val sequence = AtomicInteger()
    private val waiting = ConcurrentHashMap<Int, ArrayBlockingQueue<T>>()

    fun <R> withRequest(block: (Int) -> R): R {
        val seq = sequence.incrementAndGet()
        check(waiting.putIfAbsent(seq, ArrayBlockingQueue(1)) == null) { "请求序号仍被占用" }
        try {
            return block(seq)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } finally {
            waiting.remove(seq)
        }
    }

    fun receive(seq: Int, value: T): Boolean = waiting[seq]?.offer(value) == true

    fun await(seq: Int, timeoutMs: Long): T? =
        checkNotNull(waiting[seq]) { "请求未登记" }.poll(timeoutMs, TimeUnit.MILLISECONDS)
}
