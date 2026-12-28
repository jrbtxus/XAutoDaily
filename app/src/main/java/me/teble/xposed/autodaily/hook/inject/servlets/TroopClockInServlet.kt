package me.teble.xposed.autodaily.hook.inject.servlets

import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import me.teble.xposed.autodaily.hook.inject.BaseServlet
import me.teble.xposed.autodaily.hook.inject.PendingResponses

class TroopClockInServlet : BaseServlet(sharedResponses) {
    private companion object {
        // 宿主重建 Servlet 后，旧实例提交的在途请求仍由同一张表接收。
        val sharedResponses = PendingResponses<FromServiceMsg>()
        const val REQUEST_ID = "me.teble.xposed.autodaily.signInRequestId"
    }

    private fun target(request: ToServiceMsg): String? {
        val member = request.extraData.getString("memberUin") ?: return null
        val group = request.extraData.getString("troopUin") ?: return null
        return "$member:$group"
    }

    internal fun sendAndAwait(request: ToServiceMsg, send: (ToServiceMsg) -> Unit): FromServiceMsg? =
        responses.sendAndAwait(checkNotNull(target(request)), 30_000) { id ->
            request.appSeq = id
            // 仅随本地请求传递，保持 OIDB 请求正文不变。
            request.extraData.putInt(REQUEST_ID, id)
            send(request)
            request.appSeq
        }

    override fun deliver(request: ToServiceMsg, response: FromServiceMsg): Boolean {
        val id = request.extraData.getInt(REQUEST_ID, 0).takeIf { it != 0 }
        return responses.receiveSignIn(id, target(request), request.appSeq, response)
    }
}
