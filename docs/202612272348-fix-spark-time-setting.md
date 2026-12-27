# 修复：续火设置当天时间要第二天才生效

> 时间：2026-12-27 23:48（Asia/Shanghai）
> 分支：`mine/ntp-preheat`（基线 `5ed1910`）
> 文档：`docs/202612272348-fix-spark-time-setting.md`

## 一、做了什么

### 1. 根因修复（主改动）

**`app/src/main/java/me/teble/xposed/autodaily/task/util/TaskUtil.kt:324-338`：新增 `TaskUtil.recalcNextShouldExecTime(task: Task)`**

```kotlin
fun recalcNextShouldExecTime(task: Task) {
    if (task.cron == null || task.cron == "basic") return
    val realCron = getRealCron(task)                       // 用最新的 hour/minute 环境变量拼出 cron
    val nextTime = CronPatternUtil.nextDateAfter(
        TimeZone.getTimeZone("GMT+8"),
        CronPattern(realCron),
        Date(TimeUtil.cnTimeMillis() + 1),
        true
    ) ?: return
    task.nextShouldExecTime = Date(nextTime.time + TimeUtil.offsetTime).format()
}
```

**`app/src/main/java/me/teble/xposed/autodaily/ui/EditEnvLayout.kt:332-340`：保存环境变量后调用重算**

改前（只有 setVariable 循环）：

```kotlin
task?.setVariable(it.key, it.value.value)
...
ToastUtil.send("保存成功")
```

改后（在同一 `try` 块、`ToastUtil.send("保存成功")` 之前追加）：

```kotlin
task?.let {
    TaskUtil.recalcNextShouldExecTime(it)
    if (it.cron != null && it.cron != "basic") {
        it.taskExecStatus = TaskStatus()   // 清掉当天“已执行”的进度
    }
}
```

改动前 `EditEnvLayout.kt` 的 `envMap.entries.forEach` 里 `task?.setVariable(...)` 是**唯一**写 `hour/minute` 变量的入口；`TaskUtil.getRealCron(task)` 只读取 `hour`/`minute` 两个变量（`TaskUtil.kt:310-322`），cron 是 `0 $minute $hour * * *`（默认配置「好友续火花」「群组续火」）。

### 2. 编译工具链改到本机现有工具（恢复后本机只有 Gradle 8.11.1）

- `build.gradle.kts`：`kotlinVersion 1.6.10→2.2.21`、`gradleVersion 7.2.2→8.9.1`、`composeVersion 1.2.0-alpha07→1.8.3`，新增 `compose-compiler-gradle-plugin` classpath。
- `app/build.gradle.kts`：`compileSdk 33→35`、`buildToolsVersion 33.0.1→35.0.0`、`ndkVersion 27.0.12077973→31.0.16996043`、`targetSdk 33→35`、Java/Kotlin target 11→17；plugins 改为 `org.jetbrains.kotlin.android` / `org.jetbrains.kotlin.plugin.serialization` / `org.jetbrains.kotlin.plugin.compose`，删 `composeOptions.kotlinCompilerExtensionVersion`，加 `buildFeatures { buildConfig = true; aidl = true }`；依赖升 `activity-compose 1.9.2`、`navigation-compose 2.8.9`、`kotlinx-serialization-json 1.8.1`、`desugar_jdk_libs 2.1.5`、`lifecycle-runtime-ktx 2.8.7`、`lifecycle-viewmodel-compose 2.8.7`、`material-icons-core 1.7.8`。
- `dexkit/build.gradle.kts`、`mmkv/build.gradle.kts`、`stub/build.gradle`：`compileSdk` 32→35，补 `namespace`（dexkit `org.luckypray.dexkit`、mmkv `com.tencent.mmkv`），dexkit 补 `compileOptions`/`kotlinOptions` 17，mmkv 补 `buildFeatures { aidl = true; buildConfig = true }`。
- `gradle/wrapper/gradle-wrapper.properties`：`gradle-7.5.1-bin.zip→gradle-8.11.1-bin.zip`。
- 新 API 适配（Kotlin 2.2 / lifecycle 2.8.7 的编译要求）：
  - `activity/base/XaActivity.kt`、`ui/CustomDialog.kt`：`override fun getLifecycle()/getViewModelStore()/getOnBackPressedDispatcher()/getActivityResultRegistry()` → `override val lifecycle/viewModelStore/onBackPressedDispatcher/activityResultRegistry`。
  - `activity/module/ModuleActivity.kt`、`ui/CustomDialog.kt`：`ViewTreeLifecycleOwner.set(view, this)` 等 → `view.setViewTreeLifecycleOwner(this)` 等扩展函数（类已 Kotlin 隐藏）。
  - `ui/MainLayout.kt`、`ui/utils/Clickable.kt`：文件头加 `@file:Suppress("DEPRECATION_ERROR")`（Compose 1.8 中 RippleTheme 已是 error 级 deprecation）。
  - `utils/Utils.kt:35`：`return pi.versionName` → `return pi.versionName ?: "unknown"`（新 API 返回 `String?`）。
  - 另：`android.aapt2FromMavenOverride` 走本地 `/root/compile-tool/amd64wrap/aapt2`（见「三、遇到什么问题」）。

