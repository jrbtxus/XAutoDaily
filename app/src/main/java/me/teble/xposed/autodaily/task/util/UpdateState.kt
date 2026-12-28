package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.task.model.MetaInfo

/** 拉取失败时不覆盖上次有效缓存，也不能把旧缓存用作本次检查结果。 */
internal fun acceptMetadata(info: MetaInfo?, save: (MetaInfo) -> Unit): MetaInfo? {
    if (info == null || info.app.versionCode <= 0 || info.config.version <= 0 || info.config.needAppVersion < 0) {
        return null
    }
    save(info)
    return info
}

internal enum class ConfigUpdate { UNKNOWN, CURRENT, UPDATED, FAILED, NEED_APP }

internal data class UpdateState(val appAvailable: Boolean, val config: ConfigUpdate) {
    val message: String get() = when (config) {
        ConfigUpdate.UNKNOWN -> "检查更新失败，请稍后重试"
        ConfigUpdate.CURRENT -> if (appAvailable) "插件版本存在更新" else "当前插件与配置均是最新版本"
        ConfigUpdate.UPDATED -> if (appAvailable) "配置已更新，插件有新版本" else "配置已更新，请查看新增选项"
        ConfigUpdate.FAILED -> if (appAvailable) "插件有新版本，配置更新失败" else "配置更新失败，请稍后重试"
        ConfigUpdate.NEED_APP -> "配置有新版本，请先更新插件"
    }
}

internal fun checkUpdates(
    info: MetaInfo?, appVersion: Int, currentConfig: () -> Int, install: (Int) -> Boolean
): UpdateState {
    if (info == null) return UpdateState(false, ConfigUpdate.UNKNOWN)
    val target = info.config
    val local = currentConfig()
    val result = when {
        local <= 0 -> ConfigUpdate.UNKNOWN
        local >= target.version -> ConfigUpdate.CURRENT
        appVersion < target.needAppVersion -> ConfigUpdate.NEED_APP
        install(target.version) -> ConfigUpdate.UPDATED
        else -> ConfigUpdate.FAILED
    }
    return UpdateState(appVersion < info.app.versionCode, result)
}
