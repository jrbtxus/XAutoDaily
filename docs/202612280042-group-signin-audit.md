# 群组打卡（群打卡）时延与可靠性审计

- 审计对象：`/root/XAutoDaily`，`mine/ntp-preheat`，HEAD `d5652fa`
- 审计时间：2026-12-28 00:41（Asia/Shanghai）
- 范围：`群打卡`（`xa://GroupSignInManager/signIn?uin=${groups}$`）从 00:00:00 调度到发出 OIDB `0xeb7`、到 `syncSignIn` 返回的整条时序；以及「功能是否正常/能保证」相关的成功判定与异常处理
- 方法：只读静态审计（读代码 + 解密后的 default_conf 核实默认配置）；**未真机实测**，无 XALog 可复核；数值为代码推算

## 一、直答

**1）会不会在 0 点整后「几十到几百毫秒」完成抢打卡？——不会「保证」，并且「几十毫秒」做不到。**

- **硬下限 120ms**：`GroupSignInManager.syncSignIn` 发送后先 `Thread.sleep(120)`（`GroupSignInManager.kt:125`）才第一次 `getReceiveAndRemove` 看回包。无论回包多快，最少也要 ~120ms 才可能返回「成功」。
- **只有群里第一个群可能接近「几百毫秒」**：`群打卡` 配置 `delay: 2`（default_conf：`delay: 2`）、`repeat: 1`；`EnvFormatUtil.formatList` 把 `${groups}$` 展开成 N 条 per-group URL（`EnvFormatUtil.kt:52-104`），`TaskUtil.execute` 的 `for (i in startIdx until requests.size)` 中只有 `firstRequest` 不睡（`TaskUtil.kt:107-112`）——第 2 个群起每次 `Thread.sleep(delay*1000)` = **每群 +2s**。2 个群就是 ~2.1s 起，N 个群线性叠加。因此「全部群 0 点后几百毫秒内完成」不成立。
- **即使第一个群也不能承诺**：从 00:00:00 的 tick 到发送，中间有 (`CronTimer` 线程唤醒) → `TaskLauncher` → `TaskExecutor` → `HandlerThread.sendEmptyMessage(AUTO_EXEC)` → `scope.launch(Dispatchers.IO)` → `executorTask` 扫描 **16 个 taskGroup / 89 个 task**（default_conf 统计）的 `ConfigUtil.checkExecuteTask` → 建线程池 → 4 个 filter → `TaskUtil.execute` → `generateEnv`/`formatList` 的几十步。每段都没有 0 毫秒保证；只要总 overhead 几十~几百 ms，就会把「几百毫秒」拖没（代码里没有任何 deadline / 时延预算）。
- **最致命：CronTimer 一旦晚醒 ≥1 秒，这一分钟的 task_timer 就永远错过**。`CronTimer.run`（`CronTimer.kt:32-49`）睡到下一整秒后，把**醒来实际时间** `thisTime = TimeUtil.cnTimeMillis()`（:43）传给 `spawnLauncher`→`CronPattern.match`。`task_timer` 的 cron 是 `0 */10 * * * *`（`TaskExecutor.kt:175-177`）**秒位仅匹配 0**：若 `Thread.sleep` 晚醒到 00:00:01.xxx，秒位=1 不匹配 → 本分钟没有任何任务→下个匹配 00:10:00 的 task_timer 才检查 → `checkExecuteTask` 时 `nextShouldExecTime=00:00:00<=now` 会补跑，但已是 **00:10**。抢 0 点彻底失败。`isValidSleepMillis` 只防长期，不会处理这次过界。
- 其它能拖慢/打爆的：若启动不久、`preWarm` 的 `GroupSignInManager.init` 还没完成，首次 `isInit` 的反射初始化历史上 ~0.97s（HANDOVER 实测）；若 00:00 时正好在 `executorTask` 扫描前有 GC/系统调度；`XANotification.start()`（`TaskExecutor.kt:113`）等。
- HANDOVER 里有旧实测「服务器往返 ~124~370ms」（单次）。在 `syncSignIn` 的 120ms 轮询下，回包最早只能在 120ms 检查点被看到 → 典型成功返回约 **240~480ms** 起；这只能算「几百毫秒级」的可能，不是承诺。
- 结论：**理论上「最早 ~120ms 起、常见几百 ms」，但不保证**；尤其「几十 ms」不可能；多群必然 >2s；午夜过 1 秒睡过头会直接错过到 00:10。

**2）是否保证功能正常运行？——不保证；当前代码会把失败当成功，且业务失败不可见。**

见下面 C1-C5。

## 二、时序分段（自 00:00:00.000 起）

