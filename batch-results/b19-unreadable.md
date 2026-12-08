# B19 · `BoundButUnreadable` 漏掉的首绑后果（密码已生效）+ P2-4 / P2-5

基线 `99a3e64`，worktree `/root/HermesWorkspace/vade-client-wt/b19-ur`（`tmp/b19-unreadable`）。
未 push、未切分支、未跑 Gradle。

三个问题一个 commit（同一张失败卡的三处修正，拆开会让中间那版文案自相矛盾）。

---

## 1. P2-6（主修）· 首绑时密码已经生效，卡片没说

### 事实核对（core 侧）

`core/vade/admin/bind.py:272-296`：

```python
    # ④g. Commit, outside the lock: both remaining steps are file writes.
    try:
        if setup_required:
            init_snapshot = await run_argon2(
                ctx.setup.begin_initialize_bound, password=password, ip=ip,
            )
        device = ctx.devices.add(...)
        tokens = ctx.sessions.issue(mode="device", device_id=device.device_id, ip=ip)
    except BaseException:
        _rollback(ctx, ticket, device=device, init_snapshot=init_snapshot)
        raise
```

`begin_initialize_bound`（`setup.py:448-472`）→ `_commit_initial` 写 `admin.json`（`:395-405`），
**在 `devices.add` 之前**。回滚只覆盖「入册 / 发 token 抛异常」那条路；2xx 说明整笔事务已经跑完，
`_rollback` 根本没被调用。所以 `setup_required=true` 的绑定在本机解析失败时，用户刚输入的密码
**已经是这台 core 的管理员密码**。下一次绑定是 step-up，core 拿这个密码比 —— 用户换一个密码重绑，
得到「密码不对」。

### 怎么传

```kotlin
// AdminBindFlow.kt · bind() 第二跳 2xx 解析失败
BindResult.Failure(
    BindError.BoundButUnreadable(
        detail = failure.detail.take(300),
        setupRequired = info.setupRequired,
    ),
)
```

`info` 就是 `POST /admin/bind/info` 的解析结果（`BindInfo.setupRequired`，`:662`/`:687`），
`parseSession` 本来就用的是同一个值（`:624`）。**没有默认值** —— 每个构造点都必须回答这一跳
是不是首绑；默认成 `false` 会让以后新增的构造点静默丢掉这条警告，而错的那一侧正好是最贵的一侧
（与 `BindError.Network.Stage` 同一条纪律）。

### 两版文案全文（真跑打印，非手抄）

```
=== 失败卡 · setupRequired=true ===
[小标题] 已绑定，缺凭据
[标题]   设备已在 core 上登记，但本机没拿到凭据
[下一步] 下一步：到 core 管理面的设备列表，找到刚登记的那台设备并删掉它（它已经占了 5 个名额之一，留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 刚才那个码已经确定用掉了。另外：你刚才在这一步设置的密码已经生效，成了这台 core 的管理员密码 —— 重绑时要用它验证，别换一个。如果反复出现，把客户端升到最新版本。

=== 失败卡 · setupRequired=false ===
[小标题] 已绑定，缺凭据
[标题]   设备已在 core 上登记，但本机没拿到凭据
[下一步] 下一步：到 core 管理面的设备列表，找到刚登记的那台设备并删掉它（它已经占了 5 个名额之一，留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 刚才那个码已经确定用掉了。如果反复出现，把客户端升到最新版本。
```

差异只有一句（首绑版多出来的）：

> 另外：你刚才在这一步设置的密码已经生效，成了这台 core 的管理员密码 —— 重绑时要用它验证，别换一个。

为什么是「另外」而不是塞进第一句：第一句是**必须做的动作**（删设备 / 取新码），不能被一句
「密码的事」挤到后面；但也不能放在最后 —— 它比「反复出现就升级客户端」重要，所以排在它前面。

### 额外一步：进程级回执也带上这个标志（超出任务书，说明理由）

`AdminBindInterruptReceipt` 是「关页再回来」时唯一还活着的提示。它原来只记
`AdminBindUnknownReason`，渲染时走 `adminBindUnknownNextStep(reason)`；不改它的话，首绑读不懂
回复的用户**只要关一次页**，密码已生效这件事就再没有任何地方能说 —— 而「去管理面删设备」正是
过一会儿才做的事，关页是常态而不是边角。所以：

- `markUnreadableReply(setupRequired: Boolean)`（无默认值）；
- 新增 `pendingSetupRequired()`，只对 `UnreadableReply` 有意义，其余来源恒 `false`
  （取消 / 丢响应连 `bind/info` 都没拿到，无从判断，也不该猜）；
- `AdminBindPage` 新增 `unknownSetupRequired`，初值从回执读，三个清除点（重新提交 / 已确认 /
  取消路径）一起复位。

回执卡与失败卡因此共用同一段文案：

```
=== 回执卡 · setupRequired=true ===
[下一步] …刚才那个码已经确定用掉了。另外：你刚才在这一步设置的密码已经生效，成了这台 core 的管理员密码 —— 重绑时要用它验证，别换一个。如果反复出现，把客户端升到最新版本。
```

---

## 2. P2-4 · `else` 固定住了穷举

```kotlin
fun adminBindUnknownNextStep(
    reason: AdminBindUnknownReason? = null,
    setupRequired: Boolean = false,
): String = when (reason) {
    AdminBindUnknownReason.UnreadableReply -> adminBindUnreadableNextStep(setupRequired)
    null, AdminBindUnknownReason.Interrupted, AdminBindUnknownReason.LostAfterSent ->
        "下一步：不要直接重试…"
}
```

