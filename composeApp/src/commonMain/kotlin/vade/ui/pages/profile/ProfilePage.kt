package vade.ui.pages.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import vade.ui.app.BackPage
import vade.ui.app.LocalConnectionManager
import vade.ui.app.LocalWorkspaceAdmin
import vade.ui.app.LocalWorkspaceDiagnostics
import vade.ui.app.LocalWorkspaceProtection
import vade.ui.app.WorkspaceProtectionDetail
import vade.ui.buildconfig.VadeBuildConfig
import vade.ui.ds.components.GlassCard
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import vade.ui.app.LocalWorkspaceMode
import vade.ui.app.LocalReduceTransparency
import vade.ui.app.WorkspaceMode
import vade.ui.pages.PageDivider
import vade.ui.pages.PageListCard
import vade.ui.pages.PagePill
import vade.ui.pages.PageRow
import vade.ui.pages.PageSectionLabel
import vade.ui.pages.PageStatusCard
import vade.ui.pages.PageSubpageHeader
import vade.ui.pages.PageSwitchRow
import vade.ui.pages.PageText
import vade.ui.pages.PageTone
import vade.ui.pages.memory.FakeMemorySource
import vade.ui.pages.memory.MemoryPage
import vade.ui.pages.memory.MemorySource
import vade.ui.pages.skills.FakeSkillsSource
import vade.ui.pages.skills.SkillsPage
import vade.ui.pages.skills.SkillsSource

/**
 * 我的 · 设置页（第 4B 棒）。
 *
 * 与旧 `destinations/ProfileScreen.kt`（828 行，全仓最大）的对照：
 *
 * | 旧页功能 | 本页落点 |
 * |----------|----------|
 * | 账户 / 连接信息 | [AccountCard]：名称、现状、core 地址、设备、管理面状态 |
 * | 皮肤切换（material / miuix / glass） | [AppearanceCard]：令牌跟随皮肤，明暗独立 |
 * | 主题（跟随系统 / 亮 / 暗） | [VadeThemeMode] 三枚 chip，写入组合根（真的换 `VadeTheme`） |
 * | 底栏样式（停靠 / 悬浮 / 模糊） | [AppearanceCard]：保留偏好，大屏映射到导航栏或工作台底部 |
 * | 动态取色 | 开关（Android 12+ Monet；其余端回落默认配色） |
 * | 默认模型选择器 | 行内说明 + 状态；选择器随真模型清单接入（不画假列表） |
 * | 技能 / 记忆入口 | 两行入口 → 全屏子页（[SkillsPage] / [MemoryPage]），同一返回栈 |
 * | 绑定管理面 | 行入口 → 子页（本棒只报告状态与后续路径，不收集假凭据） |
 * | 连接 / 更换 core | 行入口 → 子页（同上） |
 * | 关于 / 版本 / 许可 | 行入口 → 子页，版本与构建时间取自 `VadeBuildConfig` |
 * | 设备与通知（旧页灰行） | 并入「偏好」开关组，不画灰按钮 |
 *
 * 子页是**同级覆盖层**而不是叠加：同一时刻只有一个 `subpage` 非空，打开另一个是替换。
 * 每一层都登记 `BackPage`，所以 Esc / 系统返回先退子页、再退页面，不会直接退出 App。
 *
 * @param account 账户 / 连接信息（默认未配对）。
 * @param themeMode 当前主题模式（状态由组合根持有，改动立刻作用于整个 App）。
 * @param dynamicColor 当前是否启用动态取色。
 * @param systemDark 系统当前是否暗色（只在「跟随系统」时展示，让 chip 的结论可核对）。
 * @param skillsSource / memorySource 子页数据缝；`null` = 各自 remember 一个假源。
 */
