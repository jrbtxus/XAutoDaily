# release 包群打卡失败（ServletPool NoClassDefFoundError）与续火 msgUniqueId 加固

时间：2026-12-28 02:41（北京时间）

## 现象

用户安装 00:56 构建的 release 包（3.0.37，versionCode 26122800）后：

- 群打卡连续失败：
  `java.lang.NoClassDefFoundError: me.teble.xposed.autodaily.hook.inject.ServletPool`
  at `GroupSignInManager.signIn`，Caused by `Failed resolution of: Lmqq/app/MSFServlet`
- 同时段好友续火花失败：
  `java.lang.RuntimeException: 生成 msgUniqueId 的方法未初始化`
  at `NtSendMessageManager.getMsgUniqueId`
- 同一个 release 包，debug 包（3.0.37.122619-debug）群打卡正常（成功 2 个）。

## 根因

### 1. 群打卡：release 下 R8 合并 lambda，导致 `ServletPool` 在类加载器注入前被提前解析

- 模块通过 `XAClassLoader` 把 `moduleClassLoader.parent` 换成「宿主 classloader 优先」的代理，之后模块代码才能加载 `mqq.app.MSFServlet` 等宿主类。
- 但 release 开启 R8，把多个 Kotlin lambda 合成一个共享类（本次为 `Ns`，内部 `invoke()` 的 switch 分支引用 `ServletPool`）。
- `TinkerStartupHook` 的 `attachBaseContext` after-hook 里 `complete()` 调 `LogUtil.i(...)` 触发 `LogUtil.<clinit>`（初始化 `pid` 的 lazy lambda），ART 校验 `Ns` 时解析 `ServletPool` → `BaseServlet` → `mqq.app.MSFServlet`；此时 `injectClassLoader()` 还没执行（它原本在 `BaseApplicationImpl.onCreate` hook 的 `initializeHost()` 里才调用），模块 classloader 的 parent 仍是原始 parent → 抛 `NoClassDefFoundError`，`ServletPool` 被 ART 永久标记为错误类。
- 之后 `ServletPool.injectServlet()`（`doInit` 里被 `runCatching` 吞掉）以及 `GroupSignInManager.signIn` 引用 `ServletPool` 全部永久失败。
- debug 包没有 R8 合并，`LogUtil.<clinit>` 的 lambda 各自独立、不引用 `ServletPool`，所以 debug 正常。
- 另外 `injectClassLoader()` 内部原本先 `LogUtil.d("replace parent classloader")` 再替换 parent，即使没有 Tinker hook，这一行本身也可能在 parent 替换前触发 `LogUtil.<clinit>`，存在同样隐患。

### 2. 好友续火花：`getMsgUniqueId` 把「方法返回 null」误报成「方法未初始化」

- QQ 9.2.90 的 `MsgService.generateMsgUniqueId(int)` 返回 boxed `java.lang.Long`，init 能找到方法并打印 `is initialize success`。
- 但在 00:57 启动的 release 进程（14143）里，01:09 / 01:19 两次调用 `Method.invoke` 返回了 null，elvis 落到 null 的 `getMsgUniqueIdMethod`，抛出「生成 msgUniqueId 的方法未初始化」。
- 同一 release 包在 01:23 重启后的进程（5372）里，01:24 好友续火花发送成功（无异常），说明不是 R8 编译问题，而是进程级时序/状态问题：`FunctionPool.preWarm()` 在 QQ 启动约 5 秒（SplashActivity）时就调用 `NtSendMessageManager.init()` 并缓存了 `msgService`，当时内核/账号可能尚未就绪；另一种可能是当时 QQ 未登录（任务执行不检查登录态）。QQ 的 `generateMsgUniqueId` 在未就绪状态下返回 null，旧代码直接当致命错误抛出。

## 做了什么

