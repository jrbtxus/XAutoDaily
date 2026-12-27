# 群组打卡：去掉 send 后硬睡 120ms，改阻塞等待响应

- 时间：2026-12-28 00:47（Asia/Shanghai）
- 依据：`docs/202612280042-group-signin-audit.md` 建议 1（用户选定只修这一条）
- 分支 `mine/ntp-preheat`，前置提交 `a0307fb`

## 一、做了什么

### 1) `hook/inject/BaseServlet.kt:19-72`：新增 `waitReceive(seq, timeoutMs)` + 响应到达 signal

- 新增 `seqLock = ReentrantLock()`、`seqCondition = seqLock.newCondition()`（:19-20）。
- 新增 `fun waitReceive(seq: Int, timeoutMs: Long): FromServiceMsg?`（:40-56）：
  - 进锁后先 `seqReceiveMap.remove(seq)` 查一次（处理「响应先到」）；
  - `seqCondition.awaitNanos(remainNs)` 挂起，醒来就 `remove(seq)` 取；
  - 超时 `remove(seq)` 清掉残留后返回 null；`InterruptedException` → 恢复中断位、返回 null。
- `onReceive`（:64-73）：把 `seqReceiveMap[...] = fromServiceMsg` 放进同一把锁并 `seqCondition.signalAll()`。
  - 仍保留 `getReceiveAndRemove(seq)` 原方法给其它调用方；行为不变。

### 2) `hook/function/impl/GroupSignInManager.kt:120-136`：`syncSignIn` 不再 sleep 120 轮询

改前：
```kotlin
val seq = signIn(groupUin)
val startTime = System.currentTimeMillis()
while (System.currentTimeMillis() - startTime < 30_000) {
    Thread.sleep(120)                                        // ← 固定先睡 120ms
    val fromServiceMsg = troopClockInServlet.getReceiveAndRemove(seq) ?: continue
    ...
    return parseOIDBPkg == 0
}
throw TaskTimeoutException(...)
```
改后：
```kotlin
val seq = signIn(groupUin)
val fromServiceMsg = troopClockInServlet.waitReceive(seq, 30_000) ?: run {
    LogUtil.i("执行群签到 $groupUin 超时")
    throw TaskTimeoutException("执行群签到 $groupUin 超时")
}
val toServiceMsg = ...
decodeResponse(...); val respBody=...; val parseOIDBPkg = ...
respBody.signInWriteRsp.ret.code
return parseOIDBPkg == 0
```
语义不变（仍是 30s 超时、同样 decode/parse），只是**撤掉了 120ms 的固定睡眠，响应到达的同一时刻被唤醒**。

## 二、效果

- 原来：发送 → 无条件 `Thread.sleep(120)` → 第一次检查。最快一次成功也 ≥120ms（见审计 §二第 7 段）。
- 现在：发送 → `waitReceive` 挂起，Servlet `onReceive` 写 map 后 `signalAll` → 立即返回查结果。
  **理论下限 = 服务器 RTT 本身**（HANDOVER 旧实测 124~370ms 的 RTT 是单次请求往返；现在可在 RTT 到达瞬间醒，不再叠加 120ms 的取模等待）。若 RTT 很小，就能做到几十毫秒起。
- 没有改：`群打卡` 的 `delay: 2`（第 2 个群起仍 2s）、`repeat:1`、30s 超时、其它任务路径。

## 三、会不会触发风控？

**不会，请求数/频率/内容都没有变**：
- 只改了「等响应」的本地等待方式（sleep→Condition.awaitNanos），**没有新增、没有更频繁地发请求**。
- 仍然每群每天 1 次 `0xeb7` OIDB 请求（`repeat:1`），多个群之间仍按 `task.delay=2s` 串行；`syncSignIn` 同一 seq 只等一次、不回包不重发。
- 没有新增重试逻辑（超时仍按原样抛 `TaskTimeoutException`）。
- 唯一变化是「响应到后能更快看到结果」，服务端收到的 RPC 完全一致。`wait/notify` 只是本机锁。

（审计里其它建议：多群并行/缩 delay/ret.code 判定/FuncTaskReqUtil 接返回值等，按用户「应该都不是什么问题」没有改。）

## 四、验证

- `:app:compileDebugKotlin` → BUILD SUCCESSFUL（`/tmp/gradle-build-9.log`，51s），无编译错误。
- 静态核对：`onReceive` 在写 map 后才 signal；`waitReceive` 在 `awaitNanos` 返回后先 remove 再判；响应先到也先查 map → 不会丢唤醒。超时清 map。
- 未做真机/延迟实测。

## 五、遇到的问题

- 第一版直接在 `synchronized(seqReceiveMap){ seqReceiveMap.wait(...) }` 上写：Kotlin 的 `ConcurrentHashMap` 引用没有 `Object.wait/notifyAll`，编译报 `Unresolved reference 'wait'`（`gradle-build-8.log`）。改为 `ReentrantLock + Condition.awaitNanos/signalAll` 后编译通过。
- 改完若在超时点残留 map 项（响应晚到），加了 `seqReceiveMap.remove(seq)` 清理。