| 段 | 代码 | 耗时/风险 |
|---|---|---|
| 0 | `CronTimer.run` `CronTimer.kt:29-49` | 睡到整秒；`thisTime` 用**醒来实际钟**判 match。晚醒≥1s → 秒位≠0 → 00:00 tick 丢失→00:10 才补 |
| 1 | `spawnLauncher`→`TaskLauncherManager.kt:21-28`→`TaskTable.executeTaskIfMatch` `TaskTable.kt:230-278`→`TaskExecutorManager.spawnExecutor`→线程池 | 1~3 次线程池派发（`Scheduler.threadExecutor` 无界 SynchronousQueue） |
| 2 | `task_timer` Runnable→`handler.sendEmptyMessage(AUTO_EXEC)` `TaskExecutor.kt:175-177`→`HandlerThread.handleMessage`→`scope.launch(Dispatchers.Default)`→`runTasks` `TaskExecutor.kt:58-82` | 跨 1 个 Handler 队列 + 协程派发，非实时 |
| 3 | `executorTask` 扫 `conf.taskGroups`（16 个 taskGroup / 89 个 task，default_conf）：每 task `task.errInfo`(MMKV读) + `ConfigUtil.checkExecuteTask`（`ConfigUtil.kt:246-281`，多次 `TimeUtil.getCNDate()`/日期解析）`TaskExecutor.kt:88-108` | **89 个 task 的无上限循环**（未量化，实测缺失）；只在这之后才建线程池 |
| 4 | `XANotification.start()` `TaskExecutor.kt:113`；`ThreadUtil.newExecutor`；`thread(false)`；`GroupTaskFilterChain.build` 4 filter；`GroupTaskCheckExecuteFilter` 再全量 `checkExecuteTask` `GroupTaskCheckExecuteFilter.kt:22-33` | 一次通知初始化 + 若干线程创建/反射 |
| 5 | `TaskUtil.execute`：`generateEnv`→`taskReqUtil.create`(formatList 逐 groups)→第一个 `i=0` 不 sleep（`TaskUtil.kt:107-112`）→`FuncTaskReqUtil.executor`→`groupSignInManager.syncSignIn` | 走到这一步才发送；**前面所有 overhead 都吃掉「几百 ms」** |
| 6 | `GroupSignInManager.signIn`（`GroupSignInManager.kt:100-118`）：组 protobuf→`OidbUtil.makeOIDBPkg`→`MethodHandleUtil.invokeSpecial(mRealHandlerReq,..., TroopClockInServlet::class.java)` | 2 个反射调用（首次 `MethodHandleUtil` 也有开销） |
| 7 | `syncSignIn`：`while(<30s){ Thread.sleep(120); getReceiveAndRemove; decodeResponse; parseOIDBPkg; return parseOIDBPkg==0 }` `GroupSignInManager.kt:120-136` | **每次先睡 120ms 再看**：最快 ≥120ms；回包 124~370ms 时命中 240~480ms 检查点；之后每 120ms 一次，最坏 30s 超时抛 `TaskTimeoutException` |
| 8 | 第 i>0 个群：每次回到 for 顶部先 `Thread.sleep(task.delay*1000)=2s`（`TaskUtil.kt:107-112`）→ 第2群≈2.1s 起、第 k 群≈(k−1)·2s | 多群别想几百 ms |

## 三、可靠性缺陷（「功能正常」不保证）

**C1（高）：`groupSignInManager.syncSignIn(...)` 的 Boolean 返回值被丢弃**
`FuncTaskReqUtil.kt:95-97`：
```kotlin
manager = groupSignInManager
groupSignInManager.syncSignIn(groupUin)   // 没接返回值
```
此后 `message` 保持空，`resultCode=200`；`TaskUtil.handleCallback` 因 `callback.assert == null` 用 `success = response.code == 200` → **永远算成功**。`status.successCount++`、`lastExecMsg=执行成功`。即使 `syncSignIn` 返回 false 也毫无影响。

**C2（高）：`syncSignIn` 读了业务码但不判断**
`GroupSignInManager.kt:130-132`：
```kotlin
val parseOIDBPkg = OidbUtil.parseOIDBPkg(...)
respBody.signInWriteRsp.ret.code          // 读了，没 if
return parseOIDBPkg == 0                  // 只判 OIDB 传输层
```
`ret.code` 非 0（未到时间/重复签到/被限制）仍返回 true。加上 C1 → 结果永远「执行成功」。**实际有没有续到/签到成功完全不可知**。
（历史 HANDOVER 也把这列为未处理隐患 #1。）

**C3（中）：超时被当「网络异常等待重试」，无 errInfo 无提醒、无限重试**
`syncSignIn` 超时 `throw TaskTimeoutException`（:135）→ `GroupTaskFilterChain.kt:68-88` 的 when 把它归到网络类分支，**不 `taskException.count++`**；因为 `TaskUtil.execute` 未走到尾部更新 `lastExecTime/nextShouldExecTime`，`nextShouldExecTime` 仍是 00:00:00<=now → 每个 10 分钟的 `task_timer`（00:10,00:20...）都会重来一次，**可无限重试，无告警**。失败会有日志，但用户无感。

