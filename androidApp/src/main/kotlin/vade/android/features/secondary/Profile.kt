package vade.android.features.secondary

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import vade.android.design.glass.VadeSwitchRow
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.components.VadeChoice
import vade.android.design.tokens.VadeDesign
import vade.android.design.glass.VadeLiquidButton
import vade.ui.icon.MetaIcons
import vade.ui.icon.VadeIcons
import vade.ui.pages.profile.NotificationKind
import androidx.compose.foundation.text.KeyboardOptions
import top.yukonga.miuix.kmp.basic.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import kotlinx.coroutines.launch
import vade.android.integration.VadeConnection
import vade.ui.admin.*
import vade.ui.pages.profile.NotificationSpecs
import vade.ui.pages.profile.ProfileSwitchSpecs
import vade.ui.platform.Preferences
import vade.android.design.theme.LocalPhoneAppearance
import top.yukonga.miuix.kmp.window.WindowListPopup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import vade.ui.pages.profile.VadeThemeMode
import vade.android.design.glass.VadeGlassTier
import vade.android.design.glass.vadeGlassTier
import androidx.compose.ui.platform.LocalView

@Composable internal fun Profile(connection: VadeConnection, go: (Destination) -> Unit, nativeAvailable: Boolean) {
    val label = connectionTitle(connection.connected, connection.busy, connection.connectionState,
        connection.canRetryStored || connection.endpoint != null)
    val admin = if (connection.adminClient?.hasToken == true)
        connection.adminState.address ?: "管理登录有效" else connection.adminState.message
    NavGroup(null, go,
        Link(Destination.Pair, MetaIcons["cloud"] ?: VadeIcons.Activity,
            connection.notice ?: connection.endpoint ?: "使用服务器地址与一次性配对码", label),
        if (nativeAvailable) Link(Destination.NativePair, MetaIcons["lock"] ?: VadeIcons.Pending) else null)
    NavGroup("应用", go,
        Link(Destination.Settings, VadeIcons.Palette, "外观、阅读与应用内提醒"),
        Link(Destination.Models, VadeIcons.Model, "内核默认值与会话模型"),
        Link(Destination.Usage, VadeIcons.PageChart))
    NavGroup("管理", go,
        Link(Destination.Bind, VadeIcons.Pending, if (connection.admin?.localModules == null)
            "$admin · 登录后可在 Core 主机安装模块" else admin),
        Link(Destination.GlobalModel, VadeIcons.Model, "管理面授权后可修改"),
        Link(Destination.Devices, MetaIcons["phone"] ?: VadeIcons.Person),
        skillLink.copy(detail = ""), memoryLink.copy(detail = ""))
    AdminTopology(connection, go)
    val owner = connection.admin
    val client = connection.adminClient
    owner?.policyAccess?.let { access ->
        key(owner, client, access) {
            Panel {
                Section("全局设置")
                NativePolicies(access, true) {
                    client != null && connection.admin === owner && connection.adminClient === client &&
                        connection.adminOwner.state.value.client === client
                }
            }
        }
    }
    owner?.localModules?.let { access ->
        key(owner, client, access) {
            Panel {
                Section("Core 本机模块")
                LocalModuleControls(
                    access = access,
                    enabled = !connection.adminState.busy,
                    current = {
                        client != null && connection.admin === owner && connection.adminClient === client &&
                            connection.adminOwner.state.value.client === client
                    },
                    note = { text, warning -> if (warning) Text(text) else Hint(text) },
                    action = { label, ready, click ->
                        VadeLiquidTextButton(label, enabled = ready, onClick = click)
                    },
                    secret = { value, change -> Input("管理员密码", value, true, secret = true, change = change) },
                )
            }
        }
    }
    owner?.moduleInvites?.let { capability ->
        key(owner, client, capability) {
            ModuleInvitation(capability) {
                client != null && connection.admin === owner && connection.adminClient === client &&
                    connection.adminOwner.state.value.client === client
            }
        }
    }
    NavGroup(null, go,
        Link(Destination.About, VadeIcons.PageFile, "版本、许可证与诊断摘要"),
        if (debuggable()) Link(Destination.Gallery, VadeIcons.Grid, "仅调试版可见") else null)
}