@Composable
fun ProfilePage(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onScrollOffsetChange: ((Float) -> Unit)? = null,
    account: ProfileAccount = ProfileAccount(),
    themeMode: VadeThemeMode = VadeThemeMode.FollowSystem,
    onThemeModeChange: (VadeThemeMode) -> Unit = {},
    dynamicColor: Boolean = false,
    onDynamicColorChange: (Boolean) -> Unit = {},
    systemDark: Boolean = false,
    skillsSource: SkillsSource? = null,
    memorySource: MemorySource? = null,
    /** FR-8.70 · 通知四开关的读写器；`null` = 进程内后端（独立预览用，重启会忘）。 */
    notificationPrefs: NotificationPrefs? = null,
    /**
     * 顶栏「技能提案」徽标点进来时 +1：>0 时本页直接展开技能子页。
     * 用递增的请求号而不是布尔，是为了「已经停在技能页时再点一次徽标」也能再次生效。
     */
    openSkillsRequest: Int = 0,
) {
    val colors = VadeDesign.colors
    val manageConnection = LocalConnectionManager.current
    // 子页的数据缝在这里 remember 一次：反复进出子页不该丢掉刚改过的启停 / 刚删掉的记忆。
    val skills = skillsSource ?: remember { FakeSkillsSource() }
    val memory = memorySource ?: remember { FakeMemorySource() }
    val notifications = notificationPrefs ?: remember {
        NotificationPrefs(InMemoryPreferenceBackend())
    }
    val workspace = vade.ui.app.LocalMiuixWorkspace.current
    val categories = listOf("连接", "外观", "服务", "通知", "关于")
    var section by remember { mutableStateOf(0) }
    val listState = androidx.compose.runtime.key(section) { rememberLazyListState() }
    var switches by remember { mutableStateOf(defaultProfileSwitches()) }
    var notificationSwitches by remember(notifications) { mutableStateOf(notifications.snapshot()) }
    var subpage by remember { mutableStateOf<ProfileSubpage?>(null) }

    // 顶栏徽标 → 技能子页：请求号变化才动作，首帧 0 不动作。
    LaunchedEffect(openSkillsRequest) {
        if (openSkillsRequest > 0) subpage = ProfileSubpage.Skills
    }

    val moduleNav = vade.ui.pages.modules.LocalModuleHost.current?.nav
    LaunchedEffect(moduleNav?.settings) {
        val target = moduleNav?.settings ?: return@LaunchedEffect
        when (target) {
            "about" -> subpage = ProfileSubpage.About
            "appearance" -> {
                subpage = null
                if (workspace) section = 1 else listState.scrollToItem(1)
            }
        }
        moduleNav.settings = null
    }
    if (onScrollOffsetChange != null) {
        LaunchedEffect(listState, onScrollOffsetChange) {
            snapshotFlow<Float> {
                listState.firstVisibleItemScrollOffset.toFloat() + listState.firstVisibleItemIndex * 1000f
            }.collect(onScrollOffsetChange)
        }
    }

    Box(modifier.fillMaxSize().background(colors.background)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = workspace && maxWidth >= 760.dp
            Row(Modifier.fillMaxSize()) {
                if (side) LazyColumn(
                    modifier = Modifier.width(206.dp).padding(horizontal = 12.dp),
                    contentPadding = PaddingValues(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(categories.size) { i ->
                        val palette = MiuixTheme.colorScheme
                        val selected = section == i
                        val ink = if (selected) palette.primary else palette.onBackground
                        val icon = when (i) {
                            0 -> VadeIcons.Refresh
                            1 -> VadeIcons.Palette
                            2 -> VadeIcons.Grid
                            3 -> VadeIcons.Activity
                            else -> VadeIcons.PageFile
                        }
                        Button(
                            onClick = { section = i },
                            modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
                            minHeight = 44.dp, cornerRadius = 14.dp,
                            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                color = if (selected) palette.primary.copy(alpha = .13f) else palette.background,
                                contentColor = ink,
                            ),
                        ) {
                            VadeIcon(icon, null, size = 20.dp, tint = ink)
                            Spacer(Modifier.width(12.dp))
                            PageText(categories[i], Modifier.weight(1f).offset(y = (-1).dp), style = MiuixTheme.textStyles.body1, color = ink)
                        }
                    }
                    item {
                        PageSectionLabel("内容管理", modifier = Modifier.padding(top = 12.dp))
                        Column(Modifier.padding(horizontal = 10.dp)) {
                            PageRow(title = "技能", icon = VadeIcons.Star, onClick = { subpage = ProfileSubpage.Skills })
                            PageRow(title = "记忆", icon = VadeIcons.PageList, onClick = { subpage = ProfileSubpage.Memory })
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    if (workspace && !side) vade.ui.app.WorkspaceTabs(
                        tabs = categories, selectedTabIndex = section, onTabSelected = { section = it },
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), minWidth = 50.dp)
                    LazyColumn(
                        state = listState,
                        // The dock is drawn above the list. End-of-list padding alone still lets
                        // BringIntoView place a focused choice behind it. Exclude its hit area
                        // from the viewport instead (the desktop workbench passes zero).
                        modifier = Modifier.fillMaxSize().padding(bottom = contentPadding.calculateBottomPadding()),
                        contentPadding = PaddingValues(
                            start = VadeDesign.spacing.space16,
                            end = VadeDesign.spacing.space16,
                            top = contentPadding.calculateTopPadding() + if (side) 16.dp else VadeDesign.spacing.space8,
                            bottom = VadeDesign.spacing.space24,
                        ),
                        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
                    ) {
                        if (!workspace || section == 0) {
                            item(key = "account", contentType = "account") {
                                AccountCard(
                                    account = account,
                                    onOpenAdmin = { subpage = ProfileSubpage.AdminBind },
                                    onOpenCore = manageConnection ?: { subpage = ProfileSubpage.CoreConnect },
                                )
                            }
                        }
                        if (!workspace || section == 1) {
                            item(key = "appearance-label", contentType = "label") {
                                PageSectionLabel(
                                    text = "外观",
                                    modifier = Modifier.padding(top = if (workspace) 0.dp else VadeDesign.spacing.space12),
                                )
                            }
                            item(key = "appearance", contentType = "appearance") {
                                AppearanceCard(
                                    themeMode = themeMode,
                                    onThemeModeChange = onThemeModeChange,
                                    dynamicColor = dynamicColor,
                                    onDynamicColorChange = onDynamicColorChange,
                                    systemDark = systemDark,
                                )
                            }
                        }
                        if (!workspace || section == 2) {
                            item(key = "services-label", contentType = "label") {
                                PageSectionLabel(
                                    text = "内容与服务",
                                    modifier = Modifier.padding(top = if (workspace) 0.dp else VadeDesign.spacing.space12),
                                )
                            }
                            item(key = "services", contentType = "services") {
                                PageListCard {
                                    PageRow(
                                        title = "默认模型",
                                        icon = VadeIcons.Model,
                                        subtitle = "在管理面查看默认模型与全局策略。单独指定模型的会话不受影响。",
                                        onClick = { subpage = ProfileSubpage.AdminBind },
                                    )
                                    PageDivider()
                                    PageRow(
                                        title = "技能",
                                        icon = VadeIcons.Star,
                                        subtitle = "列表、启停与待审核提案。",
                                        onClick = { subpage = ProfileSubpage.Skills },
                                    )
                                    PageDivider()
                                    PageRow(
                                        title = "记忆",
                                        icon = VadeIcons.PageList,
                                        subtitle = "条目列表、搜索筛选、编辑与删除。",
                                        onClick = { subpage = ProfileSubpage.Memory },
                                    )
                                }
                            }
                        }
                        if (!workspace || section == 3) {
                            item(key = "notify-label", contentType = "label") {
                                PageSectionLabel(
                                    text = "通知",
                                    modifier = Modifier.padding(top = if (workspace) 0.dp else VadeDesign.spacing.space12),
                                )
                            }
                            item(key = "notify", contentType = "notify") {
                                PageListCard {
                                    NotificationSpecs.forEachIndexed { index, spec ->
                                        if (index > 0) PageDivider()
                                        PageSwitchRow(
                                            title = spec.title,
                                            subtitle = spec.subtitle,
                                            checked = notificationSwitches[spec.kind] ?: spec.default,
                                            onCheckedChange = { on ->
                                                notifications.setEnabled(spec.kind, on)
                                                notificationSwitches = notificationSwitches + (spec.kind to on)
                                            },
                                        )
                                    }
                                }
                            }
                            item(key = "notify-note", contentType = "note") {
                                val realNotices = vade.ui.app.LocalWorkspaceNotices.current != null
                                PageText(
                                    text = if (realNotices) {
                                        "通知开关保存在当前设备。应用在后台且工作区已连接时，系统通知只显示提醒类型，" +
                                            "不含会话内容。未授权或系统不支持时，仍可在应用内查看审批和活动。关闭应用后不推送。"
                                    } else "当前页面只保存本地偏好，不发送系统通知。",
                                    style = VadeDesign.typography.micro,
                                    color = colors.textSecondary,
                                )
                            }
                            item(key = "notify-system", contentType = "action") {
                                vade.ui.app.WorkspaceSystemNoticeOption()
                            }
                        }
                        if (!workspace) {
                            item(key = "prefs-label", contentType = "label") {
                                PageSectionLabel(
                                    text = "偏好",
                                    modifier = Modifier.padding(top = VadeDesign.spacing.space12),
                                )
                            }
                            item(key = "prefs", contentType = "prefs") {
                                PageListCard {
                                    ProfileSwitchSpecs.forEachIndexed { index, spec ->
                                        if (index > 0) PageDivider()
                                        PageSwitchRow(
                                            title = spec.title,
                                            subtitle = spec.subtitle,
                                            checked = switches[spec.id] ?: spec.default,
                                            onCheckedChange = { on -> switches = switches + (spec.id to on) },
                                        )
                                    }
                                }
                            }
                            item(key = "prefs-note", contentType = "note") {
                                PageText(
                                    text = "「偏好」这几项是会话体验开关，目前只记在本进程内存里（还没有对应的" +
                                        "行为接线），重启会回到默认值。写进本地存储之前，界面不会假装它们记得住；" +
                                        "上面「通知」那一组则已经落在本地偏好里。",
                                    style = VadeDesign.typography.micro,
                                    color = colors.textDisabled,
                                )
                            }
                        }
                        if (!workspace || section == 4) {
                            item(key = "about-label", contentType = "label") {
                                PageSectionLabel(
                                    text = "关于",
                                    modifier = Modifier.padding(top = if (workspace) 0.dp else VadeDesign.spacing.space12),
                                )
                            }
                            item(key = "about", contentType = "about") {
                                PageListCard {
                                    PageRow(
                                        title = "关于 Vade",
                                        icon = VadeIcons.PageFile,
                                        subtitle = "版本 ${VadeBuildConfig.VERSION} · 构建时间 · 第三方许可",
                                        onClick = { subpage = ProfileSubpage.About },
                                    )
                                }
                            }
                            item(key = "version", contentType = "footer") {
                                PageText(
                                    text = "Vade 客户端 ${VadeBuildConfig.VERSION}",
                                    modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                                    style = VadeDesign.typography.micro,
                                    color = colors.textDisabled,
                                )
                            }
                        }
                    }

                }
            }
        }

        val current = subpage
        if (current != null) {
            // 子页是返回栈里的一页：Esc / 系统返回先退它，不会退出 App。
            BackPage(enabled = true, onBack = { subpage = null })
            // 不透明底：子页必须盖住下面的滚动列（它不是玻璃浮层，是一整页）。
            Box(Modifier.fillMaxSize().background(colors.background)) {
                when (current) {
                    ProfileSubpage.Skills -> SkillsPage(
                        source = skills,
                        contentPadding = contentPadding,
                        onBack = { subpage = null },
                        onBindAdmin = { subpage = ProfileSubpage.AdminBind },
                    )

                    ProfileSubpage.Memory -> MemoryPage(
                        source = memory,
                        contentPadding = contentPadding,
                        onBack = { subpage = null },
                        onBindAdmin = { subpage = ProfileSubpage.AdminBind },
                    )

                    ProfileSubpage.AdminBind -> AdminBindSubpage(
                        binding = account.admin,
                        contentPadding = contentPadding,
                        onBack = { subpage = null },
                    )

                    ProfileSubpage.CoreConnect -> CoreConnectSubpage(
                        account = account,
                        contentPadding = contentPadding,
                        onBack = { subpage = null },
                    )

                    ProfileSubpage.About -> AboutSubpage(
                        contentPadding = contentPadding,
                        onBack = { subpage = null },
                    )
                }
            }
        }
    }
}

