package me.teble.xposed.autodaily.hook.function.base

import me.teble.xposed.autodaily.hook.notification.XANotification
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.utils.LogUtil

abstract class BaseFunction(
    val TAG: String
) {
    abstract fun init()

    @Volatile
    private var initSucceeded = false
    @Volatile
    private var lastInitFailedAt = 0L
    private val initLock = Any()

    /**
     * 初始化是否成功。初始化失败不能像 lazy 那样把 false 永久缓存（一次瞬态失败会把本管理器废到进程结束），
     * 失败后允许后续访问重试；失败后 RETRY_INTERVAL_MS 内不重复尝试，避免日志/通知刷屏。
     */
    val isInit: Boolean
        get() {
            if (initSucceeded) return true
            synchronized(initLock) {
                if (initSucceeded) return true
                val now = System.currentTimeMillis()
                if (now - lastInitFailedAt < RETRY_INTERVAL_MS) return false
                return try {
                    init()
                    LogUtil.i("function [$TAG] is initialize success.$this")
                    initSucceeded = true
                    lastInitFailedAt = 0L
                    true
                } catch (e: Throwable) {
                    lastInitFailedAt = now
                    ToastUtil.send("初始化功能${TAG}失败。")
                    XANotification.notify("初始化功能${TAG}失败，可能是由于版本过高/低，请提取日志前往tg/github反馈")
                    LogUtil.e(e, "function [$TAG] is initialize fail. ${e.message}")
                    false
                }
            }
        }

    companion object {
        private const val RETRY_INTERVAL_MS = 5000L
    }
}