**C4（中）：没配 groups / groups 为空会除零**
`TaskUtil.execute` `val startRepeatNum = status.reqCount / requests.size`（`TaskUtil.kt:101`）：`FormatList` 对空 list 得 `requests` 空 -> `0/0` 抛 ArithmeticException → `GroupTaskFilterChain` 的 `catch Throwable` else → `errInfo.count++`，3 次后「本次启动暂停执行」。此时 0 点根本没有请求发出。

**C5（中）：中途依赖/异常只 `catch` 到 filter，可能整天不成功**
`GroupSignInManager.init()`（:30-82）依赖 `MobileQQServiceBase.getMethods(false)` 找方法；旧版/新版 QQ 改签名→`isInit` 失败。我们本轮已把 `BaseFunction.isInit` 改成可重试（不再是 lazy 永久 false），但 `FuncTaskReqUtil` 只有调用后的 `if (!manager.isInit) return 201`（:115），所以第一次失败就返回「功能版本不适配」；下一次 10 分钟 task_timer 仍 `nextShouldExecTime<=now` 会再试（好），但误差=10min。
另外 `XANotification.start()`（`TaskExecutor.kt:113`，在 try 内、外层 `runCatching` 包着）若抛异常会**在 `executorTask` 的最前**中止整个 `executorTask`：本轮 tick 所有群打卡（所有任务）都没了，也只 log、下个 10min 才再试。`TaskExecutor.executorTask` 的 `runCatching` 只 `LogUtil.e` 无用户提示。

**C6（低）：多群成功判定是「请求数×成功」**
`status.successCount++` 由 `handleCallback` 产生，见 C1 永远 true —— 所以 N 个群全发完 `successCount=N` 也说明不了签到成功。
另 `status.reqCount` 计数在 for 每群循环里，第 1 群之后每群先睡 2s（见上）——这个 2s 是 delay 语义，用户自己设的，没有按群批量并行。

## 四、建议（若要把「抢打卡」做成可信）

1. 去掉轮询前后硬睡：`syncSignIn` 的 `Thread.sleep(120)` 改成阻塞等待（Servlet 已有 `getReceiveAndRemove(seq)`；可加 `wait/notify` 或 `CountDownLatch`），或 1~5ms 轮询 → 能把 120ms 下限降到 RTT。
2. 多群：不要用 per-request delay 串行；按「同时发所有群 / 同批线程池」或至少先发首要群；`delay` 只做风控（用户此前说 delay 不改，需用户拍板）。
3. CronTimer：`spawnLauncher(nextTime)` 用**计划边界**而不是醒来时刻（`CronTimer.kt:43-44`）；并设超阈值跳过（比如晚醒>2s 才丢）。`executorTask` 扫描 89 task 的 overhead 要想办法缩（比如只在精确到点的前 N 秒预筛）。
4. `syncSignIn`：`val ret = respBody.signInWriteRsp.ret.code; return parseOIDBPkg == 0 && ret == 0`；日志打印 ret/retMsg。
5. `FuncTaskReqUtil`：`if (!groupSignInManager.syncSignIn(groupUin)) { message="执行失败"; resultCode=-1 }`，并把 `successCount` 按真实成败。
6. `TaskUtil` `requests.size==0` 时早 return；超时给 errInfo/通知。
7. 建议给上述每个阶段打时间戳（`SystemClock.elapsedRealtime`），真机一条日志就能量出「00:00:00→wake→send→ack」四段时间。

## 五、已核对正常/已在本轮修复的相关点

- `CronUtil.setMatchSecond(true)`（`Utils/TaskExecutor` 的 `startCorn` 162 左右）已开秒匹配 → `task_timer` 可 00:00:00 触发。
- 首个请求不 sleep（`TaskUtil.kt:69-71` 的 `firstRequest`）——首包不再被 `delay` 拖。
- `GroupSignInManager` 在 `FunctionPool.preWarm` 的预热门店（非 send manager 类型）中，启动时已预 init（HANDOVER：预热后省 ~0.97s）。
- 本轮已修了 `nextShouldExecTime` 的同秒回写（`TimeUtil.cnTimeMillis()/1000*1000+1000`）、`BaseFunction.isInit` 可重试、NTP 不阻塞启动等——这些对群打卡也是前置条件。
- `GroupSignInManager.syncSignIn` 的 `parseOIDBPkg==0` 判的是 OIDB 解包成功，不是业务成功（见 C2）。

## 六、验证边界/方法

- 只读静态代码审计；没真机、没 XALog 数据、没跑基准。
- 数值均从源码推（`Thread.sleep(120)` 等明确）；「89 task / 16 group / delay 2」来自解密 default_conf。
- 未改代码（本文档外）。
