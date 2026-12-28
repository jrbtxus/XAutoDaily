# 群打卡关机前交接｜2026-12-28 17:50（北京时间）

**下次从三群红灯用例开始。用户最终指定「按收到 QQ 回报就是成功」：只要本次群打卡的请求收到匹配的 QQ 回包，单群显示「执行成功」，多群计入成功数。不再以业务码、正文或“已签到”文案为门槛。此规则尚未实装，现有两个版本都不是最终修复包。** 这是回包口径，不等于服务器保证签到写入；即使业务层拒绝也可能按此口径显示成功。未发送、无回包、超时、发包异常、中断、其他请求的回包均不算成功。

## 1. 真机证据与版本辨认

分支 `mine/ntp-preheat`，HEAD `57e044c`，领先远端 19 个提交。工作区含前几轮未提交的回调关联、任务进度、Shizuku 等改动，保留现场，不要 reset/clean。前序见[回调与进度修复记录](202612281638-group-signin-regression-fix.md)。

两个调试包版本号都是 `3.0.37.122817-debug (26122817)`，要用 SHA-256 区分：

| 手机目录 `/sd/cxb/` 中的文件 | SHA-256 | 状态 |
|---|---|---|
| `app-debug.apk`、`XAutoDaily-26122817-signin-debug.apk` | `854a9d5c8baba94217285b7cb6178191df071ad5aa0fcbcfc22f6568adb219eb` | 用户实际测试的诊断包 |
| `XAutoDaily-26122817-already-signed-fix-debug.apk` | `2aa99585689561f29d4cd71f672945f8b2ae939dc5dba2c0920c2086afdfdb96` | 仅兼容明确已签文案，不满足最新要求。此前 59 项 JVM 测试通过，不含本轮新增用例，未真机验收。 |

最新日志 `/sd/cxb/XAutoDaily_2026-12-28T17_40_37.144.zip` 内 `log.txt`。用户确认三个群均已签到，包括新加的群。以下按发送顺序匿名记录，禁止把整份日志提交到仓库。

| 行号 | 群 | 解包前 → 后 | 判定相关字段 | 诊断包结果 |
|---|---|---|---|---|
| 46527–46534 | 新增群 | 272 → 268 字节 | `body=256 write=true ret=false code=null done=true msg=empty` | 未知 |
| 46537–46544 | 原群一 | 15 → 11 字节 | `stage=no-body body=0` | 未知 |
| 46547–46554 | 原群二 | 272 → 268 字节 | 与新增群相同 | 未知 |

三次均有 `TroopClockInServlet.onReceive`，`failCode=1000 cmd=3767 (0xeb7) service=1 oidb=0 header=0 outerMsg=empty`。第 46564 行汇总「成功0个，未成功3个」。这次不是调度没触发、长连接超时或串群；宿主已经去掉 4 字节头。日志只记录了形状，未保存原始回执或完成标题；不能推断空正文一定代表重复签到，也不能把模拟样本写成真机原包。

## 2. 代码停在哪里

- [GroupSignInManager.kt:119–137](../app/src/main/java/me/teble/xposed/autodaily/hook/function/impl/GroupSignInManager.kt#L119-L137) 的 `syncSignIn(groupUin: String): Boolean?` 先 `sendAndAwait(...)`，无回包时抛 `TaskTimeoutException`。有包时仍调用 `decodeResponse`、判断 `isSuccess/resultCode` 并执行 `parseSignInReceipt`。
- [SignInReceipt.kt:44–102](../app/src/main/java/me/teble/xposed/autodaily/hook/function/impl/SignInReceipt.kt#L44-L102) 的 `parseSignInReceipt(buffer: ByteArray?, report: (String) -> Unit): Boolean?` 遇到空正文直接返回 `null`；有 `doneInfo` 却无 `ret.code` 也可能返回 `null`。上一包只新增已签文案匹配，不能解决所有实际样本。
- [FuncTaskReqUtil.kt:85–87](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FuncTaskReqUtil.kt#L85-L87) → [FunctionResult.kt:27–31](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FunctionResult.kt#L27-L31) 的 `actionResult` 把 `null` 变成 `-2` → [TaskOutcome.kt:11–21](../app/src/main/java/me/teble/xposed/autodaily/task/util/TaskOutcome.kt#L11-L21) 只加请求数、不加成功数 → [TaskUtil.kt:106–139](../app/src/main/java/me/teble/xposed/autodaily/task/util/TaskUtil.kt#L106-L139) 汇总未成功。不要在 UI 或全局计数层硬改。
- **本轮只新增了失败测试，尚未修改生产逻辑。** [SignInReceiptTest.kt:16–40](../app/src/test/java/me/teble/xposed/autodaily/hook/function/impl/SignInReceiptTest.kt#L16-L40) 的 `matchedRepliesCountForAllThreeGroupsEvenWithoutBusinessCodes()` 用相同结构和长度的占位回执按 268、11、268 顺序通过 `PendingResponses` → 旧解析器 → `actionResult` → `record`。本机用现有编译类和 JUnitCore 跑该测试类，11 项中 1 项失败：`expected:<3|3|> but was:<0|3|>`。这是故意保留的复现现场，不是全量通过。

## 3. 下次开机按此顺序继续

1. **先跑红灯**。按[本机构建参数](202612281431-merge-review.md#L54-L64) 设置 Java 17、SDK、Gradle 缓存和 `g` 命令数组，使用离线单 worker。执行 `"${g[@]}" :app:testDebugUnitTest --rerun --tests '*SignInReceiptTest.matchedRepliesCountForAllThreeGroupsEvenWithoutBusinessCodes'`。
2. **只改群打卡返回边界**。保留 [TroopClockInServlet.kt:21–33](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/servlets/TroopClockInServlet.kt#L21-L33) 的 30 秒等待与 [PendingResponses.kt:45–78](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/PendingResponses.kt#L45-L78) 的请求标识、账号群号、实际序号匹配。原来 `匹配回包 → 解包和判业务码 → true/false/null`，目标 `匹配回包 → true`；`未收到 → 原有超时异常`。不要在发包后直接无条件成功。保留 QQ 原有必要的回调处理，正文解析不得再决定任务成败；清理不再使用的判定代码及临时诊断。不要新增补签、重发、清进度或改点赞等其他任务。
3. **让测试调用实际生产判定**，不是把测试里的 `parseSignInReceipt(reply)` 直接换成常量 `true`。验证三个匹配回包得到 `3|3|` 和三条「执行成功」；另测无回包、错群、迟到、重复投递、发送失败和中断。保留其他功能原有的 `false/null` 行为。执行 `"${g[@]}" :app:testDebugUnitTest --rerun` 与 `git diff --check`。
4. **经用户确认再出包**：`"${g[@]}" :app:assembleDebug`，不用 `installDebug`（会触发重启 QQ）。验签、核对版本和 SHA-256，独立命名复制到 `/sd/cxb/`，不覆盖前两份。由用户安装并彻底重启 QQ；复测同一组群，核对回包数、群内实际状态和模块「成功3个，未成功0个」，分开汇报已测与未测。
