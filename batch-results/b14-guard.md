# b14 · 护栏漏洞：测试读的源码目录没进 Gradle 任务输入

worktree `vade-client-wt/b14-g` · 分支 `tmp/b14-guard` · 基线 `ff5093c`
未跑 Gradle（本机跑不了）。P2-4 的路径对应关系用脚本核对；P2-5 是注释，改完逐句对照调用点复核。

## 1 · P2-4：把被读的那一个目录声明成 Test 的输入

`composeApp/build.gradle.kts` 里先把目录抽成一个 `val`（`systemProperty` 与 `inputs.dir` 从此共用同一个字面量，不会再各自漂），
再在同一个 `tasks.withType<Test>().configureEach {}` 里声明输入：

```kotlin
import org.gradle.api.tasks.PathSensitivity   // 新增

val vadeUnauthorizedTextSources =
    layout.projectDirectory.dir("src/commonMain/kotlin/vade/ui/destinations")

tasks.withType<Test>().configureEach {
    ...
    systemProperty("vade.src.root", layout.projectDirectory.dir("src").asFile.absolutePath)
    inputs.dir(vadeUnauthorizedTextSources)
        .withPropertyName("vadeUnauthorizedTextSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
```

### 为什么是这一条链式调用

- **`inputs.dir`**：`AdminUnauthorizedTextTest.bothScreensDelegateToThisFileInsteadOfCopyingTheLiteral`
  用 `java.io.File(root, "commonMain/kotlin/vade/ui/destinations/$file").readText()` 真读文件。
  只改那两个文件里的注释（字节码不变 → 编译产物集合不变）时，原来 Test 的输入集合完全不变，
  `from-cache`/`UP-TO-DATE` 会直接复用上一次的 PASS —— 断言一次都没跑。注释与常量写在同一
  提交里时，这个假绿是**不设防**的：护栏看着绿，其实没验。
- **`withPropertyName`**：任务输入的稳定标识。没有它，Gradle 用自动生成的 `$1`/参数名，
  重命名 Kotlin 局部变量就会改变缓存 key（无谓失效），而属性名是显式契约。
- **`withPathSensitivity(PathSensitivity.RELATIVE)`**：相对路径参与快照，换机器 / 换 checkout
  目录仍能命中缓存。若用默认的 `ABSOLUTE`，这台机器与 CI runner 的绝对路径不同，缓存永远不命中，
  等于白声明；`NONE` 则等于忽略路径（目录里改名就等于没改），断言会漏。

### 为什么只声明 `ui/destinations` 而不是整个 `src`

`src` 下任何文件（包括 `androidMain`、`wasmJsMain`、其余 30 多个 commonMain 文件）动一个字节，
都会让**全部** desktopTest 的输入快照失效、整批重跑。而被这条测试读的只有那两个文件所在的目录。
把范围收窄到 `ui/destinations` 是「输入 = 真实依赖」的最小声明：改那两个文件一定重跑（这是要的），
改别的文件不背这口锅（CI 时间不涨）。

代价（明说）：`ui/destinations` 里另外 10 个文件（`SessionsScreen.kt`、`ProfileScreen.kt` 等）改动
也会让 desktopTest 重跑一次。要再精确可以用 `inputs.files(<那两个文件>)`，但那样新增一个被读文件时
得同时在 gradle 脚本里登记，漏登记又回到「假绿」；按目录声明是「多跑一点」而不是「可能漏验」，
方向选安全的那一侧。

### 路径对应关系（本机核对过，不靠肉眼）

- 测试拼的路径：`<vade.src.root>/commonMain/kotlin/vade/ui/destinations/<file>`
- `vade.src.root` = `<composeApp>/src`
- `inputs.dir` = `<composeApp>/src/commonMain/kotlin/vade/ui/destinations`

脚本 `os.path.realpath` 对比结果：`SkillsScreen.kt → True`，`MemoryScreen.kt → True`；目录存在且
含这两个文件。即 `inputs.dir` 指向的正是测试 `readText()` 的那两个文件所在目录，不是相邻目录、
不是 `desktopMain`、不是 `admin/`。

## 2 · P2-5：选 B（保留 `= null`，把 KDoc 改成实话）

**理由：**

1. **`null` 是无害退化，`必填` 会诱导出更糟的写法。** 文案与按钮共用同一个判据
   （`hasBindEntry = onBindAdmin != null`），所以不传 = 不画按钮 = 正文自动退回「回到『我的』」那一版，
   两者永远一致。改成必填后，调用方为了少写一行会写 `onBindAdmin = {}` —— 卡片照样说
   「点下面的**按钮**」，而那个按钮点了什么都不发生。那是**真的**文案 bug（P2-5 这类），
   比「默认值暂时没人用」严重得多。
