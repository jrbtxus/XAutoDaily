# 群打卡修复与验收｜匹配回包计成功

**验收结论：2026-12-28 18:30（北京时间），用户在收到版本码 `26122818` 的双包后反馈「测试成功」。** 未指定安装的是哪个变体，也未提供新的逐群日志。下文的 `0/3 → 3/3` 是本机自动化回归结果，不是本轮真机日志读数。

本记录取代 [17:50 交接中的待办](202612281750-group-signin-handover.md#L33-L38)。分支 `mine/ntp-preheat`，群打卡实现及测试提交 `b9ca9a1`。同批已测代码还包含 [Shizuku 状态判定修复](202612281504-b05-fix-and-package.md)（`3da846b`），本次群打卡反馈不代表单独验收了保活功能。

## 1. 做了什么

单群收到**本次请求匹配的 QQ 回包**即显示「执行成功」，多群每个完成的请求计一次成功。即使正文为空、缺业务码或业务层明确拒绝也按此口径计数。这里的成功只说明模块收到了匹配回包，不能证明服务器实际写入了签到记录。

未发送、发送抛错、无匹配回包、等待超时及中断不计成功。错账号、错群、迟到及重复回调不能额外增加成功数。没有增加补签、重发或清进度操作，也没有把点赞等其他功能的 `false` 或 `null` 改成成功。

## 2. 遇到的问题和根因

[旧诊断包的脱敏记录](202612281750-group-signin-handover.md#L16-L24)显示三次回调都已到达，宿主去掉 4 字节头后，回包长度依次为 268、11、268 字节。两次有 `doneInfo` 却无 `ret.code`，一次正文为空。旧版 `parseSignInReceipt(buffer, report): Boolean?` 在这些情况下可能返回 `null`，仅兼容「已签到」文案也无法覆盖空正文。

旧链路为 `null → actionResult 返回 code=-2 → UNKNOWN → 只增加 reqCount`，所以任务请求数是 3，成功数却是 0。修复点在群打卡返回值，而不是 UI 或全局计数器。另一个回归用例发现：如果反射调用把 `InterruptedException` 包进普通异常，直接忽略解包错误会将中断误报为成功，因此必须先检查异常原因链。

## 3. 怎么做的

1. **只接收匹配回包。** [TroopClockInServlet.kt:8–33](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/servlets/TroopClockInServlet.kt#L8-L33) 的 `sendAndAwait(request, send): FromServiceMsg?` 先登记后发送一次，等待上限 30 秒。[PendingResponses.kt:19–78](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/PendingResponses.kt#L19-L78) 的 `receiveSignIn(id, target, appSeq, value)` 优先关联本地标识并排除目标冲突；没有标识时才按账号、群号和实际序号唯一匹配。无标识的早到包要等发送返回后确认实际序号，退出时撤销登记。详见[回调和进度记录](202612281638-group-signin-regression-fix.md)。
2. **在群打卡边界判定。** [GroupSignInManager.kt:95–123](../app/src/main/java/me/teble/xposed/autodaily/hook/function/impl/GroupSignInManager.kt#L95-L123) 保留 `createSignInRequest(groupUin)` 和 QQ 的 `decodeResponse(fromServiceMsg)`，`syncSignIn(groupUin: String): Boolean?` 改为 `Boolean`。移除仅用于判定的 [oidb_0xeb7.java](../app/src/main/java/me/teble/xposed/autodaily/hook/oidb/cmd/oidb_0xeb7.java#L13-L21) 中的 `SignInEnvelope`、正文解析器、已签文案正则及临时诊断。请求正文不变。

   ```kotlin
   // 改前（省略日志）：收到匹配回包后还要通过两层判定
   if (!fromServiceMsg.isSuccess || fromServiceMsg.resultCode != 1000) return false
   return parseSignInReceipt(fromServiceMsg.wupBuffer)

   // 改后：实际传入匹配后的回包对象，而不是可能为空的正文
   val reply = troopClockInServlet.sendAndAwait(createSignInRequest(groupUin), ::sendReq)
   return completeSignIn(groupUin, reply, ::decodeResponse, LogUtil::w)
   ```

3. **区分未收到与处理失败。** [SignInReceipt.kt:7–30](../app/src/main/java/me/teble/xposed/autodaily/hook/function/impl/SignInReceipt.kt#L7-L30) 的 `completeSignIn<T : Any>(groupUin: String, reply: T?, handleReply: (T) -> Unit, warn: (String) -> Unit): Boolean` 对 `null` 抛 `TaskTimeoutException`。收到回包后仍交给 QQ；普通处理异常只记录异常类型，中断、取消及包装的 `Error` 继续抛出，返回前再检查任务取消状态。发送操作在此异常处理范围之外。
4. **复用原任务计数。** [FuncTaskReqUtil.kt:85–87](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FuncTaskReqUtil.kt#L85-L87) → [FunctionResult.kt:8–31](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FunctionResult.kt#L8-L31) → [TaskOutcome.kt:10–21](../app/src/main/java/me/teble/xposed/autodaily/task/util/TaskOutcome.kt#L10-L21) → [TaskUtil.kt:106–139](../app/src/main/java/me/teble/xposed/autodaily/task/util/TaskUtil.kt#L106-L139)。默认断言下 `true → 200 → SUCCESS`，请求数与成功数各加一。代理初始化失败时不消费本群进度。自定义断言仍优先。

## 4. 验证方法和证据

按[本机构建参数](202612281431-merge-review.md#L54-L64)配置 `g`，离线、单工作线程执行：

```bash
"${g[@]}" :app:testDebugUnitTest --rerun --tests '*SignInReceiptTest.matchedRepliesCountForAllThreeGroupsEvenWithoutBusinessCodes'
"${g[@]}" :app:testDebugUnitTest --rerun
git diff --check
"${g[@]}" :app:verifyReleaseSigning :app:assembleDebug :app:assembleRelease
```

- [三群回归](../app/src/test/java/me/teble/xposed/autodaily/hook/function/impl/SignInReceiptTest.kt#L14-L46)使用同结构、同长度的合成回包，不是真机原包。改前 `expected:<3|3|> but was:<0|3|>`；改后经 `PendingResponses → completeSignIn → actionResult → record` 得到 `3|3|`、三条「执行成功」及三次处理回调。
- [异常回归](../app/src/test/java/me/teble/xposed/autodaily/hook/function/impl/SignInReceiptTest.kt#L48-L156)中，包装中断用例先失败，修复后通过。最终全量 JVM 单测 14 套 59 项，失败、错误、跳过均为 0。包括[回调匹配](../app/src/test/java/me/teble/xposed/autodaily/hook/inject/PendingResponsesTest.kt)和[未发进度保护](../app/src/test/java/me/teble/xposed/autodaily/task/request/impl/GroupSignInProgressTest.kt)。差异格式检查通过。
- 本机双包构建成功，发布专签预检及资源压缩通过。仍有 Kotlin 元数据、弃用及清单属性警告。未用云端产物，不提交 APK、原始日志或签名私钥。

## 5. 本机交付物与源码恢复

包名 `me.teble.xposed.autodaily`，版本码 `26122818`。两包均通过签名验证，与旧包证书一致；`/sd/cxb/` 副本和构建产物已逐字节比对，旧包未覆盖。

| 安装包 | 版本名 | SHA-256 |
|---|---|---|
| `XAutoDaily-26122818-signin-reply-release.apk` | `3.0.37` | `9e94ef85f52a940b745df31df9cd6c7f0466e13081664ce2e8548096e86662bd` |
| `XAutoDaily-26122818-signin-reply-debug.apk` | `3.0.37.122818-debug` | `1c2479d099efc4bb0d18233b85d2ba505da8cc3ee2eb677be200d9d8e43c772c` |

**子模块注意事项。** 已测的 `stub` 提交 `9ee4f441eb821f98dc1c155690405329cfd6100f` 在上游 `0deeb76` 基础上只改了 `build.gradle` 的编译与目标 SDK。上游没有这个本地提交，单推父仓无法保证新环境取到它。`1a93dc4` 将 [.gitmodules:1–4](../.gitmodules#L1-L4) 的来源改为同仓 `vendor/qq-stub` 分支，保留原始历史和父仓锁定的提交号，没有降级或改写已测源码。旧工作区更新后执行：

```bash
git submodule sync -- stub
git submodule update --init -- stub
git rev-parse HEAD:stub
git -C stub rev-parse HEAD  # 应与上一行一致
```
