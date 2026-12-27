package me.teble.xposed.autodaily.hook.function.impl

import com.tencent.mobileqq.qroute.QRoute
import com.tencent.qqnt.kernel.nativeinterface.IOperateCallback
import com.tencent.qqnt.kernel.nativeinterface.MsgAttributeInfo
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import me.teble.xposed.autodaily.hook.base.load
import me.teble.xposed.autodaily.hook.base.loadAs
import me.teble.xposed.autodaily.hook.function.BaseSendMessage
import me.teble.xposed.autodaily.hook.utils.NtUidUtil
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil.appRuntime
import me.teble.xposed.autodaily.task.exception.TaskTimeoutException
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.invoke
import me.teble.xposed.autodaily.utils.new
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit


open class NtSendMessageManager : BaseSendMessage(
    TAG = "NtSendMessageManager"
) {
    private lateinit var msgService: Any
    private lateinit var kernelService: Any
    private lateinit var getMsgServiceMethod: Method
    private lateinit var msgUtilApi: Any
    private lateinit var contactClass: Class<*>

    // NtQQ 8.9.30+
    private var generateMsgUniqueIdMethod: Method? = null
    // lower nt qq
    private var getMsgUniqueIdMethod: Method? = null
    // IKernelMsgService.sendMsg（同样声明在接口上，需用原生 Class.getMethods() 才能找到）
    private var sendMsgMethod: Method? = null
    private var createTextElementMethod: Method? = null

    private fun isLongReturn(m: Method): Boolean =
        m.returnType == Long::class.javaObjectType || m.returnType == Long::class.javaPrimitiveType

    private fun isIntClass(c: Class<*>): Boolean =
        c == Int::class.java || c == Int::class.javaPrimitiveType

    override fun init() {
        kernelService = appRuntime.getRuntimeService(loadAs("com.tencent.qqnt.kernel.api.IKernelService"), "all")
        // 注意：hutool 的 Any.invoke -> getMethods 封装把 withSuperInterface 写死 false，只声明在
        // IKernelService 接口上的 getMsgService 会查不到（返回 null -> !! NPE -> init 失败）。
        // 这里同样用原生 Class.getMethods()（返回公共方法，含父类与接口继承）。
        getMsgServiceMethod = kernelService.javaClass.methods.firstOrNull {
            it.name == "getMsgService" && it.parameterTypes.isEmpty()
        } ?: kernelService.javaClass.methods.firstOrNull {
            it.parameterTypes.isEmpty() && it.returnType.name.endsWith("IKernelMsgService")
        } ?: throw RuntimeException("没有找到 getMsgService 方法")
        msgService = getMsgServiceMethod.invoke(kernelService)!!

        // msgService 是 IKernelMsgService 接口的 JNI 实现，方法声明在接口上。
        val msgServiceMethods = msgService.javaClass.methods
        generateMsgUniqueIdMethod = msgServiceMethods.firstOrNull {
            it.name.contains("generateMsgUniqueId", ignoreCase = true)
                    && isLongReturn(it)
                    && it.parameterTypes.size == 1
                    && isIntClass(it.parameterTypes[0])
        }
        if (generateMsgUniqueIdMethod == null) {
            getMsgUniqueIdMethod = msgServiceMethods.firstOrNull {
                it.name.contains("getMsgUniqueId", ignoreCase = true)
                        && isLongReturn(it)
                        && it.parameterTypes.isEmpty()
            }
        }
        // 名字被混淆/旧版本时按形状兜底：只有唯一候选才接受，多个候选宁可报错也绝不 firstOrNull 乱绑
        if (generateMsgUniqueIdMethod == null && getMsgUniqueIdMethod == null) {
            val shape = msgServiceMethods.filter {
                isLongReturn(it) && it.parameterTypes.size == 1 && isIntClass(it.parameterTypes[0])
            }
            if (shape.size == 1) {
                generateMsgUniqueIdMethod = shape[0]
            }
        }
        val sendCandidates = msgServiceMethods.filter { it.name == "sendMsg" && it.parameterTypes.size == 5 }
        sendMsgMethod = sendCandidates.firstOrNull {
            it.parameterTypes[0] == java.lang.Long.TYPE
                    && it.parameterTypes[4].name.endsWith("IOperateCallback")
        } ?: sendCandidates.singleOrNull()
        if (generateMsgUniqueIdMethod == null && getMsgUniqueIdMethod == null) {
            // 找不到方法时显式失败（而非等到 sendTextMessage 里 NPE），
            // 并把 msgService 的方法列表打出来，便于定位真实签名
            LogUtil.i("NtSendMessageManager init 失败：未找到 generateMsgUniqueId/getMsgUniqueId，msgService 方法列表：")
            msgServiceMethods.forEach { LogUtil.i("    -> $it") }
            throw RuntimeException("没有找到发送消息生成 msgUniqueId 的方法")
        }
        if (sendMsgMethod == null) {
            LogUtil.i("NtSendMessageManager init 失败：未找到 sendMsg，msgService 方法列表：")
            msgServiceMethods.forEach { LogUtil.i("    -> $it") }
            throw RuntimeException("没有找到 sendMsg 方法")
        }

        msgUtilApi = QRoute.api(loadAs("com.tencent.qqnt.msg.api.IMsgUtilApi"))
        // IMsgUtilApi 也是接口实现，hutool invoke 同样可能查不到 createTextElement
        createTextElementMethod = msgUtilApi.javaClass.methods.firstOrNull {
            it.name == "createTextElement" && it.parameterTypes.size == 1
        }
        contactClass = load("com.tencent.qqnt.kernelpublic.nativeinterface.Contact")
            ?: load("com.tencent.qqnt.kernel.nativeinterface.Contact")!!
    }

    /**
     * 重新取一次 msgService：preWarm 在 QQ 启动早期就会跑 init()，此时内核/账号可能尚未就绪，
     * 提前缓存的 MsgService 实例可能已经失效（generateMsgUniqueId 返回 null）。发送前刷新一次。
     */
    private fun refreshMsgService() {
        msgService = getMsgServiceMethod.invoke(kernelService)!!
    }

    override fun sendTextMessage(uin: String, msg: String, isGroup: Boolean): Boolean {
        runCatching { refreshMsgService() }.onFailure { LogUtil.d("refreshMsgService fail: ${it.message}") }
        val chatType = if (isGroup) 2 else 1
        val peerUid = if (isGroup) {
            uin
        } else {
            NtUidUtil.getUidFromUin(uin)
        }
        val guildId = ""
        val contact = contactClass.new(chatType, peerUid, guildId)

        val textElement = TextElement()
        textElement.content = msg
        val msgElement = createTextElementMethod?.invoke(msgUtilApi, textElement)
            ?: msgUtilApi.invoke("createTextElement", textElement)
            ?: throw RuntimeException("createTextElement 返回空")
        val msgElements = arrayListOf(msgElement)

        val msgUniqueId = getMsgUniqueId(chatType)

        LogUtil.d("msgId: $msgUniqueId, contact: $contact, msgElements: $msgElements")

        val countDownLatch = CountDownLatch(1)
        val resultCodeRef = intArrayOf(Int.MIN_VALUE)
        val resultMsgRef = arrayOfNulls<String>(1)

        // 直接用反射调用接口方法（hutool 的 invoke 不遍历接口，会找不到 sendMsg）
        sendMsgMethod!!.invoke(
            msgService,
            msgUniqueId,
            contact,
            msgElements,
            HashMap<Int, MsgAttributeInfo>(),
            object : IOperateCallback {
                override fun onResult(result: Int, msg: String) {
                    resultCodeRef[0] = result
                    resultMsgRef[0] = msg
                    countDownLatch.countDown()
                }
            }
        )

        if (!countDownLatch.await(10, TimeUnit.SECONDS)) {
            throw TaskTimeoutException("发送消息超时：$uin")
        }
        if (resultCodeRef[0] != 0) {
            LogUtil.i("发送消息失败：result=${resultCodeRef[0]}, msg=${resultMsgRef[0]}")
            return false
        }
        return true
    }

    private fun tryGenerateMsgUniqueId(chatType: Int): Long? {
        generateMsgUniqueIdMethod?.let {
            val ret = it.invoke(msgService, chatType)
            if (ret is Long) return ret
        }
        getMsgUniqueIdMethod?.let {
            val ret = it.invoke(msgService)
            if (ret is Long) return ret
        }
        return null
    }

    /**
     * 底层 IKernelMsgService 的两参/一参方法（generateMsgUniqueId(int,long) / getMsgUniqueId(long)）。
     * MsgService 包装类返回 null 时，直接调用接口实现往往仍可用。
     */
    private fun tryKernelMsgUniqueId(chatType: Int): Long? {
        val iface = load("com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService")
        val candidates = ArrayList<Any>()
        var clazz: Class<*>? = msgService.javaClass
        while (clazz != null && clazz != Any::class.java) {
            clazz.declaredFields.forEach { f ->
                runCatching {
                    f.isAccessible = true
                    val v = f.get(msgService)
                    if (v != null && (iface == null || iface.isInstance(v))) {
                        candidates.add(v)
                    }
                }
            }
            clazz = clazz.superclass
        }
        val nowSeconds = System.currentTimeMillis() / 1000
        for (target in candidates) {
            runCatching {
                val m2 = target.javaClass.methods.firstOrNull {
                    it.name.contains("generateMsgUniqueId", ignoreCase = true) &&
                        it.parameterTypes.size == 2 &&
                        isIntClass(it.parameterTypes[0]) &&
                        (it.parameterTypes[1] == java.lang.Long.TYPE || it.parameterTypes[1] == Long::class.javaObjectType)
                }
                if (m2 != null) {
                    val ret = m2.invoke(target, chatType, nowSeconds)
                    if (ret is Long) return ret
                }
                val m1 = target.javaClass.methods.firstOrNull {
                    it.name.contains("getMsgUniqueId", ignoreCase = true) &&
                        it.parameterTypes.size == 1 &&
                        (it.parameterTypes[0] == java.lang.Long.TYPE || it.parameterTypes[0] == Long::class.javaObjectType)
                }
                if (m1 != null) {
                    val ret = m1.invoke(target, nowSeconds)
                    if (ret is Long) return ret
                }
            }
        }
        return null
    }

    private val msgIdRandom = java.util.Random()
    private val msgIdCounter = java.util.concurrent.atomic.AtomicInteger(msgIdRandom.nextInt())

    // QQ msgUniqueId 格式：高 32 位为秒级时间戳，低 32 位为序号/随机值
    private fun localMsgUniqueId(): Long {
        val seconds = System.currentTimeMillis() / 1000
        val low = ((msgIdCounter.incrementAndGet().toLong() * 2654435761L) xor
            (msgIdRandom.nextLong() and 0xFFFFFFFFL)) and 0xFFFFFFFFL
        return (seconds shl 32) or low
    }

    private fun getMsgUniqueId(chatType: Int): Long {
        if (generateMsgUniqueIdMethod == null && getMsgUniqueIdMethod == null) {
            throw RuntimeException("生成 msgUniqueId 的方法未初始化（generate/get 均为 null）")
        }
        // 1. 正常调用
        tryGenerateMsgUniqueId(chatType)?.let { return it }
        // 2. 可能是 msgService 取得太早（内核/账号未就绪），刷新后重试
        runCatching { refreshMsgService() }
        tryGenerateMsgUniqueId(chatType)?.let { return it }
        // 3. 尝试底层 IKernelMsgService 的方法
        tryKernelMsgUniqueId(chatType)?.let { return it }
        // 4. 最后兜底：按 QQ 的 msgId 格式本地生成，避免续火花整任务直接失败
        val local = localMsgUniqueId()
        LogUtil.i("generateMsgUniqueId 返回 null（chatType=$chatType, msgService=${msgService.javaClass.name}），使用本地生成 msgId=$local")
        return local
    }
}