2. **删默认值并不换来更多诚实，只换来更大的改动面。** 诚实靠注释说实话即可；A 的收益是
   「编译器逼每个调用点表态」，但这个参数只有 2 个调用点、都在同一个文件里，且形态已经在
   `ProfileAdminSubpagesTest` 里钉住。收益很小，代价是把一个将来可能有用的形态封死。
3. **保留它也拦不住 A 要挡的事故。** 「有人以为存在独立目的地形态」这个误解由 KDoc 纠正
   （现在明确写了「全仓没有任何调用点传 null」），不依赖参数是否必填。

改后的 `onBindAdmin` KDoc（`SkillsScreen.kt` / `MemoryScreen.kt` 同口径）明确三件事：
形式上**只有子页**（`ProfileScreen` 的 `SkillsSubpage` / `MemorySubpage` 总是传非空回调）；
默认 `null` 只是给独立目的地形态留的口子，**目前生产与测试都没有调用点用它**；
为什么保留默认值（空 lambda 更糟）。删掉了原来那句不成立的
「null（默认）= 独立目的地形态，行为与 B9 逐字节相同」。

### 顺带修正的三处过时注释

| 位置 | 原文 | 改成 |
|---|---|---|
| `SkillsScreen.kt`（只读说明行上方，原 373–374） | 「这一行**没有**按钮（列表已经画出来了，出口在「我的」页）」 | 「这一行**没有**按钮：它只在「只读 + 列表已渲染」时出现，此时屏幕上没有错误卡，也就没有卡上那个「去绑定管理面」按钮，唯一的出口是「我的」→「绑定管理面」」 |
| `MemoryScreen.kt` `onBindAdmin` KDoc | 「null（默认）= …行为与 B9 逐字节相同」 | 同 `SkillsScreen` 口径 |
| `admin/AdminUnauthorized.kt` `ADMIN_UNAUTHORIZED_TEXT_NO_ENTRY` KDoc | 「卡里**没有**按钮（独立目的地形态，`onBindAdmin == null`）」 | 「这一帧**没有**「去绑定管理面」按钮时的正文（子页里列表已渲染的只读行；独立目的地形态若将来出现也走这一版）」 |

第三处是同类错误：这版文案**当前**的运行期消费者是技能页只读行（`phase is Content`，`hasBindEntry = false`），
不是「独立目的地形态」——那个形态目前不存在。原注释把「唯一消费者」说成了一个不存在的形态。

「这一行没有按钮」这个**事实判断**经核对仍然成立：`state.readOnly && state.phase is SkillsPhase.Content`
时屏幕上只有（可选的）「返回」、标题行和列表，没有错误卡，所以那一行确实没有出口按钮；原文错在把
「这一行没按钮」推成「出口在『我的』页」这种界面级断言（失败态下卡上就有出口）。改后限定在
「这一帧」内，判断与 `hasBindEntry = false` 一一对应。

`onBindAdmin` 的调用点复核（`grep -rn onBindAdmin`）：生产只有 `ProfileScreen.kt:529/538`
（两个都传非空 lambda，经 `SkillsSubpage`/`MemorySubpage` 到 584/600），测试里没有渲染
`SkillsScreen`/`MemoryScreen` 的调用点。所以「全仓没有调用点传 null」现在是可核对的实话。

## 3 · 只能靠 CI 验的

- **`inputs.dir(...).withPropertyName(...).withPathSensitivity(...)` 在 Kotlin DSL 里能编译**：
  `withPropertyName` / `withPathSensitivity` 都返回 `TaskInputFilePropertyBuilder`，链式调用成立；
  `PathSensitivity` 用显式 `import` 引入。本机跑不了 Gradle，编译通过与否只能看 CI。
- **缓存行为本身**：`./gradlew --build-cache --rerun-tasks=false :composeApp:desktopTest` 改一处注释后
  应当**重跑**（不再 `FROM-CACHE`）。要真正验证，得在 CI 上跑两次：第一次垦出缓存，第二次改
  `SkillsScreen.kt` 的注释再跑，看第二个日志里不是 `FROM-CACHE`。本机没法做这个往返。
- **`ui/destinations` 目录若被改名/移动**：脚本不会报错，只会在测试运行时
  `readText()` 抛 `FileNotFoundException`（那是可见的失败，不是假绿），所以风险可接受。
- 注释类改动（P2-5）不需要 CI，改完按上表逐句核对过调用点与文案判据。