/** 「我的」下面的全屏子页。 */
private enum class ProfileSubpage {
    Skills,
    Memory,
    AdminBind,
    CoreConnect,
    About,
}

/**
 * 账户卡：头像槽 + 名称 / 现状 + 连接状态药丸，下面两行（管理面 / Core）是子页入口。
 */
@Composable
private fun AccountCard(
    account: ProfileAccount,
    onOpenAdmin: () -> Unit,
    onOpenCore: () -> Unit,
) {
    val colors = VadeDesign.colors
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                VadeIcon(
                    vector = VadeIcons.Person,
                    contentDescription = null,
                    size = 24.dp,
                    tint = colors.primary,
                )
            }
            Spacer(Modifier.width(VadeDesign.spacing.space12))
            Column(Modifier.weight(1f)) {
                PageText(
                    text = account.name,
                    style = VadeDesign.typography.subtitle,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PageText(
                    text = account.subtitle,
                    modifier = Modifier.padding(top = 2.dp),
                    style = VadeDesign.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 3,
                )
            }
            Spacer(Modifier.width(VadeDesign.spacing.space8))
            PagePill(
                text = when { account.connected -> "已连接"; account.coreLabel != null -> "已断开"; else -> "未配对" },
                tone = if (account.connected) PageTone.Success else PageTone.Warning,
            )
        }

        Spacer(Modifier.height(VadeDesign.spacing.space12))
        PageDivider()
        PageRow(
            title = "管理面绑定",
            icon = VadeIcons.Pending,
            subtitle = adminBindingSubtitle(account.admin),
            onClick = onOpenAdmin,
        )
        PageDivider()
        PageRow(
            title = "连接与更换 Core",
            icon = VadeIcons.Refresh,
            subtitle = account.coreLabel?.let { "$it · 管理连接" } ?: "未连接 · 点按查看",
            onClick = onOpenCore,
        )
        LocalWorkspaceProtection.current?.let { WorkspaceProtectionDetail(it) }
        account.deviceLabel?.let { device ->
            PageDivider()
            PageRow(
                title = "设备",
                icon = VadeIcons.Person,
                subtitle = device,
            )
        }
    }
}

