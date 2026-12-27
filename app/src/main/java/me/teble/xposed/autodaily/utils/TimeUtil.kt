package me.teble.xposed.autodaily.utils

import me.teble.xposed.autodaily.hook.config.Config.xaConfig
import me.teble.xposed.autodaily.task.util.millisecond
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import java.util.concurrent.Executors

object TimeUtil {

    @Volatile
    private var timeDiff: Long = 0

    private val diff: Long
        get() = timeDiff

    private val cnZoneId by lazy { ZoneId.of("+8") }

    private val defaultZoneOffset get() = OffsetDateTime.now().offset

    val offsetTime: Long
        get() = (ZonedDateTime.now(cnZoneId).offset.totalSeconds -
                ZonedDateTime.now(defaultZoneOffset).offset.totalSeconds) * 1000L

    /** 先用上次持久化的 cnTimeDiff 兜底，不必等网络；正式校时走 [init] */
    fun initCached() {
        timeDiff = xaConfig.getLong("cnTimeDiff", 0)
    }

    @Synchronized
    fun init() {
        val networkTime = getNetworkTime()
        LogUtil.d("networkTime: $networkTime")
        networkTime?.let {
            timeDiff = it - getCNTime()
            xaConfig.putLong("cnTimeDiff", timeDiff)
        } ?: run {
            if (timeDiff == 0L) timeDiff = xaConfig.getLong("cnTimeDiff", 0)
        }
    }

    /** NTP 服务器：优先腾讯，其次阿里云/公共池 */
    private val NTP_SERVERS = arrayOf(
        "time1.cloud.tencent.com",
        "time2.cloud.tencent.com",
        "time3.cloud.tencent.com",
        "time4.cloud.tencent.com",
        "time5.cloud.tencent.com",
        "ntp.tencent.com",
        "ntp1.tencent.com",
        "ntp2.tencent.com",
        "ntp3.tencent.com",
        "ntp4.tencent.com",
        "ntp5.tencent.com",
        "ntp.aliyun.com",
        "ntp1.aliyun.com",
        "cn.pool.ntp.org",
        "pool.ntp.org",
    )

    /** NTP 纪元(1900-01-01)与 Unix 纪元(1970-01-01)的秒数差 */
    private const val NTP_UNIX_OFFSET = 2208988800L

    /** 依次尝试 NTP 服务器（腾讯优先），返回校正后的当前时间（epoch millis），全部失败返回 null */
    private fun getNetworkTime(): Long? {
        // 并发询问所有服务器，最多等 5 秒；串行 15 站最坏 15×3s 会拖死启动
        val pool = Executors.newCachedThreadPool()
        try {
            val futures = NTP_SERVERS.map { host ->
                pool.submit<Long?> {
                    getNtpTime(host)?.also { LogUtil.d("NTP 校时成功 -> $host") }
                }
            }
            val deadline = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < deadline) {
                for (future in futures) {
                    if (future.isDone) {
                        val time = runCatching { future.get() }.getOrNull()
                        if (time != null) return time
                    }
                }
                Thread.sleep(50)
            }
            return null
        } finally {
            pool.shutdownNow()
        }
    }

    /** 通过 SNTP 从指定服务器获取校正后的当前时间（epoch millis），失败返回 null */
    private fun getNtpTime(host: String): Long? {
        return try {
            val address = InetAddress.getByName(host)
            DatagramSocket().use { socket ->
                socket.soTimeout = 3000
                // 48 字节 NTP 请求：LI=0, VN=3(版本3), Mode=3(客户端)
                val request = ByteArray(48)
                request[0] = 0x1B

                val t0 = System.currentTimeMillis()
                socket.send(DatagramPacket(request, request.size, address, 123))

                val response = ByteArray(48)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                val t3 = System.currentTimeMillis()

                if (packet.length < 48 || !isValidNtpResponse(response, packet.length)) {
                    LogUtil.d("NTP 校时失败 -> $host: 非法响应包")
                    return null
                }

                // t1 = 服务器接收时间（字节 32），t2 = 服务器发送时间（字节 40）
                val t1 = readNtpTimestamp(response, 32)
                val t2 = readNtpTimestamp(response, 40)

                // 时钟偏移 = ((t1 - t0) + (t2 - t3)) / 2
                val offset = ((t1 - t0) + (t2 - t3)) / 2
                if (cacheOf(offset) > 24L * 3600 * 1000) {
                    LogUtil.d("NTP 校时失败 -> $host: 偏移过大 $offset")
                    return null
                }
                // 校正后的当前时间
                t3 + offset
            }
        } catch (e: Exception) {
            LogUtil.d("NTP 校时失败 -> $host: ${e.message}")
            null
        }
    }

    private fun cacheOf(v: Long): Long = if (v < 0) -v else v

    /** 校验 NTP 响应头：包长、LI/VN/mode、stratum 与收发时间戳非零 */
    private fun isValidNtpResponse(buffer: ByteArray, length: Int): Boolean {
        if (length < 48) return false
        val b0 = buffer[0].toInt() and 0xFF
        val leap = b0 ushr 6
        val version = (b0 ushr 3) and 0x7
        val mode = b0 and 0x7
        val stratum = buffer[1].toInt() and 0xFF
        if (leap == 3) return false
        if (version < 3) return false
        if (mode != 4) return false
        if (stratum == 0 || stratum > 15) return false
        var receiveSec = 0L
        for (i in 32 until 36) receiveSec = (receiveSec shl 8) or (buffer[i].toLong() and 0xFF)
        var transmitSec = 0L
        for (i in 40 until 44) transmitSec = (transmitSec shl 8) or (buffer[i].toLong() and 0xFF)
        if (receiveSec == 0L || transmitSec == 0L) return false
        return true
    }

    /** 读取 NTP 包中 8 字节时间戳（秒.分数），返回 epoch millis */
    private fun readNtpTimestamp(buffer: ByteArray, offset: Int): Long {
        val seconds = ((buffer[offset].toLong() and 0xFF) shl 24) or
                ((buffer[offset + 1].toLong() and 0xFF) shl 16) or
                ((buffer[offset + 2].toLong() and 0xFF) shl 8) or
                (buffer[offset + 3].toLong() and 0xFF)
        val fraction = ((buffer[offset + 4].toLong() and 0xFF) shl 24) or
                ((buffer[offset + 5].toLong() and 0xFF) shl 16) or
                ((buffer[offset + 6].toLong() and 0xFF) shl 8) or
                (buffer[offset + 7].toLong() and 0xFF)
        // NTP 32 位秒在 2036-02-07 回绕（最高位从 1 变 0）：按 era 展开
        val secondsWithEra = if (seconds < 0x80000000L) seconds + (1L shl 32) else seconds
        return (secondsWithEra - NTP_UNIX_OFFSET) * 1000 + fraction * 1000 / 0x100000000L
    }

    private fun getCNTime(): Long {
        val time: LocalDateTime = LocalDateTime.now(cnZoneId)
        return time.millisecond
    }

    private fun getLocalTime(): Long {
        val time: LocalDateTime = LocalDateTime.now()
        return time.toInstant(defaultZoneOffset).toEpochMilli()
    }

    fun cnTimeMillis(): Long {
        return getCNTime() + diff
    }

    fun localTimeMillis(): Long {
        return getLocalTime() + diff
    }

    fun getCNDate(): Date {
        return Date(localTimeMillis() + offsetTime)
    }
}
