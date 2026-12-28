package me.teble.xposed.autodaily.hook.function.proxy

internal class FunctionUnavailableException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

/** 每种代理独立冷却和重试；创建成功后，实例内部的初始化重试仍由 BaseFunction 负责。 */
internal class FunctionProvider<T : Any>(
    private val name: String,
    private val now: () -> Long = System::nanoTime,
    private val create: () -> T
) {
    private var instance: T? = null
    private var failedAt: Long? = null

    @Synchronized
    fun get(): T {
        instance?.let { return it }
        failedAt?.let {
            if (now() - it < RETRY_INTERVAL_NS) {
                throw FunctionUnavailableException("功能 $name 暂不可用，稍后重试")
            }
        }
        return try {
            create().also { instance = it }
        } catch (e: Throwable) {
            if (e is InterruptedException || e is VirtualMachineError || e is ThreadDeath) throw e
            failedAt = now()
            throw FunctionUnavailableException("创建 $name 代理失败", e)
        }
    }

    private companion object {
        const val RETRY_INTERVAL_NS = 5_000_000_000L
    }
}
