# XAutoDaily 全局审计 + release 启动问题专项

- 审计对象：`/root/XAutoDaily`，分支 `mine/ntp-preheat`，HEAD `afb261f`
- 审计时间：2026-12-28 00:08（Asia/Shanghai）
- 范围：`git diff master...HEAD` 的 26 个改动文件 + 相关调用链（启动/钩子、TaskUtil/ConfigUtil、TimeUtil、MsfProbe、构建/CI/native/proguard）
- 方法：只读静态审计 + 本机可验证的构建/证书实测；**未改源码，未真机验证**
- 相关：上一份专项 `202612272356-spark-init-audit.md` 只覆盖续火初始化，本报告不重复那 7 条

## 一、结论速览

### 先回答「release 启动不了、debug 能启动」

**最可能的直接原因是 native 的签名校验只在 release 编译**：

`native-lib.cpp:41-45` `#if defined(NDEBUG) || defined(TEST_SIGNATURE)` → `checkSignature(...)`
→ 不通过 return -2。
release 的 CMake flags 里有 `-DNDEBUG`（`app/build.gradle.kts:146-155`），debug 没有（`:114-118`）；debug 根本不编译这段。
`checkSignature` 拿 APK v2 签名证书的 MD5 与写死的 `MODULE_SIGNATURE` 比较（`verify.h:93-129`），
写死值是 `FF9FF61037FF85BEDDBA5C98A3CB7600`（`app/build.gradle.kts:115、150`），
而本机无 `app/signing.properties`（已 gitignore 且不存在）→ `signingConfig = signingConfigs.debug`
→ debug/release **签名确实一致**（同一 debug key，所以不是签名不一致）；但该 debug 证书的 MD5 实测是
`dca0e3c77dcee5ab560deddf1670c326`（`apksigner verify --print-certs app-debug.apk`，20261227 本机构建），
≠ `FF9FF…` → release 的 `checkSignature` 必然 false → `JNI_OnLoad` 返回 -2
→ `System.load` 抛 `UnsatisfiedLinkError`。
后果：`Config.init()`（`Config.kt:28-39`）被 `MainHook.initializeHost` 的 runCatching 吞掉 →
`moduleLoadInit=true`、hook/调度器都没初始化 ⇒ 模块没效果/「起不来」；
模块设置 `MainActivity.onCreate:169` 的 `System.loadLibrary("xa_native")` 没有 try → Activity 直接崩。
debug 因为 NDEBUG 未定义，直接跳过 check → 能启动。**这是「签名一致但 release 挂」的根源。**

**另一条 release 独有的阻断（本机实测）**：改了本地工具链（AGP 8.9.1/Kotlin 2.2.21）后
`:app:assembleRelease` 在 `:app:minifyReleaseWithR8` 失败：
`Missing class com.sun.jna..., net.bytebuddy..., okhttp...` 等 20 个
（生成的 `app/build/outputs/mapping/release/missing_rules.txt` 全是要补的 `-dontwarn`）；
并有 137 条 `WARNING: R8: An error occurred when parsing kotlin metadata`（R8 8.9.1 不认识 Kotlin 2.2 metadata）。
即当前分支 **release 连包都打不出来**；就算用旧 CI 打的旧 release APK 也会踩上面的 native 签名校验。

### 其余全局发现（按严重度）