@Composable internal fun debuggable(): Boolean =
    (LocalContext.current.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

@Composable private fun Input(label: String, value: String, enabled: Boolean, secret: Boolean = false,
                              numeric: Boolean = false, change: (String) -> Unit) {
    TextField(value, change, label = label, enabled = enabled, singleLine = true,
        modifier = Modifier.fillMaxWidth().editorSurface(),
        colors = editorColors(),
        cursorBrush = SolidColor(VadeDesign.colors.accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when {
            secret -> KeyboardType.Password
            numeric -> KeyboardType.Number
            else -> KeyboardType.Uri
        }))
}

@Composable private fun Toggle(title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    val t = VadeDesign.tokens
    VadeSwitchRow(checked = on, onCheckedChange = change) {
        Text(title, style = if (LocalPhoneAppearance.current?.miuix == true) t.typography.subtitle else t.typography.body)
        Hint(detail)
    }
}

@Composable internal fun PairDevice(connection: VadeConnection) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var tls by remember { mutableStateOf(true) }
    var code by remember { mutableStateOf("") }
    var switching by remember { mutableStateOf(false) }
    var disconnect by remember { mutableStateOf(false) }
    val ready = !connection.busy
    BackHandler(connection.busy) { }
    LaunchedEffect(connection.endpoint, connection.connected) {
        if (connection.connected) {
            code = ""
            switching = false
        }
    }
    connection.notice?.let { Hint(it) }
    if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (connection.connected) {
        Panel {
            Section("已连接")
            TransportLabel(connection.transport)
            connection.endpoint?.let { Text(it) }
            VadeLiquidButton(enabled = ready, selected = switching, onClick = { switching = !switching; code = ""; connection.clearNotice() }) {
                Text(if (switching) "取消切换" else "切换内核")
            }
            if (switching) Hint("新配对成功后将尝试撤销旧会话。配对失败不影响现有连接。")
        }
    }
    if (connection.connected || connection.canRetryStored || connection.endpoint != null)
        VadeLiquidButton(enabled = ready, onClick = { disconnect = true }) { Text("断开并移除配对", color = VadeDesign.colors.textPrimary) }
    if (!connection.connected || switching) {
        if (!connection.connected && (connection.canRetryStored || connection.endpoint != null))
            VadeLiquidButton(enabled = ready, onClick = { connection.retry() }) { Text("使用已有凭据重连") }
        Panel {
            Section("配对设备")
            Hint("在内核生成一次性配对码。服务器地址不包含协议、端口或路径。")
            Input("服务器地址", host, ready) { host = it.trim(); connection.clearNotice() }
            Input("端口", port, ready, numeric = true) { port = it.trim(); connection.clearNotice() }
            val validPort = port.toIntOrNull()?.let { it in 1..65535 } == true
            if (port.isNotEmpty() && !validPort) Hint("端口范围是 1–65535。")
            Input("一次性配对码", code, ready, secret = true) { code = it }
            if (ready) Toggle("使用 TLS", if (tls) "验证服务器身份并加密传输。" else "明文传输可能泄露配对码和消息，仅限受信任的本地连接。", tls) {
                tls = it
                connection.clearNotice()
            }
            VadeLiquidButton(primary = true, modifier = Modifier.fillMaxWidth(), enabled = ready && host.isNotBlank() && validPort && code.isNotBlank(),
                onClick = { connection.pair(host, port, code, tls) }) { Text("连接", color = VadeDesign.colors.onAccent) }
            if (tls) Hint("使用与主机名匹配、由系统信任的证书。不跳过证书验证。")
        }
    }
    if (disconnect) Confirm("移除配对？", "本机将移除配对并停止接收事件，之后需要重新配对。管理面绑定不受影响。", "断开",
        { disconnect = false }) { disconnect = false; connection.disconnect() }
}

