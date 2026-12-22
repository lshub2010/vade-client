package vade.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import vade.ui.pages.profile.PreferenceBackend
import vade.ui.pages.profile.VadeThemeMode
import androidx.compose.runtime.remember
import vade.ui.ds.theme.AppearanceState
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.NavigationStyle
import vade.ui.ds.theme.Skin
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.LocalContentColor
import vade.ui.data.BlobHttpChannel
import vade.ui.ds.components.GlassButton
import vade.ui.ds.components.GlassSurface
import vade.ui.ds.tokens.VadeDesign
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

/** Set once at the platform entry, outside both onboarding and the signed-in tree. */
internal enum class WorkspaceMode { Desktop, Browser }

internal val LocalRequestComposerFocus = staticCompositionLocalOf<((String) -> Boolean)?> { null }
internal val LocalComposerImeGuard = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }
internal val LocalWorkspaceMode = staticCompositionLocalOf<WorkspaceMode?> { null }
internal val LocalMiuixWorkspace = staticCompositionLocalOf { false }
internal val LocalMiuixAppearance = staticCompositionLocalOf<MiuixAppearance?> { null }

/** Shared by Miuix shell, connection and workbench. A launch override never writes preferences. */
@Stable
internal class MiuixAppearance(
    val preferences: AppearanceState,
    initialMode: VadeThemeMode = VadeThemeMode.FollowSystem,
) {
    private var launchMode by mutableStateOf(initialMode.takeUnless { it == VadeThemeMode.FollowSystem })
    val mode: VadeThemeMode get() = launchMode ?: preferences.theme
    fun choose(mode: VadeThemeMode) {
        launchMode = null
        preferences.chooseTheme(mode)
    }
    fun dark(systemDark: Boolean): Boolean = when (mode) {
        VadeThemeMode.FollowSystem -> systemDark
        VadeThemeMode.Light -> false
        VadeThemeMode.Dark -> true
    }
}

internal val LocalReduceTransparency = staticCompositionLocalOf { false }

// The bundled Web font has no U+2318 glyph. Keep the symbol on native hosts.
@Composable
internal fun commandKeyLabel(): String =
    if (LocalWorkspaceMode.current == WorkspaceMode.Browser) "Cmd" else "⌘"

@Composable
internal fun WorkspaceHost(
    browser: Boolean,
    reduceTransparency: Boolean = false,
    picker: WorkspacePicker? = null,
    browserUploads: BlobHttpChannel? = null,
    imageDownloader: WorkspaceImageDownloader? = null,
    bell: WorkspaceBell? = null,
    composerImeGuard: (@Composable () -> Unit)? = null,
    miuixWorkspace: Boolean = false,
    miuixAppearance: MiuixAppearance? = null,
    content: @Composable () -> Unit,
) {
    val appearance = if (miuixWorkspace && miuixAppearance != null) miuixAppearance.preferences
        else remember { AppearanceState(SkinPreferenceBackend) }
    val previewAppearance = if (miuixWorkspace) {
        miuixAppearance ?: remember(appearance) { MiuixAppearance(appearance) }
    } else null
    CompositionLocalProvider(
        LocalAppearance provides appearance,
        LocalMiuixAppearance provides previewAppearance,
        LocalWorkspaceMode provides if (browser) WorkspaceMode.Browser else WorkspaceMode.Desktop,
        LocalReduceTransparency provides reduceTransparency,
        LocalMiuixWorkspace provides miuixWorkspace,
        LocalWorkspacePicker provides picker,
        LocalBrowserUploads provides browserUploads,
        LocalWorkspaceImageDownloader provides imageDownloader,
        LocalWorkspaceBell provides bell,
        LocalComposerImeGuard provides composerImeGuard,
        content = content,
    )
}

/** UI-only settings, never sent to Core. An unavailable local store keeps session defaults. */
internal enum class PanelWidth(val label: String, val widthDp: Int) {
    Narrow("紧凑", 280), Normal("标准", 320), Wide("宽松", 380),
}

internal class WorkspacePanelPrefs(private val backend: PreferenceBackend) {
    private val widthKey = "vade.workspace.panel.width.v1"
    private val previewKey = "vade.workspace.panel.preview.v1"
    var width by mutableStateOf(PanelWidth.entries.firstOrNull { it.name == backend.read(widthKey) } ?: PanelWidth.Normal)
        private set
    var showPreview by mutableStateOf(backend.read(previewKey) != "off")
        private set

    fun resize(value: PanelWidth) {
        width = value
        backend.write(widthKey, value.name)
    }