| # | 严重度 | 位置 | 问题 |
|---|---|---|---|
| G1 | 高 | `native-lib.cpp:41-45`、`verify.h:93-129` | release 的 NDEBUG 签名校验必失败（见上） |
| G2 | 高 | `app/build.gradle.kts:130-159` | AGP 8.9.1 下 R8 缺失类直接 ERROR，assembleRelease 失败；137 条 kotlin metadata 解析失败 |
| G3 | 高 | `.github/workflows/build-apk.yml:34-52,78` | CI 仍装 android-33/32、build-tools 33.0.1、NDK 27、JDK11；迁移后 build.gradle 要 35/8.9.1/JDK17 → CI 必失败（另违规则9 云端出包） |
| G4 | 中 | `TimeUtil.kt:75-117` | NTP 响应不验包长/字段；0 填充响应会算成负时间并持久化 `cnTimeDiff`；2036 年 NTP 秒回绕未处理 |
| G5 | 中 | `TimeUtil.kt:63-72`、`TaskExecutor.kt:160-165` | 15 个 NTP 服务器串行（每次 DNS+3s 超时，最坏 45s+）且 `TimeUtil.init()` 在 `CronUtil.start()` 前同步调；23:59 附近冷启动可错过 00:00 |
| G6 | 中 | `ConfigUtil.kt:265` | `Date(time.time - TimeUtil.offsetTime)` 符号反了（其余地方都是 `+`）：非东八区设备首次算 nextShouldExecTime 会差 2×offsetTime |
| G7 | 中 | `TaskUtil.kt:139-145` | 任务在触发秒内完成时 `cnTimeMillis()+1` 仍命中同一秒 → next 写回当前时刻，00:10 重入；依赖重跑、覆盖 lastExecMsg |
| G8 | 中 | `MsfProbe.kt:62-88` | 不看 `ConfUnit.globalEnable`（总开关关闭也会 23:55:55 发点赞）；`favoriteManager.isInit` false 时只 log 不 notify |
| G9 | 低-中 | `TaskExecutor.kt:133-140` | 20 分钟后 `shutdownNow()` 后仍 `while(!awaitTermination(1s))` 无限循环（不 break） |
| G10 | 低 | `TimeUtil.kt:16-19,129-135` | `timeDiff` 非 volatile（主线程写、调度线程读的可见性）；`offsetTime`/`defaultZoneOffset` lazy 启动后改时区不生效 |

## 二、release 专项（详细）

### R1（高，已按本机证书实测）：release 独有 `-DNDEBUG` 才走 JNI 签名校验，必 false → `JNI_OnLoad -2`

代码链：

- `app/src/main/cpp/native-lib.cpp:41-45`：
  ```cpp
  #if defined(NDEBUG) || defined(TEST_SIGNATURE)
      if (!checkSignature(env, appInterface != nullptr)) return -2;
  ```
- release 的 `CMAKE_CXX_FLAGS_RELEASE` = `-Oz -DNDEBUG -DPKG_NAME=... -DMODULE_SIGNATURE=FF9FF6...`（`app/build.gradle.kts:146-155`）；
  debug 的 `debugFlags` 只有 `-DMODULE_SIGNATURE` 没有 `-DNDEBUG`（`:114-118`，`-DTEST_SIGNATURE` 还注释着），所以 **debug 不执行 check**。
- `verify.h:93-129`：`getV2SignCert(readSignBlock(fd))` 的 DER 字节取 `MD5`，与 `STRING(MODULE_SIGNATURE)` 比较。
  本机 `apksigner verify --print-certs app/build/outputs/apk/debug/app-debug.apk`：
  `certificate MD5 digest: dca0e3c77dcee5ab560deddf1670c326`，`SHA-256: e761ff45...`（每次容器 debug keystore 不同，但都不是 FF9FF）。
  `app/signing.properties` 不存在（`.gitignore` 已列）→ `buildTypes.all` 用 `signingConfigs.debug`（`app/build.gradle.kts:106-111`）
  → debug/release 同一张证书（**是用户说的「签名一致」**）；因为 `MODULE_SIGNATURE` 是给官方证书的 MD5，不是 debug 证书 → 必不等。
- 后果链：`System.load/Library` 加载 `libxa_native.so` 时 JNI_OnLoad 返回 -2 → JVM 抛 `UnsatisfiedLinkError`；
  - `Config.init()` 调用点（`Config.kt:28-39`）外层 `MainHook.initializeHost` 有 `runCatching`（`MainHook.kt:158-186`）→ onFailure `moduleLoadInit = true` 并把 stacktrace toast 出 → **模块所有 hook/任务调度不启动**（表现「模块不生效/起不来」）。
  - `MainActivity.onCreate`（模块设置界面）`System.loadLibrary("xa_native")`（`MainActivity.kt:169`）无 try → 直接 Activity 崩 → 表现「启动不了」。