@Composable
private fun AccountControls(
    form: AdminAccountForm, ready: Boolean, begin: () -> Unit, confirm: (AdminAccountReview) -> Unit,
) {
    DisposableEffect(form) { onDispose { form.cancel() } }
    val review = form.pending
    if (review != null) {
        Confirm(review.action.title + "？", review.summary,
            when (review.action) {
                AdminAccountAction.Password -> "确认更改"
                AdminAccountAction.LogoutCurrent -> "仅退出本机"
                AdminAccountAction.LogoutAll -> "全部登出"
            },
            { if (form.pending === review) form.cancel() }) { confirm(review) }
    } else if (form.editing) {
        BackHandler { form.cancel() }
        Section("更改管理员密码")
        Input("旧密码", form.old, ready, secret = true, change = form::updateOld)
        Input("新密码", form.next, ready, secret = true, change = form::updateNext)
        Input("再次输入新密码", form.repeat, ready, secret = true, change = form::updateRepeat)
        Hint(form.problem ?: "新密码需 12–256 个字符，至少 4 个不同字符，不能使用常见弱密码。")
        Actions {
            VadeLiquidTextButton("核对更改", enabled = ready && form.canReview, onClick = {
                form.propose(AdminAccountAction.Password)
            })
            VadeLiquidTextButton("取消", enabled = ready, onClick = form::cancel)
        }
    } else {
        Actions {
            VadeLiquidTextButton("更改管理员密码", enabled = ready, onClick = { begin(); form.edit() })
            VadeLiquidTextButton("退出本机管理登录", enabled = ready, onClick = {
                begin(); form.propose(AdminAccountAction.LogoutCurrent)
            })
            VadeLiquidTextButton("登出全部设备", enabled = ready, onClick = {
                begin(); form.propose(AdminAccountAction.LogoutAll)
            })
        }
        form.notice?.let { Hint(it) }
    }
}