    fun togglePreview() {
        showPreview = !showPreview
        backend.write(previewKey, if (showPreview) "on" else "off")
    }
}

/** D89: the optional right panel must not take the last 440dp from the conversation. */
internal fun workspaceLayoutFor(
    width: Dp, height: Dp = Dp.Infinity, desktop: Boolean = false,
    panelWidth: PanelWidth = PanelWidth.Normal,
): ShellLayout {
    val base = shellLayoutFor(width)
    if (!base.showsRail) return base
    val split = if (desktop) desktopDockSupportsColumns(width, height) else width >= 840.dp
    val panel = split && width >= 1200.dp
    return base.copy(
        listWidth = if (split) 300.dp else 0.dp,
        twoPane = split,
        hasRightPanel = panel,
        panelWidth = if (panel) panelWidth.widthDp.dp.coerceAtMost(width - base.railWidth - 300.dp - 442.dp) else 0.dp,
    )
}

@Composable
internal fun WorkspacePanelControls(prefs: WorkspacePanelPrefs, exposeWidth: Boolean = true) {
    val colors = VadeDesign.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (exposeWidth) {
            Text("面板宽度", color = colors.textSecondary, style = VadeDesign.typography.caption)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PanelWidth.entries.forEach { choice ->
                    val active = choice == prefs.width
                    Box(
                        Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (active) colors.primary.copy(alpha = .16f) else colors.background)
                            .semantics { selected = active }
                            .clickable(role = Role.RadioButton) { prefs.resize(choice) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(choice.label, color = if (active) colors.primary else colors.onSurface,
                            style = VadeDesign.typography.caption)
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) { prefs.togglePreview() },
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(if (prefs.showPreview) "隐藏会话摘要" else "显示会话摘要",
                color = colors.primary, style = VadeDesign.typography.caption)
        }
    }
}

@Composable
internal fun WorkspaceBackdrop() {
    val colors = VadeDesign.colors
    val appearance = LocalAppearance.current
    val flat = LocalReduceTransparency.current || (appearance != null &&
        appearance.skin != Skin.Glass && appearance.bar != NavigationStyle.FloatingBlur)
    Canvas(Modifier.fillMaxSize().background(colors.background)) {
        if (flat) return@Canvas
        val radius = size.minDimension * .9f
        if (radius <= 0f) return@Canvas
        fun pool(center: Offset, color: Color) {
            drawCircle(
                brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius),
                radius = radius, center = center,
            )
        }
        pool(Offset(size.width * .1f, 0f), colors.primary.copy(alpha = .11f))
        pool(Offset(size.width, size.height * .76f), colors.primary.copy(alpha = .055f))
    }
}

// Same even-odd outline as Android drawable-v26/vade_agent_foreground.xml.
// Omit the launcher's adaptive-mask padding when displaying the glyph in a toolbar.
private const val WorkspaceMarkPath = "M0,52 H136 L249,257 L375,68 C405,23 446,0 496,0 C545,0 582,24 607,70 L739,313 C750,333 756,354 756,376 C756,446 704,504 638,504 H476 C455,504 445,512 437,528 L424,553 H680 C700,553 707,563 697,579 L677,610 C669,623 660,628 644,628 H433 C412,628 401,636 393,652 L382,673 H694 C716,673 722,684 711,701 L689,736 C680,751 667,760 646,760 H176 C94.262,760 28,693.738 28,612 V468 C28,423 62,386 108,386 C166,386 177,424 258,424 H576 V459 L666,385 L576,311 V346 H387 L450,249 H566 L495,119 L353,338 C328,376 291,390 250,390 C206,390 174,368 153,329 Z M116,490 H204 C261,490 307,530 307,586 C307,642 261,682 204,682 H180 C144.654,682 116,653.346 116,618 Z"

@Composable
internal fun WorkspaceMark(size: Dp) {
    val ink = if (VadeDesign.colors.background.luminance() < .5f) Color.White else Color.Black
    val glyph = remember {
        PathParser().parsePathString(WorkspaceMarkPath).toPath().apply { fillType = PathFillType.EvenOdd }
    }
    Canvas(Modifier.size(size)) {
        scale(this.size.minDimension / 760f, pivot = Offset.Zero) {
            drawPath(glyph, ink)
        }
    }
}

