package me.teble.xposed.autodaily.activity.common

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.*
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.IUserService
import me.teble.xposed.autodaily.activity.common.MainActivity.Companion.bindUserService
import me.teble.xposed.autodaily.activity.common.MainActivity.Companion.startPeekRunnable
import me.teble.xposed.autodaily.activity.module.colors
import me.teble.xposed.autodaily.application.xaApp
import me.teble.xposed.autodaily.config.DataMigrationService
import me.teble.xposed.autodaily.config.JUMP_ACTIVITY
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.config.PACKAGE_NAME_TIM
import me.teble.xposed.autodaily.hook.JumpActivityHook
import me.teble.xposed.autodaily.hook.enums.QQTypeEnum
import me.teble.xposed.autodaily.shizuku.ShizukuApi
import me.teble.xposed.autodaily.shizuku.ShizukuConf
import me.teble.xposed.autodaily.shizuku.ShizukuServiceState
import me.teble.xposed.autodaily.shizuku.UserService
import me.teble.xposed.autodaily.shizuku.shizukuServiceState
import me.teble.xposed.autodaily.ui.ActivityView
import me.teble.xposed.autodaily.ui.LineCheckBox
import me.teble.xposed.autodaily.ui.LineSwitch
import me.teble.xposed.autodaily.utils.TaskExecutor.CORE_SERVICE_FLAG
import me.teble.xposed.autodaily.utils.TaskExecutor.CORE_SERVICE_TOAST_FLAG
import me.teble.xposed.autodaily.utils.toJsonString
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.CompletableFuture.runAsync
import kotlin.math.expm1
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {

    companion object {
        var shizukuErrInfo by mutableStateOf("")
        var shizukuDaemonRunning by mutableStateOf(false)

        const val PEEK_SERVICE = 1
        const val LOOP_PEEK_SERVICE = 2
        private val handlerThread by lazy {
            HandlerThread("CoreServiceHookThread").apply { start() }
        }
        val handler = object : Handler(handlerThread.looper) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    PEEK_SERVICE -> {
                        peekUserService()
                    }
                }
            }
        }

        val peekServiceRunnable = object : Runnable {
            override fun run() {
                when (shizukuServiceState(peekUserServiceStatus())) {
                    ShizukuServiceState.RUNNING -> {
                        shizukuDaemonRunning = true
                        bindUserService()
                        return
                    }
                    ShizukuServiceState.STOPPED -> shizukuDaemonRunning = false
                    ShizukuServiceState.UNKNOWN -> Unit
                }
                handler.postDelayed(this, 500)
            }
        }

        private val userServiceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {

                if (binder != null && binder.pingBinder()) {
                    val service: IUserService = IUserService.Stub.asInterface(binder)
                    ShizukuApi.initBinder(binder)
                    try {
                        if (service.isRunning) {
                            shizukuErrInfo = ""
                            shizukuDaemonRunning = true
                        }
                    } catch (e: RemoteException) {
                        Log.e("XALog", e.stackTraceToString())
                        shizukuErrInfo = "守护进程连接失败"
                    }
                } else {
                    shizukuErrInfo = "invalid binder for $name received"
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                shizukuErrInfo = ""
                shizukuDaemonRunning = false
            }
        }

        private val userServiceArgs by lazy {
            Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, UserService::class.java.name))
                .daemon(true)
                .processNameSuffix("service")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)
        }

        fun startPeekRunnable() {
            handler.post(peekServiceRunnable)
        }

        fun rebindUserService() {
            unbindUserService() && bindUserService()
        }

        fun bindUserService(): Boolean {
            try {
                Shizuku.bindUserService(userServiceArgs, userServiceConnection)
                return true
            } catch (e: Throwable) {
                Log.e("XALog", e.stackTraceToString())
            }
            return false
        }

        fun unbindUserService(): Boolean {
            try {
                Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true)
                shizukuDaemonRunning = false
                return true
            } catch (e: Throwable) {
                Log.e("XALog", e.stackTraceToString())
            }
            return false
        }

        fun peekUserService(): Boolean =
            shizukuServiceState(peekUserServiceStatus()) == ShizukuServiceState.RUNNING

        // 停止确认需要原始状态；查询异常不等于后台服务已经退出。
        fun peekUserServiceStatus(): Int? =
            try {
                Shizuku.peekUserService(userServiceArgs, userServiceConnection)
            } catch (e: Throwable) {
                Log.e("XALog", e.stackTraceToString())
                null
            }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handler.post(peekServiceRunnable)
        System.loadLibrary("xa_native")
        setContent {
            MaterialTheme(colors = colors()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White)
                ) {
                    ModuleView()
                }
            }
        }
    }

    fun isEnabled(): Boolean {
        sqrt(1.0)
        Math.random()
        expm1(0.001)
        return false
    }
}

