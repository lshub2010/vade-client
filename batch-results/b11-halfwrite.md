# B11-halfwrite · AdminTokenStore 半写漏洞（A 的 bearer 被归到 B 地址）

分支 `tmp/b11-halfwrite`，基线 `9752a2c`，提交 `5fa9eeb`（`fix: AdminTokenStore 落盘后回读校验，半写记录清空并抛错`）。

## 结论

漏洞成立且已修：`store()` 写完用 `load()` 回读、逐字段比对；不符就**先** `clear()` 整条凭据再抛
`IllegalStateException`。修复后 A→B 换绑时 `KEY_ACCESS_TOKEN` 写失败，结果是「凭据全没了」，
不是「endpoint=B + accessToken=A」。

没有被修复掩盖的不确定项也不存在：真跑 28 条测试绿（含既有 `AdminBindFormTest` 的 23 条），
两轮变异都红。

## T1 · `store()` 回读校验（`AdminTokenStore.kt`）

比对字段（全部取自 `load()` 的返回值，与原记录逐字相等）：

| 字段 | 为什么必须比 |
|---|---|
| `endpoint` | 唯一的地址绑定依据；它自己写失败时，其余四格会写成「B 的凭据配 A 的地址」（反向泄漏） |
| `deviceId` | `load()` 的门槛之一，且 core 侧撤销设备按它定位 |
| `accessToken` | 本漏洞的泄漏对象 |
| `refreshToken` | `load()` 的门槛之一；缺它整条记录就不可用 |
| `expiresAtEpochSeconds` | 同上；字符串写入 + `toLongOrNull` 解析，写坏了 `load()` 直接 null |

实现要点：

- **判定只用 `load()`**：它的「任一键缺失/空白/非数字 → null」就是读取端语义，写成功的定义与
  已绑定的定义必须一致。不用五个独立 `Preferences.read` 做判定。
- `load()` 返回 `null` 时它只说明「整条读不回来」，点不出哪一格；此时**只读**地逐键比一遍，
  把字段名补进异常消息（不影响判定结果）。这一步只读、无副作用。
- **先 `clear()` 再抛**。若清空本身也被存储吞掉，异常消息会写
  `the stale record could not be cleared either` —— 这个分支诚实地说出「存储里可能还留着那条
  混合记录」，不假装已经清干净（清不掉的写入没有第三只手可以强制，调用方至少拿到了异常）。
  普通分支（清空成功）才是「零请求」的保证。
- 异常消息：`admin binding was not persisted: storage did not keep accessToken (endpoint=https://b.example:8444); the half-written record was cleared`
  —— 只点名字段，**不带 token 值**（它会一路显示到 UI）。`require` 的既有消息也保持英文，
  与本文件一致。
- 未改 `Preferences.write` 的吞异常契约（全局契约，外观偏好等所有调用方都依赖它）。
- 文件头 `## 全有或全无` 整段重写：原文写「写失败 = 这次启动不记得」，那只对**首次**绑定
  成立，正是本漏洞的成因，已改成实话并说明为什么 `load()` 的门槛不够。

## T2 · `persistAdminBinding` 与那条错注释（`AdminBindForm.kt`）

- **失败确实落到 `NotSaved`**：`catch (t: Throwable)` 覆盖 `IllegalStateException`，新测试
  `aWriteFailureThroughPersistAdminBindingIsReportedAsNotSavedAndKeepsNoToken` 真跑到：
  返回 `NotSaved`，message 里带 `accessToken`，存储里没有任何凭据键。
- **没有加「地址/凭据」二分类**：`NotSaved` 只有一个 `message`。地址存不进去（`storeEndpoint`
  静默失败）时地址偏好停在旧值，而凭据在 `store` 成功时 endpoint 是**新的**，`accessTokenFor`
  对旧地址返回 null —— fail-closed，不会出现「地址旧、凭据新还能用」。所以一条消息足够；
  `store` 的异常消息已带字段名与目标 endpoint。
- **错注释已改**：删掉「落盘半途的每一格都是零请求态」，换成三行真实状态表：
  `storeEndpoint` 失败 → 地址保持旧值、凭据与旧地址配对；地址写成新的而 `store` 发现半写 →
  凭据五键被 `clear()`、`load()` = null；都写且回读一致 → 拿到 token。并明确写出「只有首次
  绑定才『写失败 = 这次启动不记得』」。