/** 管理面三种状态各一句，不把「存了地址没凭据」说成「已绑定」。 */
private fun adminBindingSubtitle(binding: AdminBinding): String = when (binding) {
    AdminBinding.Unbound -> "未绑定 · 技能页 / 记忆页会显示未授权"
    is AdminBinding.EndpointOnly -> "地址已保存（${binding.baseUrl}），还没有凭据 · 点按查看"
    is AdminBinding.Bound -> {
        val device = binding.deviceId
        if (device.isNullOrBlank()) "已登录 ${binding.baseUrl} · 只读" else "已登录 ${binding.baseUrl} · 设备 $device"
    }
}

/**
 * 外观卡：皮肤、导航和明暗独立切换；不支持 Monet 的平台不显示空开关。
 *
 * 主题写入**立刻**作用于整个 App（状态在 `VadeApp` 手里）；页面不缓存副本，
 * 所以 chip 的选中态永远等于真实生效的那一档。
 */
@Composable
internal fun AppearanceCard(
    themeMode: VadeThemeMode,
    onThemeModeChange: (VadeThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    systemDark: Boolean,
) {
    val colors = VadeDesign.colors
    if (vade.ui.app.LocalMiuixWorkspace.current) {
        val temporary = LocalAppearance.current?.temporary == true
        PageListCard { MiuixAppearanceOptions(themeMode, onThemeModeChange, temporary) }
        return
    }
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        val appearance = LocalAppearance.current
        val workspace = LocalWorkspaceMode.current
        if (appearance != null) {
            AppearanceChoices("皮肤", Skin.entries, appearance.skin, { it.label }, appearance::chooseSkin)
            AppearanceChoices("底部导航", NavigationStyle.entries, appearance.bar, { it.label }, appearance::chooseBar)
            val route = when (workspace) {
                WorkspaceMode.Desktop -> "底部切换会话、活动、能力和我的。其余工具仍在顶部。"
                WorkspaceMode.Browser -> "窄窗使用底栏，宽窗自动转为侧栏。"
                else -> "导航栏会随窗口宽度自动调整。"
            }
            val storage = if (appearance.temporary) "部分设置未能保存在本机，仅本次生效。" else "外观只保存在本机。"
            val fallback = if (LocalReduceTransparency.current) "已减少透明效果，模糊将改用实色。" else ""
            PageText(route + fallback + storage, style = VadeDesign.typography.caption,
                color = if (appearance.temporary) colors.warning else colors.textSecondary)
            Spacer(Modifier.height(VadeDesign.spacing.space12))
        }
        AppearanceChoices("明暗", VadeThemeMode.entries, themeMode, { it.label() }, onThemeModeChange)
        PageText(
            text = if (themeMode == VadeThemeMode.FollowSystem) {
                "正在跟随系统（系统当前是${if (systemDark) "暗色" else "亮色"}）；想固定一边就手选。"
            } else {
                "已手动固定${themeMode.label()}，覆盖系统设置。"
            },
            modifier = Modifier.padding(top = VadeDesign.spacing.space8),
            style = VadeDesign.typography.micro,
            color = colors.textSecondary,
        )

        if (workspace == null) {
            Spacer(Modifier.height(VadeDesign.spacing.space8))
            PageDivider()
            PageSwitchRow(
                title = "动态取色",
                subtitle = "Android 12 及以上可随壁纸取色，其他系统使用所选皮肤的配色。",
                checked = dynamicColor,
                onCheckedChange = onDynamicColorChange,
            )
        }
    }
}