@Composable
fun ShizukuCard(keepAlive: Boolean, stopping: Boolean, stopError: String?, onStop: () -> Unit) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(color = Color.White, shape = RoundedCornerShape(6.dp))
            .clickable {
                if (ShizukuApi.binderAvailable && !ShizukuApi.isPermissionGranted) {
                    Shizuku.requestPermission(1101)
                    runAsync {
                        while (!ShizukuApi.isPermissionGranted) {
                            Thread.sleep(500)
                            ShizukuApi.isPermissionGranted =
                                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                        }
                    }
                    return@clickable
                }
                if (stopping) return@clickable
                // 重新进入页面时旧布尔缓存可能不准确，关闭状态仍允许直接复核停止。
                if (!keepAlive || MainActivity.shizukuDaemonRunning || stopError != null) {
                    if (ShizukuApi.isPermissionGranted) onStop()
                    return@clickable
                }
                bindUserService()
                startPeekRunnable()
                Toast
                    .makeText(xaApp, "正在启动守护进程，请稍后", Toast.LENGTH_SHORT)
                    .show()
            }
            .padding(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (ShizukuApi.binderAvailable && !ShizukuApi.isPermissionGranted) {
            Icon(Icons.Outlined.CheckCircle, "Shizuku 服务正在运行")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = "Shizuku 服务正在运行（未授权）",
                    fontFamily = FontFamily.Serif,
                    color = Color.Black
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "Shizuku Api Version: ${Shizuku.getVersion()}")
                Text(text = "点击此卡片进行授权", color = Color.Red)
            }
        } else if (ShizukuApi.isPermissionGranted) {
            Icon(Icons.Outlined.CheckCircle, "Shizuku 服务正在运行")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = "Shizuku 服务正在运行",
                    fontFamily = FontFamily.Serif,
                    color = Color.Black
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "Shizuku Api Version: ${Shizuku.getVersion()}")
                when {
                    stopping -> Text("正在确认守护进程是否已停止")
                    stopError != null -> Text(stopError, color = Color.Red)
                    MainActivity.shizukuDaemonRunning -> Text("守护进程正在运行，点击停止运行", color = Color.Green)
                    !keepAlive -> Text("保活已关闭，点击确认停止")
                    MainActivity.shizukuErrInfo.isNotEmpty() -> Text("守护进程启动失败: ${MainActivity.shizukuErrInfo}", color = Color.Red)
                    else -> Text("守护进程未在运行，点击运行", color = Color.Red)
                }
            }
        } else {
            Icon(Icons.Outlined.Warning, "Shizuku 服务未在运行")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(
                    text = "Shizuku 服务未在运行",
                    fontFamily = FontFamily.Serif,
                    color = Color.Black
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "部分功能无法运行")
            }
        }
    }
}

