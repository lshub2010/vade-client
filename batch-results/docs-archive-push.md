# 文档归档 + 全量推送交付报告

日期：2026-12-13
执行者：子代理（docs-archive-push）
仓库：`/root/HermesWorkspace/vade-client`（main 工作区）
远程：`lshub2010/vade-client`（PUBLIC）

---

## 一、归档决策表

| 文档 | 决策 | 依据（`文件:行号` / 内容摘录） |
|---|---|---|
| `docs/visual-language.md` | **归档** → `docs/archive/visual-language-2026-11-15.md` | ① `:5` 「本文件是 `vade-client` 的视觉单一来源……**实现落在 `skin/material/`**，`miuix` / `glass` 皮肤必须遵守同一套 token」—— 实测 `composeApp/src/commonMain/kotlin/vade/ui/skin/` **不存在**（`skin` / `skin/material` / `skin/miuix` 三个目录全部 ABSENT）。② `:232` 「用 **Haze 2.1.0**（`dev.chrisbanes.haze:haze-blur`）」—— 与 `ANDROID-UI-REFACTOR.md:508` 第 8 轮授权「**移除 `haze`**」直接冲突，新方案 `:117` 定液态玻璃一律用 `backdrop:2.0.2`。③ `:135` 引用用户旧原话「**要 miuix 的风格，但是也要新颖高级**」—— 已被第 6/7 轮要求取代（`ANDROID-UI-REFACTOR.md:424-441`：Miuix 的 `Glass*` 系列不许用）。④ `:122` 仍按 `skin/material/` + `skin/miuix` + `skin/glass` 三皮肤组织 token。 |
| `docs/DEVELOPING.md` | **归档** → `docs/archive/DEVELOPING-2026-11-15.md` | ① 仓库结构图 `:16-:18` 列 `skin/`（C-09 11 个组件接口）、`skin/material/`、`skin/miuix/`，`:19` `shell/`、`:20` `destinations/`、`:25` `component/liquid/` —— 六处实测全部 ABSENT。② 防回退约束 `:94` 「`Skin.kt` **恰好 11 个** `@Composable fun`」与 `:96` 「见 `GlassStructureGuardTest`」—— 实测 `find composeApp/src -name Skin.kt -o -name GlassStructureGuardTest.kt` 返回 **0**。③ 构建矩阵 `:59` 「Compose Multiplatform \| 1.12.0」，实际 `build.gradle.kts:17` 为 **1.13.0**；`:60` 桌面 JVM 目标 17 仍对，但整体矩阵已过期。④ `:145` 指向 `visual-language.md`（本次同批归档）。 |
| `docs/ENVIRONMENT.md` | **归档** → `docs/archive/ENVIRONMENT-2026-11-15.md` | ① 矩阵表 `:35` 「Kotlin \| **2.4.20**」，实际 `build.gradle.kts:15` 为 **2.5.0**。② `:43` 「Miuix \| **0.9.4**」，实际 `composeApp/build.gradle.kts:160` 为 **0.9.5-rc05**（`android-rewrite` 上已到 rc06）。③ `:44` 「Haze \| **2.1.0**」—— 新方案已授权移除 haze。④ `:86` 「`tmp/c-agp10` worktree 已存在（worktree 列表实测可见）」—— 实测 `git worktree list \| grep c-agp10` 返回 **0 命中**，该 worktree 已不存在。⑤ `:23` 「届时正解：拆出独立 androidApp 模块」—— A0 已完成该拆分，此处仍是「将来时」。 |
| `docs/QUICKSTART.md` | **保留** | 内容是「怎么从零跑起来 + 常见错误解法」，不描述架构。核对：`:12-:16` 命令（`desktopMainClasses` / `run` / `desktopTest` / `assembleDebug` / `compileKotlinWasmJs`）全部仍有效（`settings.gradle.kts:38` 仍 `include(":composeApp")`）；`:226-:338` 七个常见错误（SDK location / Gradle 版本 / MSYS 双前缀路径 / 构建缓存假绿灯 / daemon 旧环境变量 / `:composeApp:tasks` 怪癖 / 插件版本警告）全是环境层问题，与 UI 架构无关，全部仍然成立。⚠ 仅有一处过期：`:131` 仍写 `--skin=miuix` 等旧旗标，而 `Main.kt:33-35` 明确「旧 UI 的旗标（`--skin=` / `--bar=` / `--search=` / `--open=` / `--chat=` / `--showcase=` / `--motion-probe`）随旧 UI 一起删除」。该行属于局部失效而非整篇作废，**保留**并在报告末「未完成项」记为待修。 |
| `docs/rfc/RFC-0011-inputbar-split.md` | **保留** | RFC 是历史留痕，`status: proposed`、`date: 2026-11-14`，记录 C-09 组件 11→12 的决策过程与三个槽位的撞车现场。它描述的是**当时**的实现问题（`skin/material/MaterialParts.kt` 等），这正是历史记录应有的样子，不应按现状改写。`:53` 引用「视觉规范 v2 原文（docs/visual-language.md）」是**引述历史**，不是活链接，无需改。 |
| `docs/batch-results/b1-client-admin.md` / `b3-client-memory.md` / `b4-skill-proposed.md` | **保留** | 批次报告是历史记录（对应 `tmp/b1-*` / `tmp/b3-*` / `tmp/b4-*` 分支的交付证据），按任务约定不归档。 |
| `docs/ANDROID-UI-REFACTOR.md` | **保留，内容零改动** | 活文档，红线禁止修改。核对：`git log --oneline -3 -- docs/ANDROID-UI-REFACTOR.md` 最新提交仍是 `5f8843c`（本次未触碰）。 |