## T3 · 测试（新增 `desktopTest/.../admin/AdminTokenStoreTest.kt`，5 条）

自定义 `DropWritesOn(backing, keys)`：按 key 丢弃写入且**不抛**——复现的是三端实现被
`Preferences.write` 的 `runCatching` 包住之后的真实形状；`null`（删除）永远放行，否则 `clear()`
自己也会被拦下、修复失效。

1. `aHalfWrittenRecordIsClearedInsteadOfLeakingTheOldToken` —— 完整绑定 A → `DropWritesOn(KEY_ACCESS_TOKEN)` 换绑 B：
   `assertFailsWith<IllegalStateException>`；`accessTokenFor(B)` = null（漏洞本体）；
   `accessTokenFor(A)` = null；`load()` = null；存储里没有任何 `vade.admin.bind.*` 键；
   异常消息含 `accessToken`、不含 `acc_A` / `acc_B`。
2. `aSuccessfulStoreRoundTripsEveryField` —— `assertEquals(tokens, load())`（五字段全等）+ 五个键的原始值 +
   同址拿得到、异址拿不到。防把好路径搞坏。
3. `aWriteFailureOnTheEndpointKeyAlsoLeavesNothingBehind` —— 空存储、第一格就失败：抛异常、`load()` null、
   半写键被清干净。
4. `aFailedEndpointWriteDoesNotBindTheNewTokenToTheOldAddress` —— 已有 A 记录、换绑 B 时 endpoint 写失败：
   不许读出「endpoint=A + token=B」（反向泄漏）。
5. `aWriteFailureThroughPersistAdminBindingIsReportedAsNotSavedAndKeepsNoToken` —— 经 `persistAdminBinding`：
   `NotSaved`、message 带字段、地址偏好是 B、凭据零残留。

既有 `AdminBindFormTest`（23 条）在同一编译单元里跑通，无回归。

## 真跑输出原文

命令 = 任务书里那三条（`/root/.hermes/cache/scratch/b8`，`CP=$(cat cp.txt)`），测试编译多带了
`AdminBindFormTest.kt`：

```
== main compile exit: 0
== test compile exit: 0
JUnit version 4.13.2
............................
Time: 2.496

OK (28 tests)
```

（28 = 新增 5 + `AdminBindFormTest` 23。）

## 变异验证

- **变异 1：删掉回读校验整块**（`/tmp/mut-src/AdminTokenStore.kt`，其余源码不变，编到 `/tmp/vm` 并置前）：
  `Tests run: 5, Failures: 4`。红的四条分别是「应当抛异常但成功返回」×3、
  「应当 `NotSaved` 实际 `Saved`」×1；只有正常路径那条保持绿 —— 变异只砍了校验，没有顺带弄坏好路径。
- **变异 2：保留校验、抛之前不 `clear()`**（`/tmp/mut2-src`，编到 `/tmp/vm2`）：
  `Tests run: 5, Failures: 4`，且红的是漏洞断言本身：

  ```
  3) aHalfWrittenRecordIsClearedInsteadOfLeakingTheOldToken
  java.lang.AssertionError: A 的 bearer 绝不能因为一次半写就被归到 B 地址 expected null, but was:<acc_A>
  2) aFailedEndpointWriteDoesNotBindTheNewTokenToTheOldAddress
  java.lang.AssertionError: 端点是 A、token 是 B 也是泄漏 expected null, but was:<acc_B>
  ```

  这两条证明测试抓的是「泄漏」，不是「抛没抛异常」。

工作树里没有留下变异：两份变异都只在 `/tmp` 下的副本上编译。

## T4 · `Saved` 的断言 / 其他「写了就假定成功」的路径

- `AdminBindPersist.Saved(tokens)` 现在 = `store` 的返回值，而 `store` 已经回读确认过，所以
  `Saved` 名实相符；KDoc 里也写明「验证失败不会走到这里」。
- `AdminBindPage.kt:365` 的「凭据已保存在本机偏好里（未加密…）」只在 `notSaved == null`（= `Saved`）
  分支渲染 —— T1 之后这句话第一次是**真的**；修复前它可以在一次静默半写之后被显示。