- 验证缺口：没有用本机 release 包真跑（assembleRelease 在 R8 就挂了，见 R2）；证书 MD5 用 debug APK 实测 + 同一 signingConfig 推导。
- 建议（审计意见，未改代码）：最直接的「按原设计」是配一个 MD5==`FF9FF610...` 的官方签名 keystore（`app/signing.properties`）打 release；如果只是本地自用，可把 release 的 `-DNDEBUG` 拿掉（和 debug 一样跳过校验）或改 `MODULE_SIGNATURE` 成本地证书的 MD5——但这会改变「防篡改」语义，需要用户拍板（规则6 系统级/安全相关报审）。
- 另提醒：`MODULE_SIGNATURE` 在两个 variant 都写死同一个，如果换 debug keystore，其 MD5 更不会对。若要「debug 和 release 签名一致」且 release 不挂，只能以上二选一。

### R2（高，本机已实测）：AGP 8.9.1 的 R8 报 Missing class → `:app:minifyReleaseWithR8 FAILED`

`cd /root/XAutoDaily; GRADLE_USER_HOME=/root/compile-tool/gradle-home JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64 /root/compile-tool/gradle-dist/gradle-8.11.1/bin/gradle :app:assembleRelease --no-daemon -Pandroid.aapt2FromMavenOverride=/root/compile-tool/amd64wrap/aapt2`

结果 `BUILD FAILED in 8m39s`，日志 `/tmp/gradle-release-1.log`：

```
ERROR: Missing classes detected while running R8. Please add the missing classes or apply additional keep rules that are generated in .../app/build/outputs/mapping/release/missing_rules.txt.
Missing class com.sun.jna.FunctionMapper ... (net.bytebuddy...), edu.umd..., java.beans.Transient, java.lang.instrument.*, org.bouncycastle..., org.conscrypt..., org.openjsse...
> Task :app:minifyReleaseWithR8 FAILED
```
`missing_rules.txt` 共 20 条 `-dontwarn`（com.sun.jna/... 18 个 + 2）。另有 `grep -c 'WARNING: R8: An error occurred when parsing kotlin metadata' = 137` —— R8 8.9.1 不认识 Kotlin 2.2.21 的 metadata（`developer.android.com/studio/build/kotlin-d8-r8-versions`），可能把 kotlinx.serialization 的 serializer 信息弄丢 → 就算过了缺失类，release 仍可能跑不起来。
对比：`assembleDebug` 已成功（`app/build/outputs/apk/debug/app-debug.apk` 20M），因为 debug 的 `isMinifyEnabled=false`、没有 R8 这一步。
- 建议：把 `missing_rules.txt` 内容并入 `app/proguard-rules.pro`（特别 bytebuddy/hutool/okhttp 等）；
  Kotlin 2.2.21 与 AGP 8.9.1 的 R8 metadata 不匹配要么把 Kotlin 降到 R8 支持的（如 2.1.x），要么升 AGP 到支持 2.2 的版本；完成后再 `assembleRelease` 重验。
- 说明：在旧 AGP7.2.2（CI 旧配置）下 release 曾构建成功过（HANDOVER 报告），所以这是本次「本地工具链迁移到 AGP8.9.1/Kotlin2.2」后**新出现**的回归；修复需按新工具链。

### R3（高）：CI workflow 未随工具链迁移

`.github/workflows/build-apk.yml` 仍是旧值：`:39-43` 安装 `platforms;android-33 / android-32 / build-tools;33.0.1 / ndk;27.0.12077973 / cmake;3.22.1`，`:48-52` 用 JDK11（注释自己写 `AGP 7.2.2 / Gradle 7.5.1 / Kotlin 1.6.10` 的官方组合），`:78` 跑 `./gradlew :app:assembleDebug :app:assembleRelease`。
而本地迁移后的 `build.gradle.kts` 要 AGP8.9.1 / Gradle8.11.1 / Kotlin2.2.21 / compileSdk35 / build-tools35.0.0 / NDK31 / JDK17 → CI 会一上来就失败。另外 `:78` + 上传 artifact 是**云端出包**，违 no1.md 规则9（「禁止用云端 CI 出包」）。
建议：CI 不做出包，只保留测试/静态检查（或按新的工具链同步所有版本）；本地构建走 8.11.1。

### R4（中）：build release 特有差的小项

