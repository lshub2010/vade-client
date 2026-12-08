# b23 · 「去设备列表删掉」对浏览器用户是死路

基线 `8c4fabb`（分支 `tmp/b23-revoke`，worktree `b23-rv`）。只改本 worktree，未 push、未切分支、
未跑 Gradle。

---

## 1. 问题

`adminBindUnreadableNextStep(setupRequired)` 原来只写「到 core 管理面的设备列表，找到刚登记的
那台设备并删掉它」。但对**只有浏览器**的用户，这条路三步全断：

- 浏览器形态的管理面是只读会话：`DevicesCard.tsx:370` 的吊销按钮按 `readOnly` 不渲染；
- 接口也调不动：`app.py:983` 对 `mode == "browser"` 的非 GET 一律 `READ_ONLY_SESSION`（吊销不在豁免表里）；
- CLI `vade admin revoke-device` 第一条就是 `_require_not_running(data_dir)`（`cli.py:187`），
  core 在跑时会直接报错。

卡片一个字没提 CLI，用户卡在「看不到按钮、接口 403」的死路上。

---

## 2. T1 + T2 · 文案（`AdminBindForm.kt`）

### 改前（`adminBindUnreadableNextStep`，基线）

```
下一步：到 core 管理面的设备列表，找到刚登记的那台设备并删掉它（它已经占了 5 个名额之一，留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 刚才那个码已经确定用掉了。
```

（`setupRequired = true` 时追加）

```
另外：你刚才在这一步设置的密码已经生效，成了这台 core 的管理员密码 —— 重绑时要用它验证，别换一个。
```

（两版都追加）

```
如果反复出现，把客户端升到最新版本。
```

### 改后（`AdminBindForm.kt:447-470`）

```
下一步：到 core 管理面的设备列表，找到刚登记的那台设备并吊销它（它已经占了 5 个名额之一，留着也不能用）；然后回 core 取一个新的邀请码重新绑定 —— 刚才那个码已经确定用掉了。
如果手里只有浏览器（只读会话的设备列表里没有吊销按钮），就在 core 那台机器上停掉 core 服务，再跑 `vade admin revoke-device --id <设备 id>`，最后重新启动 —— 服务还在跑时这条命令会直接报错。设备 id 就是设备列表里显示的 fp8，去掉空格。
```

（`setupRequired = true` 与结尾两句保持不变，B19 的「密码已经生效」没有动。）

要点：

- **给出了具体命令** `vade admin revoke-device --id <设备 id>`；
- **写清了停服前提**，并说明在跑时会报错（`_require_not_running` 的真实行为）；
- **写明了设备 id 从哪拿**：设备列表里显示的 fp8 与 `device_id` 是同一个值
  （`core/vade/admin/devices.py` 的 `add()`：`device_id = sha256(raw)[:16]`、`fp8 = sha256(raw)[:16]`），
  去掉分组空格即可；
- 用词统一为 **「吊销」**（管理面按钮文案），不再混用「删掉」。顺带对齐了两处同流程的用户可见文案：
  - `adminBindUnknownNextStep` 的「已登记就删掉那台设备」→「已登记就吊销那台设备」；
  - `BindError.DeviceLimit` 的「先…删掉一台不再使用的设备」→「先…吊销一台不再使用的设备」。
  `AdminBindForm.kt` 内已无用户可见的「删掉」。

---

## 3. `adminBindNotSavedDetail` 核实结果

**含 deviceId**（`AdminBindForm.kt:642-643`）：

```kotlin
fun adminBindNotSavedDetail(session: BindSession): String =
    "设备 ${session.deviceId}（${session.label}）已在 core 登记，本机没有凭据。"
```

它在 `AdminBindPage.kt:432` 被直接画到「绑定成功但没存下凭据」那张卡上，用户能看到完整设备 id。

