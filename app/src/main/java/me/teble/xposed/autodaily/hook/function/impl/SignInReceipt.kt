package me.teble.xposed.autodaily.hook.function.impl

import me.teble.xposed.autodaily.hook.oidb.cmd.oidb_0xeb7

/** 仅在外层和业务层都明确返回零时确认成功。普通解包入口会吞掉解析异常，不适用。 */
internal fun parseSignInReceipt(buffer: ByteArray?): Boolean? {
    if (buffer == null) return null
    return try {
        val packet = oidb_0xeb7.SignInEnvelope()
        packet.mergeFrom(buffer)
        if (!packet.uint32_result.has()) return null
        if (packet.uint32_result.get() != 0) return false
        val response = oidb_0xeb7.RspBody()
        response.mergeFrom(packet.bytes_bodybuffer.get().toByteArray())
        val code = response.signInWriteRsp.ret.code
        if (code.has()) code.get() == 0 else null
    } catch (_: Exception) {
        // 即使解包中途已读到 code = 0，也不能采信不完整回执。
        null
    }
}