@Composable
internal fun WorkspaceTopBar(
    title: String, subtitle: String?, navigationIcon: (@Composable () -> Unit)?,
    actions: @Composable RowScope.() -> Unit, modifier: Modifier,
) {
    if (LocalMiuixWorkspace.current) {
        SmallTopAppBar(
            title = title, subtitle = subtitle.orEmpty(), modifier = modifier.fillMaxWidth(),
            navigationIcon = { navigationIcon?.invoke() }, actions = actions,
        )
        return
    }
    val colors = VadeDesign.colors
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(VadeDesign.radii.lg),
        contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            navigationIcon?.invoke()
            Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    title, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = VadeDesign.typography.subtitle.copy(fontWeight = FontWeight.SemiBold),
                )
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        subtitle, color = colors.textSecondary, style = VadeDesign.typography.caption,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            actions()
        }
    }
}

@Composable
internal fun CommandPill(onClick: () -> Unit) {
    if (LocalMiuixWorkspace.current) {
        TextButton(text = "搜索会话", onClick = onClick)
        return
    }
    val colors = VadeDesign.colors
    Row(
        Modifier.height(40.dp).clip(CircleShape)
            .background(colors.background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 14.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VadeIcon(VadeIcons.Search, contentDescription = null, size = 17.dp, tint = colors.textSecondary)
        Text("搜索会话", style = VadeDesign.typography.caption, color = colors.onSurface)
        Text(
            "Ctrl / ${commandKeyLabel()} K", color = colors.textSecondary, style = VadeDesign.typography.micro,
            modifier = Modifier.background(colors.surface, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

@Composable
internal fun WorkspaceEmpty(
    onNew: (() -> Unit)?, onSearch: () -> Unit, modifier: Modifier,
) {
    val colors = VadeDesign.colors
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            WorkspaceMark(60.dp)
            Spacer(Modifier.height(20.dp))
            Text("从哪里开始？", style = VadeDesign.typography.title, color = colors.onSurface)
            Spacer(Modifier.height(8.dp))
            Text("从左侧继续对话，或打开一个新会话。", style = VadeDesign.typography.body, color = colors.textSecondary)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(onClick = { onNew?.invoke() }, enabled = onNew != null) {
                    VadeIcon(
                        VadeIcons.Plus, null, size = 17.dp,
                        tint = if (LocalMiuixWorkspace.current) LocalContentColor.current
                            else if (onNew == null) colors.textDisabled else colors.onPrimary,
                    )
                    Text("新建会话", style = VadeDesign.typography.body)
                }
                CommandPill(onSearch)
            }
        }
    }
}

/** Web owns its outer illustration in accessible HTML; don't draw a second one on the canvas. */
@Composable
internal fun WorkspaceWelcome(form: @Composable () -> Unit) {
    val colors = VadeDesign.colors
    val desktop = LocalWorkspaceMode.current == WorkspaceMode.Desktop
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val redesigned = LocalMiuixWorkspace.current
        val wide = (desktop || redesigned) && maxWidth >= 900.dp
        val margin = if (maxWidth >= 496.dp) 24.dp else 12.dp
        Row(
            Modifier.widthIn(max = if (wide) 1008.dp else 516.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(margin),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (wide && redesigned) {
                top.yukonga.miuix.kmp.basic.Card(modifier = Modifier.weight(1f).padding(end = 30.dp)) {
                    Box(Modifier.fillMaxWidth().height(360.dp)) {
                        VadeHorizon(Modifier.matchParentSize())
                        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            WorkspaceMark(48.dp)
                            Text("Vade", style = VadeDesign.typography.display)
                            Text("打开你的工作区", style = VadeDesign.typography.title)
                            Text(if (desktop) "使用配对码或设备密钥连接 Core。" else "从 Core 终端获取一次性配对码。",
                                style = VadeDesign.typography.body)
                        }
                    }
                }
            } else if (wide) {
                Column(Modifier.weight(1f).padding(end = 56.dp)) {
                    WorkspaceMark(68.dp)
                    Spacer(Modifier.height(24.dp))
                    Text(
                        "Vade · 偕行", color = colors.onSurface,
                        style = VadeDesign.typography.display.copy(fontSize = 40.sp, lineHeight = 50.sp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "在桌面继续你的对话。", color = colors.onSurface,
                        style = VadeDesign.typography.subtitle,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "连接后，左侧是你的会话列表。用 Ctrl / ⌘ K 搜索消息，或用 Ctrl / ⌘ N 开启新会话。",
                        color = colors.textSecondary, style = VadeDesign.typography.body,
                    )
                }
            }
            Column(
                if (wide) Modifier.width(448.dp) else Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if ((desktop || redesigned) && !wide) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WorkspaceMark(32.dp)
                        Text("Vade · 偕行", style = VadeDesign.typography.subtitle, color = colors.onSurface)
                    }
                }
                form()
            }
        }
    }
}
