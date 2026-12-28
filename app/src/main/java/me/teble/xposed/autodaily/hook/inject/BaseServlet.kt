package me.teble.xposed.autodaily.hook.inject

import android.content.Intent
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.toMap
import mqq.app.MSFServlet
import mqq.app.Packet

abstract class BaseServlet internal constructor(
    internal val responses: PendingResponses<FromServiceMsg> = PendingResponses()
) : MSFServlet() {

    fun <R> withRequest(block: (Int) -> R): R = responses.withRequest(block)

    fun getReceiveAndRemove(seq: Int): FromServiceMsg? = responses.await(seq, 0)

    protected open fun deliver(request: ToServiceMsg, response: FromServiceMsg): Boolean =
        responses.receive(request.appSeq, response)

    override fun onReceive(intent: Intent, fromServiceMsg: FromServiceMsg) {
        val toServiceMsg: ToServiceMsg =
            intent.getParcelableExtra(ToServiceMsg::class.java.simpleName)!!
        fromServiceMsg.attributes[FromServiceMsg::class.java.simpleName] = toServiceMsg
        LogUtil.d(toServiceMsg.toString())
        LogUtil.d(toServiceMsg.extraData.toMap().toString())
        LogUtil.d("${this::class.java.simpleName} -> onReceive: $fromServiceMsg")
        LogUtil.d(fromServiceMsg.extraData.toMap().toString())
        if (!deliver(toServiceMsg, fromServiceMsg)) {
            LogUtil.d("${this::class.java.simpleName} 忽略未匹配或重复的回调，appSeq=${toServiceMsg.appSeq}")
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
