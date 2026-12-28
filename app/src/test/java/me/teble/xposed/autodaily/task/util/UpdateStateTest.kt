package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.model.AppMeta
import me.teble.xposed.autodaily.task.model.ConfigMeta
import me.teble.xposed.autodaily.task.model.MetaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UpdateStateTest {
    private val info = MetaInfo(AppMeta("v1", 10, "", null), ConfigMeta(2, "", 9, "", ""), null)

    @Test
    fun onlyConfirmedCurrentVersionsSayLatest() {
        val state = checkUpdates(info, 10, { 2 }) { error("相同版本无需下载") }
        assertEquals(UpdateState(false, ConfigUpdate.CURRENT), state)
        assertEquals("当前插件与配置均是最新版本", state.message)
        val updated = checkUpdates(info, 10, { 1 }) { requested -> requested == 2 }
        assertEquals(ConfigUpdate.UPDATED, updated.config)
        assertFalse(updated.message.contains("最新"))
    }

    @Test
    fun failedOrInvalidFetchDoesNotReplaceMetadataOrTime() {
        var cache: MetaInfo? = null
        var stamp = 0
        fun save(meta: MetaInfo) {
            cache = meta
            stamp++
        }
        assertEquals(info, acceptMetadata(info, ::save))
        for (bad in listOf(null, info.copy(config = info.config.copy(version = 0)), info.copy(app = info.app.copy(versionCode = -1)))) {
            val received = acceptMetadata(bad, ::save)
            assertEquals(null, received)
            assertEquals(info, cache)
            assertEquals(1, stamp)
            val state = checkUpdates(received, 10, { error("不加载配置") }) { error("不下载配置") }
            assertEquals(UpdateState(false, ConfigUpdate.UNKNOWN), state)
            assertFalse(state.message.contains("最新"))
        }
    }

    @Test
    fun failureNeverReportsLatestAndDoesNotHidePluginUpdate() {
        for (app in listOf(9, 10)) {
            val state = checkUpdates(info, app, { 1 }) { false }
            assertEquals(UpdateState(app == 9, ConfigUpdate.FAILED), state)
            assertFalse(state.message.contains("最新"))
        }
        val blocked = checkUpdates(info, 8, { 1 }) { error("不应安装不兼容配置") }
        assertEquals(UpdateState(true, ConfigUpdate.NEED_APP), blocked)
        val unknown = checkUpdates(info, 10, { 0 }) { error("本地版本未知") }
        assertEquals(ConfigUpdate.UNKNOWN, unknown.config)
    }
}
