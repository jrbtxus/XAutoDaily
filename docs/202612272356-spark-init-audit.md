# 续火初始化异常导致没续火到的审计

- 审计对象：`/root/XAutoDaily`，分支 `mine/ntp-preheat`，HEAD `efe6648`
- 审计时间：2026-12-27 23:56（Asia/Shanghai）
- 范围：好友续火花（`好友续火花`，`xa://SendMessageManager/sendMessage/friend`）的初始化链；群组续火走同一 `sendMessageManager`
- 方法：只读静态代码审阅（读调用链 + 反射/异常路径），**未改代码，未真机验证**。下列「待验证」处没有真机日志/QQ 类反编译证据。

## 一、结论速览

| # | 严重度 | 位置 | 一句话 |
|---|---|---|---|
| 1 | 高 | `BaseFunction.kt:12-23` | `isInit` 把一次初始化异常缓存成 `false` 且永不重试；一次失败 → 本次进程后续续火全走 `功能版本不适配`（201） |
| 2 | 高 | `NtSendMessageManager.kt:35-36` | `kernelService.invoke("getMsgService")` 仍走不遍历接口的 hutool `invoke`（与 e299a89 修的同类坑），可能返回 null → NPE → 落入 #1 |
| 3 | 中 | `NtSendMessageManager.kt:41-54` | 方法按「返回 Long + 参数个数」挑、不看名字；`sendMsg` 只看名字+5参数——可能误绑，初始化成功但发错方法 |
| 4 | 中 | `NtSendMessageManager.kt:101-108` | 完全忽略 `onResult(result,msg)` 的返回码与 `await(10s)` 的返回值 → 发送失败/超时仍返回 200「执行成功」 |
| 5 | 中 | `BaseFunction.kt:17` | 只 catch `Exception`，`NoClassDefFoundError` / `NoSuchMethodError` 等 Error 直接逃；`GroupTaskFilterChain.kt:68-87` 记错 3 次后当日/启动暂停 |
| 6 | 低-中 | `SplashActivityHook.kt:86-91`、`FunctionPool.kt:82-91` | `preWarm()` 没有 try/catch；前面任一管理器抛 Error 会中断协程，走不到 `sendMessageManager.isInit`；`FunctionPool` 的 `functionMap` 初始化（ByteBuddy）失败则整个 object 不可用 |
| 7 | 低 | `QApplicationUtil.kt:36-38` | `isNtQQ()` 用类存在性猜版本；类名变了会选错 `SendMessageManager`，其 init 失败 → #1 |

## 二、详细发现

### 发现 1（高）：`isInit` 的 `by lazy` 会把「一次初始化异常」缓存成 `false`，之后永不重试

证据链：

1. `SplashActivityHook.kt:86-91`：`doOnCreate` hook 后立刻 `scope.launch { withContext(Dispatchers.IO) { FunctionPool.preWarm() } }`，没有任何延迟/就绪判断。
2. `FunctionPool.kt:82-91`：`preWarm()` 遍历 `functionMap.values` 调 `function.isInit`，最后 `sendMessageManager.isInit`。所以**第一次 `isInit` 是启动早期在预热里触发的**，不是任务运行时。
3. `BaseFunction.kt:12-23`：`val isInit by lazy { try { init(); ...; true } catch (e: Exception) { Toast...; XANotification.notify(...); LogUtil.e(...); false } }`。
   - Kotlin `lazy` 会把**正常返回的 `false` 当作已初始化值缓存** → 之后所有 `isInit` 访问直接拿 `false`，不会再执行 `init()`。
   - 全仓没有任何把 `isInit` 复位/重试的地方（`Task.reset()` 只清 lastExec/next，不碰 isInit）。
