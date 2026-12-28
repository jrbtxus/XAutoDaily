package me.teble.xposed.autodaily.ui

import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskEnv
import me.teble.xposed.autodaily.task.util.Const.ENV_VARIABLE
import me.teble.xposed.autodaily.task.util.Const.NEXT_SHOULD_EXEC_TIME
import me.teble.xposed.autodaily.task.util.Const.TASK_EXEC_STATUS
import me.teble.xposed.autodaily.task.util.isTaskDue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Date

class TaskEditTest {
    private val fields = listOf(
        TaskEnv("hour", "num", 23, "7", "小时"),
        TaskEnv("minute", "num", 59, "3", "分钟"),
        TaskEnv("message", "string", 8, "原文", "文案"),
        TaskEnv("targets", "friend", 2, "1,2", "好友")
    )
    private val task = Task("样本").copy(cron = "0 \$minute \$hour * * *", envs = fields)
    private val now = Date.from(Instant.parse("2026-12-27T23:05:00Z"))
    private val dueKey = "${task.id}#$NEXT_SHOULD_EXEC_TIME"
    private val progressKey = "${task.id}#$TASK_EXEC_STATUS"
    private val defaults = fields.associate { it.name to it.default }
    private val store = mutableMapOf(dueKey to "2026-12-28 07:03:00", progressKey to "1|1|2026-12-28")

    private fun key(name: String) = "${task.id}#$ENV_VARIABLE#$name"
    private fun write(key: String, value: String?) {
        if (value == null) store.remove(key) else store[key] = value
    }

    private fun save(
        edits: Map<String, String>,
        writer: (String, String?) -> Unit = ::write,
        cron: (Map<String, String>) -> String = { "0 ${it["minute"]} ${it["hour"]} * * *" }
    ) {
        val draft = defaults.mapValues { (name, value) -> store[key(name)] ?: value } + edits
        saveTaskEdit(task, draft, defaults, now, store::get, writer, cron)
    }

    @Test
    fun unchangedAndTextOnlyEditsKeepOverdueRunAndProgress() {
        val initial = store.toMap()
        save(emptyMap(), writer = { _, _ -> error("原样保存不应写入") })
        save(mapOf("message" to "新文案")) { error("只改文案不应计算时间") }
        assertEquals(initial + (key("message") to "新文案"), store)
        val scan = Date.from(Instant.parse("2026-12-27T23:10:00Z"))
        assertTrue(isTaskDue(scan, "2026-12-27 07:10:00", store.getValue(dueKey)))
    }

    @Test
    fun changingTimeRecalculatesBeforeWriteAndResetsOnlyProgress() {
        save(mapOf("minute" to "8"))
        assertEquals("8", store[key("minute")])
        assertEquals("2026-12-28 07:08:00", store[dueKey])
        assertEquals(TaskStatus().toString(), store[progressKey])
        save(mapOf("minute" to ""))
        assertFalse(store.containsKey(key("minute")))
        assertEquals("2026-12-29 07:03:00", store[dueKey])
    }

    @Test
    fun equivalentOrUnusedTimeInputsKeepOverdueRun() {
        val initial = store.toMap()
        save(mapOf("minute" to "03"))
        save(mapOf("hour" to "9")) { "0 3 7 * * *" }
        assertEquals(initial[dueKey], store[dueKey])
        assertEquals(initial[progressKey], store[progressKey])
    }

    @Test
    fun changingTargetOrderResetsIndexButNotDueTime() {
        save(mapOf("targets" to "2,1"))
        assertEquals("2,1", store[key("targets")])
        assertEquals("2026-12-28 07:03:00", store[dueKey])
        assertEquals(TaskStatus().toString(), store[progressKey])
    }

    @Test
    fun invalidScheduleAndOverLimitInputsNeverStartWriting() {
        var writes = 0
        val writer: (String, String?) -> Unit = { _, _ -> writes++ }
        val badCron = runCatching {
            save(mapOf("minute" to "8", "message" to "新文案"), writer) {
                if (it["minute"] == "8") "0 99 7 * * *" else "0 3 7 * * *"
            }
        }
        assertTrue(badCron.isFailure)
        for (edit in listOf("targets" to "1,2,3", "hour" to "24", "minute" to "9999999999999")) {
            assertTrue(runCatching { save(mapOf(edit, "message" to "新文案"), writer) }.isFailure)
        }
        assertEquals(0, writes)
    }

    @Test
    fun failedWriteRestoresExistingKeysAndRemovesNewKeys() {
        val initial = store.toMap()
        val result = runCatching {
            save(mapOf("minute" to "8"), writer = { key, value ->
                write(key, value)
                if (key == progressKey && value != initial[key]) error("模拟进度写入异常")
            })
        }
        assertEquals("模拟进度写入异常", result.exceptionOrNull()?.message)
        assertEquals(initial, store)
    }

    @Test
    fun silentStorageFailureDoesNotReportSuccess() {
        val initial = store.toMap()
        val result = runCatching {
            save(mapOf("minute" to "8"), writer = { key, value ->
                if (key != dueKey) write(key, value)
            })
        }
        assertEquals("任务配置写入失败", result.exceptionOrNull()?.message)
        assertEquals(initial, store)
    }

    @Test
    fun bulkActionsOnlyChangeVisibleSelectionAndRetainHiddenOrder() {
        val targets = listOf(
            SelectionTarget("1", "甲"), SelectionTarget("2", "乙", "Alice"), SelectionTarget("3", "丙")
        )
        for (keyword in listOf("alice", "2", "乙")) {
            val visible = targets.filter { it.matches(keyword) }
            val hidden = linkedSetOf("3", "1")
            val all = selectVisible(hidden, visible, invert = false)
            assertEquals("3,1,2", all.joinToString(","))
            assertEquals(hidden, selectVisible(all, visible, invert = true))
            assertEquals(all, selectVisible(hidden, visible, invert = true))
            assertEquals(hidden, selectVisible(hidden, emptyList(), invert = true))
        }
    }

    @Test
    fun limitsCoverEveryTargetKindNumbersAndText() {
        for (type in listOf("friend", "group", "guild", "list")) {
            val env = TaskEnv("targets", type, 2, "", "对象")
            assertTrue(env.withinLimit("3,1"))
            assertFalse(env.withinLimit("3,1,2"))
            assertTrue(env.copy(limit = 0).withinLimit("3,1,2"))
        }
        assertFalse(fields[0].withinLimit("-1"))
        assertTrue(fields[0].withinLimit("23"))
        assertFalse(fields[2].withinLimit("123456789"))
        val random = fields[2].copy(type = "randString", limit = 3)
        assertTrue(random.withinLimit("123|456"))
        assertFalse(random.withinLimit("123|4567"))
    }
}