/**
 * 管理面绑定的子页。
 *
 * **不收集假凭据**：本棒没有管理面凭据来源（数据面 cookie 不能当 Bearer 发），
 * 所以这里只报告状态、说明两条登录的区别、并指出后续入口。填一个假 token 进去、
 * 让用户以为「绑好了」，比明说「还没接」糟得多。
 */
@Composable
private fun AdminBindSubpage(
    binding: AdminBinding,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = VadeDesign.colors
    val management = LocalWorkspaceAdmin.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = VadeDesign.spacing.space16,
            end = VadeDesign.spacing.space16,
            top = contentPadding.calculateTopPadding() + VadeDesign.spacing.space8,
            bottom = contentPadding.calculateBottomPadding() + VadeDesign.spacing.space24,
        ),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        item(key = "header") { PageSubpageHeader(title = "管理面绑定", onBack = onBack) }
        if (management != null) {
            item(key = "management") { management.Controls() }
            return@LazyColumn
        }
        item(key = "status") {
            PageStatusCard(
                icon = when (binding) {
                    AdminBinding.Unbound -> VadeIcons.Pending
                    is AdminBinding.EndpointOnly -> VadeIcons.Waiting
                    is AdminBinding.Bound -> VadeIcons.Check
                },
                title = when (binding) {
                    AdminBinding.Unbound -> "还没有绑定管理面"
                    is AdminBinding.EndpointOnly -> "地址已保存，缺少凭据"
                    is AdminBinding.Bound -> "已绑定管理面"
                },
                body = buildString {
                    append(adminBindingSubtitle(binding))
                    append("。管理面凭据（Bearer）与数据面配对是两套独立的登录，配对成功不会自动拿到管理面权限。")
                },
                tone = when (binding) {
                    AdminBinding.Unbound -> PageTone.Warning
                    is AdminBinding.EndpointOnly -> PageTone.Info
                    is AdminBinding.Bound -> PageTone.Success
                },
            )
        }
        item(key = "detail") {
            PageListCard {
                PageRow(
                    title = "地址",
                    icon = VadeIcons.PageFile,
                    subtitle = when (binding) {
                        AdminBinding.Unbound -> "未保存"
                        is AdminBinding.EndpointOnly -> binding.baseUrl
                        is AdminBinding.Bound -> binding.baseUrl
                    },
                )
                PageDivider()
                PageRow(
                    title = "凭据",
                    icon = VadeIcons.Pending,
                    subtitle = if (binding is AdminBinding.Bound) "已保存（Bearer）" else "未保存",
                )
                PageDivider()
                PageRow(
                    title = "设备标识",
                    icon = VadeIcons.Person,
                    subtitle = (binding as? AdminBinding.Bound)?.deviceId ?: "真源未给",
                )
            }
        }
        item(key = "note") {
            PageText(
                text = "管理凭据与会话连接独立。此处只显示本机有效的绑定记录，实际访问权限以管理服务的响应为准。",
                style = VadeDesign.typography.micro,
                color = colors.textDisabled,
            )
        }
    }
}

