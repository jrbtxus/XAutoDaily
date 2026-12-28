package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.cron.pattent.CronPattern
import me.teble.xposed.autodaily.task.cron.pattent.CronPatternUtil
import java.util.Date
import java.util.TimeZone

internal const val TASK_SCAN_CRON = "0 */10 * * * *"
private const val IMMINENT_TRIGGER_MS = 60_000L

/** 匹配包含起点，故从下一整秒开始，避免命中刚执行的这一秒。 */
internal fun nextCronTime(cron: String, now: Date): String? =
    CronPatternUtil.nextDateAfter(
        TimeZone.getTimeZone("GMT+8"), CronPattern(cron), Date(now.time / 1000 * 1000 + 1000), true
    )?.format()

internal fun isTaskDue(now: Date, lastExecTime: String?, next: String): Boolean {
    if (next <= now.format()) return true
    if (parseDate(lastExecTime) != null || next.startsWith(now.formatDate())) return false
    // 首跑漏跑时补偿，但距跨日触发不足一分钟时仍等待计划时刻。
    val nextDate = parseDate(next) ?: return true
    return nextDate.time - now.time >= IMMINENT_TRIGGER_MS
}
