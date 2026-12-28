package me.teble.xposed.autodaily.hook.inject

import android.content.Intent
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.toMap
import mqq.app.MSFServlet
import mqq.app.Packet

abstract class BaseServlet: MSFServlet() {

    private val responses = PendingResponses<FromServiceMsg>()

    fun <R> withRequest(block: (Int) -> R): R = responses.withRequest(block)

    fun getReceiveAndRemove(seq: Int): FromServiceMsg? = responses.await(seq, 0)

    /** 超时才返回 null；线程中断由调用方沿异常路径结束本轮任务。 */
    fun waitReceive(seq: Int, timeoutMs: Long): FromServiceMsg? = responses.await(seq, timeoutMs)

    override fun onReceive(intent: Intent, fromServiceMsg: FromServiceMsg) {
        val toServiceMsg: ToServiceMsg =
            intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)!!
        fromServiceMsg.attributes[FromServiceMsg::class.java.simpleName] = toServiceMsg
        LogUtil.d(toServiceMsg.toString())
        LogUtil.d(toServiceMsg.extraData.toMap().toString())
        LogUtil.d("${this::class.java.simpleName} -> onReceive: $fromServiceMsg")
        LogUtil.d(fromServiceMsg.extraData.toMap().toString())
        responses.receive(toServiceMsg.appSeq, fromServiceMsg)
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