- `app/build.gradle.kts:130-133`：`isMinifyEnabled = true` + `isShrinkResources = true` + `proguardFiles("proguard-rules.pro")`。除 R2 的缺失类和 kotlin metadata 外，R8 的混淆对反射依赖面（`load/loadAs` 的 host 类不受影响；模块内被反射/ByterBuddy 使用的类已由 proguard 规则 keep，但 `me.teble...hook.function.proxy.*`/`BaseFunction` 子类方法已 keep）——**待修完 R2 后才可验证**，不把「可能混淆破坏」当已证实。
- `MainLayout.kt:173` / `BugHook.isCompatible = BuildConfig.DEBUG` / `QLogHook.isCompatible = BuildConfig.DEBUG`：release 下这些 debug 工具钩子/测试入口关闭，属预期，不构成启动失败。
- `app/build.gradle.kts:115 / 150` 的 `MODULE_SIGNATURE` 和 `verify.h:16-18` 的默认宏必须同时改，别只改一处（现在两处同值）。`verify.h` default 在没传 `-DMODULE_SIGNATURE` 时会 fallback，当前两处已显式传。

## 三、其余全局发现（详细）

### G4（中）TimeUtil NTP 响应校验缺失 / 2036 回绕

`TimeUtil.kt:75-117`：`socket.receive(DatagramPacket(response,48))` 后没有检查 `packet.length==48`、NTP 头（LI=0, VN=3/4, Mode=4, Stratum 1..15、Originate 是否匹配本次请求等）。若收到短包：其余 byte 0 → `readNtpTimestamp` 的 `seconds=0` → `(0-2208988800)*1000` 约 -2.2e12 → `timeDiff = 那个 - now` 写进 `xaConfig`（`TimeUtil.kt:32-37`）→ 全天的 cron 比较/nextShouldExecTime 崩。真机网络少见但恶意/错误 UDP 就能。
2036-02-07 后 NTP 32 位秒回绕（seconds < 2^31），代码没有 era 处理 → 必算负。`readNtpTimestamp` 也没有按 到现在的 epoch 展开。
建议：验 `packet.length`、`lI==0 && mode==4 && stratum in1..15`、originate/transmit、对 32 位秒用 eras；`timeDiff` 落盘前用合理范围 clamp 并回退旧值。

### G5（中）NTP 串行 15 站阻塞 `CronUtil.start()`（冷启动 23:59 可错过 00:00）

`TimeUtil.getNetworkTime`（63-72）顺序循环 15 个 host，每 `getNtpTime` 中 `InetAddress.getByName` 可能阻塞（无 DNS 超时）＋`soTimeout=3000`。`TaskExecutor.startCorn` 的 `runAsync` 先 `TimeUtil.init()`（161）再 `CronUtil.start()`（165）；`startCorn` 在 `MainHook.filterAndHook` 的 module 初始化里被调。若 23:59:30 冷启并且网络放黑洞：可等 45s+ → 调度器启动时已过 00:00（`task_timer` 只在每 10 分的 0 秒）→ 00:00 任务延迟到 00:10（前面的 `ConfigUtil` imminent 阈值还会抑制补跑）。
建议：先用缓存时间启动，再异步限总时长（并行/`withTimeout`）校时；`CronUtil.start()` 不依赖 NTP。
（之前上一轮 audit 已提过但修复未落地；本分支当前代码仍如此。）

### G6（中）`ConfigUtil.checkExecuteTask` 的 offsetTime 符号反了

`ConfigUtil.kt:265`：`task.nextShouldExecTime = Date(time.time - TimeUtil.offsetTime).format()`，其他所有地方都是 `time.time + TimeUtil.offsetTime`（`TaskUtil.kt:94,145`、我的 `recalcNextShouldExecTime` 也 +）。`offsetTime = (东八区偏移 - 本机默认时区偏移)*1000`（`TimeUtil.kt:25-27`）。
若手机时区是东八区 → offsetTime=0，恰好不显；若非东八区，首次（nextShouldExecTime null）将写入 `-2*offset` 的错误值 → 在 `checkExecuteTask` 比较/判断「今天漏跑」都会错（提前/延后 16h）。只影响 nextShouldExecTime 为 null 的那条分支（之后 TaskUtil 会用 + 覆盖）。
建议：统一符号；加非东八区单测。

### G7（中）任务在触发秒内完成 → next 写回当前秒，`task_timer` 00:10 重入