4. `FunctionProxy.kt:16-19`：所有被 ByteBuddy 代理的方法都先 `val isInit = mFunction.isInit; if (!isInit) return null` → 初始化失败时 `sendTextMessage(...)` 是**静默空操作**（不抛异常）。
5. `FuncTaskReqUtil.kt:70-75,103-105`：续火分支先 `sendMessageManager.sendTextMessage(uin,data,false)`，随后 `if (!manager.isInit) return TaskResponse(null, "功能版本不适配，详情请看日志", 201)`。
6. `TaskUtil.kt:187-188`：`callback.assert == null`（好友续火花配置正是 null）→ `success = response.code == 200` → 201 判失败；`lastExecMsg` 显示「执行失败: 功能版本不适配，详情请看日志」。

触发场景（静态可推出，具体是否发生待真机日志）：
- `preWarm` 在 `SplashActivity.doOnCreate` 后立刻跑（#1-1），快于 QQ kernel 服务就绪时：`NtSendMessageManager.init()` 的 `appRuntime.getRuntimeService(...)` 返回 null / `kernelService.invoke(...)!!` NPE / `QRoute.api(...)` 未就绪等 → `isInit` catch 到 `Exception` → 存 `false` → 本次进程内**所有**续火请求都 201。
- 任何一次性、瞬时异常（服务忙、类加载时序）都一样会永久废掉续火；只有重启 QQ（新进程新 lazy）才可能好。

影响：只失败一次就永久生效；`errInfo.count` 并不会增加（201 是普通 `TaskResponse`，`TaskUtil.execute` 不抛异常；`GroupTaskFilterChain.kt:68-87` 的 `catch` 走不到），所以也不会触发「3 次暂停」的自恢复路径，表现为每天一次「诊断说 功能版本不适配」。

建议：`isInit` 不能布尔一次定终身——改成三态（未初始化/成功/失败可重试）或捕获异常后把值置回未初始化（下次 access 重试）；`preWarm` 里失败只记日志别锁死；`preWarm` 延后到账号/服务就绪后再做（例如收到登录回调后），并给 `preWarm` 加 runCatching。

### 发现 2（高）：`kernelService.invoke("getMsgService")` 仍在用不遍历接口的 hutool `invoke`

- `NtSendMessageManager.kt:35-36`：
  ```kotlin
  val kernelService = appRuntime.getRuntimeService(loadAs("com.tencent.qqnt.kernel.api.IKernelService"), "all")
  msgService = kernelService.invoke("getMsgService")!!
  ```
- 这里的 `invoke` 是 `me.teble.xposed.autodaily.utils.invoke`（`ReflectUtil.kt:88-104`），它内部走 `getMethods(withSuper)` → `ReflectUtil.getMethodsDirectly(clazz, withSuper, false)`（`ReflectUtil.kt:16-19`）——**第三个参数 withSuperInterface 写死 false**，与 `e299a89` 修掉的 `msgService` 方法同一个坑。
- 若 `getMsgService()` 只声明在 `IKernelService` 接口上（其实现类没有在 class 里重新声明/重写），`invoke` 会 `return null` → `!!` 抛 NPE → `init()` 抛异常 → 落入发现 #1：`isInit` 缓存 false → 续火全 201。
- 上一轮（e299a89）只把 `msgService.javaClass.methods` 和 `sendMsgMethod.invoke` 改成原生反射，**这一句漏掉了**。
- 状态：**待验证**（未反编译 QQ 的 IKernelService 实现类）；即使实现类声明了 `getMsgService` 同名方法也可能有混淆名，`name=="getMsgService"` 也未必可靠。
- 建议：换成 `kernelService.javaClass.methods.firstOrNull { it.name == "getMsgService" && it.parameterTypes.isEmpty() }`（或给 `invoke` 增加 withSuperInterface=true 的重载），找不到时打印方法列表并显式抛错。

### 发现 3（中）：方法查找按「形状」不按名字，可能误绑

