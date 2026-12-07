# B10 · 未授权卡：文案指向 App 内绑定入口 + 卡上加可点出口

分支 `tmp/b10-unauth-cta`（基线 `10b9f78`，已含 B9）。未跑 Gradle，未 push。

## 改了哪些文件

| 文件 | 改动 |
|---|---|
| `composeApp/src/commonMain/kotlin/vade/ui/admin/AdminUnauthorized.kt`（新增） | 未授权卡正文的两版常量 + 纯函数 `adminUnauthorizedText(hasBindEntry)`、按钮标签 `ADMIN_BIND_ENTRY_LABEL = "去绑定管理面"`。**不 import 任何 Compose 类型**，所以这一支本机能真跑。 |
| `destinations/SkillsScreen.kt` | `SKILLS_UNAUTHORIZED_TEXT` 改成 `= ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY`（名字保留：既有测试/文档的钉子）；新增形参 `onBindAdmin: (() -> Unit)? = null`；未授权失败卡正文按「有没有按钮」选口径，并在 `onBindAdmin != null` 时画 `skin.Button("去绑定管理面", BtnStyle.Text)`；`Content + readOnly` 那行常驻说明固定用「无入口」口径（那里没有按钮）。 |
| `destinations/MemoryScreen.kt` | 同上，`MEMORY_UNAUTHORIZED_TEXT` 与技能页**同源**（原来两处逐字重复）。 |
| `destinations/ProfileScreen.kt` | 打开/关闭绑定子页收敛成 `openAdminBind(origin)` / `closeAdminBind()` 两个本地 lambda；`SkillsSubpage` / `MemorySubpage` 各加 `onBindAdmin` 形参并透传；新增私有 `enum AdminBindOrigin { Skills, Memory }` 记住「从哪张卡进来的」。 |
| `desktopTest/.../admin/AdminUnauthorizedTextTest.kt`（新增） | 3 条纯逻辑测试：有入口口径 / 无入口口径 / 两页常量同源。 |
| `desktopTest/.../destinations/ProfileAdminSubpagesTest.kt` | 原来断言 `SKILLS_UNAUTHORIZED_TEXT` / `MEMORY_UNAUTHORIZED_TEXT` 的地方改成 `ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY`（子页形态真的有按钮，正文就该说「点下面」——**更新钉子，不是删断言**）；新增 2 条导航测试：点「去绑定管理面」→ 绑定子页打开且技能 / 记忆子页离开组合。 |

文案（真跑输出）：

```
无入口：未授权：这台设备还没绑定管理面。回到「我的」→「绑定管理面」完成绑定后重试。
有入口：未授权：这台设备还没绑定管理面。点下面的「去绑定管理面」完成绑定后重试。
```

## T2 的回调设计理由

1. **默认 `null` ⇒ 行为逐字节不变。** `SkillsScreen` / `MemoryScreen` 首先是独立目的地（B2/B3 形态，自己在 `remember(api)` 里持状态机）。给它们加一个**必填**的导航回调会强迫所有调用方（包括将来的预览/渲染测试/独立目的地）凭空接一根线，还会把「未授权」变成「必须由宿主决定怎么走」。默认 `null` = 不画按钮 + 正文退回旧口径，独立形态的最小差异就是零。
2. **两个页面各自不知道「设置页在哪里」。** 回设置页的绑定子页是 `ProfileScreen` 的私有状态（5 个 `show*`），技能页没有也不该有这个知识；它只知道「有一次机会把这个动作交给宿主」。这跟 `onBack` 已经是同一个模式（B5 就用了 `onBack: (() -> Unit)? = null`），没有引入第二种约定。
3. **正文与按钮用同一个判据。** `body = adminUnauthorizedText(hasBindEntry = onBindAdmin != null)`，按钮的 `if` 也用同一个条件 —— 文案说「点下面的按钮」时下面一定真有按钮。判据留在渲染层：状态机只知道「未授权」这个事实，它不知道宿主接没接线（也不该知道，否则 `SkillsUiState` 要带一个 UI 形态位）。
4. **零请求契约不受影响。** 回调只做导航（`showSkills = false; showAdminBind = true`），不碰 `AdminApi`。「未授权时零网络请求」仍由 `AdminClient`（`token ?: return Unauthorized`）撑着，`noCredentialMeansZeroNetworkRequests` 那条会计数的断言原样保留（只换了它断言的文案）。
5. **绑定成功后回到原页。** `bindOrigin` + `bindBound`：从技能卡进来、绑定成功、关掉绑定页 → 重新打开技能页（此时 `adminBindingVersion++` 已让 `effectiveAdminApi` 换新，页面直接读出真实列表）。取消则回「我的」，不把用户塞回一张还是未授权的卡里。

