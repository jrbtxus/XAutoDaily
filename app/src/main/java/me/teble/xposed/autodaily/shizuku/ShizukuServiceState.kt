package me.teble.xposed.autodaily.shizuku

internal enum class ShizukuServiceState {
    RUNNING,
    STOPPED,
    UNKNOWN,
}

internal fun shizukuServiceState(status: Int?): ShizukuServiceState = when {
    status != null && status >= 0 -> ShizukuServiceState.RUNNING
    status == -1 -> ShizukuServiceState.STOPPED
    else -> ShizukuServiceState.UNKNOWN
}