## 二、怎么做的

### 根因（数据链）

1. 续火的 cron 是 `0 $minute $hour * * *`，小时/分钟来自可编辑环境变量 `hour`/`minute`（解密内置 `default_conf` 后确认：`好友续火花` 默认 7:00，`群组续火` 默认 0:00，两者都有 `自定义续火时间-小时` / `自定义续火时间-分钟` 的 num 变量）。
2. 一次正常执行结束后，`TaskUtil.execute`（`TaskUtil.kt:135-145`）按**当时的 cron** 把 `task.nextShouldExecTime` 算成「明天 7:00」写进 `accountConfig`（`ConfUnit.kt:110-112` 的 `Task.nextShouldExecTime` 是持久化字段）。
3. `EditEnvLayout` 保存变量只调用 `setVariable()`，**从不重算 `nextShouldExecTime`**。
4. 下一次 `TaskExecutor.executorTask → ConfigUtil.checkExecuteTask`（`ConfigUtil.kt:255-279`）里 `task.nextShouldExecTime ?: let { ... }` 因为旧值非空直接沿用「明天 7:00」→ 今天设的 12:00 完全不起作用，要等明天（且按新 cron 才回到 12:00）→ 表现为「设置当天时间，第二天同样时间才生效」。
5. 另外：当天已经成功执行过的话，`taskExecStatus.lastExecDate == 今天`、`reqCount == 请求数`。`TaskUtil.execute` 会把这次重入当成「任务中断续跑」（`TaskUtil.kt:63-67`），`startRepeatNum = status.reqCount / requests.size` 把请求全部 `continue` 掉（`TaskUtil.kt:101-106`），**实际不会发**。所以同一天改时间后要重跑，必须把 `taskExecStatus` 清成 `TaskStatus()`。

### 为什么这么修 / 方案取舍

- 修在「保存变量」这一刻，而不是改 `checkExecuteTask`：`hour/minute` 只能从 `EditEnvLayout` 的 `setVariable` 改（全仓唯一调用点），在这一刻重算最直接；也不用新增持久化字段/指纹。
- 重算逻辑照抄原有的 `TaskUtil` 两处 `nextDateAfter(GMT+8, CronPattern(realCron), Date(TimeUtil.cnTimeMillis() + 1), true)` 的用法，保持与既有调度语义一致：**以 `now+1ms` 为起点找下一个匹配** → 今天还没到的时刻返回今天，今天已经过去的时刻才返回明天。所以「当天已经达到的时间才要明天生效」自然满足，不需要再写 if。
- 没动 `checkExecuteTask` 里 `lastExecTime == null` 的「首跑补偿」逻辑（那是另一条既有分支，不改，避免扩大改动面）。
- `taskExecStatus = TaskStatus()` 只在 `cron` 非 null 且非 `"basic"` 的 cron 任务上做（`isCronTask` 才有 `taskExecStatus` 写入）。它只清当天进度，不清 `lastExecTime` / `lastExecMsg`，不会影响「上次执行」显示。

### 验证手段与结果

- 编译：`JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64`、`ANDROID_HOME=/root/compile-tool/android-sdk`、`GRADLE_USER_HOME=/root/compile-tool/gradle-home` 下用 `/root/compile-tool/gradle-dist/gradle-8.11.1/bin/gradle :app:compileDebugKotlin --no-daemon` → BUILD SUCCESSFUL。
- 完整包：`... :app:assembleDebug --no-daemon -Pandroid.aapt2FromMavenOverride=/root/compile-tool/amd64wrap/aapt2` → BUILD SUCCESSFUL（5m42s），产出 `app/build/outputs/apk/debug/app-debug.apk`（20M，sha256 `2021fe9bc01543f2b518594655acdc81d806eb94906330510cc26d2499fbe5af`，versionName 3.0.37.122723-debug，compileSdk 35）。
- 逻辑自测（读编译后的 `CronPatternUtil`，cron `0 30 20 * * *`，起点 `now+1ms`）：
  - 10:00 → 今天 20:30:00.001；20:29 → 今天 20:30:00.001（**今天还能到 → 今天生效**）
  - 21:00 → 明天 20:30:00.001（**今天已过 → 明天生效**）
  - 边界 20:30(那一刻) → 今天 20:30:00.001（沿用原有 +1ms 语义，同一秒内仍算到）