### 归档方式确认：全部是 rename，不是 delete

`git mv` 三个文件后，`git status --short` 输出：

```
R  docs/DEVELOPING.md -> docs/archive/DEVELOPING-2026-11-15.md
R  docs/ENVIRONMENT.md -> docs/archive/ENVIRONMENT-2026-11-15.md
R  docs/visual-language.md -> docs/archive/visual-language-2026-11-15.md
```

提交后 `git show --name-status --find-renames ab0b179` 的真实输出：

```
M	README.md
M	README.zh-CN.md
M	docs/QUICKSTART.md
R097	docs/DEVELOPING.md	docs/archive/DEVELOPING-2026-11-15.md
R100	docs/ENVIRONMENT.md	docs/archive/ENVIRONMENT-2026-11-15.md
R100	docs/visual-language.md	docs/archive/visual-language-2026-11-15.md
```

`R097` / `R100` = 相似度 97% / 100%，git 判定为**重命名**。`ENVIRONMENT` 与 `visual-language` 正文 **100% 原样**（0 行改动），`DEVELOPING` 97% 是因为我修了它内部三条指向链接（见下）。**没有任何文件被删除。**

### 顺带修掉的失效链接

归档会让引用它们的链接变死链，因此同步修正（均为链接文本替换，不改内容语义）：

| 文件 | 改动 |
|---|---|
| `README.md:195-197` + `:173` | 三条 `docs/DEVELOPING.md` / `docs/ENVIRONMENT.md` / `docs/visual-language.md` 链接改指 `docs/archive/*-2026-11-15.md`，并新增一行指向 `docs/ANDROID-UI-REFACTOR.md`（标注 current design authority） |
| `README.zh-CN.md:195-197` + `:173` | 同上，中文表述 |
| `docs/QUICKSTART.md:349` | 「动矩阵前先读 `docs/ENVIRONMENT.md`」→ `docs/archive/ENVIRONMENT-2026-11-15.md` |
| `docs/archive/DEVELOPING-2026-11-15.md:143-145` | 自身「进一步阅读」表：`QUICKSTART.md` → `../QUICKSTART.md`（同级目录已变），另两条指向同目录归档件 |

校验：`grep -rn "docs/DEVELOPING.md\|docs/ENVIRONMENT.md\|docs/visual-language.md" --include=*.md .` 现在只剩 `docs/rfc/RFC-0011-inputbar-split.md:53` 一处，且那是历史引述（「视觉规范 v2 原文（docs/visual-language.md，v2 · 2026-11-14）」），**故意保留不改**。

---

## 二、提交

`main` 上本次新增 2 个提交（叠在原有 8 个 docs 提交之上，共 10 个领先 `16d611f`）：

