# 群打卡回归修复：保留未发进度，隔离回调序号

基线为 `mine/ntp-preheat` 的 `57e044c` 加工作区已有的 B05 改动。本次依据用户贴出的回归分析正文；工作树中没有找到所指的 16:10 原件。没有回滚 B05，也没有重置用户现有的任务记录。

## 做了什么

1. **未发包不计数。** [FuncTaskReqUtil.kt:33–39、85–88](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FuncTaskReqUtil.kt#L33-L88) 的 `executor(TaskRequest): TaskResponse` 复用 [FunctionResult.kt:6–19](../app/src/main/java/me/teble/xposed/autodaily/task/request/impl/FunctionResult.kt#L6-L19) 的 `executeFunctionRequest(url, log, execute)`。原来代理创建或初始化抛出 `FunctionUnavailableException` 后一律转为 201；现在群打卡重新抛出，其他功能仍返回 201。异常在 [TaskUtil.execute:106–130](../app/src/main/java/me/teble/xposed/autodaily/task/util/TaskUtil.kt#L106-L130) 的 `executor` 处退出，绕过 `record()`、本群进度写入和下次计划计算。已完成的群保留，未发的群等下次正常扫描。已发请求的 `true/false/null` 判定不变，不用 HTTP 状态码推断是否发过包。
2. **限制重试并报告未完成。** [GroupTaskFilterChain.kt:63–117](../app/src/main/java/me/teble/xposed/autodaily/task/filter/GroupTaskFilterChain.kt#L63-L117) 的 `handleError(Task, Throwable)` 沿用按北京日期累计异常的路径，更新未发提示。累计三次暂停普通扫描，启动恢复和跨日清理仍按 [TaskErrorInfo.resetIfNeeded:193–204](../app/src/main/java/me/teble/xposed/autodaily/ui/ConfUnit.kt#L193-L204) 执行。`runGroupTasks(tasks, onError, execute)` 不再吃掉全部异常：其他任务照常执行，末尾把首个异常交给执行器，触发已有的 [FAILED 提示](../app/src/main/java/me/teble/xposed/autodaily/utils/TaskExecutor.kt#L82-L99)。中断立即退出；网络超时仍不计入三次初始化异常。
3. **回调不再只认发送前的 `appSeq`。** [GroupSignInManager.kt:100–131](../app/src/main/java/me/teble/xposed/autodaily/hook/function/impl/GroupSignInManager.kt#L100-L131) 将请求构造拆成 `createSignInRequest(String): ToServiceMsg`，`syncSignIn(String): Boolean?` 调用 [TroopClockInServlet.sendAndAwait:8–33](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/servlets/TroopClockInServlet.kt#L8-L33)。先登记，再把本地标识写入请求的 `extraData`，只调用一次 `send(request)`，返回后读取实际 `appSeq`。保持原 OIDB 正文、30 秒等待与回执解析，不增加重发。

## 怎么做的

- [BaseServlet.onReceive:11–33](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/BaseServlet.kt#L11-L33) 改经 `deliver(request, response)` 分发。群打卡实例共用同一张在途表；点赞仍使用自己的登记表和原有轮询。
- [PendingResponses.kt:19–78](../app/src/main/java/me/teble/xposed/autodaily/hook/inject/PendingResponses.kt#L19-L78) 的 `register` 在 `finally` 撤销登记。`receiveSignIn(id, target, appSeq, value)` 优先匹配本地标识，过期标识不回退。若宿主剥离标识，按账号、群和实际序号核对；发送返回前只在唯一候选的登记内暂存一条，返回后核对序号。无标识也无目标、目标不符或关联不唯一时不猜测。发送和阻塞等待均在登记表锁外。
- [进度测试](../app/src/test/java/me/teble/xposed/autodaily/task/request/impl/GroupSignInProgressTest.kt#L14-L80) 使用生产请求异常边界、任务组执行器和计数函数，模拟到期标志、错误写回、代理失败和恢复。[回调测试](../app/src/test/java/me/teble/xposed/autodaily/hook/inject/PendingResponsesTest.kt#L14-L189) 包括早到、撞号、无标识、跨线程、跨实例、超时、中断及发送异常。

## 遇到的问题与验证

- 旧编译类两次重放均出现 `0|1`、改号丢包和撞号错投。先提取测试边界保留原行为，定向 11 项中 6 项失败：第二群尚未发出却从 `1|1` 变为 `1|2`，执行器返回 `COMPLETED`，四项回调测试失败。首次修复编译发现普通请求登记缺少目标参数，显式使用 `Request(null)` 后通过。
- 本机按[本地环境及 Gradle 参数](202612281431-merge-review.md#L54-L67) 配置 Java 17、离线、单 worker。定向 `:app:testDebugUnitTest --rerun --tests '*GroupSignInProgressTest' --tests '*PendingResponsesTest'` 14 项通过；全量 `:app:testDebugUnitTest --rerun` 14 套 52 项，失败、错误、跳过均为 0。`git diff --check` 通过。
- 用调试编译类和合成字符串回执重放：初始化异常后进度 `0|0`；序号不变、改号、撞号、两个群签到 Servlet 实例之间投递、无标识但目标与实际序号匹配，各 100/100 符合预期。没有连接 QQ，未测宿主是否改号、是否保留本地字段、真实持久化和群内签到；未打包或安装。旧版本已经推进的计划不能仅凭失败计数判定是否发过包，因此不做自动补签。