1. **提前注入模块类加载器**（`MainHook.kt` / `XAClassLoader.kt`）
   - `handleLoadPackage` 设置 `hostClassLoader` 后、`TinkerStartupHook.initializeBeforeAppCreate(...)` 之前立即调用 `injectClassLoader(loadPackageParam.classLoader)`。
   - `XAClassLoader.qClassLoader` 改为 `@Volatile var`，新增 `updateHostClassLoader()`；`injectClassLoader()` 若发现 parent 已经是 `XAClassLoader`，只更新宿主 classloader，不再重复包裹。
   - `updateHostClassLoader()`（Tinker 运行期 classloader 更新）与 `initializeHost()` 都会同步更新 `XAClassLoader` 的宿主 classloader。
   - `injectClassLoader()` 改为先 `fParent.set(...)` 替换 parent，再 `LogUtil.d(...)`，避免日志本身提前触发 `LogUtil.<clinit>`。
   - `initializeHost()` 里新增一行诊断日志：`classloader injected: isInject=..., parent=..., host=...`，以后 release 日志可直接确认注入是否成功。

2. **加固 `NtSendMessageManager.getMsgUniqueId`**（`NtSendMessageManager.kt`）
   - `init()` 保存 `kernelService` 与 `getMsgService` 方法；新增 `refreshMsgService()`。
   - 每次 `sendTextMessage` 前刷新一次 `msgService`（失败则沿用旧实例）。
   - `getMsgUniqueId` 流程：
     1. 正常调用 `generateMsgUniqueId(int)` / `getMsgUniqueId()`；
     2. 返回 null 时刷新 `msgService` 再试一次；
     3. 再失败则反射找到 `MsgService` 内部的 `IKernelMsgService` 实现，调用两参 `generateMsgUniqueId(int,long)` 或一参 `getMsgUniqueId(long)`；
     4. 最后按 QQ msgId 格式本地生成（高 32 位秒级时间戳 + 低 32 位序号/随机）并打日志；
     5. 只有「generate/get 方法都为 null」才抛「生成 msgUniqueId 的方法未初始化（generate/get 均为 null）」，不再用该消息掩盖 invoke 返回 null。

## 遇到什么问题

- 旧 release 的 mapping 行号与源码对不上（`sendTextMessage` 行号错位），需要按 R8 mapping 的「混淆行号 → 原源码行号」方向逐条核对，确认堆栈 58 行就是 throw 语句。
- 日志里 `LogUtil.<clinit>` 在 `attachBaseContext` hook 里失败，但同进程又正常打出 `android version` 等日志，排查花了些时间；结合 release smali 确认是 R8 把 lambda 合并到 `Ns`、`LogUtil.<clinit>` 创建 lazy lambda 时触发 `ServletPool` 解析，才锁定「类加载器注入时序」这一根因。
- 确认 12-27 21:36/22:08 的 debug 日志里 `NtSendMessageManager init 失败` 是更早一版 debug 的筛选条件问题（当时只认 primitive long），与本次 release 问题无关。
- 好友续火花问题无法在本地复现（依赖真机 QQ 登录态/内核时序），因此按「刷新 + 底层接口 + 本地兜底 + 明确日志」做健壮性修复，并在日志里区分方法缺失与返回 null。

## 验证

- `:app:assembleDebug :app:assembleRelease` 构建成功。
- 反编译新 release APK（baksmali）确认：
  - `MainHook.handleLoadPackage` 中 `injectClassLoader`（`JD;->l`）在 `TinkerStartupHook`（`mV.a`）之前调用；
  - `injectClassLoader` 先 `Field.set(parent)` 再 `LogUtil.d`，且 parent 为 `XAClassLoader` 时走更新分支；
  - `NtSendMessageManager` 存在 `refreshMsgService` / `tryGenerateMsgUniqueId` / `tryKernelMsgUniqueId` / `localMsgUniqueId`，`getMsgUniqueId` 控制流为「正常 → 刷新重试 → 底层接口 → 本地兜底」。
- 产物：
  - release：`app/release/XAutoDaily_3.0.37.apk`，sha256 `4c5b558cd952ab39229600ac9372de7532c13e981d38af87fa8b9aca04cecb2a`
  - debug：`app/build/outputs/apk/debug/app-debug.apk`，sha256 `4b51db6e60448f3c9c732e0fe814a8ff9dca6928a240f8b7f3e75c8f78175d4b`
  - 已复制到 `/sd/cxj/XAutoDaily_3.0.37.apk` 与 `/sd/cxj/XAutoDaily-debug.apk`
