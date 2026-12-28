package me.teble.xposed.autodaily.hook

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import com.github.kyuubiran.ezxhelper.utils.findMethod
import com.github.kyuubiran.ezxhelper.utils.hookAfter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.activity.common.MainActivity
import me.teble.xposed.autodaily.activity.module.ModuleActivity
import me.teble.xposed.autodaily.config.GITHUB_RELEASE_URL
import me.teble.xposed.autodaily.config.PACKAGE_NAME_SELF
import me.teble.xposed.autodaily.config.PAN_URL
import me.teble.xposed.autodaily.config.SplashActivity
import me.teble.xposed.autodaily.hook.annotation.MethodHook
import me.teble.xposed.autodaily.hook.base.BaseHook
import me.teble.xposed.autodaily.hook.base.ProcUtil
import me.teble.xposed.autodaily.hook.base.hostApp
import me.teble.xposed.autodaily.hook.base.hostAppName
import me.teble.xposed.autodaily.hook.base.hostVersionCode
import me.teble.xposed.autodaily.hook.base.hostVersionName
import me.teble.xposed.autodaily.hook.base.isInjectClassLoader
import me.teble.xposed.autodaily.hook.base.modulePath
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.task.util.ConfigUtil.loadSaveConf
import me.teble.xposed.autodaily.task.util.format
import me.teble.xposed.autodaily.task.util.formatDate
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.lastExecTime
import me.teble.xposed.autodaily.ui.refreshErrors
import me.teble.xposed.autodaily.ui.reset
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskExecutor.AUTO_EXEC
import me.teble.xposed.autodaily.utils.TaskExecutor.handler
import me.teble.xposed.autodaily.utils.TimeUtil
import me.teble.xposed.autodaily.utils.getArtApexVersion
import me.teble.xposed.autodaily.utils.getModulePath
import java.io.File
import java.io.RandomAccessFile

class SplashActivityHook : BaseHook() {

    override val isCompatible: Boolean
        get() = ProcUtil.isMain

    override val enabled: Boolean
        get() = true

    private val scope = CoroutineScope(Dispatchers.Default)

    @MethodHook("SplashActivity Hook")
    private fun splashActivityHook() {
        findMethod(SplashActivity) { name == "doOnCreate" }.hookAfter {
            val context = it.thisObject as Activity
            scope.launch {
                withContext(Dispatchers.IO) {
                    val daemonDir = context.getExternalFilesDir("xa_daemon")
                    val file = File(daemonDir, ".init_service")
                    if (file.exists()) {
                        runCatching {
                            // 只在检测时持锁，不让提示框的生命周期阻塞服务重新启动。
                            val idle = RandomAccessFile(file, "rw").use { it.channel.tryLock() != null }
                            if (idle) {
                                LogUtil.d("获取文件锁成功，守护进程未在运行？")
                                context.openJumpModuleDialog(file)
                            }
                        }.onFailure { LogUtil.e(it, "try lock fail: ") }
                    }
                    ConfUnit.metaInfoCache ?: ConfigUtil.checkUpdate(false)
                    autoResetTask(true)
                    resetTasksNextExecTime()
                }
                handler.sendEmptyMessageDelayed(AUTO_EXEC, 10_000)
            }
            // 预热功能管理器，避免午夜定时任务首次使用时才懒初始化
            scope.launch {
                withContext(Dispatchers.IO) {
                    FunctionPool.preWarm()
                }
            }
        }

        findMethod(SplashActivity) { name == "doOnStart" }.hookAfter {
            val context = it.thisObject as Activity
            scope.launch {
                withContext(Dispatchers.IO) {
                    if (ConfUnit.metaInfoCache == null
                        || System.currentTimeMillis() - ConfUnit.lastFetchTime > 1 * 60 * 60_000L) {
                        ConfigUtil.checkUpdate(false)
                    }
                    autoResetTask(false)
                }
                if (ConfUnit.needUpdate) {
                    context.openAppUpdateDialog()
                } else if (ConfUnit.needShowUpdateLog) {
                    context.openConfigUpdateLog()
                }
                if (isEnvDamage()) {
                    context.openModuleErrorDialog()
                }
            }
        }
    }
}

private var lastAutoResetTime = 0L

@Synchronized
private fun autoResetTask(isOnCreate: Boolean) {
    if (System.currentTimeMillis() - lastAutoResetTime < 30 * 60_000L) {
        return
    }
    lastAutoResetTime = System.currentTimeMillis()
    val conf = loadSaveConf()
    val currDateStr = TimeUtil.getCNDate().formatDate()
    val retryLimit = if (isOnCreate) 3 else 2
    conf.taskGroups.forEach { group ->
        group.tasks.forEach { task ->
            task.refreshErrors(currDateStr, retryLimit)
        }
    }
}

fun isEnvDamage(): Boolean {
    return !isInjectClassLoader
}

private lateinit var moduleErrorDialog: AlertDialog

