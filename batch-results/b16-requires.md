# b16 — P2-7：`require` 分支没清盘面，注释却写「已整条清空」

## 结论

`AdminTokenStore.store()` 的五个 `require` 位于 `clearAndVerify()` **之前**。参数契约不符时
抛 `IllegalArgumentException`，存储**一个键都没动**，旧记录原封不动。而 `AdminBindForm` 的
`NotSaved` / `StorageRejected` KDoc 把「半写/旧记录已被整条清空」写成了所有写盘失败的共同结局，
对 `require` 分支是假话。本次只改注释 + 补一条钉住该分支盘面的测试，行为零改动。

## T1 · 注释分情形（改前 / 改后）

### 1. `AdminBindForm.kt` · `AdminBindPersist.NotSaved`（:574）

改前：

> 写盘失败（含 `store` 回读发现存储丢弃了写入）。绑定本身已经成功（core 侧已建记录），
> 但本机**没有留下任何可用凭据**：半写/旧记录已被整条清空（清不干净时 [detail] 会说），
> 下次启动要重新绑定。

改后（分两种盘面结局）：

> 写盘失败（含 [AdminTokenStore.store] 的 `require` 拒绝与回读发现存储丢弃了写入）。
> 绑定本身已经成功（core 侧已建记录），但本机这次没有留下可用的**新**凭据。
> 盘面结局分两种，不能混写：
>
> - **`require` 拒绝**（参数契约不符）：`store` 在 `clear()` 之前就抛，存储**一个键都
>   没动** —— 旧记录（若有）原封不动，`load()` 仍读得出，只是它属于旧 endpoint。对当前
>   地址的零请求靠 P1-6 的地址绑定（endpoint 不匹配），不靠清空。
> - **回读不一致 / 清空失败**：半写记录（或换绑前的旧记录）被 `clear()` 清掉；清不干净
>   时 [detail] 会明说「could not be cleared」并点名残留字段，不会谎报已清空。

### 2. `AdminBindForm.kt` · `NotSavedReason.StorageRejected`（:596）

改前：

> [AdminTokenStore.store] 拒了这次写入：`require` 契约不符，或回读发现存储吞掉了某一格
> （此时半写/旧记录已被整条清空）。这是最常见的一种……

改后：

> [AdminTokenStore.store] 拒了这次写入，两种情形盘面不同：
> - `require` 契约不符（参数非法）：校验在清空之前，**盘面未动**，旧记录原封不动；
> - 回读发现存储吞掉了某一格：半写/旧记录会被 `clear()` 清掉（清不干净时由 detail 报告）。

### 3. `AdminBindForm.kt` · `persistAdminBinding` 的「中断点」表（:625）

补了 `require` 拒绝一行，并修正原先「第二种是唯一『地址是新的、凭据是空的』的组合」这句
（`require` 分支下地址是新的、旧凭据却还在，不是空）：

| 中断点 | 结果 |
|---|---|
| 地址写成新的、`store` 的 `require` 拒绝 | 凭据记录**原封不动**（若有，属于旧地址）→ `accessTokenFor(B)` = `null` → 对 B 零请求；旧绑定只对旧地址有效 |

表格后的结论改成：第二种是唯一「地址是新的、凭据被清空」的组合；`require` 那一行是
「地址是新的、旧凭据原封不动」。两者都不会把 A 的 token 发给 B —— 前者读不出来，后者读得
出来但 endpoint 是 A。

### 4. `AdminTokenStore.kt` · 文件头「半写防护：闭合了什么，还剩什么」

审查要求检查此处是否有同样过度断言。有两处：

- 顺序句原写「**先 [clear]，再逐键写，最后回读比对**」，漏掉排在最前的参数校验 → 改为
  「**先校验参数（五个 `require`），再 [clear]，再逐键写，最后回读比对**」。
- 新增一条「**不在『清空』叙事里**」：`require` 拒绝时盘面一个键都没动，旧记录原封不动；
  不能把「store 失败」一律读成「零请求态」——对另一台 core 的零请求来自 endpoint 不匹配
  （P1-6），不是记录被清掉。