```
31229b2 docs: 入库 Android UI 重构验收基准表（340 条功能盘点）
ab0b179 docs: 归档三份与新重构方案冲突/过时的文档到 docs/archive/
5f8843c docs: 记录第 9 轮子代理模型分派规则（前端 minimax / 后端 deepseek）
6a8ece3 docs: 写入 emil 设计工程口径与动效审核 10 条标准（Compose 翻译版）
cc671e1 docs: 记录第 8 轮授权（四项按建议执行 + UI 排版结构由父代理负责 + 实用清楚简约总纲）
79966c3 docs: 整理 Android 端 UI 重构实施方案（范围/技术栈/删留边界/功能覆盖/视觉规范/分棒/验收/风险）
c0c525e docs: 记录第 7 轮液态玻璃口径（统一用 backdrop 套 Miuix 组件，Miuix Glass 系列不用）
78aaa49 docs: 记录第 5 轮技术栈定稿（Miuix 0.9.5-rc06 + backdrop 2.0.2，版本全升最新）
615974f docs: 记录第 4 轮验收标准（代码能跑 + 子代理读代码审视觉），子代理模型改为 auto/minimax-m4
4258a72 docs: 建立 Android 端 UI 重构需求收集文档（活文档，含现状基线与三分支规划）
```

验收基准表提交内容：`batch-results/ui-feature-inventory.md`，**1,042 行 / 81,277 字节**（`wc -l -c` 实测），`git show --stat` 显示 `1 file changed, 1042 insertions(+)`。`git check-ignore` 确认未被忽略。

---

## 三、推送对照表（前后 sha）

| 分支 | 推送前远程 sha | 推送后远程 sha | 本地 sha | 结果 |
|---|---|---|---|---|
| `main` | `16d611f51c3b22343138ba886bde95fd229e052e` | `31229b267d76000588e20770b021bea94c86a60e` | `31229b267d76000588e20770b021bea94c86a60e` | ✅ 一致（fast-forward `16d611f..31229b2`） |
| `android-rewrite` | 不存在（`ls-remote` 零命中） | `bdad68153125091a24ee3ac2acf45f19bb88f4e0` | `bdad68153125091a24ee3ac2acf45f19bb88f4e0` | ✅ 一致（new branch，3 个提交） |
| `desktop-rewrite` | 不存在 | `16d611f51c3b22343138ba886bde95fd229e052e` | `16d611f51c3b22343138ba886bde95fd229e052e` | ✅ 一致（new branch，占位） |
| `web-rewrite` | 不存在 | `16d611f51c3b22343138ba886bde95fd229e052e` | `16d611f51c3b22343138ba886bde95fd229e052e` | ✅ 一致（new branch，占位） |
| `tmp/a0-arch` | 不存在 | `3904b13bebac59b6bd807edd471cc2056b7f2fd5` | `3904b13bebac59b6bd807edd471cc2056b7f2fd5` | ✅ 一致（new branch，10 个提交） |
| `tmp/a1-ds` | 不存在 | `a123373fffbe81d8bbce7c432f1806745d7399a0` | `a123373fffbe81d8bbce7c432f1806745d7399a0` | ✅ 一致（new branch，11 个提交，**含半成品**） |

推送前已 `git ls-remote --heads origin` 全量核对：远程有 `main` + 约 90 个 `tmp/*` 旧分支 + `ci/gradle` + `fix/b7-review`，**六个目标分支名全部零命中**，无覆盖风险，未使用任何 `--force`。

`git status --short --branch` 各分支均干净：

```
## main...origin/main        （无 ahead/behind 标记）
/root/HermesWorkspace/vade-client                       0 个未提交改动
/root/HermesWorkspace/vade-client-wt/android-rewrite    0
/root/HermesWorkspace/vade-client-wt/a1-ds              0
```

逐分支 sha 相等性校验（`git rev-parse <b>` vs `git ls-remote --heads origin refs/heads/<b>`）：

```
OK   main              31229b267d76000588e20770b021bea94c86a60e
OK   android-rewrite   bdad68153125091a24ee3ac2acf45f19bb88f4e0
OK   desktop-rewrite   16d611f51c3b22343138ba886bde95fd229e052e
OK   web-rewrite       16d611f51c3b22343138ba886bde95fd229e052e
OK   tmp/a0-arch       3904b13bebac59b6bd807edd471cc2056b7f2fd5
OK   tmp/a1-ds         a123373fffbe81d8bbce7c432f1806745d7399a0
```