- `NtSendMessageManager.kt:41-45`：`generateMsgUniqueIdMethod = msgServiceMethods.firstOrNull { 返回 Long && 参数数 1 && 参数 Int }` —— **没有校验 `it.name`**。`Class.getMethods()` 顺序无保证，只要 msgService 里有其它 `long xxx(int)` 方法就会先被选中（比如普通的 id 生成）。
- `:47-51`：`getMsgUniqueIdMethod` 只要求「无参 + 返回 Long」，也不看名。
- `:52-54`：`sendMsgMethod = firstOrNull { it.name == "sendMsg" && it.parameterTypes.size == 5 }` —— 只看名字+参数个数；若有重载（5 参但类型不同）会选错。
- 后果：init 不报错（方法非 null）→ `getMsgUniqueId(chatType)` 用错方法拿到一个随意 Long → `sendMsg` 可能失败；而 `onResult` 的 result 又被忽略（发现 #4）→ 任务仍报「执行成功」。
- 建议：按 `name`（含混淆候选）精确匹配并核对参数类型；匹配多个时报错+打印全部候选；别用 firstOrNull(shape)。

### 发现 4（中）：发送回调结果与超时被忽略，失败也报「执行成功」

- `NtSendMessageManager.kt:101-104`：`IOperateCallback.onResult(result: Int, msg: String) { countDownLatch.countDown() }` —— 完全不看 `result`。
- `:108`：`countDownLatch.await(10, TimeUnit.SECONDS)` 的 `Boolean` 返回值被丢弃（超时也继续往下）。
- `sendTextMessage` 返回 Unit → `FuncTaskReqUtil.kt:70-75` 的 `message` 保持 `""` → `:106` 返回 `TaskResponse(null, "", 200)` → `TaskUtil.kt:187-188` 认为成功。
- 后果：`sendMsg` 返回 `onResult(result=-1)` 或回调根本没有被调（10 秒超时）时，续火任务仍写「执行成功」，实际一条没发。属于「没续火到」的静默路径；是否由初始化相关问题导致，取决于 #3。
- 建议：把 `onResult` 的 result 存入 AtomicInteger，`await` 返回 false 抛 `TaskTimeoutException`；`sendTextMessage` 返回 Boolean 并在 `FuncTaskReqUtil` 置 `resultCode=-1`/message 失败。

### 发现 5（中）：`BaseFunction.isInit` 只 catch `Exception`，Error 逃逸

- `BaseFunction.kt:17` `catch (e: Exception)`：`NoClassDefFoundError`、`NoSuchMethodError`、`ExceptionInInitializerError`、`VerifyError`、OOM 等 `Throwable` 不会变成 `false`，会从 `lazy` 里抛出来。
- 逃逸路径：`FunctionProxy.intercept:16` 读 `mFunction.isInit` 抛 → `FuncTaskReqUtil.executor` → `TaskUtil.execute` → `GroupTaskFilterChain.kt:68` `catch (e: Throwable)` 的 else（非网络类）→ `taskException.count++`，3 次后「本次启动暂停执行」。
- 换句话说：这类错误不会命中发现 #1 的 `false` 缓存，但每次访问都会重试并继续抛；结果同样是续火不了。日志只有「执行任务 好友续火花 异常」。
- 建议：`catch (e: Throwable)` 统一进 `isInit` 的可重试态；把 Error 与 Exception 分类记录。

### 发现 6（低-中）：`preWarm()` 无异常保护，可能中途中断

- `SplashActivityHook.kt:87-91` 的 `scope.launch` 没有 try/catch，`FunctionPool.preWarm()` 返回 Unit，异常直接冒到 coroutine（可能只在日志）。
- `FunctionPool.kt:82-91`：`functionMap.values.forEach { function.isInit }` 先跑 12 个其它管理器，再 `sendMessageManager.isInit`。前 12 个任一抛 `Error`（#5）就中断，后面 `sendMessageManager.isInit` 不会执行——不过任务首次用 `sendMessageManager` 还会走 lazy 再试一次，所以不必然永久；但如果原因不是瞬时，还是失败。
- `FunctionPool.kt:46-69` 的 `functionMap` 是 object 的字段初始化：`hostContext.getDir(...)` / ByteBuddy `.subclass().make().load(...).newInstance()` 任一抛异常 → `ExceptionInInitializerError`，之后所有 FunctionPool 访问都 `NoClassDefFoundError`（所有功能全废）。`Modifier.toString(cls.modifiers).contains("final")` 的 `throw RuntimeException("修饰符错误")` 也在其中。
- 建议：`preWarm` 每个 `isInit` 单独 `runCatching { ... }` 并记录；`functionMap` 构建失败要有可读日志；别在 object 初始化里做重活。