- 「已闭合」补上「清空本身也失败时，异常消息如实报告残留，不谎报已清空」。

### 5. `AdminTokenStore.kt` · `store()` 自己的 KDoc

- 顺序说明同样补上「先校验参数（五个 `require`）」。
- 新增一段：`require` 拒绝发生在任何 `clear()` 之前，存储一个键都没动，旧记录原封不动；
  别与「半写后清空」分支混为一谈。
- 回读段落补「若清空本身也失败，异常消息会明说 could not be cleared 并点名残留字段」。
- 新增 `@throws IllegalArgumentException`，明确「校验在写之前，所以盘面未动」。

## T2 · 新测试

`AdminTokenStoreTest.aRequireRejectionLeavesTheOldRecordUntouched`：

1. 先 `store(session("acc_A"), endpointA, now)` 存一份完整的 A，并记下 `load()` 结果；
2. 用 `session("acc_B", expiresIn = 0)` 调 `store(..., endpointB, now)`，断言抛
   `IllegalArgumentException` 且消息点名 `expiresIn`；
3. 断言盘面未动：
   - `load() == before`，且 `endpoint == endpointA`、`accessToken == acc_A`；
   - `accessTokenFor(endpointA) == "acc_A"`（旧绑定对旧地址仍有效）；
   - `accessTokenFor(endpointB) == null`（P1-6 在该分支未破）；
   - 存储快照五个键逐一等于 A 的值（endpoint/deviceId/accessToken/refreshToken/expiresAt）。

## T3 · 另一条同类注释（P2-8）

`AdminTokenStoreTest.kt:324` 原写：

> 这是唯一会在 UI 上显示「安全提示」的失败分支（凭据可能还残留），以前零测试覆盖。

核实为**假**：

- `AdminBindPage.kt:397-418`：所有 `NotSaved` 共用 `adminBindNotSavedText(reason)` 选出的
  同一句中文，`detail` 折叠在「详情（排障用）」里；没有按分支出现的「安全提示」。
- 写前清空失败那条分支（`aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint`）
  同样会留一格旧凭据、同样把 `could not be cleared` 放进 detail ——「唯一」在 UI 和盘面两边
  都不成立。
- 该分支真正独特的地方是异常消息的结论：`could not be cleared` 而非 `was cleared`。

已按此改写注释（只改注释，不改行为）。

## 真跑输出

环境：`/root/.hermes/cache/scratch/b8/run16.sh`（run14.sh 模板，`REPO` 换成
`/root/HermesWorkspace/vade-client-wt/b16-rq`）。改前基线：

```
JUnit version 4.13.2
..................................................................................................
Time: 4.461

OK (98 tests)
```

改后：

```
JUnit version 4.13.2
...................................................................................................
Time: 4.458

OK (99 tests)
```

三个测试类（AdminBindFlowTest / AdminBindFormTest / AdminTokenStoreTest）全部通过，无回归。

## 变异结果

在 `/tmp/mut16` 的副本里删掉 `require(session.expiresIn > 0)` 后编译运行（未污染 worktree）：

```
There were 2 failures:
1) aBrokenContractIsReportedAsNotSavedAndLeavesNoUsableToken(vade.ui.admin.AdminBindFormTest)
   java.lang.AssertionError: Expected value to be of type <AdminBindPersist$NotSaved>, actual <AdminBindPersist$Saved>
2) aRequireRejectionLeavesTheOldRecordUntouched(vade.ui.admin.AdminTokenStoreTest)
   java.lang.AssertionError: Expected an exception of class java.lang.IllegalArgumentException to be thrown,
   but was completed successfully with the result: <AdminTokens(endpoint=https://b.example:8444, ...)>

FAILURES!!!
Tests run: 99,  Failures: 2
```

新测试与既有的契约测试都按预期变红：没有 `require` 时 `store` 直接成功、旧记录被 B 覆盖。

## 改动文件

- `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminTokenStore.kt`（注释）
- `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt`（注释）
- `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminTokenStoreTest.kt`（注释 + 新测试）