/** 连接 / 更换 core 的子页：只报告状态，不做假的配对流程。 */
@Composable
private fun CoreConnectSubpage(
    account: ProfileAccount,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = VadeDesign.colors
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = VadeDesign.spacing.space16,
            end = VadeDesign.spacing.space16,
            top = contentPadding.calculateTopPadding() + VadeDesign.spacing.space8,
            bottom = contentPadding.calculateBottomPadding() + VadeDesign.spacing.space24,
        ),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        item(key = "header") { PageSubpageHeader(title = "连接与更换 Core", onBack = onBack) }
        item(key = "status") {
            PageStatusCard(
                icon = if (account.connected) VadeIcons.Check else VadeIcons.Person,
                title = if (account.connected) "已连接 core" else "还没有配对 core",
                body = if (account.connected) {
                    "当前地址：${account.coreLabel ?: "真源未报"}。更换 core 会吊销旧凭据、清空缓存的会话列表，再重连。"
                } else {
                    "演示工作区与实际服务隔离。请退出演示模式，使用可信 Core 提供的一次性配对码进入实际工作区。"
                },
                tone = if (account.connected) PageTone.Success else PageTone.Warning,
            )
        }
        item(key = "detail") {
            PageListCard {
                PageRow(
                    title = "core 地址",
                    icon = VadeIcons.PageFile,
                    subtitle = account.coreLabel ?: "未连接",
                )
                PageDivider()
                PageRow(
                    title = "设备标识",
                    icon = VadeIcons.Person,
                    subtitle = account.deviceLabel ?: "真源未给",
                )
            }
        }
        item(key = "note") {
            PageText(
                text = "配对码只用于数据连接，管理权限需单独绑定。",
                style = VadeDesign.typography.micro,
                color = colors.textDisabled,
            )
        }
    }
}

