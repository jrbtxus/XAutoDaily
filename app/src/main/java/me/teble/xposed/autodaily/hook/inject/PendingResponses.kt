package me.teble.xposed.autodaily.hook.inject

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** 发送前登记，发送失败、超时、中断、正常返回都撤销。回调只能投递，不能创建等待记录。 */
internal class PendingResponses<T : Any> {
    private class Request<T : Any>(val target: String?) {
        val replies = ArrayBlockingQueue<T>(1)
        var appSeq: Int? = null
        var early: Pair<Int, T>? = null
    }

    private var sequence = 0
    private val waiting = mutableMapOf<Int, Request<T>>()

    fun <R> withRequest(block: (Int) -> R): R = register(Request(null), block)

    private fun <R> register(request: Request<T>, block: (Int) -> R): R {
        val seq = synchronized(waiting) {
            do { sequence++ } while (sequence == 0 || sequence in waiting)
            waiting[sequence] = request
            sequence
        }
        try {
            return block(seq)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } finally {
            synchronized(waiting) { waiting.remove(seq) }
        }
    }

    fun receive(seq: Int, value: T): Boolean = synchronized(waiting) {
        waiting[seq]?.takeIf { it.target == null }?.replies?.offer(value) == true
    }

    fun await(seq: Int, timeoutMs: Long): T? {
        val request = synchronized(waiting) { checkNotNull(waiting[seq]) { "请求未登记" } }
        return request.replies.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** 宿主可在发送期间改写 appSeq。只在登记和核对时持锁，不锁住发送或等待。 */
    fun sendAndAwait(target: String, timeoutMs: Long, send: (Int) -> Int): T? {
        val request = Request<T>(target)
        return register(request) { id ->
            val actual = send(id)
            synchronized(waiting) {
                request.appSeq = actual
                request.early?.let { (seq, value) ->
                    if (seq == actual) request.replies.offer(value)
                }
                request.early = null
            }
            request.replies.poll(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }

    fun receiveSignIn(id: Int?, target: String?, appSeq: Int, value: T): Boolean = synchronized(waiting) {
        // 带本地标识时绝不降级到 appSeq，防止迟到包撞入另一条活跃请求。
        if (id != null) {
            val request = waiting[id] ?: return false
            if (request.target == null || (target != null && target != request.target)) return false
            return request.replies.offer(value)
        }

        // 宿主没保留自定义字段时，只接受账号、群和实际序号能唯一确定的请求。
        if (target == null) return false
        val request = waiting.values.singleOrNull {
            it.target == target && (it.appSeq == null || it.appSeq == appSeq)
        } ?: return false
        if (request.appSeq != null) return request.replies.offer(value)
        // send 尚未返回，候选仅随当前登记存活，返回后再核对实际序号。
        if (request.early != null) return false
        request.early = appSeq to value
        true
    }
}