### `desktop-rewrite` / `web-rewrite` 该不该推 —— 决定：推

理由：用户第 2 轮要求「VadeClient 应该要有**三个分支**」（`ANDROID-UI-REFACTOR.md:197` 起第 2 轮记录），`ANDROID-UI-REFACTOR.md:167-178` §1.9 明确列出三支并注明「⚠ 三个分支远程都不存在，全是本地分支，**从未推送**」—— 这条是本次要消除的状态。两支 HEAD 均为 `16d611f`（与 `origin/main` 原 sha 相同，且 `16d611f` 是 `main` 的祖先），推上去是**零新提交的占位分支**，不产生任何 diff、不覆盖任何东西。作用是把「三分支已建立」这件事在远程落实，后续 `desktop-rewrite` / `web-rewrite` 开工时直接在远程分支上接续，不必再解释分支从哪来。副作用仅是多两个与 `origin/main` 同 sha 的分支名。

> 注：我推的是 `16d611f`（文档记载的建支点），**不是** `main` 的最新 sha。这样两支与 §1.9 的记载严格一致，且不把 main 的 10 个 docs 提交算进重写线。

---

## 四、`tmp/a1-ds` 含未验证半成品 —— 明确说明

⚠ **`tmp/a1-ds` 的 HEAD `a123373` 是未验证的半成品，不是完成的工作。**

提交原文：`wip(a1-ds): 设计系统底座半成品（5 文件，棒被中断，未验证编译）`

- 该棒（A1 设计系统底座）被中断，**从未验证编译**。
- 涉及 5 个文件，均在 `androidApp/src/main/kotlin/vade/android/design/` 下：`glass/BackdropSupport.kt`、`glass/VadeGlass.kt`、`motion/VadeMotion.kt`、`theme/VadeTheme.kt`、`tokens/VadeTokens.kt`。
- 分支名带 `wip`、提交信息带 `wip` 与「未验证编译」，**任何人读提交历史都能立刻看出状态**，不会被误当已交付。
- 它叠在 `tmp/a0-arch` 的 `3904b13` 之上（11 个提交 = a0-arch 的 10 个 + 这 1 个 wip）。
- 推送它符合「保留现场、便于后续接续」的意图，但**不得在任何验收/进度汇报里被算作 A1 已完成**。

`tmp/a0-arch`（`3904b13`）则是**已验证的工作**：含 A0 架构拆分（`:core` + `:composeApp` + `:androidApp` 三模块）、A0b CI/release 修复，以及 2 份批次报告（`batch-results/a0-arch.md`、`a0b-ci-fix.md`）。

---

## 五、遇到的坑

### 1. ⚠ `workflow` scope 警告与实际不符 —— 推送成功，未遇到拒绝

任务背景提示「`gh` token 缺 `workflow` scope，推 workflow 文件会被拒」。**实测不成立**：

```
$ gh auth status
  ✓ Logged in to github.com account lshub2010
  - Token scopes: 'gist', 'read:org', 'repo', 'workflow'
```

`tmp/a0-arch` 与 `tmp/a1-ds` 都改了 `.github/workflows/ci.yml` + `.github/workflows/release.yml`，两个分支**都推送成功**：

```
 * [new branch]      tmp/a0-arch -> tmp/a0-arch
 * [new branch]      tmp/a1-ds -> tmp/a1-ds
```

并已用 API 回读确认 workflow 文件真的落在远程（不是只推了 git 对象）：

```
$ gh api repos/lshub2010/vade-client/contents/.github/workflows/ci.yml?ref=tmp/a0-arch
ci.yml   6205   512f75a8c1c0039eff3b409f0a5ed0f4fc135ce1
$ gh api .../release.yml?ref=tmp/a0-arch
release.yml   7175
```

**结论：本次没有 workflow scope 被拒的情况。** 后续若换 token，仍需重核这一项。

### 2. `tmp/a0-arch` worktree 有 1 个未跟踪文件（非本次产生，未处理）

`/root/HermesWorkspace/vade-client-wt/a0-arch` 有 `?? batch-results/a0-contract-guard-review.md`。这不在本次任务范围（我只处理 main 工作区 + 推送既有提交），**未 add、未 commit、未删除**。它的存在使该 worktree 的 `git status --porcelain` 计数为 1，但**不影响分支 HEAD 与远程一致**（`3904b13` 双方相等）。建议父代理后续决定是否入库。