### 发现 7（低）：`isNtQQ()` 用类存在性判定版本

- `QApplicationUtil.kt:36-38`：`load("com.tencent.qqnt.base.BaseActivity") != null`。若新版本 QQ 改了类名，会返回 false → `FunctionPool.sendMessageManager`（`FunctionPool.kt:105-111`）选到旧版 `SendMessageManager`，其 `init()`（`SendMessageManager.kt:20-43`）按 `ChatActivityFacade` 的 6 参签名找方法，找不到就 `throw RuntimeException("没有找到发送消息的方法")` → `isInit` false 缓存 → 续火 201。反过来若 TIM 旧版也有这个类，则选 `NtSendMessageManager` 也可能 init 失败。
- 建议：`isNtQQ` 用 QQ 版本号/SDK 判定，失败时允许两个候选都试 init 并记录。

## 三、已核对、未发现问题的点

- `BaseFunction.isInit` 是 Kotlin `lazy`（默认 SynchronizedLazyImpl），并发访问是线程安全的；没有重复 init。
- `FunctionPool.sendMessageManager` 的懒加载与 `FuncTaskReqUtil` 用的是同一个属性，预热和实际选择一致（都基于 `isNtQQ()`）。
- e299a89 后的 `msgService.javaClass.methods` 查找（`NtSendMessageManager.kt:40`）确实会拿到接口继承的公共方法（`Class.getMethods()` 语义）；`sendMsgMethod.invoke` 的 `msgService` 传参正确。
- `FuncTaskReqUtil.executor` 在调用 `sendMessageManager.sendTextMessage` 之前不检查 `isInit`，但由于 `FunctionProxy.intercept` 会先读 `isInit` 并 `if(!isInit) return null`，不会对未初始化的对象调用真方法；`manager` 在返回前已赋值，`:103` 的 `!manager.isInit` 也能拿到正确结果。
- `TaskUtil.execute` 收到 201（`TaskResponse` code 非 200、assert 为 null）会判失败（`TaskUtil.kt:187-188`），不是误判成功。

## 四、建议的验证方式（未做，仅列计划）

1. 真机：在 `NtSendMessageManager.init` 加一行 log 记录 `appRuntime.getRuntimeService(...)` 的返回与 `kernelService.javaClass.methods`（是否包含 `getMsgService`/`generateMsgUniqueId` 的真实 `name`），confirm #2/#3 是假还是真。
2. 真机日志搜 `初始化功能NtSendMessageManager失败` 是否出现过；是否有「功能版本不适配，详情请看日志」（201）的 lastExecMsg。
3. 在 `preWarm` 前后打点（时间戳 vs `moduleLoadInit`/`appRuntime` 可用），确认 #1 的「预热太早」是否可复现。
4. 单测（纯 JVM）：`BaseFunction` 的 isInit lazy 对 false 的缓存重试语义、`BaseFunction` 对 Error 的逃逸；ReflectUtil 的 withSuperInterface=false 对接口方法查不到。

---

未修改任何源码；本文件仅为审计记录。相关实现文件：`BaseFunction.kt`、`FunctionProxy.kt`、`FunctionPool.kt`、`SplashActivityHook.kt`、`NtSendMessageManager.kt`、`FuncTaskReqUtil.kt`、`ReflectUtil.kt`。