private fun openHostSetting(context: Context, type: QQTypeEnum) {
    val intent = Intent().apply {
        component = ComponentName(type.packageName, JUMP_ACTIVITY)
        action = Intent.ACTION_VIEW
        putExtra(JumpActivityHook.JUMP_ACTION_CMD, "jump")
    }
    runCatching {
        Log.d("XALog", "启动 ${type.appName} 设置")
        context.startActivity(intent)
    }.onFailure {
        Log.e("XALog", "启动失败 ${type.appName} ", it)
        Toast.makeText(context, "启动失败，请确定 ${type.appName} 已安装并未被停用（冻结）", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun SettingCard() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(color = Color.White, shape = RoundedCornerShape(6.dp))
            .padding(24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Settings, "设置")
        Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
            Text(
                text = "模块设置",
                color = Color.Black
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = "请在 QQ/TIM 内进行操作")
            Text(text = "APP 侧滑 > 设置 > XAutoDaily")
            Spacer(modifier = Modifier.height(10.dp))
            Row {
                val context = LocalContext.current
                Text(text = "QQ",
                    color = Color(0xFF409EFF),
                    modifier = Modifier.clickable {
                        openHostSetting(context, QQTypeEnum.QQ)
                    }
                )
                Spacer(modifier = Modifier.width(20.dp))
                Text(text = "TIM",
                    color = Color(0xFF409EFF),
                    modifier = Modifier.clickable {
                        openHostSetting(context, QQTypeEnum.TIM)
                    }
                )
            }
        }
    }
}

