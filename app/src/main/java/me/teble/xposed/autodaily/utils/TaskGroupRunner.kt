package me.teble.xposed.autodaily.utils

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 多轮扫描共用一个登记表。配置重新加载后，仍按组 ID 而非配置对象判重。 */
internal class TaskGroupRunner<T>(
    private val id: (T) -> String,
    private val isDue: (T) -> Boolean,
    private val onFailure: (Throwable) -> Unit,
    private val execute: (T) -> Unit
) {
    enum class Result { EMPTY, COMPLETED, FAILED, TIMED_OUT, INTERRUPTED }

    private class Reservation<T>(val id: String, val group: T, var started: Boolean = false)
    private val active = mutableMapOf<String, Reservation<T>>()

    fun run(
        groups: List<T>,
        threads: Int,
        timeoutMs: Long = 20 * 60_000L,
        onStart: () -> Unit = {}
    ): Result {
        val jobs = synchronized(active) {
            // 先完成整轮筛选再登记，避免筛选抛错后留下部分占用。
            groups.filter { id(it) !in active && isDue(it) }.distinctBy(id)
                .map { Reservation(id(it), it) }
                .also { jobs -> jobs.forEach { active[it.id] = it } }
        }
        if (jobs.isEmpty()) return Result.EMPTY

        val cancelled = AtomicBoolean()
        val interrupted = AtomicBoolean()
        val failed = AtomicBoolean()
        var pool: ExecutorService? = null
        try {
            onStart()
            pool = Executors.newFixedThreadPool(threads)
            for (job in jobs) {
                pool.execute {
                    synchronized(active) {
                        if (cancelled.get()) return@execute
                        job.started = true
                    }
                    try {
                        currentCancellation.set(cancelled)
                        checkCancelled()
                        execute(job.group)
                    } catch (e: InterruptedException) {
                        interrupted.set(true)
                        Thread.currentThread().interrupt()
                    } catch (e: Throwable) {
                        failed.set(true)
                        onFailure(e)
                    } finally {
                        currentCancellation.remove()
                        synchronized(active) {
                            if (active[job.id] === job) active.remove(job.id)
                        }
                    }
                }
            }
            pool.shutdown()
            return when {
                !pool.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS) -> Result.TIMED_OUT
                interrupted.get() -> Result.INTERRUPTED
                failed.get() -> Result.FAILED
                else -> Result.COMPLETED
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return Result.INTERRUPTED
        } finally {
            // 取消与开始共用一把锁。未启动项可立即释放；运行中项只由工作线程退出时释放。
            if (pool?.isTerminated != true) {
                synchronized(active) {
                    cancelled.set(true)
                    for (job in jobs) {
                        if (!job.started && active[job.id] === job) active.remove(job.id)
                    }
                }
                pool?.shutdownNow()
            }
        }
    }

    companion object {
        // 底层调用可能吞掉线程中断，仍须在下一次任务/请求前停止。
        private val currentCancellation = ThreadLocal<AtomicBoolean>()

        fun checkCancelled() {
            if (currentCancellation.get()?.get() == true || Thread.currentThread().isInterrupted) {
                throw InterruptedException("本轮任务已取消")
            }
        }
    }
}