suspend fun Activity.openModuleErrorDialog() {
    if (ConfUnit.disableDamageEnv) {
        LogUtil.i("不再显示环境弹窗")
        return
    }
    withContext(Dispatchers.IO) {
        var builder: AlertDialog.Builder? = null
        val isInitialized = ::moduleErrorDialog.isInitialized
        if (!isInitialized) {
            builder = AlertDialog.Builder(this@openModuleErrorDialog, 5).apply {
                setTitle("模块环境异常")
                val text = """
                    模块初始化异常，部分功能可能无法正常使用！
                    请使用完整适配当前安卓版本的框架加载模块！！！
                    
                    安卓版本: ${Build.VERSION.RELEASE}(${Build.VERSION.SDK_INT})
                    ART版本: ${getArtApexVersion(hostApp)}
                    QQ版本: $hostAppName-$hostVersionName($hostVersionCode)
                    injectClassLoader: $isInjectClassLoader
                    是否内置包: ${getModulePath().startsWith("/data/app").not()}
                    模块版本: ${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})
                    模块路径: $modulePath
                """.trimIndent()
                setItems(arrayOf(text), null)
                setPositiveButton("我已知晓，不再提示") { _, _ ->
                    ConfUnit.disableDamageEnv = true
                }
            }
        }
        withContext(Dispatchers.Main) {
            if (!isInitialized) {
                moduleErrorDialog = builder!!.create()
            }
            if (!moduleErrorDialog.isShowing && !isFinishing) {
                moduleErrorDialog.show()
            }
        }
    }
}

private lateinit var appUpdateDialog: AlertDialog

suspend fun Activity.openAppUpdateDialog() {
    withContext(Dispatchers.IO) {
        var builder: AlertDialog.Builder? = null
        val isInitialized = ::appUpdateDialog.isInitialized
        if (!isInitialized) {
            builder = AlertDialog.Builder(this@openAppUpdateDialog, 5).apply {
                setTitle("检测到新版本 ${ConfUnit.metaInfoCache?.app?.versionName ?: ""}")
                val updateLog = ConfUnit.metaInfoCache?.app?.updateLog ?: ""
                val updateLogLines = updateLog.lines().toTypedArray()
                setItems(updateLogLines, null)
                setNeutralButton("本次更新不再提示") { _, _ ->
                    ConfUnit.skipUpdateVersion = "${ConfUnit.metaInfoCache?.app?.versionCode}"
                }
                setNegativeButton("123盘") { _, _ ->
                    context.startActivity(Intent().apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(PAN_URL)
                    })
                }
                setPositiveButton("github") { _, _ ->
                    context.startActivity(Intent().apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(GITHUB_RELEASE_URL)
                    })
                }
            }
        }
        withContext(Dispatchers.Main) {
            if (!isInitialized) {
                appUpdateDialog = builder!!.create()
            }
            if (!appUpdateDialog.isShowing && !isFinishing
                && ConfUnit.skipUpdateVersion != "${ConfUnit.metaInfoCache?.app?.versionCode}") {
                appUpdateDialog.show()
            }
        }
    }
}

/** 只在主线程持有当前页面正在展示的对话框，页面销毁后不复用其上下文。 */
private class PageDialog {
    private var current: AlertDialog? = null
    private var version = 0

    fun show(owner: Activity, key: Int = 0, build: AlertDialog.Builder.() -> Unit) {
        if (owner.isFinishing || owner.isDestroyed) return
        val previous = current
        if (previous != null && previous.ownerActivity === owner && previous.isShowing && version == key) return
        previous?.dismiss()
        val dialog = AlertDialog.Builder(owner, 5).apply(build).create()
        dialog.setOwnerActivity(owner)
        val decor = owner.window.decorView
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = dialog.dismiss()
        }
        dialog.setOnDismissListener {
            decor.removeOnAttachStateChangeListener(listener)
            if (current === dialog) current = null
        }
        dialog.show()
        decor.addOnAttachStateChangeListener(listener)
        version = key
        current = dialog
    }
}

private val configUpdateDialog = PageDialog()
private val jumpModuleDialog = PageDialog()

suspend fun Activity.openConfigUpdateLog() {
    val conf = withContext(Dispatchers.IO) { loadSaveConf() }
    withContext(Dispatchers.Main) {
        configUpdateDialog.show(this@openConfigUpdateLog, conf.version) {
            setTitle("配置更新日志")
            val updateLog = conf.updateLogs.asReversed().map { "v${it.version}:\n${it.desc}" }.toTypedArray()
            setCancelable(false)
            setItems(updateLog, null)
            setNegativeButton("确定") { _, _ ->
                ConfUnit.needShowUpdateLog = false
            }
            setPositiveButton("前往配置") { _, _ ->
                ConfUnit.needShowUpdateLog = false
                context.startActivity(Intent(context, ModuleActivity::class.java))
            }
        }
    }
}

suspend fun Activity.openJumpModuleDialog(file: File) {
    withContext(Dispatchers.Main) {
        jumpModuleDialog.show(this@openJumpModuleDialog) {
            setTitle("守护进程提示")
            setMessage("检测到守护进程异常退出，是否前往模块启动？")
            setNegativeButton("我不需要") { _, _ ->
                runCatching {
                    // 等用户选择期间服务可能已重新运行，不能删除正被占用的标记。
                    if (file.exists()) RandomAccessFile(file, "rw").use {
                        if (it.channel.tryLock() != null) file.delete()
                    }
                }.onFailure { LogUtil.e(it, "清理守护提示失败") }
            }
            setPositiveButton("前往模块") { _, _ ->
                context.startActivity(Intent().apply {
                    component = ComponentName(PACKAGE_NAME_SELF, MainActivity::class.java.name)
                })
            }
        }
    }
}

suspend fun resetTasksNextExecTime() {
    withContext(Dispatchers.IO) {
        val conf = loadSaveConf()
        val currCnDate = TimeUtil.getCNDate().format()
        conf.taskGroups.forEach { group ->
            group.tasks.forEach { task ->
                task.lastExecTime?.let {
                    if (it > currCnDate) {
                        LogUtil.d("任务${task.id}时间错误，当前时间：$currCnDate，上次执行时间：$it")
                        task.reset()
                    }
                }
            }
        }
    }
}
