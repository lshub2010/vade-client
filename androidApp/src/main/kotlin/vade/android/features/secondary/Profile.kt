package vade.android.features.secondary

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import vade.android.design.glass.VadeSwitchRow
import vade.android.design.glass.VadeLiquidTextButton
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
import androidx.compose.ui.text.input.*
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*
import vade.android.integration.VadeConnection
import vade.ui.admin.*
import vade.ui.pages.profile.NotificationSpecs
import vade.ui.pages.profile.ProfileSwitchSpecs
import vade.ui.platform.Preferences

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
        Link(Destination.Bind, VadeIcons.Pending, admin),
        Link(Destination.GlobalModel, VadeIcons.Model, "管理面授权后可修改"),
        Link(Destination.Devices, MetaIcons["phone"] ?: VadeIcons.Person),
        skillLink.copy(detail = ""), memoryLink.copy(detail = ""))
    AdminTopology(connection, go)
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
        Text(title, style = t.typography.body)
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
        Hint("只接受系统信任、主机名匹配的 HTTPS 证书。不支持默认明文或未受信任的自签名证书。")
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
                    throw UserIssue("无法核验证书。请核对网络、HTTPS 主机名和系统证书信任，未发送邀请。", true)
                }
                "已核验系统证书和主机名。"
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
            (if (cert.hasInvitationPin) "邀请中的证书指纹已匹配。"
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

@Composable internal fun PreferencesPage(onTheme: ((String) -> Unit)?, onBarStyle: ((String) -> Unit)?, inbox: SecondaryInbox) {
    var theme by remember { mutableStateOf(Preferences.read("android.theme") ?: "system") }
    if (onTheme != null || onBarStyle != null) Panel {
        Section("外观")
        if (onTheme != null) {
            Hint("主题")
            Segments(listOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色"), theme) { value ->
                Preferences.write("android.theme", value)
                theme = value
                onTheme(value)
            }
        }
        if (onBarStyle != null) {
            var bar by remember { mutableStateOf(Preferences.read("android.barStyle") ?: "floatingBlur") }
            Hint("底部导航")
            Segments(listOf("fixed" to "固定", "floating" to "悬浮", "floatingBlur" to "悬浮模糊"), bar) { value ->
                Preferences.write("android.barStyle", value)
                bar = value
                onBarStyle(value)
            }
        }
        Hint("外观与阅读偏好保存在这台设备上。")
    }
    Panel {
        Section("阅读与输入")
        for (spec in ProfileSwitchSpecs) {
            val key = "android." + spec.id.name
            var on by remember(key) { mutableStateOf(Preferences.read(key)?.let { it != "off" } ?: spec.default) }
            Toggle(spec.title, spec.subtitle, on) { on = it; Preferences.write(key, if (it) "on" else "off") }
        }
    }
    Panel {
        Section("提醒")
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

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

@Composable internal fun Devices(admin: AdminClient, connection: VadeConnection, go: (Destination) -> Unit) {
    val op = rememberMutation()
    var revoke by remember { mutableStateOf<String?>(null) }
    val self = connection.adminState.deviceId
    var refresh by remember { mutableIntStateOf(0) }
    Feedback(op, go)
    Panel {
        Section("本机当前会话")
        TransportLabel(connection.transport)
        Hint("下列设备登记仅代表管理面授权，不能据此推断其他设备的消息加密方式。")
    }
    VadeLiquidButton(onClick = { refresh++ }, enabled = !op.working) { Text("刷新设备", color = VadeDesign.colors.textPrimary) }
    Remote(op.revision to refresh, go, { admin.get("/admin/api/devices", JsonObject.serializer()).valueOrThrow() }) { data ->
        val devices = data["items"] as? JsonArray
        when {
            devices == null -> Hint("无法识别设备列表。")
            devices.isEmpty() -> Hint("未找到已绑定设备。")
            else -> {
                Hint("已绑定 ${devices.size}" + (data.field("max")?.let { " / $it" } ?: ""))
                devices.forEach { item ->
                    val device = item as? JsonObject ?: return@forEach
                    val id = device.field("device_id") ?: return@forEach
                    Panel {
                        Section((device.field("label")?.ifBlank { null } ?: id) + if (self == id) " · 本机" else "")
                        Text(id)
                        Hint(listOfNotNull(device.field("alg"), device.field("fp8"),
                            when (device.field("hardware_backed")) {
                                "true" -> "硬件保护"
                                "false" -> "软件密钥"
                                else -> "密钥保护方式未知"
                            }).joinToString(" · "))
                        if (device.field("hardware_backed") == "false")
                            Text("此密钥未受硬件保护", color = VadeDesign.colors.warning, style = VadeDesign.typography.caption)
                        listOfNotNull(device.field("platform"), device.field("app_version"))
                            .joinToString(" · ").takeIf { it.isNotBlank() }?.let { Hint(it) }
                        device.field("added_at")?.let { Hint("添加于 $it") }
                        device.field("last_used_at")?.let { Hint("上次使用 $it") }
                        if (!op.readOnly) VadeLiquidTextButton(text = "撤销访问",
                            enabled = !op.working, onClick = { revoke = id })
                    }
                }
            }
        }
    }
    revoke?.let { id ->
        Confirm("撤销设备访问？", id + if (self == id) "\n本机需要重新绑定管理面。" else "\n该设备将失去管理权限。",
            "撤销", { revoke = null }) {
            revoke = null
            op.run {
                val ack = admin.send(HttpMethod.Post, "/admin/api/devices/${Uri.encode(id)}/revoke",
                    AdminAck.wireSerializer, JsonObject(emptyMap())).valueOrThrow()
                if (!ack.ok) throw UserIssue("内核未确认撤销，请刷新设备列表。")
                if (self == id && connection.adminClient === admin) {
                    val result = connection.adminOwner.retireConfirmed(admin.baseUrl, id)
                    "已撤销设备访问。$result"
                } else "已撤销设备访问"
            }
        }
    }
}