- `AdminEndpointPrefs.storeEndpoint()` 本身仍返回 `Unit`、`write` 仍吞异常（本次没动）：若它失败，
  地址停在旧值，而凭据的 endpoint 已经是新地址 → `accessTokenFor(旧地址)` = null，fail-closed，
  不会把新凭据发给旧 core。代价是「地址框里显示的还是旧地址」这种可解释的 UI 现象，不构成泄漏。
- `ProfileScreen.kt:461` 的 `AdminTokenStore.load()?.deviceId` 只用于展示，清空后显示未绑定，正确。
- `adminTokenProvider` / `isAdminBound` 走 `accessTokenFor`，跟着 `load()` 的 null 走，无需改。

## 只能靠 CI（本机没跑）

- Gradle 全量编译：本机只编了 `commonMain/vade/ui/admin` 的五个文件 + 三个 stub，没有跑
  Android / Wasm actual 与 Compose 薄壳（`AdminBindPage.kt` 的改动只涉及 KDoc，但 Compose 真正编译
  要 CI）。
- 桌面 `java.util.prefs` 的真实写入行为（本机测试全在 `InMemoryPreferenceStore` 上）；三端 actual 的
  写失败形状只能由真机/CI 观察。
- 既有 `AdminBindFormTest` 在 Gradle 模块里跑（`internal set` 同模块解析）；本机是用 kotlinc 把
  `Preferences.kt` 源码与测试一起编来模拟同模块的，语义一致但不是 Gradle 的那条路径。
- 未 push、未切分支，全部改动只在 `vade-client-wt/b11-half`。

## P1 修订：写到一半进程被杀（审查 P1）

`AdminTokenStore.store` 原来是「五次 `Preferences.write` → 回读」。桌面 actual 每键一次
`flush()`（`Preferences.desktop.kt:22-28`，`java.util.prefs` 的 `flush` 重写整个节点），所以写第一格
`KEY_ENDPOINT` 那一刻，磁盘上就已经是「endpoint=B + token=A」。回读校验在五次写之后，进程死在
那儿就永远不会跑 —— 盘上永久留下 A 的 bearer 配 B 的地址，与修复前一样。

### T1 · 写前先 `clear()`（主修）

`store()` 在五个 `require` 之后、五次写之前先清空（`clearAndVerify()`）。理由写进了文件头与
`store` 的 KDoc：

- `clear()` 删的是**整条记录**，任何中间时刻盘上都是「部分键缺失」→ `load()` 返回 `null` →
  `adminTokenProvider` 返回 null → `AdminClient` 一个请求都不发 = 零请求态。
- 换掉的是「旧凭据发给新地址」，代价是「丢一次绑定，用户重绑」——宁可丢绑定。
- 反过来（先写 endpoint 再写 token）无论回读多严都留着一格窗口，因为回读在窗口之后。

### T2 · `clear()` 之后逐键校验（补漏）

`clear()` 里每次 `Preferences.write(key, null)` 也可能被 `runCatching` 吞掉。只看
`load() != null` 发现不了：其它键都缺了，`load()` 照样 null，残留的那一格（常常是旧
`accessToken`）却还在盘上，下次写 endpoint 时也未必覆盖得到。

`clearAndVerify()` 现在返回「仍然存在的键名」，`store` 在**写之前**判定：非空就抛
`IllegalStateException`（消息点名字段、不带 token），一个字节的新记录都不写。失败回滚路径也换成
同一个函数，异常消息点名清不掉的那一格，不再只给一句 `the stale record could not be cleared either`。

### T3 · 断言改成实话

文件头那一节从「全有或全无」改成「半写防护：闭合了什么，还剩什么」：**已闭合**（同进程内写入
被吞 → 回读校验）、**已缩小**（进程中断窗口 → `clear()` 后中间态是空记录）、**仍未闭合**
（`clear()` 自己被打断 → 记录是「部分键」，`load()` 仍是 null）。`AdminBindForm.persistAdminBinding`
的中断点表格补了一行「凭据写到一半进程被杀」。

### 真跑（kotlinc + JUnit，未跑 Gradle）

