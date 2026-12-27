package me.teble.xposed.autodaily.hook.inject

import android.content.Intent
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.toMap
import mqq.app.MSFServlet
import mqq.app.Packet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

abstract class BaseServlet: MSFServlet() {

    protected val seqReceiveMap = ConcurrentHashMap<Int, FromServiceMsg>()
    protected val seqFactory = AtomicInteger(0)
    private val seqLock = ReentrantLock()
    private val seqCondition = seqLock.newCondition()

    fun generateSeq(): Int {
        return seqFactory.addAndGet(1)
    }

    fun getReceiveAndRemove(seq: Int): FromServiceMsg? {
        if (seqReceiveMap.containsKey(seq)) {
            val fromServiceMsg = seqReceiveMap[seq]
            seqReceiveMap.remove(seq)
            return fromServiceMsg
        }
        return null
    }

    /**
     * 阻塞等到 seq 的响应到达（或超时返回 null）。
     * 响应在 onReceive 写入后 notifyAll 唤醒，避免「先 sleep 120ms 再轮询」的固定延迟。
     * 只是等待方式变化：不会多发任何请求。
     */
    fun waitReceive(seq: Int, timeoutMs: Long): FromServiceMsg? {
        seqLock.lock()
        try {
            seqReceiveMap.remove(seq)?.let { return it }
            var remainNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (remainNs > 0) {
                remainNs = seqCondition.awaitNanos(remainNs)
                seqReceiveMap.remove(seq)?.let { return it }
            }
            seqReceiveMap.remove(seq)
            return null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } finally {
            seqLock.unlock()
        }
    }

    override fun onReceive(intent: Intent, fromServiceMsg: FromServiceMsg) {
        val toServiceMsg: ToServiceMsg =
            intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)!!
        fromServiceMsg.attributes[FromServiceMsg::class.java.simpleName] = toServiceMsg
        LogUtil.d(toServiceMsg.toString())
        LogUtil.d(toServiceMsg.extraData.toMap().toString())
        LogUtil.d("${this::class.java.simpleName} -> onReceive: $fromServiceMsg")
        LogUtil.d(fromServiceMsg.extraData.toMap().toString())
        seqLock.lock()
        try {
            seqReceiveMap[toServiceMsg.appSeq] = fromServiceMsg
            seqCondition.signalAll()
        } finally {
            seqLock.unlock()
        }
    }

    override fun onSend(intent: Intent, packet: Packet) {
        val toServiceMsg: ToServiceMsg? =
            intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)
        toServiceMsg?.let {
            packet.setSSOCommand(toServiceMsg.serviceCmd)
            packet.putSendData(toServiceMsg.wupBuffer)
            packet.setTimeout(toServiceMsg.timeout)
            @Suppress("UNCHECKED_CAST")
            packet.attributes = toServiceMsg.attributes as HashMap<String, Any>?
            if (!toServiceMsg.isNeedCallback) {
                packet.setNoResponse()
            }
        }
    }
}
