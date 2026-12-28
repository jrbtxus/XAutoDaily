package me.teble.xposed.autodaily.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.teble.xposed.autodaily.hook.config.Config.accountConfig
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskEnv
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.task.util.EnvFormatUtil
import me.teble.xposed.autodaily.task.util.TaskUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TimeUtil

private val targetNames = mapOf("friend" to "好友", "group" to "群组", "guild" to "频道")

/** 空值表示尚未加载完，空列表表示已加载但没有可选对象。 */
@Composable
private fun rememberTargets(task: Task?, type: String): List<SelectionTarget>? {
    var targets by remember(task, type) { mutableStateOf<List<SelectionTarget>?>(null) }
    LaunchedEffect(task, type) {
        if (task?.envs.orEmpty().none { it.type == type }) return@LaunchedEffect
        targets = withContext(Dispatchers.IO) {
            runCatching {
                when (type) {
                    "friend" -> FunctionPool.friendsManager.getFriends().orEmpty().map {
                        SelectionTarget(it.uin, it.nike, it.remark)
                    }
                    "group" -> FunctionPool.troopManager.getTroopInfoList().orEmpty().map {
                        SelectionTarget(it.uin, it.name)
                    }
                    "guild" -> FunctionPool.guildManager.getGuildInfoList().orEmpty().map {
                        SelectionTarget(it.uin, it.name)
                    }
                    else -> emptyList()
                }
            }.onFailure { LogUtil.e(it, "获取${targetNames[type]}列表失败") }.getOrDefault(emptyList())
        }
    }
    return targets
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun EditEnvLayout(
    navController: NavHostController,
    groupId: String?,
    taskId: String?
) {
    var task by remember(groupId, taskId) { mutableStateOf<Task?>(null) }
    LaunchedEffect(groupId, taskId) {
        task = ConfigUtil.loadSaveConf().taskGroups.firstOrNull { it.id == groupId }
            ?.tasks?.firstOrNull { it.id == taskId }
        if (task?.envs.orEmpty().none { it.isEditable }) ToastUtil.send("没有需要编辑的环境变量")
    }
    // 表单和草稿同时随任务生成，不能在任务尚未加载时只初始化一次空表。
    val currentTask = task
    val envList = remember(currentTask) { currentTask?.envs.orEmpty().filter { it.isEditable } }
    val defaults = remember(currentTask) {
        envList.associate { it.name to EnvFormatUtil.format(it.default, HashMap()) }
    }
    val envMap = remember(currentTask) {
        defaults.mapValues { (name, value) -> mutableStateOf(requireNotNull(currentTask).getVariable(name, value)) }
    }
    val targets = mapOf(
        "friend" to rememberTargets(currentTask, "friend"),
        "group" to rememberTargets(currentTask, "group"),
        "guild" to rememberTargets(currentTask, "guild")
    )
    var dialogEnv by remember(currentTask) { mutableStateOf<TaskEnv?>(null) }
    dialogEnv?.let { env ->
        val field = envMap.getValue(env.name)
        TargetCheckDialog(
            title = targetNames.getValue(env.type),
            env = env,
            targets = targets[env.type].orEmpty(),
            initial = field.value,
            onConfirm = {
                field.value = it
                dialogEnv = null
            },
            onDismiss = { dialogEnv = null }
        )
    }
    ActivityView(title = "${taskId}-变量编辑") {
        Box(Modifier.fillMaxSize()) {

            LazyColumn(
                modifier = Modifier
                    .padding(top = 13.dp)
                    .padding(horizontal = 13.dp),
                contentPadding = WindowInsets.Companion.navigationBars.asPaddingValues(),
                verticalArrangement = Arrangement.spacedBy(15.dp)
            ) {
                envList.forEach { env ->
                    item {
                        val input = envMap.getValue(env.name)
                        val targetName = targetNames[env.type]
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(13.dp))
                                .background(Color.White)
                                .combinedClickable(
                                    onClick = {
                                        if (targetName != null) {
                                            val options = targets[env.type]
                                            when {
                                                options == null -> ToastUtil.send("正在获取${targetName}列表，请稍后重试")
                                                options.isEmpty() -> ToastUtil.send("${targetName}列表为空或获取失败")
                                                else -> dialogEnv = env
                                            }
                                        }
                                    }
                                )
                                .padding(horizontal = 13.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = buildString {
                                    append("变量：${env.name}")
                                    if (targetName != null) append(" (点击打开${targetName}列表)")
                                },
                                fontSize = 18.sp,
                                modifier = Modifier.padding(8.dp)
                            )
                            Text(
                                text = env.desc,
                                fontSize = 14.sp,
                                color = Color(0xFFFF4A4A),
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                            val limitErr = !env.withinLimit(input.value)
                            OutlinedTextField(
                                value = input.value,
                                onValueChange = { input.value = it },
                                label = { Text(text = env.name) },
                                modifier = Modifier
                                    .padding(horizontal = 10.dp)
                                    .fillMaxWidth()
                                    .padding(bottom = 10.dp),
                                isError = limitErr
                            )
                            if (limitErr && env.limit > 0) {
                                Text(
                                    text = "${env.name} 超出限制，请检查输入（上限 ${env.limit}）",
                                    color = Color(0xFFFF4A4A),
                                    fontSize = 14.sp,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(30.dp)
                .padding(bottom = 60.dp)
                .size(60.dp)
                .clip(CircleShape)
                .background(Color(0xFF409EFF))
                .combinedClickable {
                    if (currentTask == null) return@combinedClickable
                    try {
                        val config = accountConfig
                        saveTaskEdit(
                            currentTask, envMap.mapValues { it.value.value }, defaults, TimeUtil.getCNDate(),
                            config::getString, config::putString
                        ) { values -> TaskUtil.getRealCron(currentTask, values) }
                        ConfUnit.taskDataVersion.value++
                        ToastUtil.send("保存成功，计划到期：${currentTask.nextShouldExecTime ?: "未计算"}")
                    } catch (e: Exception) {
                        ToastUtil.send("保存失败，请检查时间和变量设置")
                        LogUtil.e(e, "保存变量失败：")
                    }
                }
            ) {
                Image(
                    Save, "保存",
                    colorFilter = ColorFilter.tint(Color.White),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(35.dp)
                )
            }
        }
    }
}

public val Save: ImageVector
    get() {
        if (_save != null) {
            return _save!!
        }
        _save = materialIcon(name = "Filled.Save") {
            materialPath {
                moveTo(17.0f, 3.0f)
                lineTo(5.0f, 3.0f)
                curveToRelative(-1.11f, 0.0f, -2.0f, 0.9f, -2.0f, 2.0f)
                verticalLineToRelative(14.0f)
                curveToRelative(0.0f, 1.1f, 0.89f, 2.0f, 2.0f, 2.0f)
                horizontalLineToRelative(14.0f)
                curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
                lineTo(21.0f, 7.0f)
                lineToRelative(-4.0f, -4.0f)
                close()
                moveTo(12.0f, 19.0f)
                curveToRelative(-1.66f, 0.0f, -3.0f, -1.34f, -3.0f, -3.0f)
                reflectiveCurveToRelative(1.34f, -3.0f, 3.0f, -3.0f)
                reflectiveCurveToRelative(3.0f, 1.34f, 3.0f, 3.0f)
                reflectiveCurveToRelative(-1.34f, 3.0f, -3.0f, 3.0f)
                close()
                moveTo(15.0f, 9.0f)
                lineTo(5.0f, 9.0f)
                lineTo(5.0f, 5.0f)
                horizontalLineToRelative(10.0f)
                verticalLineToRelative(4.0f)
                close()
            }
        }
        return _save!!
    }

private var _save: ImageVector? = null

@Preview
@Composable
fun PreviewEditEnvLayout() {
    EditEnvLayout(
        navController = rememberNavController(),
        groupId = "会员相关",
        taskId = "会员排行榜"
    )
}