编 `commonMain/vade/ui/admin` 六个文件 + 三个 stub → `/tmp/v`；测试 `AdminTokenStoreTest` +
`AdminBindFormTest` + `IsolatedPreferencesTest` + stub → `/tmp/t`：

```
JUnit version 4.13.2
........
Time: 0.333

OK (8 tests)      ← AdminTokenStoreTest：原 5 条 + 新增 3 条

JUnit version 4.13.2
.......................
Time: 2.642

OK (23 tests)     ← AdminBindFormTest：无回归
```

新增三条：

- `aFailedStoreLeavesNoTraceEvenIfTheProcessDiesMidWrite` —— 换绑 B，写完 endpoint、deviceId
  后第 3 格当场「死」（`DiesOnWrite` 抛 `OutOfMemoryError`，被 `Preferences.write` 的 `runCatching`
  吞掉，这正是真实形状；`dead` 置位保证死后不再写、只能读）。断言：盘上确实有 endpoint=B
  （证明真的写到一半）、`accessToken` 格是 null、`load()` 为 null、`accessTokenFor(B)` 与
  `accessTokenFor(A)` 都是 null。
- `clearBeforeWriteMakesTheIntermediateStateUnreadable` —— 写第 2 格就停，断言这一刻 `load()`
  已经是 null，而不是「endpoint=B + token=A」。
- `aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint` —— `KEY_ACCESS_TOKEN` 的删除
  被吞（旧值 `acc_A` 留在盘上）+ 第 2 次写入进程死：断言抛错、消息点名 `accessToken`、且
  **新 endpoint 一个字节都没写**。

为什么这么验：`runCatching` 捕 `Throwable`，所以「让 write 抛」不可能从存储里冒出来（会绿在错误的
层）。「进程死」建模成「此后写入一律不落盘、读取仍看得到磁盘」，断言对象是**死时的盘面**，不是
「有没有抛异常」。

### 变异

- **变异 1：删掉写前 `clear()` 整块**（保留回读校验）→

  ```
  1) clearBeforeWriteMakesTheIntermediateStateUnreadable
  java.lang.AssertionError: 旧 token 不能活到这一格之后 expected null, but was:<acc_A>
  2) aFailedStoreLeavesNoTraceEvenIfTheProcessDiesMidWrite
  java.lang.AssertionError: 写前没 clear：磁盘上留下 endpoint=B + token=A，正是 P1 expected null, but was:<acc_A>
  3) aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint
  java.lang.AssertionError: 旧记录没清干净就不许写新地址：写下去就是 endpoint=B + token=A expected null, but was:<https://b.example:8444>
  Tests run: 8,  Failures: 3
  ```

- **变异 2：保留写前 `clear()`、只删掉逐键校验的抛错**（T2 的守护）→

  ```
  1) aStoreThatCannotClearTheOldRecordRefusesToWriteTheNewEndpoint
  java.lang.AssertionError: 旧记录没清干净就不许写新地址：写下去就是 endpoint=B + token=A expected null, but was:<https://b.example:8444>
  Tests run: 8,  Failures: 1
  ```

  只有 T2 那条红 —— 它单独钉住了「没清干净就绝不写新 endpoint」。

两份变异都只在 `/tmp` 下的源码副本上编译，工作树里没留变异。

### 还剩什么没闭合

- `clear()` 自己被进程打断：盘上是「部分键」→ `load()` null，安全，但这次绑定不留记录 ——
  用户看到的是未绑定，须重绑。这是有意接受的代价，不是「已经原子」。
- `Preferences.read` 也包着 `runCatching`：某端 `read` 持续抛错时，`clearAndVerify()` 会把
  「读不到」当成「删掉了」。这是存储层的诊断盲区（三端 actual 目前都不这样），本棒不动全局
  `Preferences` 契约。
- 真机 `java.util.prefs` 的 flush/崩溃语义、Android / Wasm actual、Gradle 全量编译、Compose 薄壳
  仍需 CI；本机只跑了 kotlinc + JUnit 这条路径。
- 提交：`f01e775`（分支 `tmp/b11-halfwrite`，未 push）。改动：`AdminTokenStore.kt`、
  `AdminTokenStoreTest.kt`、`AdminBindForm.kt`（仅 KDoc 表格一行）。