/** 关于子页：版本 / 构建时间 / 第三方许可（许可条目逐字来自 README 的同一份清单）。 */
@Composable
private fun AboutSubpage(
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val colors = VadeDesign.colors
    val diagnostics = LocalWorkspaceDiagnostics.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = VadeDesign.spacing.space16,
            end = VadeDesign.spacing.space16,
            top = contentPadding.calculateTopPadding() + VadeDesign.spacing.space8,
            bottom = contentPadding.calculateBottomPadding() + VadeDesign.spacing.space24,
        ),
        verticalArrangement = Arrangement.spacedBy(VadeDesign.spacing.space8),
    ) {
        item(key = "header") { PageSubpageHeader(title = "关于", onBack = onBack) }
        item(key = "version") {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                PageText(
                    text = "Vade 客户端",
                    style = VadeDesign.typography.subtitle,
                    color = colors.onSurface,
                )
                PageText(
                    text = "版本 ${VadeBuildConfig.VERSION}",
                    modifier = Modifier.padding(top = VadeDesign.spacing.space4),
                    style = VadeDesign.typography.body,
                    color = colors.onSurface,
                )
                PageText(
                    text = "构建时间 ${VadeBuildConfig.BUILD_TIME}",
                    modifier = Modifier.padding(top = 2.dp),
                    style = VadeDesign.typography.caption,
                    color = colors.textSecondary,
                )
                PageText(
                    text = "版本号单一来源：gradle.properties 的 vadeVersion，构建时注入。",
                    modifier = Modifier.padding(top = VadeDesign.spacing.space8),
                    style = VadeDesign.typography.micro,
                    color = colors.textDisabled,
                )
            }
        }
        if (diagnostics != null) {
            item(key = "diagnostics") { WorkspaceDiagnosticsCard(diagnostics) }
        }
        item(key = "licenses-label") {
            PageSectionLabel(text = "第三方许可", modifier = Modifier.padding(top = VadeDesign.spacing.space8))
        }
        item(key = "licenses") {
            PageListCard {
                vadeLicenseEntries.forEachIndexed { index, entry ->
                    if (index > 0) PageDivider()
                    PageRow(
                        title = entry.name,
                        subtitle = if (entry.adopted) {
                            "${entry.license} · ${entry.copyright}"
                        } else {
                            "${entry.license} · 预留位（README 标注待定，当前未采用）"
                        },
                    )
                }
            }
        }
        item(key = "note") {
            PageText(
                text = "完整声明见仓库 README 的「第三方许可与致谢」。",
                style = VadeDesign.typography.micro,
                color = colors.textDisabled,
            )
        }
    }
}

/** 一条许可。与 README 同源：加依赖 = 在这里加一行，同时改 README。 */
private data class LicenseRow(
    val name: String,
    val license: String,
    val copyright: String,
    val adopted: Boolean = true,
)

private val vadeLicenseEntries: List<LicenseRow> = listOf(
    LicenseRow(
        name = "KernelSU",
        license = "Apache License 2.0",
        copyright = "Copyright (c) 2023-2026 weishu & contributors",
    ),
    LicenseRow(
        name = "Miuix",
        license = "Apache License 2.0",
        copyright = "Miuix KMP 构件（界面基础件与模糊）",
    ),
    LicenseRow(
        name = "Tabler Icons",
        license = "MIT License",
        copyright = "Copyright (c) 2018-2026 Tabler contributors",
    ),
    LicenseRow(
        name = "HarmonyOS Sans",
        license = "HarmonyOS Sans Fonts License Agreement",
        copyright = "Huawei Device Co., Ltd.",
        adopted = false,
    ),
)
