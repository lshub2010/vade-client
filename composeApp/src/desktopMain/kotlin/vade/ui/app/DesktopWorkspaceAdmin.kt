package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.admin.*
import vade.ui.ds.tokens.VadeDesign

/** URI or address + identity fingerprint + ticket. Never discard an invitation's TLS pin. */
internal fun desktopInvite(raw: String, address: String, fingerprint: String): BindUri? {
    parseBindUri(raw)?.let { return it }
    val normalized = normalizeTicket(raw) ?: return null
    val endpoint = parseAdminEndpoint(address)?.takeIf { it.isSecure } ?: return null
    val fp = fingerprint.trim().lowercase()
    if (!Regex("[0-9a-f]{16}").matches(fp)) return null
    return BindUri("${endpoint.host}:${endpoint.port}", fp, normalized, BIND_URI_VERSION)
}

internal class DesktopWorkspaceAdmin(private val owner: DesktopAdminOwner = DesktopAdminOwner()) : WorkspaceAdmin {
    override val state get() = owner.state
    override fun close() = owner.close()

    @Composable
    override fun Controls() {
        val access by state.collectAsState()
        val bound = access
        val scope = rememberCoroutineScope()
        var signingIn by remember { mutableStateOf(false) }
        var invite by remember { mutableStateOf("") }
        var address by remember { mutableStateOf("") }
        var fingerprint by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var local by remember { mutableStateOf("") }
        var confirmation by remember { mutableStateOf("") }
        var certificate by remember { mutableStateOf<AdminCertificateReview?>(null) }
        var identity by remember { mutableStateOf<AdminIdentityReview?>(null) }
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf<String?>(null) }
        fun clear() {
            invite = ""; password = ""; local = ""; confirmation = ""; fingerprint = ""
            certificate = null; identity = null; notice = null
        }
        fun run(block: suspend () -> String?) {
            if (busy) return
            busy = true
            notice = null
            scope.launch {
                try { notice = block() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { notice = "核验未通过。请检查管理地址、HTTPS 证书和邀请指纹。自签证书需要带 tls 指纹的完整邀请。" }
                finally { busy = false }
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("桌面管理 · Ed25519 软件密钥", style = VadeDesign.typography.body, color = VadeDesign.colors.onSurface)
            AdminNote("管理授权与会话配对相互独立。本机密钥由独立口令加密，不是硬件密钥。重启后需重新登录，不能用此登录代替会话审批。", warning = true)
            val cert = certificate
            val review = identity
            if (bound != null) {
                AdminNote("已登录 ${bound.address} · 设备 ${bound.deviceId}")
                val account = remember(owner, bound) { AdminAccountForm { owner.reviewAccount(bound, it) } }
                DesktopAccountControls(account, !busy) { review ->
                    run {
                        val result = account.confirm(review) { owner.confirmAccount(bound, it) }
                        if (state.value == null) {
                            address = bound.address
                            signingIn = true
                        }
                        result
                    }
                }
                val self = bound.deviceId
                if (self != null) bound.api.managementDevices?.let { capability ->
                    key(capability, self) {
                        DesktopManagementDevices(capability, self, !busy) { state.value === bound }
                    }
                }
                bound.api.policyAccess?.let { access ->
                    key(access) { DesktopPolicies(access, !busy) { state.value === bound } }
                }
                bound.api.nodeAccess?.let { access ->
                    key(access) { DesktopNodes(access, !busy) { state.value === bound } }
                }
                bound.api.localModules?.let { capability ->
                    key(capability) {
                        LocalModuleControls(
                            access = capability, enabled = !busy, current = { state.value === bound },
                            note = { text, warning -> AdminNote(text, warning) },
                            action = { label, ready, click -> AdminButton(label, ready, click) },
                            secret = { value, change -> AdminSecret("管理员密码（非本机密钥口令）", value, !busy, change) },
                        )
                    }
                }
                bound.api.moduleInvites?.let { capability ->
                    key(capability) { DesktopModuleInvite(capability, !busy) { state.value === bound } }
                }
                AdminButton("退出管理登录，保留本机密钥", !busy) {
                    run {
                        address = bound.address
                        signingIn = true
                        if (owner.logout(bound)) "已退出管理登录。" else "未能确认这次管理登录已退出，请核对当前登录状态。"
                    }
                }
            } else {
                val endpoint = parseAdminEndpoint(address)?.takeIf { it.isSecure }
                if (!signingIn && cert == null) {
                    AdminSecret("邀请链接或 26 位绑定票", invite, !busy) { invite = it }
                    if (parseBindUri(invite) == null) {
                        TextField(address, { address = it }, label = "管理地址 https://主机:8444", singleLine = true,
                            enabled = !busy, modifier = Modifier.fillMaxWidth())
                        TextField(fingerprint, { fingerprint = it }, label = "Core 身份指纹（16 位）", singleLine = true,
                            enabled = !busy, modifier = Modifier.fillMaxWidth())
                    }
                    val parsed = desktopInvite(invite, address, fingerprint)
                    if (parsed != null) {
                        AdminNote("仅先核验 https://${parsed.host} 证书。此步不发送绑定票或密码。")
                    }
                    AdminButton("检查服务证书", !busy && parsed != null) {
                        if (parsed != null) run {
                            certificate = owner.inspectCertificate(parsed)
                            invite = ""
                            address = "https://${parsed.host}"
                            null
                        }
                    }
                } else if (cert != null && review == null) {
                    SelectionContainer { AdminNote("${cert.address}\n证书公钥 SHA-256：${cert.leaf}\n邀请身份指纹：${cert.identityShort}") }
                    AdminNote(if (cert.hasInvitationPin) "邀请中的证书指纹已匹配。请通过独立可信渠道核对地址、身份指纹和证书公钥摘要，再发送绑定票。"
                        else "邀请无证书指纹，请与管理员独立核对完整证书公钥摘要。")
                    AdminButton("确认服务并发送绑定票", !busy) {
                        run { identity = owner.inspectIdentity(cert); null }
                    }
                } else {
                    if (review != null) {
                        SelectionContainer { AdminNote("${review.address}\n已验签的 Core 身份 SHA-256：${review.identity}") }
                        AdminNote("请与管理员核对身份。确认后将登记此桌面设备。")
                    } else {
                        TextField(address, { address = it }, label = "已登记的管理地址 https://主机:8444",
                            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    }
                    AdminSecret(if (review?.firstSetup == true) "设置管理员密码" else "管理员密码", password, !busy) { password = it }
                    AdminSecret("独立的本机管理密钥口令", local, !busy) { local = it }
                    if (!signingIn) {
                        AdminSecret("再次输入本机口令", confirmation, !busy) { confirmation = it }
                        AdminNote("口令 12–256 个字符，至少 4 种字符；不会发送给服务器。已有密钥不会被覆盖。")
                    }
                    val problem = review?.problem(password)
                    if (problem != null && password.isNotEmpty()) AdminNote(problem, warning = true)
                    val valid = password.isNotEmpty() && local.length in 12..256 && local != password &&
                        (if (signingIn) endpoint != null else review != null && problem == null &&
                            local == confirmation && local.toSet().size >= 4)
                    if (password.isNotEmpty() && local == password) AdminNote("请为本机密钥使用不同的口令。", true)
                    AdminButton(if (signingIn) "使用已登记密钥登录" else "确认身份并登记本机", !busy && valid) {
                        run {
                            val secret = local.toCharArray()
                            val entered = password
                            clear()
                            try {
                                if (review != null) owner.enroll(review, entered, secret)
                                else owner.signIn(requireNotNull(endpoint).baseUrl, entered, secret)
                            } finally { secret.fill('\u0000') }
                        }
                    }
                }
                if (cert != null) AdminButton("取消本次核验", !busy) { clear() }
                AdminButton(if (signingIn) "使用管理员邀请绑定" else "已有本机密钥，直接登录", !busy) {
                    clear(); signingIn = !signingIn
                }
            }
            if (busy) AdminNote("正在核验管理服务…")
            notice?.let { AdminNote(it) }
        }
    }
}

@Composable
private fun DesktopAccountControls(
    form: AdminAccountForm, enabled: Boolean, confirm: (AdminAccountReview) -> Unit,
) {
    DisposableEffect(form) { onDispose { form.cancel() } }
    val review = form.pending
    if (review != null) {
        AdminNote(review.action.title + "？\n" + review.summary, warning = true)
        AdminButton("确认" + review.action.title,
            enabled) { confirm(review) }
        AdminButton("取消", enabled, form::cancel)
    } else if (form.editing) {
        AdminSecret("旧密码", form.old, enabled, form::updateOld)
        AdminSecret("新密码", form.next, enabled, form::updateNext)
        AdminSecret("再次输入新密码", form.repeat, enabled, form::updateRepeat)
        AdminNote(form.problem ?: "新密码需 12–256 个字符，至少 4 个不同字符。不要使用本机密钥口令。")
        AdminButton("核对更改", enabled && form.canReview) { form.propose(AdminAccountAction.Password) }
        AdminButton("取消", enabled, form::cancel)
    } else {
        AdminButton("更改管理员密码", enabled, form::edit)
        AdminButton("登出全部设备", enabled) { form.propose(AdminAccountAction.LogoutAll) }
        form.notice?.let { AdminNote(it, warning = true) }
    }
}

@Composable
private fun DesktopModuleInvite(access: ModuleInviteAccess, enabled: Boolean, current: () -> Boolean) {
    val form = remember(access) { ModuleInviteForm(access, current = current) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    DisposableEffect(form) { onDispose { form.dispose() } }
    LaunchedEffect(form, form.pending) {
        while (form.pending) {
            form.tick()
            kotlinx.coroutines.delay(250)
        }
    }
    if (!open) {
        AdminButton("邀请模块接入", enabled) { open = true }
        return
    }
    AdminNote("填写模块清单中的 ID。配对码仅在此显示一次，离开页面不会自动撤销。请只交给你信任的模块。")
    TextField(form.module, form::update, label = "模块 ID，如 com.example.assistant", singleLine = true,
        enabled = enabled && !form.busy && !form.pending, modifier = Modifier.fillMaxWidth())
    TextField(form.instance, form::updateInstance, label = "实例 ID（可选），如 worker-1", singleLine = true,
        enabled = enabled && !form.busy && !form.pending, modifier = Modifier.fillMaxWidth())
    AdminNote("留空即不限定实例。可使用小写字母、数字和短横线，不以短横线开头，最多 32 位。")
    val question = form.confirmation
    if (question != null) {
        AdminNote(question, warning = true)
        AdminButton("确认", enabled && !form.busy) { scope.launch { form.confirm() } }
        AdminButton("取消", enabled && !form.busy, form::cancel)
    } else if (form.pending) {
        form.code?.let { AdminNote("一次性配对码：$it · 剩余 ${form.remaining} 秒") }
        AdminButton("撤销本次邀请…", enabled && !form.busy, form::proposeRevoke)
    } else {
        AdminButton("为此模块签发 3 分钟配对码…", enabled && form.canIssue, form::proposeIssue)
        AdminButton("收起", enabled && !form.busy) { open = false }
    }
    form.notice?.let { AdminNote(it) }
}

@Composable
private fun DesktopNodes(access: NodeAccess, enabled: Boolean, current: () -> Boolean) {
    val model = remember(access) { NodeDirectory(access, current) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var page by remember(model.rows) { mutableIntStateOf(0) }
    DisposableEffect(model) { onDispose { model.dispose() } }
    val ready = enabled && !model.busy
    AdminButton(if (open) "收起节点" else "查看节点", ready) {
        open = !open
        model.cancel()
        if (open) scope.launch { model.refresh() }
    }
    if (!open) return
    LaunchedEffect(model) { model.watch() }
    if (model.busy) AdminNote("正在核验节点状态…")
    model.notice?.let { AdminNote(it) }
    val question = model.question
    if (question != null) {
        model.preview?.let { AdminNote(it.summary) }
        question.lines().chunked(8).forEach { AdminNote(it.joinToString("\n"), warning = true) }
        val label = if (model.chosen?.permanent == true) "确认吊销全部已列绑定" else "确认变更"
        AdminButton(label, ready) { scope.launch { model.confirm() } }
        AdminButton("取消", ready) { model.cancel() }
        return
    }
    val preview = model.preview
    if (preview != null) {
        var toolsPage by remember(preview) { mutableIntStateOf(0) }
        AdminNote(preview.id)
        AdminNote(preview.summary)
        AdminNote(preview.mode)
        AdminButton("返回节点列表", ready) { model.cancel() }
        for (control in preview.controls) {
            AdminButton(control.label, ready) { model.choose(control) }
        }
        val first = toolsPage * 4
        if (preview.tools.isNotEmpty()) AdminNote("工具风险 · 第 ${first + 1}–${minOf(first + 4, preview.tools.size)} 个")
        for (tool in preview.tools.drop(first).take(4)) {
            AdminNote(tool.description)
            for (action in preview.actionsFor(tool))
                AdminButton(action.label, ready) { model.choose(action) }
        }
        if (toolsPage > 0) AdminButton("上一组工具", ready) { toolsPage-- }
        if (first + 4 < preview.tools.size) AdminButton("下一组工具", ready) { toolsPage++ }
        return
    }
    val nodes = model.rows
    if (model.hasSnapshot && nodes.isEmpty()) AdminNote("管理面未返回任何节点。")
    val from = page * 6
    val end = minOf(nodes.size, from + 6)
    if (end > from) AdminNote("第 ${from + 1}–$end 个，共 ${nodes.size} 个节点 · ${if (model.live) "实时同步" else "手动刷新"}")
    for (node in nodes.drop(from).take(6)) {
        AdminNote(listOfNotNull(node.label, node.id).joinToString(" · "))
        AdminNote(listOfNotNull(node.kind, node.status, node.management,
            node.toolCount?.let { "$it 个工具" }, node.roles.takeIf { it.isNotEmpty() }?.joinToString("、"))
            .joinToString(" · "))
        node.enabled?.let { active ->
            val label = if (model.requiresPreview) "查看影响与管理操作"
                else if (active) "停用此节点…" else "允许此节点重连…"
            AdminButton(label, ready) { scope.launch { model.review(node) } }
        }
    }
    if (from > 0) AdminButton("上一页", ready) { page-- }
    if (end < nodes.size) AdminButton("下一页", ready) { page++ }
    AdminButton("刷新节点", ready) { scope.launch { model.refresh() } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopPolicies(access: PolicyAccess, enabled: Boolean, current: () -> Boolean) {
    val model = remember(access) { PolicyEditor(access, current) }
    val scope = rememberCoroutineScope()
    var open by remember(access) { mutableStateOf(false) }
    var section by remember(access) { mutableStateOf("模型") }
    val ready = enabled && !model.busy
    DisposableEffect(model) { onDispose { model.dispose() } }
    AdminButton(if (open) "收起全局设置" else "默认模型与管理策略", ready) {
        open = !open
        if (open) scope.launch { model.refresh() } else model.cancel()
    }
    if (!open) return
    AdminNote("只修改本次管理登录对应的 Core，不影响已单独选择模型的会话。")
    model.notice?.let { AdminNote(it) }
    if (model.busy) {
        AdminNote("正在核验管理设置…")
        return
    }
    val question = model.question
    val selected = model.selected
    when {
        question != null -> {
            AdminNote(question, warning = true)
            AdminButton("确认修改", ready) { scope.launch { model.confirm() } }
            AdminButton("取消", ready) { model.cancel() }
        }
        selected != null -> {
            AdminNote("${selected.name} · 当前：${selected.format()}")
            if (selected.isChoice) {
                var search by remember(selected) { mutableStateOf("") }
                var page by remember(selected, search) { mutableIntStateOf(0) }
                if (selected.choices.size > 6) {
                    TextField(search, { search = it }, label = "搜索可用模型", singleLine = true,
                        enabled = ready, modifier = Modifier.fillMaxWidth())
                }
                val matches = selected.choices.filter { selected.format(it).contains(search, ignoreCase = true) }
                AdminNote("拟改为：${selected.format(model.draft)}")
                if (matches.isEmpty()) AdminNote("没有匹配的选项。")
                matches.drop(page * 6).take(6).forEach { choice ->
                    AdminButton(selected.format(choice), ready && choice != model.draft) { model.update(choice) }
                }
                if (page > 0) AdminButton("上一页", ready) { page-- }
                if ((page + 1) * 6 < matches.size) AdminButton("下一页", ready) { page++ }
            } else {
                TextField(model.draft, model::update, label = "${selected.name}（${selected.range}）",
                    enabled = ready, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (selected.group == "上下文") AdminNote("压缩后的目标占比应低于触发占比。")
            }
            AdminButton("核对修改…", ready && model.canPropose) { model.propose() }
            AdminButton("取消", ready) { model.cancel() }
        }
        else -> {
            val sections = model.rows.map { it.group }.distinct()
            val shown = section.takeIf { it in sections } ?: sections.firstOrNull()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                sections.forEach { item ->
                    vade.ui.ds.components.GlassButton(onClick = { section = item }, enabled = ready && shown != item) {
                        Text(item)
                    }
                }
            }
            model.sectionNote(shown)?.let { AdminNote(it) }
            model.rows.filter { it.group == shown }.forEach { item ->
                AdminNote(item.summary)
                if (item.writable) AdminButton("修改${item.name}", ready) { model.edit(item) }
            }
            AdminButton("刷新设置", ready) { scope.launch { model.refresh() } }
        }
    }
}

/** Separate from chat pairing. Never guess another device's data-plane identity or crypto mode. */
@Composable
internal fun DesktopManagementDevices(
    access: ManagementDeviceAccess, self: String, enabled: Boolean, current: () -> Boolean,
) {
    var open by remember(access, self) { mutableStateOf(false) }
    if (!open) {
        AdminButton("管理设备授权", enabled) { open = true }
        return
    }
    val owner by rememberUpdatedState(current)
    val directory = remember(access, self) { ManagementDevices(access, self) { owner() } }
    DisposableEffect(directory) { onDispose { directory.dispose() } }
    LaunchedEffect(directory) { directory.refresh() }
    val scope = rememberCoroutineScope()
    val ready = enabled && !directory.busy
    LocalWorkspaceProtection.current?.let { protection ->
        AdminNote("本机当前聊天连接（与下方管理授权独立，可能连接到不同服务）")
        WorkspaceProtectionDetail(protection)
    }
    AdminNote("仅限管理面登记。此版本未报告平台和应用版本；设备名称与硬件保护均非独立认证结果。")
    if (directory.busy) AdminNote("正在核对管理设备…")
    directory.notice?.let { AdminNote(it) }
    if (directory.maximum > 0) AdminNote("已绑定 ${directory.rows.size} / ${directory.maximum}")
    val question = directory.question
    if (question != null) {
        AdminNote(question, warning = true)
        AdminButton("确认撤销管理授权", ready) { scope.launch { directory.confirm() } }
        AdminButton("取消撤销", ready, directory::cancel)
    } else {
        for (device in directory.rows) {
            key(device.id) {
                SelectionContainer {
                    AdminNote("${device.label}${if (device.self) " · 本机" else ""}\n设备 ID：${device.id}")
                }
                AdminNote(device.protection, warning = !device.hardwareClaim)
                AdminNote(device.times)
                if (device.self) {
                    AdminNote("可退出本机管理登录。如需撤销本机，请在另一台已绑定设备操作。")
                } else AdminButton("撤销设备授权…", ready && directory.canPropose(device)) {
                    directory.propose(device)
                }
            }
        }
        AdminButton("刷新管理设备", ready) { scope.launch { directory.refresh() } }
        AdminButton("收起设备列表", ready) { open = false }
    }
}