@SuppressLint("MutableCollectionMutableState")
@Composable
fun ModuleView() {
    ActivityView(title = "XAutoDaily") {
        var infoList by remember { mutableStateOf(listOf<String>()) }
        val keepAliveChecked = remember { mutableStateOf(xaApp.prefs.getBoolean("KeepAlive", false)) }
        var stopping by remember { mutableStateOf(false) }
        var stopError by remember { mutableStateOf<String?>(null) }
        val stopDaemon: () -> Unit = {
            if (!stopping) {
                stopping = true
                val handler = MainActivity.handler
                handler.removeCallbacks(MainActivity.peekServiceRunnable)
                handler.post {
                    // 与旧探测串行执行，取消它在上次检查结束时重新挂起的轮询。
                    handler.removeCallbacks(MainActivity.peekServiceRunnable)
                    if (shizukuServiceState(MainActivity.peekUserServiceStatus()) != ShizukuServiceState.STOPPED) {
                        MainActivity.unbindUserService()
                    }
                    handler.postDelayed({
                        val state = shizukuServiceState(MainActivity.peekUserServiceStatus())
                        Handler(Looper.getMainLooper()).post {
                            stopError = when (state) {
                                ShizukuServiceState.STOPPED -> {
                                    MainActivity.shizukuDaemonRunning = false
                                    MainActivity.shizukuErrInfo = ""
                                    null
                                }
                                ShizukuServiceState.RUNNING -> {
                                    MainActivity.shizukuDaemonRunning = true
                                    "守护进程仍在运行，点击重试停止"
                                }
                                ShizukuServiceState.UNKNOWN -> "无法确认守护进程已停止，点击重试"
                            }
                            stopping = false
                            Toast.makeText(xaApp, stopError ?: "守护进程已停止", Toast.LENGTH_SHORT).show()
                        }
                    }, 500)
                }
            }
        }
        LaunchedEffect(ShizukuApi.isPermissionGranted) {
            infoList = if (!ShizukuApi.isPermissionGranted) {
                if (ShizukuApi.binderAvailable) {
                    listOf("shizuku正在运行，但是未授权，无法勾选")
                } else {
                    listOf("shizuku没有在运行，无法勾选")
                }
            } else {
                listOf()
            }
        }
        LazyColumn(
            modifier = Modifier
                .padding(top = 13.dp)
                .padding(horizontal = 13.dp),
            contentPadding = WindowInsets.Companion.navigationBars.asPaddingValues(),
            // 绘制间隔
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                ShizukuCard(keepAliveChecked.value, stopping, stopError, stopDaemon)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                item {
                    val checked = remember { mutableStateOf(xaApp.prefs.getBoolean("UntrustedTouchEvents", false)) }
                    LineSwitch(
                        title = "取消安卓12不受信触摸",
                        desc = "安卓12后启用对toast弹窗等事件触摸不可穿透，勾选此项可关闭",
                        checked = checked,
                        enabled = ShizukuApi.isPermissionGranted,
                        onChange = {
                            ShizukuApi.setUntrustedTouchEvents(it)
                            checked.value = it
                            xaApp.prefs.edit()
                                .putBoolean("UntrustedTouchEvents", it)
                                .apply()
                        },
                        modifier = Modifier
                            .background(color = Color.White, shape = RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        otherInfoList = infoList
                    )
                }
            }
            item {
                val qqKeepAlive = remember {
                    mutableStateOf(xaApp.prefs.getBoolean("QKeepAlive", false))
                }
                val timKeepAlive = remember {
                    mutableStateOf(xaApp.prefs.getBoolean("TimKeepAlive", false))
                }
                LaunchedEffect(qqKeepAlive.value, timKeepAlive.value, keepAliveChecked.value) {
                    val confDir = File(xaApp.getExternalFilesDir(null), "conf")
                    if (confDir.isFile) {
                        confDir.delete()
                    }
                    if (!confDir.exists()) {
                        confDir.mkdirs()
                    }
                    val confFile = File(confDir, "conf.json")
                    val conf = ShizukuConf(keepAliveChecked.value,
                        mutableMapOf<String, Boolean>().apply {
                            put(PACKAGE_NAME_QQ, qqKeepAlive.value)
                            put(PACKAGE_NAME_TIM, timKeepAlive.value)
                        })
                    val confString = conf.toJsonString()
                    Log.d("XALog", confString)
                    confFile.writeText(confString)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(color = Color.White, shape = RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.Center
                ) {
                    LineSwitch(
                        checked = keepAliveChecked,
                        title = "是否启用shizuku保活机制",
                        desc = "通过shizuku运行一个service，当监测到qq/tim被杀死后重新拉起进程",
                        enabled = ShizukuApi.isPermissionGranted && !stopping,
                        onChange = {
                            keepAliveChecked.value = it
                            xaApp.prefs.edit()
                                .putBoolean("KeepAlive", it)
                                .apply()
                            if (!it) stopDaemon()
                        },
                        otherInfoList = infoList
                    )
                    if (keepAliveChecked.value) {
                        if (xaApp.qPackageState.containsKey(PACKAGE_NAME_QQ)) {
                            LineCheckBox(
                                checked = qqKeepAlive,
                                title = "启用qq保活",
                                desc = "单击此处尝试后台唤醒qq，如果模块hook生效将会显示一个气泡",
                                enabled = ShizukuApi.isPermissionGranted,
                                onClick = {
                                    ShizukuApi.startService(PACKAGE_NAME_QQ, DataMigrationService,
                                        arrayOf(
                                            "-e", CORE_SERVICE_FLAG, "$",
                                            "-e", CORE_SERVICE_TOAST_FLAG, "$"
                                        ))
                                },
                                onChange = {
                                    qqKeepAlive.value = it
                                    xaApp.prefs.edit()
                                        .putBoolean("QKeepAlive", it)
                                        .apply()
                                }
                            )
                        }
                        if (xaApp.qPackageState.containsKey(PACKAGE_NAME_TIM)) {
                            LineCheckBox(
                                checked = timKeepAlive,
                                title = "启用tim保活",
                                desc = "单击此处尝试后台唤醒tim，如果模块hook生效将会显示一个气泡",
                                enabled = ShizukuApi.isPermissionGranted,
                                onClick = {
                                    ShizukuApi.startService(PACKAGE_NAME_TIM, DataMigrationService,
                                        arrayOf(
                                            "-e", CORE_SERVICE_FLAG, "$",
                                            "-e", CORE_SERVICE_TOAST_FLAG, "$"
                                        ))
                                },
                                onChange = {
                                    timKeepAlive.value = it
                                    xaApp.prefs.edit()
                                        .putBoolean("TimKeepAlive", it)
                                        .apply()
                                }
                            )
                        }
                    }
                }
            }
            item {
                SettingCard()
            }
        }
    }
}