### 3. `desktop-rewrite` / `web-rewrite` 的 upstream 未设置

`git rev-list --left-right --count origin/<b>...<b>` 对四个新推分支报 `no tracking`，因为 `git push` 未带 `-u`，本地分支没设 upstream。**不影响正确性**（sha 已逐个比对相等），只是 `git status` 不会显示 ahead/behind。未主动改 upstream，因为 `android-rewrite` 在 §1.8 第 7 步被父代理**刻意解除**过 upstream（改为独立分支线），我不想擅自恢复该类状态。

### 4. 归档后死链（已修）

`git mv` 只搬文件不改引用。若不管，README 的三条文档链接、QUICKSTART 的一条、归档件自身的三条都会指向不存在的路径。已按「一、归档决策表」末的表格全部修正。

---

## 六、未完成项（如实列出）

1. **`docs/QUICKSTART.md:131` 的旧旗标未改**：该行仍写 `--skin=miuix` / `--bar=fixed|floating|blur` / `--open=` / `--chat=` / `--search=` / `--motion-probe`，而 `composeApp/src/desktopMain/kotlin/vade/ui/Main.kt:33-35` 已注明这些旗标「随旧 UI 一起删除」。本次只改了同文件的 `:349`（ENVIRONMENT 链接）。**保留整篇但留了这一处局部过期**，因为改它属于「更新构建文档内容」而非「归档」，超出本任务授权范围，且需要确认新旗标集合（现役的是 `--dest=` / `--size=` / `--panel=` / `--dark` / `--gallery` / `--light` / `--reduce-motion`）—— 建议单独一棒修。
2. **`docs/archive/` 在 `main` 上原本不存在**，由 `git mv` 自动创建（`mkdir -p` + `git mv`）。`android-rewrite` 分支上已有的 `docs/archive/UI-REWRITE-HANDOFF-2026-12-11.md` 与本目录是两条分支上各自的历史，**未做合并**（任务红线禁止 merge）。
3. **未跑任何编译/测试**：本次改动纯文档（3 个 rename + 4 个 .md 链接修正 + 1 个 .md 新增），未触碰 `composeApp/` / `core/` / `androidApp/` 源码或构建脚本。校验：`git diff --name-only origin/main~1..main` 只列出 `.md` 文件，`git diff --name-only` 对 `composeApp/src` / `*.kt` / `*.kts` 零命中。
4. **未开 PR、未 merge、未删分支、未强推** —— 按红线执行，只 `git push`。

---

## 附记：本报告自身的提交

本报告（`batch-results/docs-archive-push.md`）作为**紧随其后的一个独立提交**推入 `main`。因此上表「推送后远程 sha」记录的是**文档推送完成那一刻**的状态（`31229b2`），而 `main` 的最终 sha 会比它多一个提交（即本报告）。两者与远程始终相等，核对方式不变：

```bash
git rev-parse main
git ls-remote --heads origin refs/heads/main
```

---

## 七、红线遵守自查

| 红线 | 状态 |
|---|---|
| 不删任何文件 | ✅ 三个归档件均为 `git mv`，`git show --name-status` 显示 `R097` / `R100` / `R100`，零 `D` |
| 不改 `docs/ANDROID-UI-REFACTOR.md` | ✅ 该文件最新提交仍是 `5f8843c`，本次两个提交未包含它 |
| 不碰 `:composeApp` / `:core` / `:androidApp` 源码 | ✅ `git diff --name-only` 对 `composeApp/src`、`*.kt`、`*.kts` 零命中 |
| 不 merge / 不开 PR / 不删分支 | ✅ 只有 6 次 `git push`，全部无 `--force` |
| 不 `git add .` / `git add -A` | ✅ 逐文件 `git add`：3 个 archive 路径 + README.md + README.zh-CN.md + docs/QUICKSTART.md；第二个提交单独 `git add batch-results/ui-feature-inventory.md` |
| 推送前核对目标与远程状态 | ✅ 先 `ls-remote --heads origin` 全量确认六个分支名零命中 |
| 每完成一个子项就 commit | ✅ 归档 → commit `ab0b179`；基准表 → commit `31229b2`；代码提交均早于本报告 |
