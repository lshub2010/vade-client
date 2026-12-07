# B17 · 同址续绑不再把可用凭据弄成不可读

分支 `tmp/b17-rebind`，基线 `a58d39c`，提交 `854e30e`。

## 改了什么

- `AdminTokenStore.store()`：`clearAndVerify()` 之前先 `load()`，只有 **endpoint 变了 / 原来没有记录**
  才走「写前清空」。同址续绑（token 过期后重绑同一台 core）不清空，直接五次写 + 回读校验。
- 回读校验（`mismatchedFields`）两条路径都保留，但**失败时的盘面纪律分叉**：
  - 换址：整条 `clearAndVerify()` 再抛（P1-6 的老行为，不变）；
  - 同址：**不清空**，只抛，旧记录留在原地。
- `store` 的 KDoc 改成两分支对照表（换址 / 同址续绑），文件头的「半写防护」小节同步；
  `AdminBindForm.persistAdminBinding` 的中断点表按两条路径拆成四行，`NotSavedReason.StorageRejected`
  的说明补上第三种盘面。

## T1 · 「同址混搭是否无害」的判断：无害

判断：**同址时「旧 token + 新 deviceId」这类混搭不算问题，而且比清空好**。

理由（按可能的最坏组合逐条）：

1. **跨端混搭的前提不存在。** P1-6 的风险是「A 的 bearer 配 B 地址」，前提是 `endpoint` 那一格
   变了。同址时新旧 `endpoint` 是同一个字符串，写 endpoint 无论成没成都写同一个值，所以记录里
   的 endpoint 永远是这台 core —— 混搭拼不出跨端泄漏。
2. **五个值本来就出自同一台 core。** 旧 token / 旧 refresh / 旧 deviceId 是这台 core 上一次发的，
   新 token 是它这次发的。混出的记录仍然是「这台 core 的某两代凭据」拼起来的。
3. **deviceId 只用于展示。** 全仓 `deviceId` 的用法只有 `ProfileScreen` 的「设备 $deviceId」文案
   与 `BindSession` 的字段；`AdminClient` 发请求只带 bearer，不携带 deviceId。所以「新 deviceId +
   旧 token」不会让请求失败或越权，最多是界面上显示的设备号比实际 token 新。
4. **失败形态是 401，不是泄漏。** 旧 access token 多半已经过期（这正是用户来续绑的原因），带它
   发请求得到 401 → 再绑一次；而清空的形态是 `tokenProvider` 返回 `null` → **一个请求都不发**，
   用户连 401 都看不到，只能重启重绑。前者是「可用性略降」，后者是「凭据消失」。
5. **混不出「半条记录」。** 旧记录的五格都在，写入只逐格覆盖，`load()` 不会返回 `null`
   （这一点由测试的盘面断言钉住：`endpoint` 格仍在，`accessTokenFor(endpointA)` 非 null）。

因此同址路径上的 `clear()` 是**纯损失**，回读校验发现不一致时也不清空 —— 它在写失败时只抛
`IllegalStateException`（消息 `… the previous credential for the same endpoint was left in place;
storage did not keep accessToken …`），把决定权交回调用方（`persistAdminBinding` →
`NotSaved(StorageRejected)`，UI 提示「这次启动不记得，重启要重绑」）。

## 真跑输出

```
$ cd /root/.hermes/cache/scratch/b8
$ sed -i 's|REPO=.*|REPO=/root/HermesWorkspace/vade-client-wt/b17-rb|' run14.sh
$ bash run14.sh /tmp/v17 /tmp/t17
warning: unable to find kotlin-stdlib.jar in the Kotlin home directory. ...
JUnit version 4.13.2
......................................................................................................
Time: 4.518

OK (102 tests)
```

102 = 基线 99 + 新增 3。新增的三条（`AdminTokenStoreTest`）：

| 测试 | 钉住什么 |
|---|---|
| `aSameEndpointRebindKeepsTheOldCredentialReadableWhenAWriteIsDropped` | 存储删不掉 `KEY_ACCESS_TOKEN` 时，同址续绑**一次删除都没发生**，`accessTokenFor(endpointA)` 非 null（写成功即 `acc_A2`）；末尾再断言该存储确实会吞掉那一格的删除（前提不是空转） |
| `aSameEndpointRebindThatDropsTheNewTokenLeavesTheOldOneReadable` | 新 token 那格写失败 → 抛 `IllegalStateException`，消息含 `left in place`、不含 `could not be cleared`、不带 token；盘面 `accessTokenFor(endpointA)` = `acc_A`（旧凭据仍可用），`deviceId` 已是新的（混搭存在但同址无害） |
| `aCrossEndpointRebindStillClearsFirst` | 换址仍先清空：`remove` 全部发生在 `put` 之前，正好 5 次删除、顺序同 `BINDING_KEYS`；换址后 B 可用、A 不可用 |

## 变异

把 `if (!sameEndpoint)` 改成 `if (true)`（永远清空），重跑：

```
There were 2 failures:
1) aSameEndpointRebindThatDropsTheNewTokenLeavesTheOldOneReadable
java.lang.AssertionError: 同址写失败把可用凭据弄成不可读了：{vade.admin.bind.endpoint=https://a.example:8444,
  vade.admin.bind.deviceId=dev_acc_A2, ...} expected:<acc_A> but was:<null>
2) aSameEndpointRebindKeepsTheOldCredentialReadableWhenAWriteIsDropped
java.lang.IllegalStateException: admin binding was not persisted: the previous record could not be cleared
  (accessToken still present); refusing to write a new record over it (endpoint=https://a.example:8444)

FAILURES!!!
Tests run: 102,  Failures: 2
```

两条新测试都红，而且红得**正是线上那个 bug 的形状**：第 2 条就是「先删 endpoint、下一格删不掉 →
`clearAndVerify` 报残留 → 不写新记录 → 凭据归零」。变异后源文件已从备份还原（`grep MUTATION` 为 0），
还原后重跑 102 绿。

## 残余风险

1. **同址写失败的混搭要等 refresh 批次收口。** 若新 `accessToken` 落盘、旧 `refreshToken` / 旧
   `deviceId` 没被覆盖，将来「用 deviceId+refreshToken 签名刷新」会失败（401，不是泄漏）。现在的
   选择是「保留旧记录 + 抛错」；那一批落地时这条路径应升级为「写失败就整条回滚到旧值」，否则
   刷新会平白多一次失败。
2. **同址写半途进程被杀**：盘上是同一条记录的新旧混合，`isExpired` 可能用新的（更晚的）
   `expiresAt` 配旧的 token → 客户端以为有效、请求得到 401。可自愈（重绑），但没有「下一次启动
   立刻重绑」的提示，用户会先看到一次 401。
3. **`sameEndpoint` 是字符串比较。** 旧记录若用了未规范化的写法（带尾斜杠、大小写不同的 host），
   会判成「换址」走保守路径（先清空）—— 安全方向，但那种情况下仍会丢一次凭据。当前唯一的写入口
   `persistAdminBinding` 总用 `AdminEndpoint.baseUrl`，所以只在手工改过存储时出现。
4. **文档与代码的耦合**：`AdminBindForm` 中断点表、`store` KDoc、文件头注释现在三处描述同一套
   双路径纪律，将来改 `store` 要同步三处（本次已全部核对过）。
5. **本棒没跑 Gradle**（按纪律）。验证是 `run14.sh` 的单文件编译 + JUnit，覆盖这 6 个 commonMain
   文件与 3 个测试类；仓库其余部分未编译。