@Composable internal fun BindAdmin(connection: VadeConnection) {
    val owner = connection.adminOwner
    val state = connection.adminState
    val op = rememberMutation()
    if (state.indexUnreadable) {
        BackHandler(op.working) { }
        Panel {
            Section("管理身份暂不可用")
            Hint(state.message)
            Hint("请先解锁手机，确认本机存储可用，再重新核验。不会清空本机记录或撤销服务器上的设备。")
            VadeLiquidButton(enabled = !op.working, onClick = {
                op.run { owner.restore() }
            }) { Text(if (op.working) "正在核验…" else "重新核验本机记录") }
            Hint("如果仍无法读取，请使用另一台已验证的管理设备核对原登记，或联系管理员。请勿撤销唯一可用的管理设备。聊天配对不受影响。")
        }
        return
    }
    var invite by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var certificate by remember { mutableStateOf<AdminCertificateReview?>(null) }
    var verified by remember { mutableStateOf<AdminIdentityReview?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var retire by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf(false) }
    val ready = !op.working && !state.busy
    val address = state.address
    val device = state.deviceId
    BackHandler(op.working) { }
    Feedback(op)
    Panel {
        Section("管理面")
        Hint(state.message)
        if (state.canRetry) VadeLiquidButton(enabled = ready, onClick = {
            op.run { owner.restore() }
        }) { Text("重新核验本机管理身份") }
        address?.let { Text(it) }
        device?.let { Hint("本机设备：$it") }
        if (state.canLogin && address != null && device != null && !switching) {
            val active = state.client
            if (active != null) {
                val account = remember(owner, active) { AdminAccountForm { owner.reviewAccount(active, it) } }
                AccountControls(account, ready, begin = { password = "" }) { review ->
                    op.run { account.confirm(review) { owner.confirmAccount(active, it) } }
                }
                if (account.editing || account.pending != null) return@Panel
            }
            Input("管理员密码", password, ready, secret = true) { password = it }
            VadeLiquidButton(primary = true, enabled = ready && password.isNotEmpty(),
                onClick = { login = true }) { Text("使用原设备密钥登录", color = VadeDesign.colors.onAccent) }
            Hint("重新登录不会新增设备。请仅在旧设备已撤销或确认未登记时停用原身份。")
            VadeLiquidTextButton(text = "核对并停用原身份", enabled = ready, onClick = { retire = true })
            if (state.canPrepareInvite) {
                Hint("切换成功后，本机将无法再恢复当前身份，原服务器的设备名额仍会保留。请先确认还有其他管理入口。")
                VadeLiquidTextButton(text = "绑定其他管理面", enabled = ready,
                    onClick = { password = ""; switching = true })
            }
        }
    }
    if (address != null && device != null && login) {
        Confirm("确认使用原设备密钥登录？", "$address\n设备：$device\n将向此管理面验证密码并签署本次登录挑战。",
            "登录", { login = false }) {
            val entered = password
            password = ""
            login = false
            op.run { owner.login(address, device, entered) }
        }
    }
    if (address != null && device != null && retire) {
        Confirm("确认原设备已撤销或未登记？",
            "$address\n设备：$device\n本机将停用此身份，不会删除历史密钥或替你撤销服务器登记。重新绑定会占用一个设备名额。",
            "停用本机身份", { retire = false }) {
            password = ""; retire = false
            op.run { owner.retireConfirmed(address, device) }
        }
    }
    if (!ready || !state.canPrepareInvite || (state.canLogin && !switching)) return
    if (switching) VadeLiquidTextButton(text = "返回原管理面", onClick = {
        password = ""; invite = ""; switching = false; verified = null; certificate = null
    })
    val identity = verified
    if (identity == null) Panel {
        Section("核对邀请")
        Hint("只接受主机名匹配的 HTTPS。自签证书请使用带 tls 指纹的完整邀请，并通过可信渠道核对。")
        Hint("短码另需填写管理面地址和独立核对过的身份指纹。")
        Input("邀请链接或绑定码", invite, ready, secret = true) { invite = it }
        val pasted = parseBindInput(invite)
        val uri = when (pasted) {
            is BindInput.FromUri -> pasted.uri
            is BindInput.TicketOnly -> {
                Input("管理面地址", host, ready) { host = it.trim() }
                Input("身份指纹（16 位）", fingerprint, ready) { fingerprint = it.trim().lowercase() }
                val target = parseAdminEndpoint(if ("://" in host) host else "https://$host")
                if (target?.isSecure == true && Regex("[0-9a-f]{16}").matches(fingerprint))
                    BindUri(target.baseUrl.substringAfter("://"), fingerprint, pasted.ticket, 1)
                else null
            }
            else -> null
        }
        if (invite.isNotBlank() && uri == null) Hint("请核对链接、地址和身份指纹。")
        VadeLiquidButton(primary = true, enabled = uri != null, onClick = {
            if (uri != null) op.run {
                certificate = try { owner.inspectCertificate(uri) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    throw UserIssue("无法核验证书。请核对网络、HTTPS 主机名和证书指纹，未发送绑定票。", true)
                }
                "已核验证书和主机名。"
            }
        }) { Text("检查服务器证书", color = VadeDesign.colors.onAccent) }
    } else Panel {
        Section(if (identity.firstSetup) "设置管理员密码" else "验证管理员密码")
        Text(identity.address)
        Hint("已验证身份签名：${identity.identity}")
        Hint("证书 SPKI：${identity.leaf}")
        Input(if (identity.firstSetup) "设置新密码" else "管理员密码", password, ready, secret = true) { password = it }
        if (identity.firstSetup) Hint("新密码 12–256 个字符，至少 4 个不同字符，不能使用常见弱密码。")
        val problem = identity.problem(password)
        if (password.isNotEmpty() && problem != null) Hint(problem)
        Hint("签名挑战有效期最多 60 秒，超时后需重新核验。")
        VadeLiquidButton(primary = true, enabled = problem == null, onClick = { confirm = true }) {
            Text("核对并绑定", color = VadeDesign.colors.onAccent)
        }
        VadeLiquidTextButton(text = "取消本次绑定", onClick = { verified = null; password = "" })
    }
    certificate?.let { cert ->
        Confirm("核对管理面和证书", "${cert.address}\n身份指纹：${cert.identityShort}\n证书 SPKI：${cert.leaf}\n" +
            (if (cert.hasInvitationPin) "邀请中的证书指纹已匹配。请通过独立可信渠道核对地址、身份指纹与 SPKI。"
             else "邀请没有附带证书指纹，请通过另一个可信渠道核对上方 SPKI。") +
            "确认后仅向该证书对应的管理面发送一次性邀请，核验服务器身份。", "核验身份", { certificate = null }) {
            certificate = null
            op.run {
                verified = try { owner.inspectIdentity(cert) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) {
                    throw UserIssue("无法核验管理面身份或有效期。请核对邀请、证书和系统时间后再试。", true)
                }
                invite = ""
                "身份核验通过。"
            }
        }
    }
    if (identity != null && confirm) {
        Confirm("确认登记硬件密钥？", "${identity.address}\n身份指纹：${identity.identity.take(16)}\n" +
            (if (switching) "绑定成功后本机将停用原管理身份，但不会释放原服务器的设备名额。请保留其他管理入口。\n" else "") +
            "新登记占用一个设备名额（上限 5 台）。不影响聊天配对。",
            "确认绑定", { confirm = false }) {
            val entered = password
            password = ""; verified = null; confirm = false
            op.run {
                val result = owner.enroll(identity, entered)
                switching = false
                result
            }
        }
    }
}