**但要注意一个任务书前提与代码的偏差**：`BoundButUnreadable`（2xx 读不懂）走的是 `failure` 卡，
`boundSession` 为 null、`notSaved` 也为 null，所以**这张卡并不会画 `adminBindNotSavedDetail`** ——
它只画 `adminBindErrorDetail(error)`（解析失败的本地原因），不带设备 id。
`BoundButUnreadable` 本身也只有 `detail` + `setupRequired` 两个字段，客户端拿不到 id。

因此本次在文案里补了 id 的来源（列表里的 fp8），保证命令可执行；没有为此改 `BindError` /
`AdminBindFlow` 的解析（best-effort 解析 2xx 响应体属于另一项改动）。

---

## 4. T3 · 测试（`AdminBindFormTest.kt`，未删任何测试）

- `anUnreadableReplyTellsTheUserToDeleteTheDeviceAtTheCore`：
  - 「删掉」断言 → 「吊销」；
  - 新增：含 `浏览器`、`revoke-device`、`--id`、`停`、`fp8`；并断言**不含**「删掉」。
- `aFirstBindThatCouldNotBeReadSaysThePasswordIsAlreadyInEffect`：
  - 首绑的 `已经生效` 改为精确的 `密码已经生效`（B19 成果保留）；
  - 两版（首绑 / step-up）都新增 `revoke-device` 与 `停` 断言。
- `theThreeKindsOfUnknownEachSayWhyTheyDoNotKnow`：
  - `unreadableNextStep` 的「删掉」→「吊销」，并新增 `revoke-device` 断言（回执卡同入口）。

---

## 5. 真跑输出

```bash
cd /root/.hermes/cache/scratch/b8
sed -i 's|REPO=.*|REPO=/root/HermesWorkspace/vade-client-wt/b23-rv|' run14.sh
bash run14.sh /tmp/v23 /tmp/t23
```

```
JUnit version 4.13.2
.............................................................................................................
Time: 4.605

OK (109 tests)
```

基线 109 条，全绿。

## 6. 变异

把「停掉服务」那半句删掉（`就在 core 那台机器上停掉 core 服务，` → `就在 core 那台机器上，`），
重跑：

```
There were 2 failures:
1) aFirstBindThatCouldNotBeReadSaysThePasswordIsAlreadyInEffect(vade.ui.admin.AdminBindFormTest)
   java.lang.AssertionError: 两版都要说明先停服：下一步：…就在 core 那台机器上，再跑 `vade admin revoke-device --id <设备 id>`…
2) anUnreadableReplyTellsTheUserToDeleteTheDeviceAtTheCore(vade.ui.admin.AdminBindFormTest)
   java.lang.AssertionError: 必须先停掉 core，否则 CLI 会报错：下一步：…就在 core 那台机器上，再跑 `vade admin revoke-device --id <设备 id>`…

Tests run: 109,  Failures: 2
```

恢复原文后重跑：`OK (109 tests)`。

---

## 7. 哪些靠 CI

- 本机 `run14.sh` 只编译并跑了 `commonMain` 的 `AdminBindForm.kt` / `AdminBindFlow.kt` 等纯逻辑
  与 `AdminBindFormTest` / `AdminBindFlowTest` / `AdminTokenStoreTest` / `AdminBindAttemptTest`；
  **Compose UI（`AdminBindPage.kt`、`AdminBindPageTest.kt`）本机未编译**，靠 CI 的 `client` job
  （desktopTest）验证。本次未改这些文件，`adminBindErrorNextStep` 签名未变，风险仅在文案渲染。
- Android / iOS 全量构建未跑，靠 CI。

---

## 8. 改动文件

| 文件 | 改动 |
| --- | --- |
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminBindForm.kt` | 下一步文案增加 CLI 吊销路径 + 停服说明 + fp8→设备 id 说明；KDoc 记录浏览器只读死路；删掉→吊销对齐两处 |
| `composeApp/src/desktopTest/kotlin/vade/ui/admin/AdminBindFormTest.kt` | 同步断言（吊销 / revoke-device / 停 / fp8 / 密码已经生效），新增变异可捕获的断言 |