`TaskUtil.kt:135-145`：执行完 `nextTime = CronPatternUtil.nextDateAfter(GMT+8, CronPattern(realCron), Date(TimeUtil.cnTimeMillis() + 1), true)`。`CronPatternUtil.matchedDates` 从 start 起步进，且 `CronPattern.match` 只看秒字段（`isMatchSecond=true` 时）。若任务 `00:00:00.xxx` 内完成，start=`00:00:00.xxx+1ms` 仍属 `00:00:00` 这个秒 → 匹配到「今天 00:00:00」→ nextShouldExecTime 写回当前秒。下一个 00:10 的 task_timer → checkExecuteTask 为 true → `execute()` 内 `status.lastExecDate==今天`、`reqCount == 请求数` → `startRepeatNum=1` → 请求被 `continue` 跳过（`TaskUtil.kt:101-106`），但还会把 `lastExecTime`、`lastExecMsg` 改写：`lastMsg` 初值「任务没有执行」会 write 到 lastExecMsg → 呈现「任务没有执行」/成功记录被覆盖。
建议：next 起点用 `cnTimeMillis()/1000 + 1` 的下一秒起点或 `Date(time.time + 1000)`，并跳过当前秒。

### G8（中）MsfProbe 不看总开关 + init 失败不提醒

`MsfProbe.kt:62-88 probe()` 只在 `currentUin` 为 0 时跳过，不检查 `ConfUnit.globalEnable`（`ConfUnit.kt:96-98`）。而 `MainLayout` 的开关说明「关闭总开关后一切任务不执行」；`TaskExecutor.runTasks` 也先看 globalEnable（`TaskExecutor.kt:64-69`）。所以关闭总开关时，23:55:55 仍会对自身发一次 `syncFavorite`（真实协议请求）——违「全局关闭」语义。
并且 70-73：`if (!favoriteManager.isInit) { LogUtil.e(...); return false }` 只 log，不 `onMsfDead()`、无 toast → 预热失败时用户收不到提醒；另 `probe()` 的 Boolean 返回值在 `CronUtil.schedule` callback 里被丢弃。
建议：probe 首检查 globalEnable；isInit false 也要走提醒/日志；返回结果记录。

### G9（低-中）TaskExecutor 20 分钟超时后可能死循环

`TaskExecutor.kt:133-140`：
```kotlin
while (!withContext(Dispatchers.IO) { threadPool.awaitTermination(1, TimeUnit.SECONDS) }) {
    if (System.currentTimeMillis() - executeTime > 20 * 60 * 1000) threadPool.shutdownNow()
}
```
达到 20min 调 `shutdownNow()` 后条件仍可能 false（线程没退）→ 每 1s 无限循环，且无 break。任务卡死时 `executorTask` 一直不返回（coroutine 占用）。建议超时后 break/返回并记日志。

### G10（低）timeDiff 线程可见性 / lazy 时区

`TimeUtil.timeDiff` 普通 `var`（16-19），在 `startCorn` coroutine（Default/IO）写入、`cnTimeMillis` 从执行线程读取；没有 `@Volatile`，冷启动可能读 0；`defaultZoneOffset`/`offsetTime` 是 `by lazy` 只算一次，应用运行中切时区不更新（通常无感）。建议 `@Volatile`；时区每次取。

## 四、已核对正常 / 无需改的点

- `app/build.gradle.kts:106-111`：`buildTypes.all` 对 debug/release 都赋同一个 `signingConfig`（`signingConfigs.debug`，因为无 `signing.properties`）→ 用户说「debug 和 release 签名一致」与代码一致；**不是**证书不同造成 release 挂，是 R1 的 NDEBUG 条件导致的。
- 新迁移 `compileDebugKotlin`/`assembleDebug` 已成功（非本轮）；`app-debug.apk` 20M sha256 `2021fe9b…`（前一 doc）。
- 修改后没有发现 `app` 侧因 Kotlin 2.2 的 `@JvmName` 破坏反射等额外问题（本轮没改）。
- `TimeUtil.offsetTime` 的通用时区计算除 G6 一处外均按 `+` 使用。
- `TaskUtil.recalcNextShouldExecTime`（本轮之前的修复）不再赘述。

## 五、验证边界

- 已实测：`assembleRelease` 失败日志/缺失类；`apksigner --print-certs` 的 debug 证书 MD5；`assembleDebug` 之前成功。
- 未做：修完 R8 后重编 release；真机安装 release/debug 对比；真机 NTP 断网 45s；非东八区时区实机。
- 没有修改任何源码（只新增本文档）。