/** Keep group headings outside the continuous surface, as in the phone reference. */
@Composable private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val t = VadeDesign.tokens
    if (LocalPhoneAppearance.current?.miuix == true) {
        Column(verticalArrangement = Arrangement.spacedBy(t.spacing.space4)) {
            SmallTitle(title, modifier = Modifier.semantics { heading() },
                textColor = t.colors.textSecondary,
                insideMargin = PaddingValues(horizontal = t.spacing.space16, vertical = t.spacing.space4))
            Panel(content)
        }
    } else Panel { Section(title); content() }
}

@Composable private fun <T> SettingChoice(
    title: String, options: List<Pair<T, String>>, selectedValue: T, onChange: (T) -> Unit,
) {
    val t = VadeDesign.tokens
    if (LocalPhoneAppearance.current?.miuix != true) {
        Hint(title)
        Segments(options, selectedValue, onChange)
        return
    }
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        BasicComponent(title = title,
            insideMargin = PaddingValues(vertical = t.spacing.space12),
            modifier = Modifier.heightIn(min = t.metrics.touchTargetMin),
            endActions = {
                Text(options.firstOrNull { it.first == selectedValue }?.second.orEmpty(),
                    style = t.typography.body, color = t.colors.textSecondary)
                DropdownArrowEndAction(t.colors.textTertiary, Modifier.padding(start = t.spacing.space4))
            }, role = Role.Button, onClick = { open = true })
        WindowListPopup(show = open, onDismissRequest = { open = false }) {
            ListPopupColumn {
                options.forEach { (value, label) ->
                    BasicComponent(title = label, role = Role.RadioButton,
                        modifier = Modifier.semantics { selected = value == selectedValue },
                        onClick = { open = false; onChange(value) })
                }
            }
        }
    }
}

