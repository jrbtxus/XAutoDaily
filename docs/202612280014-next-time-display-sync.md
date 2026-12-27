# 下一次触发时间显示同步（保存即见）

- 时间：2026-12-28 00:13（Asia/Shanghai）
- 分支：`mine/ntp-preheat`
- 文档：`docs/202612280014-next-time-display-sync.md`

## 一、做了什么

在上一轮「保存环境变量 → 调 `TaskUtil.recalcNextShouldExecTime`」的基础上，把重算后的 `nextShouldExecTime` 接到「签到设置」页的显示上：

1. `app/src/main/java/me/teble/xposed/autodaily/ui/ConfUnit.kt:36-41`：新增可供 Compose 订阅的数据版本号
   ```kotlin
   val taskDataVersion = mutableStateOf(0)   // 文件头新增 import androidx.compose.runtime.mutableStateOf
   ```
2. `app/src/main/java/me/teble/xposed/autodaily/ui/EditEnvLayout.kt:340-343`：保存成功后（`recalcNextShouldExecTime` / `taskExecStatus` 之后）自增，并把下次时间带进 Toast
   - 改前：`ToastUtil.send("保存成功")`
   - 改后：
     ```kotlin
     ConfUnit.taskDataVersion.value++
     ToastUtil.send("保存成功，下次触发：${task?.nextShouldExecTime ?: "未计算"}")
     ```
3. `app/src/main/java/me/teble/xposed/autodaily/ui/SignLayout.kt:22,30,63`：订阅并重新读取
   ```kotlin
   val taskDataVersion = ConfUnit.taskDataVersion.value       // 读 snapshot state，触发重组
   LaunchedEffect(errorMap, taskDataVersion) { ... }            // 重新 loadSaveConf()
   LaunchedEffect(checked, taskDataVersion) { ... nextShouldExecTime = task.nextShouldExecTime ?: "从未执行" }
   ```

## 二、怎么做的（根因与取舍）

- 上一轮的 `TaskUtil.recalcNextShouldExecTime(task)` 已经把新的下一次时间写进 `accountConfig` 的
  `${task.id}#nextShouldExecTime`（`ConfUnit.kt:117-119` 的 `Task.nextShouldExecTime` 扩展属性）。
- 但 `SignLayout` 的「下次: $nextShouldExecTime」来自 `var nextShouldExecTime by remember { mutableStateOf("") }`，
  只在 `LaunchedEffect(checked)` 里赋值（`SignLayout.kt:62-73`）。`checked` 是一个 `remember` 的布尔 state，
  从 `EditEnvLayout` 返回后它没变 → effect 不会重跑 → 显示还是旧的。因此要做「后端（数据层）→ UI」的同步接驳。
- 方案选择：在 `ConfUnit` 放一个 `mutableStateOf(0)` 的 `taskDataVersion` 版号作轻量的发布/订阅信号：
  保存成功后 `value++` → 读到该 state 的 `SignLayout` 重组 → 两个 `LaunchedEffect` 的 key 多了 version → 重跑并重新从
  `accountConfig` 读 `task.nextShouldExecTime`（**数据真源仍是 accountConfig，不是 UI 复制的字符串**）。
  没有用 `navController.previousBackStackEntry.savedStateHandle` 之类的返回参数：直接把「数据版本」放全局状态，
  以后其它修改 `nextShouldExecTime` 的入口（手动执行/task.reset 等若愿意）也可以复用同一信号。
- 时间公式沿用上一轮：`TaskUtil.recalcNextShouldExecTime` 用 `CronPatternUtil.nextDateAfter(GMT+8, 新 cron, now+1ms, true)`
  → 今天还没到的时刻显示今天，今天已过的才到明天；显示的就是 `task.nextShouldExecTime` 的 `yyyy-MM-dd HH:mm:ss` 原文，
  即「设定好就能看见，按保存出去就看见」的同一个值。
- 只改 UI 层 3 个文件，未动任务调度语义。

## 三、验证

- `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64 ANDROID_HOME=/root/compile-tool/android-sdk GRADLE_USER_HOME=/root/compile-tool/gradle-home /root/compile-tool/gradle-dist/gradle-8.11.1/bin/gradle :app:compileDebugKotlin --no-daemon` → **BUILD SUCCESSFUL（1m25s）**（日志 `/tmp/gradle-build-6.log`）。
- 未做：真机/模拟器 UI 实测（本环境无 Android 真机），未跑 compose UI 测试。
- 复核对：`grep -rn '下次\|nextShouldExecTime' ui` 确认只有 `SignLayout.kt:102` 一处「下次:」显示，且它的两个 effect 已接 version。

## 四、遇到的问题

- 只靠「返回时重进页面会自动重组」不可靠：`remember` 的局部 `nextShouldExecTime` 在 `LaunchedEffect(checked)` 里赋值，
  `checked` 这个 key 在返回时不变，effect 不会重新执行 → 显示是旧值。这是要加 `taskDataVersion` key 的原因。
- `ConfUnit` 原来没引 Compose runtime：加 `import androidx.compose.runtime.mutableStateOf`，用 `mutableStateOf(0)` 的
  `value` 读/自增（没引 `getValue/setValue` 委托，避免多余）。
- 不能把自增写进 `TaskUtil.recalcNextShouldExecTime` 里（那是非 Compose、可能后台线程调用的工具函数）——只放在
  `EditEnvLayout` 保存按钮的 UI 上下文里；其它调用方需自己发信号（以后可抽 helper）。
- 已编译通过；第一次 600s 内编译 OK，无新增 warning/error。