`else` 删掉，三个「可能成、可能没成」的来源逐个列出（`null` 也列：它就是
`adminBindInterruptNextStep()` 的入口）。`setupRequired` 是新增的第二个参数，KDoc 写明它只在
`UnreadableReply` 时有意义 —— 其余来源传什么都忽略，因为那两种根本没拿到 `bind/info`。

---

## 3. P2-5 · 两处文案

1. `这次这个码` → `刚才那个码`。原句「取一个新的邀请码重新绑定 —— 这次这个码已经确定用掉了」
   里，「这个码」紧跟在「新的邀请码」后面，读起来像在说**新**码。改成「刚才那个」后指代明确，
   且两版（首绑 / step-up）共用。
2. 小标题 `core 侧已绑定，本机没有凭据` → `已绑定，缺凭据`。卡片标题已经是「设备已在 core 上
   登记，但本机没拿到凭据」，同义重复把真正的下一步挤下去。

---

## 4. 真跑

```bash
cd /root/.hermes/cache/scratch/b8
sed -i 's|REPO=.*|REPO=/root/HermesWorkspace/vade-client-wt/b19-ur|' run14.sh
bash run14.sh /tmp/v19 /tmp/t19
```

```
JUnit version 4.13.2
............................................................................................................
Time: 4.348

OK (108 tests)
```

基线 106 → **108**：新增 `aFirstBindThatCannotBeReadCarriesTheSetupFlagSoTheCopyCanWarnAboutThePassword`
（AdminBindFlowTest）与 `aFirstBindThatCannotBeReadSaysThePasswordIsAlreadyInEffect`（AdminBindFormTest）。
既有断言没有一条被放宽或删除；`anUnreadableReplyTellsTheUserToDeleteTheDeviceAtTheCore` 里补了
`assertEquals("已绑定，缺凭据", label)`，`theThreeKindsOfUnknown…` 里补了回执入口的首绑版本。

---

## 5. 变异

### 变异 1 · `setupRequired` 永远传 `false`

把 `AdminBindFlow.kt:657` 的 `setupRequired = info.setupRequired` 改成 `false`：

```
There was 1 failure:
1) aFirstBindThatCannotBeReadCarriesTheSetupFlagSoTheCopyCanWarnAboutThePassword(vade.ui.admin.AdminBindFlowTest)
java.lang.AssertionError: 首绑读不懂回复时密码已经在 core 侧生效，flag 不能丢
...
FAILURES!!!
Tests run: 108,  Failures: 1
```

只有新测试红，其余 107 条绿 —— 说明这条测试钉的正是这个字段，而不是顺带被别的断言抓到。
改动已用备份还原，还原后重跑 108 绿。

### 变异 2 · `when` 加回 `else`

`else` 的害处是「编译器不说话」，所以直接对**真实文件**做：给
`AdminBindUnknownReason` 临时加一个 `SimulatedNewReason` 成员，编译：

```
AdminBindForm.kt:364:72: error: 'when' expression must be exhaustive. Add the 'SimulatedNewReason' branch or an 'else' branch.
AdminBindForm.kt:373:70: error: 'when' expression must be exhaustive. ...
AdminBindForm.kt:409:13: error: 'when' expression must be exhaustive. ...
```

`409` 就是 `adminBindUnknownNextStep` 的 `when`（364 / 373 是 `adminBindUnknownHeadline` /
`adminBindUnknownDetail`，本来就穷举）。再加一份隔离对照（同形 enum + when，`-no-stdlib` 编译）：

- 去掉 `else` + 第四个成员 → `error: 'when' expression must be exhaustive. Add the 'FourthMemberAddedLater' branch or an 'else' branch.`，`kotlinc exit=1`
- 保留 `else` + 第四个成员 → `kotlinc exit=0`，一句警告都没有

即：改前新增成员编译器沉默，改后点名。

---

## 6. 只能靠 CI 的部分

- **`AdminBindPage.kt` 编不了**。它是 Compose 组合，本机测试台（kotlinc + 纯 JVM）不含
  Compose 编译器插件。这一文件改了 6 处：`unknownSetupRequired` 的声明 / 三处复位 /
  `markUnreadableReply(error.setupRequired)` / `adminBindUnknownNextStep(reason, unknownSetupRequired)`。
  都是同一屏内的局部改动，但没有编译证据 —— 要等 CI 的 `assemble` 与桌面 UI 测试。
- **回执卡真的把「密码已生效」画出来**：文案函数被真跑覆盖，回执字段也被真跑覆盖
  （`pendingSetupRequired()`），但「页面把它传进 `UiText`」这一行只有 Compose 渲染能证。
- **视觉**：小标题变短会不会让某一皮肤下的 SectionLabel 换行，需要看图，不在这一步。

---

## 7. 改动清单

| 文件 | 改动 |
| --- | --- |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindFlow.kt` | `BoundButUnreadable(detail, setupRequired)`；构造点传 `info.setupRequired`；三处 KDoc |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt` | 小标题压缩；`adminBindUnreadableNextStep(setupRequired)` 两版；`adminBindUnknownNextStep` 去 `else` + `setupRequired` 参数；回执记 `pendingWasFirstBind` / `pendingSetupRequired()` |
| `composeApp/src/commonMain/kotlin/vade/ui/destinations/AdminBindPage.kt` | `unknownSetupRequired` 状态 + 三处复位；回执写入带 `error.setupRequired`；渲染时传入 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFlowTest.kt` | 新增首绑 flag 测试；既有两条补 `setupRequired` 断言 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFormTest.kt` | 新增两版文案测试；小标题断言；回执首绑断言；构造点补参数 |