@Composable internal fun PreferencesPage(inbox: SecondaryInbox) {
    val phone = LocalPhoneAppearance.current
    if (phone != null) {
        SettingsGroup("外观") {
            Section("界面风格")
            Segments(listOf(false to "Material", true to "Miuix"), phone.miuix, phone::chooseMiuix)
            if (phone.miuix) {
                Toggle("玻璃效果", "为导航和控件添加玻璃质感。", phone.glass, phone::chooseGlass)
                if (phone.glass) when (vadeGlassTier(LocalView.current.isHardwareAccelerated)) {
                    VadeGlassTier.Flat -> Hint("当前设备不支持背景模糊，已使用高对比度底色。")
                    VadeGlassTier.Blur -> Hint("当前设备支持模糊，不启用折射。")
                    VadeGlassTier.Refraction -> Unit
                }
            }
        }
        SettingsGroup("显示") {
            SettingChoice("导航样式", listOf(false to "固定", true to "悬浮"), phone.floating, phone::chooseFloating)
            SettingChoice("明暗", listOf(VadeThemeMode.FollowSystem to "跟随系统", VadeThemeMode.Light to "浅色",
                VadeThemeMode.Dark to "深色"), phone.state.theme, phone.state::chooseTheme)
            if (phone.temporary) Hint("部分外观设置未能保存在本机，仅本次生效。")
        }
    }
    SettingsGroup("阅读与输入") {
        for (spec in ProfileSwitchSpecs) {
            val key = "android." + spec.id.name
            var on by remember(key) { mutableStateOf(Preferences.read(key)?.let { it != "off" } ?: spec.default) }
            Toggle(spec.title, spec.subtitle, on) { on = it; Preferences.write(key, if (it) "on" else "off") }
        }
    }
    SettingsGroup("提醒") {
        SystemNoticeSetting()
        for (spec in NotificationSpecs) {
            val description = when (spec.kind) {
                NotificationKind.Approval -> "在活动页标出尚未处理的审批。"
                NotificationKind.TaskDone -> "任务结束后更新活动页的未读数。"
                NotificationKind.SkillProposal -> "在能力页标出新收到的技能提案。"
                NotificationKind.Failure -> "会话回复或后台任务失败时更新活动页的未读数。"
            }
            Toggle(spec.title, description, inbox.notificationEnabled(spec.kind)) {
                inbox.setNotification(spec.kind, it)
            }
        }
    }
}

@Composable internal fun Diagnostics(connection: VadeConnection) {
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    @Suppress("DEPRECATION")
    val build = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionCode }
    Panel {
        Section("Vade · 偕行")
        Text("版本 $version · 构建 $build")
        Hint("Apache License 2.0")
        TransportLabel(connection.transport)
    }
    DiagnosticsExport(connection, version.orEmpty(), build)
    val summary = listOf("Vade · $version ($build)", "Android API ${android.os.Build.VERSION.SDK_INT}",
        if (connection.connected) "内核已连接" else "内核未连接",
        if (connection.adminClient?.hasToken == true) "管理登录有效" else "没有有效的管理会话").joinToString("\n")
    Panel {
        Section("诊断摘要")
        Text(summary)
        Hint("分享内容仅包含以上信息。")
        var failed by remember { mutableStateOf(false) }
        VadeLiquidButton(primary = true, onClick = {
            val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, summary)
            failed = runCatching { context.startActivity(Intent.createChooser(share, "分享诊断摘要")) }.isFailure
        }) { Text("分享摘要", color = VadeDesign.colors.onAccent) }
        if (failed) Hint("未找到可用的分享应用。")
    }
}