## 子页切换逻辑：不会两个子页同时可见

- 五个子页（关于 / 换 core / 技能 / 记忆 / 绑定）是同一个 `Box` 里的**同级覆盖层**，各是一个 `if (show*)` 块 + 各一层 `BackLayer`。原先 `showAdminBind = true` 是直接赋值：若从技能卡里点，`showSkills` 仍是 true → 两页叠着、两层 `BackLayer`，Esc 一次只退一层。
- 现在只有 `openAdminBind(origin)` 一个开页入口，它**先** `showSkills = false; showMemory = false` **再** `showAdminBind = true`；`closeAdminBind()` 只开一页（要么回原页，要么什么都不开）。设置页那一行的 `onClick` 也改走 `openAdminBind(null)`（顺带清掉上次的 `bindBound`/`bindOrigin`）。
- 新增的两条导航测试钉住了这一点：点「去绑定管理面」之后，`ADMIN_UNAUTHORIZED_TEXT_WITH_ENTRY` 的节点数必须是 0（子页已离开组合）、`"技能"` 只剩「我的」页那一个入口。

## 哪些只能靠 CI 验

- **所有 Compose 层**：按钮画不画、按钮在卡里的位置、点下去之后子页替换、绑定成功回到原页。本机没有 Gradle（任务要求不跑），也没有可用的 Compose 编译 classpath。
- 新增/改写的 5 条 desktopTest（2 条导航 + 3 条纯文案里的 2 条 Compose 无关的也走 Gradle 的 test 任务）。
- 我只能做**解析级**检查：用 `kotlin-compiler-embeddable` 以空 classpath 编这 6 个文件，`expecting / unexpected tokens / syntax error` 计数为 **0**（其余报错全是空 classpath 造成的 `unresolved reference` / 无法推断泛型）。这是「语法能过」，**不是类型检查**，不能替代 CI。

## 本机真跑过的部分

`admin/AdminUnauthorized.kt` 是纯 Kotlin（零 Compose import），用 kotlinc-embeddable 真编真跑：

```
ok   withEntry==const / names the button / says 点下面 / has no 回到
ok   noEntry==const / names 我的 / names 绑定管理面 / has no 点下面
ok   both versions differ / no core-wizard wording
ok   const alias            ← const val X: String = 另一个 const val（两个 Screen 用的写法）
```

最后一项是特意验的：`const val SKILLS_UNAUTHORIZED_TEXT: String = ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY` 这种「const 引用 const」必须编译期成立，否则两个 Screen 都得退回写字面量。

## 已知的取舍

- `Content + readOnly(Unauthorized)` 那条常驻说明**没有**按钮（固定「无入口」口径）。实际上这条分支基本不可达：没有 token 时 `listSkills()` 直接返回 `Unauthorized` 而不是列表，走到 `Content` 说明 token 是好的。为它单独画一个按钮只会多一条没人走的路。
- 绑定页绑定成功后停在回执，`bindBound` 在关页时才被消费；用户若在回执上点「返回」，会回到原页（此时已拿到 token）。