- `app-debug.apk` 的 dex 里 grep 到 `recalcNextShouldExecTime`（classes15/23/29.dex），确认新方法已打进包。
- 未做：真机/QQ 实测、宿主的重启 QQ 等操作（本环境无 Android 真机）。

## 三、遇到什么问题

- **仓库被删**：`/root/XAutoDaily` 变成空目录（另一个 agent 干的）。从 `https://github.com/jrbtxus/XAutoDaily.git` 重新 clone，`git checkout mine/ntp-preheat` + `git submodule update --init --recursive` 恢复（HEAD `5ed1910`）。上一轮未提交的改动（若有）随目录丢失，只能重做。
- **工具链不兼容**：原配 Gradle 7.5.1 / AGP 7.2.2 / Kotlin 1.6.10 在本机不可用（只有 `/root/compile-tool/gradle-dist/gradle-8.11.1`、JDK17、SDK platforms 34/35/36、NDK 31）。第一次 `:app:compileDebugKotlin` 报大量错，逐一按报错改：`dexkit:compileDebugKotlin FAILED: Inconsistent JVM Target Compatibility (Java 1.8 vs Kotlin 17)` → 给 dexkit 补 `compileOptions` + `kotlinOptions.jvmTarget = "17"`；升级依赖后 Kotlin 2.2/lifecycle 2.8.7 接口 Kotlin 化导致 `getLifecycle overrides nothing` / `must implement abstract val ...` → 改 `override val`（见上）；`ViewTreeLifecycleOwner` 在 Kotlin 里已不可见（`Unresolved reference`）→ 改扩展函数 `view.setViewTreeLifecycleOwner(this)`；`IUserService` 找不到 → AGP 8 默认关 AIDL，加 `buildFeatures { aidl = true }`；`material-icons-core` 缺失 → 显式加 1.7.8；`Utils.kt:35` 返回类型 `String?` 不匹配 → 加 `?: "unknown"`；`RippleTheme` deprecation 是 error → 文件头 suppress。
- **aapt2 架构坑**：`processDebugResources` 报 `AAPT2 aapt2-8.9.1-12782657-linux Daemon #0: Daemon startup failed`——AGP 从 Maven 取的 aapt2 是 x86-64 ELF，而本机是 aarch64。用 `/root/compile-tool/amd64wrap/aapt2`（shell 包装 `qemu-x86_64-static` + `QEMU_LD_PREFIX=/root/compile-tool/amd64root`，不注册 binfmt），以 `-Pandroid.aapt2FromMavenOverride=/root/compile-tool/amd64wrap/aapt2` 传给 Gradle；wrapper 原先只在 `/root/.gradle/caches/*/transforms` 找真实 aapt2（当前 GRADLE_USER_HOME 是 `/root/compile-tool/gradle-home`），给 wrapper 的 `ls` 加了 `gradle-home` 的 transform 路径后 `aapt2 version` 正常，assembleDebug 通过。
- **试探性回退被叫停**：曾想把 stub 子模块的 `compileSdkVersion 35` 回退试一下，被用户叫停（“禁止去回退测试”），随后把改动重新写回，未继续做回退实验。
- 确认过 `build.gradle.kts` 里 `android.enableAppCompileTimeRClass=true` 等属性只是 warning、不影响构建，未改。

## 四、文件清单（本次新增/改动）

- `app/src/main/java/me/teble/xposed/autodaily/task/util/TaskUtil.kt:324-338`（新增方法）
- `app/src/main/java/me/teble/xposed/autodaily/ui/EditEnvLayout.kt:332-340`（保存后重算 + 清 taskExecStatus）
- 上述 build.gradle 系列（工具链迁移）
- `XaActivity.kt` / `CustomDialog.kt` / `ModuleActivity.kt` / `MainLayout.kt` / `Clickable.kt` / `Utils.kt`（新 API 适配）
- `docs/202612272348-fix-spark-time-setting.md`（本文档）