@Composable internal fun Devices(admin: AdminClient, connection: VadeConnection, go: (Destination) -> Unit) {
    val self = connection.adminState.deviceId
    val access = connection.admin?.managementDevices
    if (self == null || access == null || connection.adminClient !== admin) {
        NeedsAdmin(go)
        return
    }
    key(access, admin, self) {
        val directory = remember {
            ManagementDevices(access, self, allowSelf = true) {
                connection.adminClient === admin && connection.adminOwner.state.value.client === admin &&
                    connection.adminState.deviceId == self
            }
        }
        val scope = rememberCoroutineScope()
        DisposableEffect(directory) { onDispose { directory.dispose() } }
        LaunchedEffect(directory) { directory.refresh() }
        Panel {
            Section("本机当前会话")
            TransportLabel(connection.transport)
            Hint("下列登记仅代表管理授权。当前管理面未报告平台、应用版本，不能据此推断其他设备的消息加密方式。")
        }
        if (directory.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        directory.notice?.let { Hint(it) }
        VadeLiquidButton(onClick = { scope.launch { directory.refresh() } },
            enabled = !directory.busy && directory.pending == null) { Text("刷新设备", color = VadeDesign.colors.textPrimary) }
        if (directory.maximum > 0) Hint("已绑定 ${directory.rows.size} / ${directory.maximum}")
        for (record in directory.rows) key(record.id) {
            Panel {
                Section(record.label + if (record.self) " · 本机" else "")
                Text("设备 ID：${record.id}")
                if (record.hardwareClaim) Hint(record.protection)
                else Text(record.protection, color = VadeDesign.colors.warning, style = VadeDesign.typography.caption)
                Hint(record.times)
                VadeLiquidTextButton(text = "撤销访问", enabled = directory.canPropose(record),
                    onClick = { directory.propose(record) })
            }
        }
        directory.question?.let { question ->
            Confirm("撤销设备访问？", question, "确认撤销", directory::cancel) {
                scope.launch {
                    if (directory.confirm() && connection.adminClient === admin &&
                        connection.adminState.deviceId == self) {
                        connection.adminOwner.retireConfirmed(admin.baseUrl, self)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModuleInvitation(access: ModuleInviteAccess, current: () -> Boolean) {
    val form = remember(access) { ModuleInviteForm(access, current = current) }
    var open by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(form) { onDispose { form.dispose() } }
    LaunchedEffect(form, form.pending) {
        while (form.pending) {
            form.tick()
            kotlinx.coroutines.delay(250)
        }
    }
    Panel {
        Section("模块配对")
        if (!open) {
            VadeLiquidTextButton("邀请模块接入", onClick = { open = true })
        } else {
            Hint("配对码仅显示一次，离开页面不会自动撤销。请只交给你信任的模块。")
            Input("模块 ID，如 com.example.assistant", form.module, !form.busy && !form.pending, change = form::update)
            Input("实例 ID（可选），如 worker-1", form.instance, !form.busy && !form.pending,
                change = form::updateInstance)
            Hint("留空即不限定实例。可使用小写字母、数字和短横线，不以短横线开头，最多 32 位。")
            val question = form.confirmation
            if (question != null) {
                Hint(question)
                Actions {
                    VadeLiquidTextButton("确认", enabled = !form.busy, onClick = { scope.launch { form.confirm() } })
                    VadeLiquidTextButton("取消", enabled = !form.busy, onClick = form::cancel)
                }
            } else if (form.pending) {
                form.code?.let { Hint("一次性配对码：$it · 剩余 ${form.remaining} 秒") }
                VadeLiquidTextButton("撤销本次邀请…", enabled = !form.busy, onClick = form::proposeRevoke)
            } else {
                VadeLiquidTextButton("为此模块签发 3 分钟配对码…", enabled = form.canIssue,
                    onClick = form::proposeIssue)
                VadeLiquidTextButton("收起", enabled = !form.busy, onClick = { open = false })
            }
            form.notice?.let { Hint(it) }
        }
    }
}

@Composable
private fun NativePolicies(access: PolicyAccess, enabled: Boolean, current: () -> Boolean) {
    val model = remember(access) { PolicyEditor(access, current) }
    val scope = rememberCoroutineScope()
    var open by remember(access) { mutableStateOf(false) }
    var section by remember(access) { mutableStateOf("模型") }
    val ready = enabled && !model.busy
    DisposableEffect(model) { onDispose { model.dispose() } }
    PolicyAction(if (open) "收起全局设置" else "默认模型与管理策略", ready) {
        open = !open
        if (open) scope.launch { model.refresh() } else model.cancel()
    }
    if (!open) return
    Hint("只修改本次管理登录对应的 Core，不影响已单独选择模型的会话。")
    model.notice?.let { Hint(it) }
    if (model.busy) {
        Hint("正在核验管理设置…")
        return
    }
    val question = model.question
    val selected = model.selected
    val risk = model.proposedRisk
    when {
        question != null -> {
            if (risk == null) Hint(question)
            else PolicyWarning("风险设置，需二次确认：$question", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            PolicyAction(risk?.confirmLabel ?: "确认修改", ready && model.canPropose) { scope.launch { model.confirm() } }
            PolicyAction("取消", ready) { model.cancel() }
        }
        selected != null -> {
            PolicyValue(selected, "${selected.name} · 当前：${selected.format()}")
            if (selected.isChoice) {
                var search by remember(selected) { mutableStateOf("") }
                var page by remember(selected, search) { mutableIntStateOf(0) }
                if (selected.choices.size > 6) {
                    Input("搜索可用模型", search, ready) { search = it }
                }
                val matches = selected.choices.filter { selected.format(it).contains(search, ignoreCase = true) }
                Hint("拟改为：${selected.format(model.draft)}")
                if (matches.isEmpty()) Hint("没有匹配的选项。")
                matches.drop(page * 6).take(6).forEach { choice ->
                    VadeChoice(selected.format(choice), selected = choice == model.draft,
                        enabled = ready && choice != model.draft) { model.update(choice) }
                }
                if (page > 0) PolicyAction("上一页", ready) { page-- }
                if ((page + 1) * 6 < matches.size) PolicyAction("下一页", ready) { page++ }
            } else {
                Input("${selected.name}（${selected.range}）", model.draft, ready, change = model::update)
                if (selected.group == "上下文") Hint("压缩后的目标占比应低于触发占比。")
            }
            if (risk != null) PolicyWarning("修改风险：${risk.explanation}")
            PolicyAction("核对修改…", ready && model.canPropose) { model.propose() }
            PolicyAction("取消", ready) { model.cancel() }
        }
        else -> {
            val sections = model.rows.map { it.group }.distinct()
            val shown = section.takeIf { it in sections } ?: sections.firstOrNull()
            Actions {
                sections.forEach { item ->
                    VadeChoice(item, selected = shown == item, enabled = ready) { section = item }
                }
            }
            model.sectionNote(shown)?.let { Hint(it) }
            model.rows.filter { it.group == shown }.forEach { item ->
                PolicyValue(item, item.summary)
                if (item.writable) PolicyAction("修改${item.name}", ready) { model.edit(item) }
            }
            PolicyAction("刷新设置", ready) { scope.launch { model.refresh() } }
        }
    }
}

@Composable
private fun PolicyValue(item: AdminPolicy, text: String) {
    if (item.currentRisk == null) Hint(text) else PolicyWarning("当前风险设置：$text")
}

@Composable
private fun PolicyWarning(text: String, modifier: Modifier = Modifier) {
    // Keep risk text on the tested opaque surface, not on tinted glass.
    val colors = VadeDesign.colors
    Text(text, modifier.fillMaxWidth().background(colors.surface), style = VadeDesign.typography.body, color = colors.danger)
}

@Composable
private fun PolicyAction(title: String, ready: Boolean, click: () -> Unit) {
    VadeLiquidTextButton(title, enabled = ready, onClick = click)
}
