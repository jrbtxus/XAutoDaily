package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.cron.pattent.CronPattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Date
import java.util.TimeZone

class TaskScheduleTest {
    @Test
    fun dueTimeAndScanTimeAreIndependent() {
        val beijing = TimeZone.getTimeZone("GMT+8")
        val scan = CronPattern(TASK_SCAN_CRON)
        val start = Date.from(Instant.parse("2026-12-27T23:00:00Z"))
        val next = checkNotNull(nextCronTime("0 3 7 * * *", start))
        assertEquals("2026-12-28 07:03:00", next)
        val last = "2026-12-27 07:10:00"
        assertTrue(scan.match(beijing, start.time, true))
        assertFalse(scan.match(beijing, start.time + 1_000, true))
        assertFalse(isTaskDue(start, last, next))
        val due = Date(start.time + 180_000)
        assertFalse(scan.match(beijing, due.time, true))
        assertTrue(isTaskDue(due, last, next))
        val later = Date(start.time + 600_000)
        assertTrue(scan.match(beijing, later.time, true))
        assertTrue(isTaskDue(later, last, next))
    }

    @Test
    fun cronSearchSkipsTheCurrentSecondEvenWithMilliseconds() {
        val now = Date.from(Instant.parse("2026-12-28T15:59:59.001Z"))
        assertEquals("2026-12-29 00:00:00", nextCronTime("* * * * * *", now))
    }

    @Test
    fun firstRunUsesAbsoluteTimeAtBeijingMidnight() {
        val next = "2026-12-29 00:00:00"
        val midnight = Instant.parse("2026-12-28T16:00:00Z").toEpochMilli()
        val original = TimeZone.getDefault()
        try {
            for (zone in listOf("GMT+8", "GMT+9", "UTC")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                assertEquals(zone, midnight, parseDate(next)!!.time)
                assertEquals(zone, next, Date(midnight).format())
                assertFalse(zone, isTaskDue(Date(midnight - 30_000), null, next))
                assertTrue(zone, isTaskDue(Date(midnight - 60_000), null, next))
                assertTrue(zone, isTaskDue(Date(midnight - 7_200_000), null, next))
                assertFalse(zone, isTaskDue(Date(midnight - 7_200_000), "2026-12-28 00:00:00", next))
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
