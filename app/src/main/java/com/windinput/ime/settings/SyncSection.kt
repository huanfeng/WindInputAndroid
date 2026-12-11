package com.windinput.ime.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.SyncHub
import com.windinput.ime.settings.SyncModel.Form
import com.windinput.ime.settings.SyncModel.IdentityView
import com.windinput.ime.settings.SyncModel.LoginPhase
import com.windinput.ime.settings.SyncModel.Plan
import com.windinput.ime.settings.SyncModel.Step
import com.windinput.ime.settings.SyncModel.WizStep
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.RadioButtonLocation
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import uniffi.wind_android.MobileSyncHandle
import uniffi.wind_android.SyncException

/** 同步页在设置清单里的页 id */
internal const val PAGE_SYNC = "sync"

/** 状态刷新间隔：同步线程在后台推进，页面开着时轮询一次状态快照（很轻） */
private const val POLL_MS = 2000L

/** 清除结果未知后连设置一起轮询的次数（约 1 分钟） */
private const val CLEAR_POLLS = 30

/**
 * 同步页的导航：读当前子页、跳到某个子页。由设置页的路由实现（[SyncFlow.title] 即路由名），
 * 子页因此和其他设置子页一样有进出动画、侧滑返回，返回后主页面停在离开时的位置。
 */
internal class SyncNav(
    private val sub: () -> String?,
    private val detail: () -> String?,
    private val go: (sub: String?, detail: String?) -> Unit,
) {
    val flow: SyncFlow? get() = SyncFlow.current(sub(), detail())

    fun open(f: SyncFlow) {
        val (s, d) = SyncFlow.openFrom(f)
        go(s, d)
    }

    fun up() {
        val (s, d) = SyncFlow.up(sub(), detail())
        go(s, d)
    }

    /** 回同步主页面（从二级子页一步回去） */
    fun home() = go(null, null)
}

/**
 * 同步页的界面状态跨主页面与各子页共用，挂在设置页顶层：进入同步页时建、离开时丢
 * （设置页按 [ui] 起停 [SyncUiState.pollLoop]）。设置页的每次路由变化都要报给 [onRoute]。
 */
internal class SyncHolder(private val context: Context, private val scope: CoroutineScope, private val nav: SyncNav) {
    var ui by mutableStateOf<SyncUiState?>(null)
        private set

    fun onRoute(oldPage: String?, oldFlow: SyncFlow?, newPage: String?, newFlow: SyncFlow?) {
        if (oldPage == PAGE_SYNC && oldFlow != null && oldFlow != newFlow) ui?.flowLeft()
        if (newPage == PAGE_SYNC) {
            if (ui == null) ui = SyncUiState(context, scope, nav)
            // 配对页的查找与发码窗口跟着路由起停（离开同步页时由 dispose 收）
            ui?.clip?.onFlow(if (oldPage == PAGE_SYNC) oldFlow else null, newFlow)
        } else {
            ui?.dispose()
            ui = null
        }
    }

    /** 设置页销毁（转屏、回收）：界面状态随之作废 */
    fun dispose() {
        ui?.dispose()
    }
}

/**
 * 同步与互联页：与电脑版同一套流程与文案（`wind-setting/src/pages/sync/`），纯逻辑在 [SyncModel]。
 *
 * - 未加入同步库：只有配置区（「开始配置」「从配置文本导入」）；
 * - 已加入：服务器卡（存储信息、已用空间、同步密钥、配置文本导入导出与清除），另有状态、设备（列表在子页）、同步内容、安全几个区块。
 *
 * 电脑版的对话框（向导、导入 / 导出配置文本、确认身份、改号、换组、查看密钥、重置远端）在这里是子页（[SyncFlow]），
 * 系统返回先关子页；新生成的同步密钥没勾「我已保存」、导入在途时关不掉。
 * 行尾箭头只给进子页的行；弹对话框的行右侧写当前值，直接执行的用行尾小按钮。
 * 同步逻辑全在核心（进程内运行，见 [SyncHub]）。所有命令都在后台线程调（最长等 60 秒）。
 * 机密（存储密码、Secret、同步密钥）只在输入框状态里，提交后立刻清空，不写日志。
 */
@Composable
internal fun SyncSection(ui: SyncUiState) {
    MainPage(ui)
}

/** 同步页的子页 */
@Composable
internal fun SyncFlowScreen(ui: SyncUiState, flow: SyncFlow) {
    // 能关时交给设置页的返回（带动画）；关不得时拦下并说明原因
    BackHandler(enabled = ui.closeBlocked) { ui.closeFlow() }
    // 授权页要从设置页所在的任务打开（Custom Tab 叠在设置页上，回跳后一并收掉）
    val host = LocalContext.current
    DisposableEffect(host) {
        ui.hostContext = host
        onDispose { if (ui.hostContext === host) ui.hostContext = null }
    }
    when (flow) {
        SyncFlow.WIZARD -> WizardFlow(ui)
        SyncFlow.LINK_IMPORT -> LinkImportFlow(ui)
        SyncFlow.LINK_EXPORT -> LinkExportFlow(ui)
        SyncFlow.IDENTITY -> IdentityFlow(ui)
        SyncFlow.GROUP -> GroupFlow(ui)
        SyncFlow.GROUP_JOIN -> GroupJoinFlow(ui)
        SyncFlow.KEY_VIEW -> KeyViewFlow(ui)
        SyncFlow.RESET -> ResetFlow(ui)
        SyncFlow.PURGE -> PurgeFlow(ui)
        SyncFlow.USAGE -> UsageFlow(ui)
        SyncFlow.PAIR -> PairFlow(ui)
        SyncFlow.PAIR_HOST -> PairHostFlow(ui)
        SyncFlow.CLIP_OPTIONS -> ClipOptionsFlow(ui)
        SyncFlow.TRANSFER -> if (com.windinput.ime.BuildConfig.ANY_FILE) TransferFlow()
        SyncFlow.DEVICES -> DevicesFlow(ui)
    }
}

// ───────────────────────────── 主页面 ─────────────────────────────

@Composable
private fun MainPage(ui: SyncUiState) {
    val st = ui.status
    if (!ui.loaded) {
        Muted("读取中…")
        MessageLine(ui)
        return
    }
    val mode = SyncModel.pageMode(st.configured, ui.saved)
    if (mode == SyncModel.PageMode.UNKNOWN_BACKEND) {
        // 已保存的是更新版本才有的存储类型（只读）：只能重新配置或清除
        SectionTitle("服务器")
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow("需要更新版本", SyncModel.UNKNOWN_BACKEND_HINT, highlight = true)
            NavRow("重新配置", "更换同步存储", icon = SettingsIcons.backup) {
                if (!ui.busy) ui.openWizard()
            }
            ClearRow(ui)
        }
        MessageLine(ui)
        ConfirmPrompt(ui)
        return
    }
    if (mode == SyncModel.PageMode.SETUP) {
        // 没加入但留有配置（向导中途放弃、清除没清完、远端被重置）：也给清除
        val residue = SyncModel.hasResidue(st.hasSecret, ui.saved)
        SectionTitle("服务器")
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow("开始配置", if (residue) SyncModel.residueText(ui.saved) else SyncModel.INTRO, icon = SettingsIcons.backup) {
                if (!ui.busy) ui.openWizard()
            }
            NavRow("从配置文本导入", SyncModel.LINK_IMPORT_DESC, icon = SettingsIcons.import) {
                if (!ui.busy) ui.openLinkImport()
            }
            if (residue) ClearRow(ui)
        }
        // 设备互联不需要存储，放在最下；没有存储时同步密钥条目单独一张卡，在它之上
        SyncKeyStandalone(ui)
        ClipSyncCard(ui)
        MessageLine(ui)
        ConfirmPrompt(ui)
        return
    }

    // ── 服务器：存储信息、已用空间、同步密钥与配置文本操作 ──
    ServerCard(ui)

    // ── 状态 ──
    SectionTitle("状态")
    Card(modifier = Modifier.fillMaxWidth()) {
        SwitchPreference(
            checked = st.enabled,
            onCheckedChange = { ui.setMaster(it) },
            title = "数据同步",
            summary = "关闭后暂停同步，配置都保留",
        )
        InfoRow(
            "同步状态",
            "${SyncModel.statusValue(st)} · ${SyncModel.pendingText(st)}\n上次成功：${SyncModel.lastOkText(st.lastOk)}",
        ) {
            MiniButton("立即同步", enabled = SyncModel.canSyncNow(st) && !ui.busy) { ui.syncNow() }
        }
        ValueRow("同步间隔", "${ui.saved.intervalMin} 分钟", enabled = !ui.busy) { ui.intervalEditing = true }
        if (st.needsIdentity) {
            NavRow("需要确认本机身份", "确认之前本机不会同步", highlight = true) {
                if (!ui.busy) ui.openIdentity()
            }
        }
        when (st.errorKind) {
            SyncModel.ErrorKind.DANGER -> {
                NavRow("出错", st.lastError, highlight = true)
                if (st.duplicateDevice) NavRow("给本机改号", "另一台设备在用本机的设备号") { ui.openField(SyncModel.EditField.DEVICE_ID) }
            }
            SyncModel.ErrorKind.NOTICE -> NavRow("提示", "${st.lastError}。会自动重试，无需处理")
            SyncModel.ErrorKind.UPDATE -> NavRow("提示", st.updateNotice)
            SyncModel.ErrorKind.MASS_DELETE -> {
                NavRow("同步已暂停", st.lastError, highlight = true)
                DangerRow("确认删除…", SyncModel.MASS_DELETE_DESC) {
                    if (!ui.busy) ui.confirmKey = CONFIRM_MASS
                }
            }
            SyncModel.ErrorKind.NONE -> {}
        }
        if (st.conflicts > 0) {
            WithTitleInfo(SyncModel.CONFLICT_TITLE, SyncModel.CONFLICT_INFO) {
                NavRow(SyncModel.CONFLICT_TITLE, SyncModel.conflictDesc(st.conflicts))
            }
        }
    }
    MessageLine(ui)

    // ── 设备：本机名称、同步组、设备列表（列表在子页） ──
    SectionTitle("设备")
    Card(modifier = Modifier.fillMaxWidth()) {
        ValueRow(SyncModel.EditField.NAME.title, SyncModel.displayName(st, ui.saved), enabled = !ui.busy) {
            ui.openField(SyncModel.EditField.NAME)
        }
        ValueRow(SyncModel.EditField.DEVICE_ID.title, st.device.ifEmpty { "读取中…" }, enabled = !ui.busy) {
            ui.openField(SyncModel.EditField.DEVICE_ID)
        }
        val line = SyncModel.groupLine(st.group, st.groupName, ui.devices)
        if (st.needsIdentity) {
            // 身份未确认时核心拒绝换组
            NavRow(SyncFlow.GROUP.title, "$line（确认本机身份后可修改）")
        } else {
            NavRow(SyncFlow.GROUP.title, line) { if (!ui.busy) ui.openSub(SyncFlow.GROUP) }
        }
        NavRow(
            SyncFlow.DEVICES.title,
            SyncModel.devicesSummary(ui.devices, ui.devicesErr, st.removedWithData.size),
            highlight = ui.devicesErr.isNotEmpty(),
        ) { ui.openSub(SyncFlow.DEVICES) }
    }

    ConfirmPrompt(ui)
    FieldDialog(ui)
    if (ui.intervalEditing) IntervalDialog(ui)

    // ── 同步内容 ──
    SectionTitle("同步内容")
    Card(modifier = Modifier.fillMaxWidth()) {
        val c = ui.saved.content
        SwitchPreference(
            checked = c.learned,
            enabled = !ui.busy,
            onCheckedChange = { ui.setContent(c.copy(learned = it)) },
            title = "学习数据",
            summary = "临时词、选词计数、联想历史",
        )
        SwitchPreference(
            checked = c.completion,
            enabled = !ui.busy,
            onCheckedChange = { ui.setContent(c.copy(completion = it)) },
            title = "补全历史",
            summary = "邮箱后缀、网址、快捷输入历史",
        )
        SwitchPreference(
            checked = c.stats,
            enabled = !ui.busy,
            onCheckedChange = { ui.setContent(c.copy(stats = it)) },
            title = "打字统计",
            summary = "本机统计上传、其他设备统计下载",
        )
        SwitchPreference(
            checked = c.schemas,
            enabled = !ui.busy,
            onCheckedChange = { ui.setContent(c.copy(schemas = it)) },
            title = "方案",
            summary = SyncModel.resourceDesc(SyncModel.SCHEMAS_DESC, ui.localSizes.schemas),
        )
        SwitchPreference(
            checked = c.themes,
            enabled = !ui.busy,
            onCheckedChange = { ui.setContent(c.copy(themes = it)) },
            title = "皮肤",
            summary = SyncModel.resourceDesc(SyncModel.THEMES_DESC, ui.localSizes.themes),
        )
        if (!c.schemas || !c.themes) Body { Muted(SyncModel.RESOURCE_OFF_HINT) }
    }

    // ── 安全 ──
    SectionTitle("安全")
    Card(modifier = Modifier.fillMaxWidth()) {
        // 官方同步云端只读、已删除或未开通时不能重置
        val writable = ui.saved.kind != SyncModel.BackendKind.OFFICIAL || st.official?.let(SyncModel::officialWritable) ?: true
        if (writable) {
            NavRow(SyncFlow.RESET.title, SyncModel.RESET_DESC, icon = SettingsIcons.clear) { if (!ui.busy) ui.openReset() }
        } else {
            NavRow(SyncFlow.RESET.title, SyncModel.RESET_READ_ONLY, icon = SettingsIcons.clear)
        }
    }

    // ── 设备互联（与数据同步分开，放最下） ──
    ClipSyncCard(ui)
}

/**
 * 服务器卡（已配置）：首行只显示存储类型与信息；官方登录失效给「重新登录」，账号中心（官方、只开 https）整行开浏览器；
 * 已用空间整行进明细、行尾「刷新」（满额与只读用警示色）；其后是同步密钥、重新配置、配置文本导入导出与清除。
 */
@Composable
private fun ServerCard(ui: SyncUiState) {
    val st = ui.status
    val context = LocalContext.current
    val official = ui.saved.kind == SyncModel.BackendKind.OFFICIAL
    SectionTitle("服务器")
    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(SyncModel.serverTitle(ui.saved), SyncModel.serverSubtitle(ui.saved))
        if (SyncModel.needsLogin(ui.saved, st)) {
            NavRow(SyncModel.ROW_RELOGIN, SyncModel.RELOGIN_DESC, highlight = true) { if (!ui.busy) ui.openRelogin() }
        }
        SyncModel.accountCenterUrl(ui.saved, st)?.let { url ->
            NavRow(SyncModel.ROW_ACCOUNT_CENTER, SyncModel.ACCOUNT_CENTER_DESC) { openHttps(context, url) }
        }
        val o = st.official
        val (line, desc) = when {
            !official -> SyncModel.usageLine(st) to SyncModel.usageDesc(st, LocalDate.now())
            // 重启后首轮之前还没取到账号状态
            o == null -> SyncModel.OFFICIAL_USAGE_NONE to ""
            else -> SyncModel.officialUsageLine(o) to SyncModel.officialUsageDesc(o, LocalDate.now())
        }
        val warn = official && o != null && SyncModel.officialUsageWarns(o)
        BasicComponent(
            title = "已用空间",
            summary = listOf(line, if (warn) "" else desc).filter { it.isNotEmpty() }.joinToString("\n"),
            endActions = { MiniButton("刷新", enabled = SyncModel.canRefreshUsage(st, ui.busy)) { ui.refreshUsage() } },
            onClick = if (SyncModel.usageHasDetail(st)) ({ ui.openUsage() }) else null,
        )
        if (warn && desc.isNotEmpty()) Body { ErrorLine(desc) }
        SyncKeyEntry(ui)
        NavRow(SyncModel.ROW_RECONFIGURE, SyncModel.RECONFIGURE_DESC, icon = SettingsIcons.backup) {
            if (!ui.busy) ui.openWizard()
        }
        NavRow(SyncFlow.LINK_EXPORT.title, "其他设备导入后即可加入同步", icon = SettingsIcons.export) {
            if (!ui.busy) ui.openLinkExport()
        }
        NavRow(SyncFlow.LINK_IMPORT.title, "换成另一台设备的存储与同步密钥", icon = SettingsIcons.import) {
            if (!ui.busy) ui.openLinkImport()
        }
        ClearRow(ui)
    }
}

/** 「设备列表」子页：按组列出，组标题旁「刷新」；可移除的设备行尾「移除」（确认框），末尾清除已移除设备的数据 */
@Composable
private fun DevicesFlow(ui: SyncUiState) {
    val st = ui.status
    if (ui.devicesErr.isNotEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) { NavRow("读取设备列表失败", ui.devicesErr, highlight = true) }
    }
    val today = LocalDate.now()
    val groups = SyncModel.groupDevices(ui.devices, st.group)
    if (groups.isEmpty()) {
        TitleWithAction("设备") { MiniButton("刷新") { ui.loadDevices() } }
        if (ui.devicesErr.isEmpty()) Card(modifier = Modifier.fillMaxWidth()) { Body { Muted("读取中…") } }
    }
    groups.forEachIndexed { i, g ->
        val title = "${g.name} · ${g.devices.size} 台"
        if (i == 0) TitleWithAction(title) { MiniButton("刷新") { ui.loadDevices() } } else SectionTitle(title)
        Card(modifier = Modifier.fillMaxWidth()) {
            for (d in g.devices) {
                if (!d.removable) {
                    // 本机看 is_self；与本机同号的他机（未确认身份时）也不可移除
                    NavRow(if (d.isSelf) "${d.title}（本机）" else d.title, d.detail(today))
                } else {
                    InfoRow(d.title, d.detail(today)) {
                        MiniButton("移除", enabled = !ui.busy, danger = true) { ui.confirmKey = CONFIRM_REMOVE + d.id }
                    }
                }
            }
        }
    }
    val purge = SyncModel.purgeSummary(st.removedWithData)
    if (purge.isNotEmpty()) {
        Card(modifier = Modifier.fillMaxWidth()) {
            NavRow(purge, "清除它们留在存储里的数据", icon = SettingsIcons.clear) { if (!ui.busy) ui.openPurge() }
        }
    }
    MessageLine(ui)
    ConfirmPrompt(ui)
}

/** 「清除同步配置…」：弹确认框，不进子页 */
@Composable
private fun ClearRow(ui: SyncUiState) {
    DangerRow("清除同步配置…", "本机回到未配置；不动词库与远端数据") {
        if (!ui.busy) ui.confirmKey = CONFIRM_CLEAR
    }
}

private const val CONFIRM_MASS = "mass"
private const val CONFIRM_REMOVE = "rm:"
private const val CONFIRM_CLEAR = "clear"

/** 危险操作（确认大批量删除、移除设备、清除同步配置）的确认框，与其它页的恢复 / 清空一致 */
@Composable
private fun ConfirmPrompt(ui: SyncUiState) {
    val key = ui.confirmKey ?: return
    val dismiss = { ui.confirmKey = null }
    if (key == CONFIRM_CLEAR) {
        ConfirmDialog(
            title = "清除同步配置",
            text = SyncModel.CLEAR_WHAT + "\n\n" + SyncModel.CLEAR_KEEP,
            confirmText = "清除",
            danger = true,
            onConfirm = { dismiss(); ui.clearConfig() },
            onDismiss = dismiss,
        )
        return
    }
    if (key == CONFIRM_MASS) {
        ConfirmDialog(
            title = "确认删除并同步",
            text = SyncModel.MASS_DELETE_WARN,
            confirmText = "删除并同步",
            danger = true,
            onConfirm = { dismiss(); ui.confirmMassDelete() },
            onDismiss = dismiss,
        )
        return
    }
    val id = key.removePrefix(CONFIRM_REMOVE)
    val title = ui.devices.firstOrNull { it.id == id }?.title ?: id
    ConfirmDialog(
        title = "移除设备",
        text = "移除「$title」。${SyncModel.REMOVE_DEVICE_WARN}",
        confirmText = "移除",
        danger = true,
        onConfirm = { dismiss(); ui.removeDevice(id) },
        onDismiss = dismiss,
    )
}

/** 同步间隔对话框：样式同 [ConfirmDialog]，一个数字框 + 范围说明 */
@Composable
private fun IntervalDialog(ui: SyncUiState) {
    var text by remember { mutableStateOf(ui.saved.intervalMin.toString()) }
    val dismiss = { ui.intervalEditing = false }
    Dialog(onDismissRequest = dismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text("同步间隔", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "分钟",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(8.dp))
                Muted(SyncModel.INTERVAL_DESC)
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = dismiss)
                    TextButton(text = "保存", enabled = !ui.busy, onClick = {
                        dismiss()
                        ui.saveInterval(text)
                    })
                }
            }
        }
    }
}

// ───────────────────────────── 流程 ─────────────────────────────

/** 设置数据同步：存储 → 测试连接 → 同步密钥与同步内容（云端为空时先选内容） → 本机身份 → 完成 */
@Composable
private fun WizardFlow(ui: SyncUiState) {
    val step = ui.wizStep
    val hasNewKey = ui.newKey.isNotEmpty()
    val head = SyncModel.wizHead(
        step,
        ui.wizContentFirst,
        ui.wizFromLink,
        ui.wizRemoteInit,
        reconfigure = ui.mode == SyncModel.PageMode.CONFIGURED,
    )
    val primary = SyncModel.wizPrimaryText(step, ui.wizRemoteInit, hasNewKey, ui.wizOwnKey, ui.wizFromLink)?.let { text ->
        PageAction(
            text,
            enabled = SyncModel.wizPrimaryEnabled(step, ui.busy, ui.wizTestOk, ui.wizRemoteInit, hasNewKey, ui.keyAck, ui.idLoaded),
        ) { ui.wizardNext() }
    }
    val back = if (SyncModel.wizShowBack(step, hasNewKey)) PageAction("上一步", enabled = !ui.busy) { ui.wizardBack() } else null
    FlowPage(
        heading = head.heading,
        intro = head.lead,
        info = head.info,
        infoTitle = head.heading,
        primary = primary,
        secondary = back,
        // 错误与进度紧贴按钮栏：第 1 步表单很长，放在表单里会被滚出视野，看起来像点了没反应
        note = { BarStatus(ui, ui.wizErr) },
    ) {
        when (step) {
            WizStep.STORAGE -> {
                Card(modifier = Modifier.fillMaxWidth()) { KindChoices(ui) }
                Card(modifier = Modifier.fillMaxWidth()) {
                    if (ui.edit.kind == SyncModel.BackendKind.OFFICIAL) Body { Muted(SyncModel.OFFICIAL_SHORT) } else StorageFields(ui)
                }
            }
            WizStep.LOGIN -> Card(modifier = Modifier.fillMaxWidth()) { LoginBlock(ui) }
            WizStep.TEST -> when {
                ui.busy -> Unit
                ui.wizTestOk -> Card(modifier = Modifier.fillMaxWidth()) {
                    Body { Text(text = ui.wizTestText, color = MiuixTheme.colorScheme.primary) }
                }
                else -> Card(modifier = Modifier.fillMaxWidth()) {
                    Body { Muted(SyncModel.WIZ_TEST_FAILED) }
                    if (ui.wizCanRetry) BasicComponent(title = "重新测试", onClick = { ui.retryTest() })
                }
            }
            WizStep.CONTENT -> Card(modifier = Modifier.fillMaxWidth()) { ContentChoices(ui) }
            WizStep.KEY -> when {
                ui.wizRemoteInit -> Card(modifier = Modifier.fillMaxWidth()) {
                    Body {
                        if (ui.wizFromLink) SecretKeyInput(ui.importKey) { ui.importKey = it } else KeyInput(ui.importKey) { ui.importKey = it }
                    }
                }
                hasNewKey -> NewKeyBlock(ui)
                ui.wizFromLink -> Card(modifier = Modifier.fillMaxWidth()) {
                    Body {
                        Muted(SyncModel.WIZ_LINK_KEY_NOTE)
                        SecretKeyInput(ui.importKey) { ui.importKey = it }
                    }
                }
                else -> Card(modifier = Modifier.fillMaxWidth()) {
                    SwitchPreference(
                        checked = ui.wizOwnKey,
                        onCheckedChange = {
                            ui.wizOwnKey = it
                            ui.importKey = ""
                            ui.wizErr = ""
                        },
                        title = SyncKeyModel.OWN_KEY,
                        summary = SyncModel.OWN_KEY_DESC,
                        enabled = !ui.busy,
                    )
                    if (ui.wizOwnKey) Body { KeyInput(ui.importKey) { ui.importKey = it } }
                }
            }
            WizStep.IDENTITY -> Card(modifier = Modifier.fillMaxWidth()) { IdentityOptions(ui) }
            WizStep.DONE -> Card(modifier = Modifier.fillMaxWidth()) { Body { Text(text = ui.wizDone) } }
        }
        MessageLine(ui)
    }
}

/** 按钮栏上方的一行：出错原因、后台命令在途的转圈 */
@Composable
private fun BarStatus(ui: SyncUiState, err: String) {
    if (err.isNotEmpty()) {
        Text(text = err, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp), color = MiuixTheme.colorScheme.error)
    }
    if (ui.busy && ui.busyNote.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(size = 16.dp, strokeWidth = 2.dp)
            Text(text = ui.busyNote, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}

/** 向导内容步：顶上一行云端已有什么，下面每项一个开关；默认值取当前配置 */
@Composable
private fun ContentChoices(ui: SyncUiState) {
    val c = ui.wizContent
    val hint = ui.wizContentHint
    if (hint.isNotEmpty()) Body { Text(text = hint, color = MiuixTheme.colorScheme.primary) }
    SwitchPreference(checked = c.learned, onCheckedChange = { ui.wizContent = c.copy(learned = it) }, title = "学习数据", summary = "临时词、选词计数、联想历史")
    SwitchPreference(checked = c.completion, onCheckedChange = { ui.wizContent = c.copy(completion = it) }, title = "补全历史", summary = "邮箱后缀、网址、快捷输入历史")
    SwitchPreference(checked = c.stats, onCheckedChange = { ui.wizContent = c.copy(stats = it) }, title = "打字统计", summary = "本机统计上传、其他设备统计下载")
    SwitchPreference(
        checked = c.schemas,
        onCheckedChange = { ui.wizContent = c.copy(schemas = it) },
        title = "方案",
        summary = SyncModel.resourceDesc(SyncModel.SCHEMAS_DESC, ui.localSizes.schemas),
    )
    SwitchPreference(
        checked = c.themes,
        onCheckedChange = { ui.wizContent = c.copy(themes = it) },
        title = "皮肤",
        summary = SyncModel.resourceDesc(SyncModel.THEMES_DESC, ui.localSizes.themes),
    )
}

/** 从配置文本导入：粘贴 →（口令）→ 核对存储位置 → 进配置向导，存储、密码、同步密钥已按文本预填，之后逐步确认 */
@Composable
private fun LinkImportFlow(ui: SyncUiState) {
    FlowPage(
        intro = SyncModel.LINK_IMPORT_INTRO,
        info = SyncModel.LINK_IMPORT_LEAD,
        infoTitle = SyncFlow.LINK_IMPORT.title,
        primary = PageAction("下一步", enabled = !ui.busy && ui.linkText.isNotBlank()) { ui.inspectLink() },
        note = { BarStatus(ui, ui.linkErr) },
    ) {
        Card(modifier = Modifier.fillMaxWidth()) { Body { LinkImportFields(ui) } }
        MessageLine(ui)
    }
    ui.linkPreview?.let { p ->
        val configured = ui.mode == SyncModel.PageMode.CONFIGURED
        ConfirmDialog(
            title = "使用这个存储？",
            text = SyncModel.importConfirmText(p, configured),
            confirmText = "下一步",
            onConfirm = { ui.importLink() },
            onDismiss = { ui.linkPreview = null },
        )
    }
}

/** 导出配置文本：填口令（可空）后点底部「复制配置文本」 */
@Composable
private fun LinkExportFlow(ui: SyncUiState) {
    FlowPage(
        intro = SyncModel.LINK_EXPORT_INTRO,
        info = SyncModel.LINK_EXPORT_LEAD + SyncModel.LINK_WARN,
        infoTitle = SyncFlow.LINK_EXPORT.title,
        primary = PageAction(SyncModel.LINK_COPY, enabled = !ui.busy) { ui.copyLink() },
        note = { BarStatus(ui, ui.exportErr) },
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Body {
                Field(SyncModel.LINK_PASS_HINT, ui.linkPass, secret = true) {
                    ui.linkPass = it
                    ui.exportErr = ""
                }
            }
        }
        Text(
            text = SyncModel.LINK_WARN_SHORT,
            modifier = Modifier.padding(horizontal = 16.dp),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        MessageLine(ui)
    }
}

/** 粘贴配置文本：多行明文框；设了口令的才显示口令框。不读剪贴板，只收用户粘贴的 */
@Composable
private fun LinkImportFields(ui: SyncUiState) {
    TextField(
        value = ui.linkText,
        onValueChange = { ui.editLinkText(it) },
        label = "粘贴配置文本",
        modifier = Modifier.fillMaxWidth(),
        singleLine = false,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
    if (ui.linkPassVisible) Field("口令", ui.linkPass, secret = true) { ui.linkPass = it }
}

/**
 * 官方同步的登录进度（向导登录步、导入官方账号的配置文本共用）：回跳方式提示回到这里，可重新打开或改用验证码；
 * 验证码方式显示码与输入页。失败给「重试」，重新配置登录到另一个账号时错误下方另有说明
 */
@Composable
private fun LoginBlock(ui: SyncUiState) {
    val context = LocalContext.current
    val phase = ui.loginPhase
    val device = ui.loginMethod == "device"
    when {
        phase == LoginPhase.STARTING && !device -> Body { Muted("正在打开授权页…") }
        device && (phase == LoginPhase.STARTING || (phase == LoginPhase.WAITING && ui.loginCode.isEmpty())) -> Body { Muted("正在获取验证码…") }
        phase == LoginPhase.WAITING && !device -> {
            Body { Muted(SyncModel.LOGIN_BROWSER_HINT) }
            BasicComponent(title = "重新打开授权页", enabled = ui.loginUrl.isNotEmpty(), onClick = { ui.reopenAuthPage() })
            BasicComponent(title = "改用验证码登录", enabled = !ui.busy, onClick = { ui.startLogin("device") })
        }
        phase == LoginPhase.WAITING -> {
            Body {
                Muted(SyncModel.LOGIN_DEVICE_HINT)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text = ui.loginCode, fontFamily = FontFamily.Monospace, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    MiniButton("复制") { ui.copyLoginCode() }
                }
            }
            val uri = ui.loginUri
            if (SyncModel.isHttpsUrl(uri)) NavRow(uri, null) { openHttps(context, uri) } else Body { Text(text = uri) }
        }
        phase == LoginPhase.BINDING -> Body { Muted("登录成功，正在连接…") }
        else -> {}
    }
    if (ui.loginErr.isNotEmpty()) Body { ErrorLine(ui.loginErr) }
    if (phase == LoginPhase.FAILED) BasicComponent(title = "重试", enabled = !ui.busy, onClick = { ui.retryLogin() })
    if (ui.loginHint.isNotEmpty()) Body { Muted(ui.loginHint) }
}

/** 外部打开 https 网址（账号中心、验证码页）；别的协议一律不开 */
private fun openHttps(context: Context, url: String) {
    if (!SyncModel.isHttpsUrl(url)) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())).withTaskFlag(context))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "没有可打开网页的应用", Toast.LENGTH_SHORT).show()
    }
}

/** 不是从 Activity 打开时要另起任务 */
private fun Intent.withTaskFlag(context: Context): Intent = apply {
    if (context.findActivity() == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * 打开授权页：优先 Custom Tab，设备上没有支持它的浏览器时退回 ACTION_VIEW。打开了返回 null，打不开返回原因。
 * 只开 http / https（授权页地址取自服务端元数据）
 */
private fun openAuthPage(context: Context, url: String): String? {
    val uri = Uri.parse(url)
    // http 只为用 WIND_SYNC_API 指向本机假服务端测试时可用；正式服务端的授权页是 https
    if (uri.scheme?.lowercase() !in setOf("http", "https")) return "授权页地址不是网页"
    return try {
        if (CustomTabsClient.getPackageName(context, null) != null) {
            val tab = CustomTabsIntent.Builder().build()
            tab.intent.withTaskFlag(context)
            tab.launchUrl(context, uri)
        } else {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).withTaskFlag(context))
        }
        null
    } catch (e: ActivityNotFoundException) {
        "没有可用的浏览器"
    } catch (e: SecurityException) {
        e.message ?: "系统拒绝打开"
    }
}

/** 状态区「需要确认本机身份」打开：内容同向导第 4 步 */
@Composable
private fun IdentityFlow(ui: SyncUiState) {
    FlowPage(
        intro = SyncModel.ID_INTRO,
        info = SyncModel.ID_INFO,
        infoTitle = SyncFlow.IDENTITY.title,
        primary = PageAction("确定", enabled = !ui.busy && ui.idLoaded) { ui.confirmIdentity() },
        note = { BarStatus(ui, "") },
    ) {
        Card(modifier = Modifier.fillMaxWidth()) { IdentityOptions(ui) }
        MessageLine(ui)
    }
}

/** 身份选项（向导第 4 步与确认身份共用） */
@Composable
private fun IdentityOptions(ui: SyncUiState) {
    if (!ui.idLoaded) {
        Body {
            if (ui.busy) Muted("正在读取设备列表…")
            ErrorLine(ui.idErr)
        }
        if (!ui.busy) BasicComponent(title = "重新读取", onClick = { ui.loadIdentity() })
        return
    }
    val v = ui.idView
    if (v.mine.isNotEmpty()) {
        Choice(v.mine, SyncModel.ID_MINE_DESC, ui.idMode == 0) { ui.idMode = 0 }
        Choice("作为新设备", SyncModel.idNewDeviceDesc(v.myId), ui.idMode == 1) { ui.idMode = 1 }
    } else {
        if (v.devices.isNotEmpty()) {
            Choice("恢复为已有设备", SyncModel.ID_RESTORE_DESC, ui.idMode == 0) { ui.idMode = 0 }
            if (ui.idMode == 0) SubChoices(v.devices, ui.idDevPick) { ui.idDevPick = it }
        }
        if (v.groups.isNotEmpty()) {
            Choice("加入已有组", SyncModel.ID_JOIN_DESC, ui.idMode == 1) { ui.idMode = 1 }
            if (ui.idMode == 1) SubChoices(v.groups, ui.idGroupPick) { ui.idGroupPick = it }
        }
        Choice("新建独立组", SyncModel.ID_NEW_GROUP_DESC, ui.idMode == 2) { ui.idMode = 2 }
    }
    if (ui.idErr.isNotEmpty()) Body { ErrorLine(ui.idErr) }
}

/** 点开对话框改一个值（显示名称、设备号、新建组、重命名组）：错误在框内，确定即生效 */
@Composable
private fun FieldDialog(ui: SyncUiState) {
    val f = ui.fieldEdit ?: return
    Dialog(onDismissRequest = { ui.closeField() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(f.title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(f.hint, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Field(f.label, ui.fieldText) {
                    ui.fieldText = it
                    ui.fieldErr = ""
                }
                ErrorLine(ui.fieldErr)
                DialogButtons {
                    TextButton(text = "取消", onClick = { ui.closeField() })
                    TextButton(
                        text = "确定",
                        enabled = !ui.busy,
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { ui.submitField() },
                    )
                }
            }
        }
    }
}

/** 同步组：顶部当前组，下面加入其他组（二级子页）、新建独立组、重命名本组（对话框） */
@Composable
private fun GroupFlow(ui: SyncUiState) {
    val st = ui.status
    val joinable = SyncModel.joinableGroups(st.group, ui.devices)
    FlowPage {
        SectionTitle("当前组")
        Card(modifier = Modifier.fillMaxWidth()) {
            BasicComponent(title = SyncModel.currentGroupLine(st.group, st.groupName, ui.devices))
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            if (joinable.isEmpty()) {
                NavRow(SyncFlow.GROUP_JOIN.title, SyncModel.joinableSummary(0))
            } else {
                NavRow(SyncFlow.GROUP_JOIN.title, SyncModel.joinableSummary(joinable.size)) {
                    if (!ui.busy) ui.openSub(SyncFlow.GROUP_JOIN)
                }
            }
            for (f in listOf(SyncModel.EditField.GROUP_NEW, SyncModel.EditField.GROUP_RENAME)) {
                BasicComponent(title = "${f.title}…", summary = f.hint, enabled = !ui.busy, onClick = { ui.openField(f) })
            }
        }
        BusyNote(ui)
        MessageLine(ui)
    }
    FieldDialog(ui)
}

/** 加入其他组：列出可加入的组，点一个弹框选以哪边设置为准，确认即加入 */
@Composable
private fun GroupJoinFlow(ui: SyncUiState) {
    val joinable = SyncModel.joinableGroups(ui.status.group, ui.devices)
    FlowPage(intro = "只列出与本机同类设备所在的组") {
        Card(modifier = Modifier.fillMaxWidth()) {
            if (joinable.isEmpty()) BasicComponent(summary = SyncModel.joinableSummary(0))
            for (g in joinable) {
                BasicComponent(
                    title = g.name,
                    summary = "${g.devices.size} 台 · " + g.devices.joinToString("、") { it.title },
                    enabled = !ui.busy,
                    onClick = { ui.openJoin(g.id, g.name) },
                )
            }
        }
        BusyNote(ui)
        MessageLine(ui)
    }
    val pick = ui.joinPick ?: return
    Dialog(onDismissRequest = { ui.joinPick = null }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(vertical = 20.dp)) {
                Text(
                    "加入「${pick.second}」",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "以哪边的设置为准",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Choice("用组内设置替换本机", null, ui.joinTheirs) { ui.joinTheirs = true }
                Choice("用本机设置替换组内", null, !ui.joinTheirs) { ui.joinTheirs = false }
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        SyncModel.joinConfirmText(ui.joinTheirs),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    ErrorLine(ui.joinErr)
                    DialogButtons {
                        TextButton(text = "取消", onClick = { ui.joinPick = null })
                        TextButton(
                            text = "加入",
                            enabled = !ui.busy,
                            colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { ui.join() },
                        )
                    }
                }
            }
        }
    }
}

/** 重置远端：填确认词与可选的新密钥，点下再确认一次；成功后在同一页显示新密钥，勾选已保存才能完成 */
@Composable
private fun ResetFlow(ui: SyncUiState) {
    var confirming by remember { mutableStateOf(false) }
    val done = ui.newKey.isNotEmpty()
    FlowPage(
        intro = if (done) SyncModel.RESET_DONE else SyncModel.RESET_INTRO,
        info = if (done) null else SyncModel.RESET_WARN,
        infoTitle = SyncFlow.RESET.title,
        primary = if (done) {
            PageAction("完成", enabled = ui.keyAck) { ui.closeFlow() }
        } else {
            PageAction(SyncFlow.RESET.title, enabled = SyncModel.resetReady(ui.resetTyped, ui.resetKey, ui.busy), danger = true) {
                confirming = true
            }
        },
    ) {
        if (!done) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Body {
                    Field("请输入「${SyncModel.RESET_CONFIRM_WORD}」以确认", ui.resetTyped) { ui.resetTyped = it }
                    Muted(SyncKeyModel.RESET_KEY_LABEL)
                    KeyInput(ui.resetKey) { ui.resetKey = it }
                    val kc = SyncKeyModel.resetKeyCheck(ui.resetKey)
                    if (kc is SyncKeyModel.Check.Bad) ErrorLine(kc.reason) else if (ui.resetKey.isNotBlank()) Muted(SyncKeyModel.RESET_KEY_HINT)
                }
            }
        } else {
            NewKeyBlock(ui)
        }
        BusyNote(ui)
        MessageLine(ui)
    }
    if (confirming) {
        ConfirmDialog(
            title = SyncFlow.RESET.title,
            text = SyncModel.RESET_CONFIRM_TEXT,
            confirmText = "重置",
            danger = true,
            onConfirm = {
                confirming = false
                ui.confirmReset()
            },
            onDismiss = { confirming = false },
        )
    }
}

/** 清除已移除设备的数据：列出设备号，点「清除」再确认 */
@Composable
private fun PurgeFlow(ui: SyncUiState) {
    var confirming by remember { mutableStateOf(false) }
    val devs = ui.status.removedWithData
    FlowPage(
        intro = SyncModel.PURGE_INTRO,
        info = SyncModel.PURGE_WARN,
        infoTitle = SyncFlow.PURGE.title,
        primary = PageAction("清除", enabled = !ui.busy && devs.isNotEmpty(), danger = true) { confirming = true },
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            for (d in devs) BasicComponent(title = d)
        }
        Text(
            text = SyncModel.PURGE_LINE,
            modifier = Modifier.padding(horizontal = 16.dp),
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.error,
        )
        BusyNote(ui)
        MessageLine(ui)
    }
    if (confirming) {
        ConfirmDialog(
            title = SyncFlow.PURGE.title,
            text = SyncModel.purgeConfirmText(devs.size),
            confirmText = "清除",
            danger = true,
            onConfirm = {
                confirming = false
                ui.confirmPurge()
            },
            onDismiss = { confirming = false },
        )
    }
}

/** 空间占用明细：分类、各设备、存储服务给出的用量；纯展示，值在右侧 */
@Composable
private fun UsageFlow(ui: SyncUiState) {
    val u = ui.status.usage
    val desc = SyncModel.usageDesc(ui.status, LocalDate.now())
    FlowPage(intro = desc.ifEmpty { SyncModel.USAGE_INTRO }, info = SyncModel.USAGE_NOTE, infoTitle = SyncFlow.USAGE.title) {
        Card(modifier = Modifier.fillMaxWidth()) {
            if (u == null) {
                BasicComponent(title = "未统计")
            } else {
                val o = ui.status.official.takeIf { ui.saved.kind == SyncModel.BackendKind.OFFICIAL }
                val rows = if (o != null) SyncModel.officialUsageRows(o) else SyncModel.usageRows(u, ui.devices)
                for ((label, value) in rows) {
                    if (SyncModel.usageValueInline(value)) {
                        BasicComponent(
                            title = label,
                            endActions = { Text(text = value, color = MiuixTheme.colorScheme.onSurfaceVariantActions) },
                        )
                    } else {
                        BasicComponent(title = label, summary = value)
                    }
                }
            }
        }
    }
}

// ───────────────────────────── 小部件 ─────────────────────────────

@Composable
internal fun Body(content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
internal fun Muted(text: String) {
    Text(text = text, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}

@Composable
internal fun ErrorLine(text: String) {
    if (text.isNotEmpty()) Text(text = text, color = MiuixTheme.colorScheme.error)
}

/** 危险操作的一行：图标与标题用警示色。点了弹确认框，所以不带箭头 */
@Composable
internal fun DangerRow(title: String, summary: String?, onClick: () -> Unit) {
    val danger = MiuixTheme.colorScheme.error
    BasicComponent(
        title = title,
        summary = summary,
        titleColor = BasicComponentDefaults.titleColor(color = danger),
        startAction = { RowIconTinted(SettingsIcons.clear, danger) },
        onClick = onClick,
    )
}

@Composable
private fun RowIconTinted(icon: ImageVector, tint: androidx.compose.ui.graphics.Color) {
    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.padding(end = 14.dp).size(24.dp), tint = tint)
}

/** 点开对话框改值的一行：右侧写当前值，不带箭头（箭头只给进子页的行） */
@Composable
internal fun ValueRow(title: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
    BasicComponent(
        title = title,
        endActions = { Text(text = value, color = MiuixTheme.colorScheme.onSurfaceVariantActions) },
        onClick = onClick,
        enabled = enabled,
    )
}

/** 本身不可点的一行，行尾放直接执行的小按钮 */
@Composable
internal fun InfoRow(title: String, summary: String?, actions: @Composable () -> Unit) {
    BasicComponent(
        title = title,
        summary = summary?.ifEmpty { null },
        endActions = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() } },
    )
}

/** 行尾、标题旁的小按钮：直接执行，不进子页 */
@Composable
internal fun MiniButton(text: String, enabled: Boolean = true, danger: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    TextButton(
        text = text,
        onClick = onClick,
        enabled = enabled,
        minWidth = 0.dp,
        minHeight = 32.dp,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        colors = if (danger) {
            top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error)
        } else if (primary) {
            top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
        } else {
            top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColors()
        },
        textStyle = MiuixTheme.textStyles.body2,
    )
}

/** 区块标题，右侧带一个小按钮（如「设备」旁的「刷新」） */
@Composable
private fun TitleWithAction(title: String, action: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { SmallTitle(title) }
        action()
    }
}

/** 页内的操作结果提示 */
/** 后台命令在途：转圈加一句在做什么，按钮栏上方 */
@Composable
internal fun BusyNote(ui: SyncUiState) {
    if (!ui.busy || ui.busyNote.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator(size = 16.dp, strokeWidth = 2.dp)
        Text(text = ui.busyNote, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

@Composable
internal fun MessageLine(ui: SyncUiState) {
    ui.message?.let {
        Text(
            text = it,
            modifier = Modifier.padding(horizontal = 16.dp),
            color = if (ui.messageError) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    TextField(
        value = value,
        onValueChange = onChange,
        label = label,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        // 密码键盘：别让输入法把存储密码记进联想或云端词库
        keyboardOptions = if (secret) {
            KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
        } else {
            KeyboardOptions.Default
        },
    )
}

/** 粘贴同步密钥的输入框（明文，便于核对） */
@Composable
internal fun KeyInput(value: String, onChange: (String) -> Unit) {
    TextField(
        value = value,
        onValueChange = onChange,
        label = SyncModel.KEY_PLACEHOLDER,
        modifier = Modifier.fillMaxWidth(),
        singleLine = false,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
}

/** 预填的同步密钥输入框：默认遮住，框尾眼睛切换显示，也可重输 */
@Composable
internal fun SecretKeyInput(value: String, onChange: (String) -> Unit) {
    var shown by remember { mutableStateOf(false) }
    TextField(
        value = value,
        onValueChange = onChange,
        label = SyncModel.KEY_PLACEHOLDER,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(
                    imageVector = if (shown) MiuixIcons.Hide else MiuixIcons.Show,
                    contentDescription = if (shown) "隐藏同步密钥" else "显示同步密钥",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                )
            }
        },
    )
}

/** 单选的一行：选中项右侧打勾 */
@Composable
internal fun Choice(title: String, summary: String?, selected: Boolean, onClick: () -> Unit) {
    RadioButtonPreference(
        title = title,
        summary = summary,
        selected = selected,
        onClick = onClick,
        radioButtonLocation = RadioButtonLocation.End,
    )
}

/** 选中某项后展开的子列表（设备或组） */
@Composable
private fun SubChoices(items: List<Pair<String, String>>, pick: Int, onPick: (Int) -> Unit) {
    Column(modifier = Modifier.padding(start = 24.dp)) {
        items.forEachIndexed { i, (_, label) -> Choice(label, null, pick == i) { onPick(i) } }
    }
}

/** 刚生成的同步密钥（向导建库、重置远端）：与「同步密钥」页同样的列表；勾「我已保存」后才能往下走或关页 */
@Composable
private fun NewKeyBlock(ui: SyncUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        KeyRow(ui.newKey)
        BasicComponent(title = SyncKeyModel.COPY_ROW, onClick = { ui.copyKey(ui.newKey) })
        CheckboxPreference(
            title = SyncModel.KEY_ACK,
            checked = ui.keyAck,
            onCheckedChange = { ui.keyAck = it },
            checkboxLocation = CheckboxLocation.End,
        )
    }
    Text(
        text = SyncKeyModel.SAVE_NOTE,
        modifier = Modifier.padding(horizontal = 16.dp),
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    )
}

/** 向导第 1 步的存储类型：纵向单选，每项一行说明，加类型只需加一项 */
@Composable
private fun KindChoices(ui: SyncUiState) {
    for (k in SyncModel.BackendKind.selectable) {
        Choice(k.label, k.desc, ui.edit.kind == k) { ui.editStorage(ui.edit.copy(kind = k)) }
    }
}

/** 向导第 1 步的存储参数。改了已保存的存储位置又没填密码时，密码框下就地提示 */
@Composable
private fun StorageFields(ui: SyncUiState) {
    val f = ui.edit
    val relocated = SyncModel.backendLocationChanged(ui.saved, f)
    val hint = if (relocated) SyncModel.RELOCATED_PLACEHOLDER else SyncModel.secretPlaceholder(ui.status.hasSecret, !ui.saved.backendBlank)
    val relocatedHint = @Composable {
        if (SyncModel.relocatedWithoutSecret(ui.saved, f, ui.secret)) {
            Text(text = SyncModel.RELOCATED_HINT, color = MiuixTheme.colorScheme.error)
        }
    }
    Body { StorageInputs(ui, hint, relocatedHint) }
    if (f.s3) {
        SwitchPreference(
            checked = f.s3PathStyle,
            onCheckedChange = { ui.editStorage(ui.edit.copy(s3PathStyle = it)) },
            title = "Path-style 寻址",
            summary = "MinIO 等自建服务通常要开",
        )
    }
    WithTitleInfo(SyncModel.SKIP_CERT_LABEL, SyncModel.SKIP_CERT_WARN) {
        SwitchPreference(
            checked = f.skipCertVerify,
            onCheckedChange = { ui.editStorage(ui.edit.copy(skipCertVerify = it)) },
            title = SyncModel.SKIP_CERT_LABEL,
        )
    }
    if (f.skipCertVerify) Body { Text(text = SyncModel.SKIP_CERT_ON, color = MiuixTheme.colorScheme.error) }
}

/** 存储参数的输入框（WebDAV 或 S3） */
@Composable
private fun StorageInputs(ui: SyncUiState, hint: String, relocatedHint: @Composable () -> Unit) {
    val f = ui.edit
    if (f.s3) {
        Field("Endpoint（如 https://s3.example.com）", f.s3Endpoint) { ui.editStorage(ui.edit.copy(s3Endpoint = it)) }
        Field("Bucket", f.s3Bucket) { ui.editStorage(ui.edit.copy(s3Bucket = it)) }
        Field("Region（如 auto，可留空）", f.s3Region) { ui.editStorage(ui.edit.copy(s3Region = it)) }
        Field("Access Key ID", f.s3AccessKeyId) { ui.editStorage(ui.edit.copy(s3AccessKeyId = it)) }
        Field("Secret（$hint）", ui.secret, secret = true) { ui.editSecret(it) }
        relocatedHint()
        Field("路径前缀（可留空）", f.s3Prefix) { ui.editStorage(ui.edit.copy(s3Prefix = it)) }
    } else {
        Field("WebDAV 地址（如 https://dav.example.com/dav/）", f.wdUrl) { ui.editStorage(ui.edit.copy(wdUrl = it)) }
        Field("用户名", f.wdUser) { ui.editStorage(ui.edit.copy(wdUser = it)) }
        Field("密码（$hint）", ui.secret, secret = true) { ui.editSecret(it) }
        relocatedHint()
    }
}

// ───────────────────────────── 界面状态 ─────────────────────────────

/** 一串步骤的执行结果：全部成功带回每一步的回执，失败带回第几步出错 */
private sealed interface StepsResult {
    data class Ok(val replies: List<String>) : StepsResult
    data class Failed(val at: Int, val error: String) : StepsResult
}

/** 依次执行，遇错即停。必须在后台线程调（command 会阻塞） */
private fun execute(h: MobileSyncHandle, steps: List<Step>): StepsResult {
    val replies = ArrayList<String>(steps.size)
    steps.forEachIndexed { i, s ->
        try {
            replies += when (s) {
                is Step.SetSettings -> h.setSettings(s.json)
                is Step.Command -> h.command(s.op, s.args)
                Step.ReadStatus -> h.status()
            }
        } catch (e: SyncException) {
            return StepsResult.Failed(i, (e as? SyncException.Failed)?.reason ?: e.toString())
        } catch (e: Exception) {
            return StepsResult.Failed(i, e.message ?: e.toString())
        }
    }
    return StepsResult.Ok(replies)
}

/** 页面状态。命令都在 IO 线程跑，同时只有一串在途（[busy]），结果回主线程；当前子页以路由为准（[nav]） */
internal class SyncUiState(private val context: Context, private val scope: CoroutineScope, private val nav: SyncNav) {
    var status by mutableStateOf(SyncModel.Status())
    /** 最近一次读到 / 成功保存的设置：存储摘要、改间隔、总开关都以它为准 */
    var saved by mutableStateOf(Form())
    var devices by mutableStateOf<List<SyncModel.Device>>(emptyList())
    var devicesErr by mutableStateOf("")
    var busy by mutableStateOf(false)
    /** 会带回新同步密钥的命令在途（建库、建库撞库后的取回）：回执回来前不许关流程，否则密钥被丢、用户从没见过 */
    var keyPending by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var messageError by mutableStateOf(false)
    val flow: SyncFlow? get() = nav.flow

    /** 主页面形态：未知存储类型压过状态里的 joined */
    val mode: SyncModel.PageMode get() = SyncModel.pageMode(status.configured, saved)
    /** 读到过一次设置与状态：之前不显示「开始配置…」，免得已配置的用户先看到它闪一下 */
    var loaded by mutableStateOf(false)
    /** 同步间隔对话框开着 */
    var intervalEditing by mutableStateOf(false)
    private var devicesLoaded = false

    // 存储表单（向导第 1 步）；机密只在 [secret] 里，提交即清空
    var edit by mutableStateOf(Form())
    var secret by mutableStateOf("")

    // 同步密钥：粘贴的、刚生成的（向导建库、重置远端）、「查看…」读到的
    var importKey by mutableStateOf("")
    var newKey by mutableStateOf("")
    var keyAck by mutableStateOf(false)
    var exportedKey by mutableStateOf("")
    /** 重置远端前照打的确认文字 */
    var resetTyped by mutableStateOf("")
    /** 重置远端时指定的新密钥（可空 = 随机） */
    var resetKey by mutableStateOf("")
    /** 向导建库时改用已有密钥（密钥填在 [importKey]） */
    var wizOwnKey by mutableStateOf(false)

    // 向导
    var wizStep by mutableStateOf(WizStep.STORAGE)
    var wizTestOk by mutableStateOf(false)
    var wizTestText by mutableStateOf("")
    var wizCanRetry by mutableStateOf(false)
    /** 最近一次第 2 步发出的表单与其中 set_secret 的步号（重试用；不含机密） */
    private var wizSent: Pair<Form, Int?>? = null
    var wizRemoteInit by mutableStateOf(false)
    /** 向导内容步的开关（与同步页的内容卡各自独立，向导打开时取当前配置） */
    var wizContent by mutableStateOf(SyncModel.Content())
    /** 内容步排在同步密钥之前（影响标题里的步骤号）；选完内容后去的步骤 */
    var wizContentFirst by mutableStateOf(false)
    private var wizContentThen: WizStep? = null
    /** 本机各类资源的体量，说明里显示 */
    var localSizes by mutableStateOf(SyncModel.LocalSizes())
    /** 内容步顶上一行：云端已有什么 */
    val wizContentHint: String
        get() = when {
            wizContentFirst && !wizRemoteInit -> "云端还没有数据。"
            wizContentFirst -> status.usage?.let { SyncModel.cloudContentLine(it, status.usageBusy) } ?: ""
            else -> SyncModel.cloudContentLine(status.usage, status.usageBusy)
        }
    private var wizJoined = false
    private var wizNeedsIdentity = false
    var wizErr by mutableStateOf("")
    var wizDone by mutableStateOf("")

    // 配置文本：粘贴的原文、口令（导出与导入共用，关流程即清）
    var linkText by mutableStateOf("")
    var linkErr by mutableStateOf("")
    var exportErr by mutableStateOf("")
    var linkPass by mutableStateOf("")
    /** inspect_link 说要口令（没给或给错） */
    var linkNeedPass by mutableStateOf(false)
    /** 解析成功、等用户确认的存储信息；非空时弹确认框 */
    var linkPreview by mutableStateOf<SyncModel.LinkInspect.Ok?>(null)
    /** 向导由配置文本预填：存储、密码、密钥都已填好，仍逐步确认 */
    var wizFromLink by mutableStateOf(false)
    private var linkStart: SyncModel.LinkStart? = null
    private var linkHandoff = false
    /** 后台命令在途时显示的一句说明（配合转圈） */
    var busyNote by mutableStateOf("")

    // 本机身份（向导第 4 步与确认身份共用）
    var idView by mutableStateOf(IdentityView())
    var idLoaded by mutableStateOf(false)
    var idMode by mutableStateOf(0)
    var idDevPick by mutableStateOf(0)
    var idGroupPick by mutableStateOf(0)
    var idErr by mutableStateOf("")

    // 点开对话框改的单个值（显示名称、设备号、新建组、重命名组）；null = 没开
    var fieldEdit by mutableStateOf<SyncModel.EditField?>(null)
    var fieldText by mutableStateOf("")
    var fieldErr by mutableStateOf("")

    // 加入其他组：选中的组 (id, 名称)；null = 没弹框。[joinTheirs] = 用组内设置替换本机
    var joinPick by mutableStateOf<Pair<String, String>?>(null)
    var joinTheirs by mutableStateOf(true)
    var joinErr by mutableStateOf("")

    /** 正在弹确认框的危险操作（移除设备、确认大批量删除），null = 没有 */
    var confirmKey by mutableStateOf<String?>(null)

    // 官方同步登录（向导登录步、导入官方账号的配置文本共用）
    var loginPhase by mutableStateOf(LoginPhase.IDLE)
    /** `app`（回跳）或 `device`（验证码） */
    var loginMethod by mutableStateOf("")
    var loginUrl by mutableStateOf("")
    var loginCode by mutableStateOf("")
    var loginUri by mutableStateOf("")
    var loginErr by mutableStateOf("")
    /** 错误下方的补充说明（换账号要先清除配置） */
    var loginHint by mutableStateOf("")
    /** 要求登录的账号号（重新登录、导入配置文本） */
    private var loginExpect: String? = null
    /** 已登录成功的账号号与打码邮箱：存设置或测连接失败时「重试」只重做那一步 */
    private var loginAccount: Pair<String, String>? = null
    /** 重新登录而总开关是关的：登录后只写回账号，不重开同步 */
    private var reloginKeepOff = false
    /** 这次登录属于导入配置文本：成功后接着导入，不存设置 */
    /** 每收到一次 `login_start` 回执加一：回执之前开始读的状态快照里的登录进度是上一次的，不看 */
    private var loginEpoch = 0
    /** 本次登录的编号（`login_start` 回执的 `id`）：只认同编号的登录状态 */
    private var loginId = 0L
    /** 界面状态已作废（离开同步页、设置页销毁）：迟到的回执不再开浏览器、不再等回跳 */
    private var disposed = false

    /** 当前子页的 Context（设置页 Activity），打开授权页用；没有时退回应用 Context 另起任务 */
    var hostContext: Context? = null

    /** 本界面状态在回跳门禁里的编号 */
    private val gateOwner = OAuthCallback.nextOwner()

    /** 设备互联组（[ClipSyncCard]） */
    val clip = ClipUi(this, context, scope)

    /** 同步密钥子页的更换状态（[KeyViewFlow]） */
    val key = KeyUi(this, context)

    init {
        // 上一个界面状态（转屏、回收前）留下的应用内登录已没人接：取消并提示
        if (OAuthCallback.gate.register(gateOwner)) {
            sendLoginCancel()
            showMessage("登录已中断，请重新登录", error = true)
        }
    }

    /** 离开同步页或设置页销毁：取消进行中的登录并注销，之后的回跳不再转交给本界面状态 */
    fun dispose() {
        disposed = true
        clip.dispose()
        key.dispose()
        if (loginWaiting) sendLoginCancel()
        settleLogin(LoginPhase.IDLE)
        OAuthCallback.gate.unregister(gateOwner)
    }

    private fun handle(): MobileSyncHandle? {
        val core = CoreAccess.obtainCore(context) ?: return null
        return SyncHub.get(context, core, (context as WindInputApp).dataDirs)
    }

    // ── 读取 ──

    /** 页面开着时的轮询：首次读取失败（核心还没就绪）时接着重试，别一直停在「读取中…」；清除结果未知时连设置一起读 */
    suspend fun pollLoop() {
        clip.loadReceiveOpen()
        localSizes = withContext(Dispatchers.IO) {
            (context as? WindInputApp)?.let { SyncModel.localSizes(it.dataDirs.userRoot) } ?: SyncModel.LocalSizes()
        }
        reload()
        while (currentCoroutineContext().isActive) {
            delay(POLL_MS)
            if (loaded && !clearPending()) refreshStatus() else reload()
        }
    }

    /** 读设置与状态（已加入时连设备名册）。有命令在途时不读设置：读到的可能是写之前的 */
    suspend fun reload() {
        val epoch = loginEpoch
        val got = withContext(Dispatchers.IO) {
            // 设置里没填名称时，默认显示名由核心按系统设备名与型号取（见 SyncHub）
            handle()?.let { h -> h.getSettings() to h.status() }
        }
        if (got == null) {
            showMessage("输入法核心未就绪，同步不可用", error = true)
            return
        }
        if (!busy) applyForm(SyncModel.parseForm(got.first))
        // 设备互联或文件互传开关变了，分享菜单里的清风入口跟着启停
        val clipOn = SyncModel.parseForm(got.first).clip.let { it.enabled && it.files }
        withContext(Dispatchers.IO) { com.windinput.ime.core.TransferFeature.applyComponents(context, clipOn) }
        applyStatus(SyncModel.parseStatus(got.second), loginFresh = epoch == loginEpoch)
        loaded = true
        if (clearPolls > 0 && !busy) {
            clearPolls--
            if (!status.configured && !SyncModel.hasResidue(status.hasSecret, saved)) {
                clearPolls = 0
                afterClear()
                showMessage("已清除同步配置")
            }
        }
    }

    suspend fun refreshStatus() {
        val epoch = loginEpoch
        val s = withContext(Dispatchers.IO) { handle()?.status() } ?: return
        applyStatus(SyncModel.parseStatus(s), loginFresh = epoch == loginEpoch)
    }

    private fun applyStatus(s: SyncModel.Status, loginFresh: Boolean) {
        status = s
        if (SyncModel.pageMode(s.configured, saved) == SyncModel.PageMode.CONFIGURED && !devicesLoaded) {
            devicesLoaded = true
            loadDevices()
        }
        if (loginFresh) onLoginStatus(s.login)
    }

    /**
     * 已保存的设置落到界面。存储表单只在向导没打开时跟着回到已保存的样子：
     * 命令失败后的兜底刷新不能冲掉填了一半的内容（草稿保护）。
     */
    private fun applyForm(f: Form) {
        saved = f
        if (flow != SyncFlow.WIZARD) resetStorageForm()
    }

    /** 改了存储表单：上次校验的错误已过时 */
    fun editStorage(f: Form) {
        edit = f
        wizErr = ""
    }

    fun editSecret(s: String) {
        secret = s
        wizErr = ""
    }

    private fun resetStorageForm() {
        edit = SyncModel.wizardForm(saved)
        secret = ""
    }

    /** 拉一次设备名册（后台，不占 busy） */
    fun loadDevices() {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                handle()?.let { execute(it, listOf(Step.Command("list_devices"))) }
            } ?: return@launch
            when (r) {
                is StepsResult.Ok -> {
                    devicesErr = ""
                    devices = SyncModel.parseDevices(r.replies.first())
                }
                is StepsResult.Failed -> {
                    val (t, notice) = SyncModel.failureText("读取设备列表", r.error)
                    if (!notice) devicesErr = t
                }
            }
        }
    }

    /** 命令之后：设置、状态、名册都再读一次 */
    private fun refreshAll() {
        scope.launch {
            runCatching { reload() }
            if (mode == SyncModel.PageMode.CONFIGURED) loadDevices()
        }
    }

    // ── 执行 ──

    /** 后台依次执行，遇错即停；结果回主线程交给 [done]，之后兜底刷新 */
    private fun run(
        steps: List<Step>,
        refresh: Boolean = true,
        yieldsKey: Boolean = false,
        note: String = "",
        done: (StepsResult) -> Unit,
    ) {
        if (busy) return
        busy = true
        busyNote = note
        keyPending = yieldsKey
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                handle()?.let { execute(it, steps) } ?: StepsResult.Failed(0, "输入法核心未就绪")
            }
            busy = false
            busyNote = ""
            keyPending = false
            done(r)
            if (refresh) refreshAll()
        }
    }

    /**
     * 剪贴板卡用的执行入口：占 [busy]、遇错即停；`done(replies, error)` 在主线程，error 为 null 即成功。
     * 失败原因原样给出（卡里自己翻成可操作的话）。
     */
    internal fun runSteps(steps: List<Step>, done: (List<String>?, String?) -> Unit) {
        run(steps) { r ->
            when (r) {
                is StepsResult.Ok -> done(r.replies, null)
                is StepsResult.Failed -> done(null, r.error)
            }
        }
    }

    /** 不占 [busy] 的单条命令（读附近设备、关配对窗口）：在后台线程执行，回执交回主线程 */
    internal fun quietCommand(op: String, args: String = "{}", done: (String?, String?) -> Unit = { _, _ -> }) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                handle()?.let { execute(it, listOf(Step.Command(op, args))) } ?: StepsResult.Failed(0, "输入法核心未就绪")
            }
            when (r) {
                is StepsResult.Ok -> done(r.replies.firstOrNull(), null)
                is StepsResult.Failed -> done(null, r.error)
            }
        }
    }

    /**
     * 不随界面作用域取消的单条命令：离开同步页后回执照样回到主线程。配对窗口靠它收尾——
     * 「添加设备」等回执期间离开页面，界面作用域已取消，窗口若没人关会开满 5 分钟。
     */
    internal fun detachedCommand(op: String, done: (String?, String?) -> Unit = { _, _ -> }) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            val r = try {
                handle()?.let { execute(it, listOf(Step.Command(op))) } ?: StepsResult.Failed(0, "输入法核心未就绪")
            } catch (e: Throwable) {
                StepsResult.Failed(0, e.message ?: "命令失败")
            }
            main.post {
                when (r) {
                    is StepsResult.Ok -> done(r.replies.firstOrNull(), null)
                    is StepsResult.Failed -> done(null, r.error)
                }
            }
        }, "wind-sync-detached").start()
    }

    internal fun clipSaved(c: SyncModel.Clip) {
        saved = saved.copy(clip = c)
    }

    internal fun say(text: String, error: Boolean = false) = showMessage(text, error)

    /** 简单命令：成功 / 失败各给一句提示 */
    private fun runSimple(label: String, steps: List<Step>, ok: String, onOk: (List<String>) -> Unit = {}) {
        message = null
        run(steps) { r ->
            when (r) {
                is StepsResult.Ok -> {
                    if (ok.isNotEmpty()) showMessage(ok)
                    onOk(r.replies)
                }
                is StepsResult.Failed -> failed(label, r.error)
            }
        }
    }

    private fun showMessage(text: String, error: Boolean = false) {
        message = text
        messageError = error
    }

    /** 子页做完关掉后的结果：主页面停在原来的滚动位置，页内提示可能在屏幕外，用 Toast */
    private fun toast(text: String) {
        message = null
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    private fun failed(label: String, e: String) {
        val (t, notice) = SyncModel.failureText(label, e)
        showMessage(t, error = !notice)
    }

    // ── 状态区 ──

    fun syncNow() = runSimple("立即同步", listOf(Step.Command("sync_now")), "已开始同步")

    /** 总开关：只改启用开关；忙时不发，开关仍显示已保存的状态 */
    fun setMaster(on: Boolean) {
        if (busy) return
        val steps = SyncModel.masterSwitchSteps(saved, on)
        runSimple(if (on) "启用同步" else "停用同步", steps, if (on) "已启用同步" else "已停用同步") {
            saved = saved.copy(enabled = on)
        }
    }

    fun saveInterval(text: String) {
        val f = SyncModel.intervalChange(saved, SyncModel.clampInterval(text).toDouble()) ?: return
        saved = f
        runSimple("保存同步间隔", listOf(Step.SetSettings(f.toSettingsJson())), "")
    }

    /** 同步内容开关：只改 content，改了即存；忙时不发，开关仍显示已保存的状态 */
    fun setContent(c: SyncModel.Content) {
        if (busy || c == saved.content) return
        val steps = SyncModel.contentSwitchSteps(saved, c)
        runSimple("保存同步内容", steps, "") { saved = saved.copy(content = c) }
    }

    /** 重算远端空间占用；核心后台进行，结果见状态里的 usage */
    fun refreshUsage() {
        if (!SyncModel.canRefreshUsage(status, busy)) return
        runSimple("统计空间占用", listOf(Step.Command("refresh_usage")), "")
    }

    fun openPurge() = open(SyncFlow.PURGE)

    fun openUsage() = open(SyncFlow.USAGE)

    fun confirmPurge() {
        val devs = status.removedWithData
        if (devs.isEmpty()) return
        message = null
        run(SyncModel.purgeSteps(devs)) { r ->
            when (r) {
                is StepsResult.Ok -> {
                    if (flow == SyncFlow.PURGE) nav.up()
                    toast("已清除")
                }
                is StepsResult.Failed -> failed("清除已移除设备的数据", SyncModel.purgeFailure(r.at, devs, r.error))
            }
        }
    }

    fun confirmMassDelete() =
        runSimple("确认删除", listOf(Step.Command("confirm_mass_delete")), "已确认，将把这些删除同步到所有设备")

    /** 移除按钮在设备区，页内提示在状态卡下面可能看不到：成功用 Toast */
    fun removeDevice(id: String) =
        runSimple("移除设备", listOf(Step.Command("remove_device", SyncModel.removeDeviceArgs(id))), "") { toast("已移除该设备") }

    // ── 流程开关 ──

    /** 正显示新生成的同步密钥、还没勾「我已保存」：不让前进或关闭 */
    private fun keyUnacked() = newKey.isNotEmpty() && !keyAck

    private fun clearSecrets(keepKey: Boolean = false) {
        secret = ""
        if (!keepKey) importKey = ""
        linkText = ""
        linkPass = ""
    }

    private fun clearNewKey() {
        newKey = ""
        keyAck = false
    }

    /** 子页现在关不得：导入、生成密钥在途，新密钥没确认保存，重置在途（新密钥还没回来，回来没处显示） */
    val closeBlocked: Boolean get() = keyPending || keyUnacked() || (flow == SyncFlow.RESET && busy)

    /** 关子页（取消、返回键、完成）回上一层；关不得时说明原因 */
    fun closeFlow() {
        if (keyPending) {
            showMessage("正在生成同步密钥，请稍候")
            return
        }
        if (keyUnacked()) {
            showMessage("请先保存同步密钥并勾选「${SyncModel.KEY_ACK}」", error = true)
            return
        }
        if (closeBlocked) return
        nav.up()
    }

    /** 离开了某个子页（含侧滑返回）：已完成的步骤不回滚，输入的机密与读到的密钥清掉 */
    fun flowLeft() {
        message = null
        if (linkHandoff) {
            linkHandoff = false
            linkPreview = null
            linkNeedPass = false
            linkErr = ""
            return
        }
        wizFromLink = false
        linkStart = null
        cancelLogin()
        clearSecrets()
        clearNewKey()
        linkPreview = null
        linkNeedPass = false
        linkErr = ""
        exportErr = ""
        exportedKey = ""
        resetTyped = ""
        resetKey = ""
        fieldEdit = null
        joinPick = null
        resetStorageForm()
    }

    private fun open(f: SyncFlow) {
        message = null
        nav.open(f)
    }

    /** 设备配对、互传记录、设备列表这类不需要准备草稿的子页 */
    fun openSub(f: SyncFlow) = open(f)

    /** 开始配置 / 重新配置：同一个向导，表单预填已保存的存储 */
    fun openWizard() {
        wizFromLink = false
        linkStart = null
        resetStorageForm()
        clearSecrets()
        clearNewKey()
        wizStep = WizStep.STORAGE
        wizTestOk = false
        wizTestText = ""
        wizCanRetry = false
        wizSent = null
        wizRemoteInit = false
        wizOwnKey = false
        wizContentThen = null
        wizContentFirst = false
        wizContent = saved.content
        wizJoined = false
        wizNeedsIdentity = false
        wizErr = ""
        wizDone = ""
        resetIdentity()
        resetLogin()
        open(SyncFlow.WIZARD)
    }

    fun openLinkImport() {
        clearSecrets()
        linkErr = ""
        linkPreview = null
        linkNeedPass = false
        resetLogin()
        open(SyncFlow.LINK_IMPORT)
    }

    fun openLinkExport() {
        linkPass = ""
        exportErr = ""
        open(SyncFlow.LINK_EXPORT)
    }

    fun openIdentity() {
        resetIdentity()
        open(SyncFlow.IDENTITY)
        loadIdentity()
    }

    fun openField(f: SyncModel.EditField) {
        if (busy) return
        fieldText = SyncModel.fieldInitial(f, status.device, saved, status.groupName)
        fieldErr = ""
        fieldEdit = f
    }

    fun closeField() {
        fieldEdit = null
        fieldErr = ""
    }

    /** 对话框「确定」：校验不过在框内说；没变直接关；成功关框并提示，失败原因留在框内 */
    fun submitField() {
        val f = fieldEdit ?: return
        if (busy) return
        when (val p = SyncModel.fieldPlan(f, fieldText, status.device, saved, status.groupName)) {
            is Plan.Invalid -> fieldErr = p.reason
            is Plan.Run -> if (p.steps.isEmpty()) {
                closeField()
            } else {
                fieldErr = ""
                run(p.steps) { r ->
                    when (r) {
                        is StepsResult.Ok -> {
                            if (fieldEdit == f) closeField()
                            toast("已保存")
                        }
                        is StepsResult.Failed -> {
                            val t = SyncModel.failureText(f.action, r.error).first
                            if (fieldEdit == f) fieldErr = t else showMessage(t, error = true)
                        }
                    }
                }
            }
        }
    }

    fun openJoin(id: String, name: String) {
        if (busy) return
        joinTheirs = true
        joinErr = ""
        joinPick = id to name
    }

    /** 加入选中的组；成功回主页面 */
    fun join() {
        val (id, _) = joinPick ?: return
        if (busy) return
        joinErr = ""
        run(SyncModel.groupChangeCommands(SyncModel.GroupChange.Join(id, theirs = joinTheirs))) { r ->
            when (r) {
                is StepsResult.Ok -> {
                    joinPick = null
                    if (flow == SyncFlow.GROUP_JOIN || flow == SyncFlow.GROUP) nav.home()
                    toast("已加入")
                }
                is StepsResult.Failed -> {
                    val t = SyncModel.failureText("加入同步组", r.error).first
                    if (joinPick != null) joinErr = t else showMessage(t, error = true)
                }
            }
        }
    }

    /** 更换 / 生成密钥后重读，页面上的显示跟着变 */
    internal fun reloadKey() {
        exportedKey = ""
        quietCommand("export_key") { reply, _ -> exportedKey = reply?.let(SyncModel::keyFromReply).orEmpty() }
    }

    /** 先进页（显示「正在读取…」），密钥回来再填进去；失败就退回 */
    fun openKeyView() {
        exportedKey = ""
        key.reset()
        open(SyncFlow.KEY_VIEW)
        // 还没有密钥（只用设备互联）时没有可读的
        if (status.keyState == SyncModel.KeyState.NONE) return
        run(listOf(Step.Command("export_key")), refresh = false) { r ->
            if (flow != SyncFlow.KEY_VIEW) return@run
            val key = (r as? StepsResult.Ok)?.let { SyncModel.keyFromReply(it.replies.first()) }
            when {
                key != null -> exportedKey = key
                r is StepsResult.Failed -> {
                    nav.up()
                    failed("读取同步密钥", r.error)
                }
                else -> {
                    nav.up()
                    showMessage("同步线程没有返回同步密钥", error = true)
                }
            }
        }
    }

    fun openReset(prefillKey: String = "") {
        resetTyped = ""
        resetKey = prefillKey
        clearNewKey()
        open(SyncFlow.RESET)
    }

    fun confirmReset() {
        if (!SyncModel.resetWordOk(resetTyped)) return
        val chosen = (SyncKeyModel.resetKeyCheck(resetKey) as? SyncKeyModel.Check.Ok)?.key ?: return
        run(listOf(Step.Command("reset_remote", SyncKeyModel.resetArgs(chosen))), note = SyncModel.BUSY_RESET) { r ->
            when (r) {
                is StepsResult.Failed -> if (flow == SyncFlow.RESET) failed("重置远端", r.error)
                is StepsResult.Ok -> {
                    val key = SyncModel.keyFromReply(r.replies.first())
                    if (flow == SyncFlow.RESET && key != null) {
                        keyAck = false
                        newKey = key
                    } else {
                        // 没拿到新密钥就不留页（可在「查看…」里看）
                        if (flow == SyncFlow.RESET) nav.up()
                        toast("远端已重置，将以本机数据为准重新上传")
                    }
                }
            }
        }
    }

    fun copyKey(key: String) {
        copySensitive("sync-key", key)
        showMessage("已复制同步密钥，粘贴到别的设备后请清空剪贴板")
    }

    /** 复制并标记敏感：系统剪贴板预览与别的剪贴板工具不显示内容 */
    internal fun copySensitive(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        val key = if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE"
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean(key, true) }
        cm.setPrimaryClip(clip)
    }

    /** 导出配置文本并复制；口令留空不加密，非空至少 8 位。回执含全部凭据，只进剪贴板 */
    fun copyLink() {
        message = null
        exportErr = ""
        when (val p = SyncModel.exportLinkSteps(linkPass)) {
            is Plan.Invalid -> exportErr = p.reason
            is Plan.Run -> run(p.steps, refresh = false) { r ->
                val got = (r as? StepsResult.Ok)?.let { SyncModel.exportReply(it.replies.first()) }
                when {
                    got != null -> {
                        copySensitive("sync-config", got.first)
                        showMessage(SyncModel.exportCopiedText(got.second))
                    }
                    r is StepsResult.Failed -> {
                        val (t, notice) = SyncModel.failureText("导出配置文本", r.error)
                        if (notice || flow != SyncFlow.LINK_EXPORT) showMessage(t, error = !notice) else exportErr = t
                    }
                    else -> exportErr = "同步线程没有返回配置文本"
                }
            }
        }
    }

    // ── 清除同步配置 ──

    /** 清掉本机同步配置回到未配置；不动词库、学习数据与远端。核心最长阻塞 60 秒 */
    fun clearConfig() {
        showMessage("正在清除同步配置…")
        run(SyncModel.clearConfigSteps()) { r ->
            when (r) {
                is StepsResult.Ok -> {
                    afterClear()
                    showMessage("已清除同步配置")
                }
                is StepsResult.Failed -> {
                    val (t, notice) = SyncModel.clearFailure(r.error)
                    showMessage(t, error = !notice)
                    // 结果未知：之后的轮询连设置一起读，清完了就回到未配置
                    if (r.error.trim() == SyncModel.CLEAR_UNKNOWN) clearPolls = CLEAR_POLLS
                }
            }
        }
    }

    /** 清除结果未知后还要连设置一起轮询的次数 */
    private var clearPolls = 0

    fun clearPending(): Boolean = clearPolls > 0

    /** 本地先回到未配置，不等刷新：期间点「开始配置…」不会预填旧存储、也不会因旧的 has_secret 免填密码 */
    private fun afterClear() {
        devices = emptyList()
        devicesErr = ""
        devicesLoaded = false
        status = SyncModel.Status(installed = status.installed)
        applyForm(Form())
    }

    // ── 从配置文本导入 ──

    fun editLinkText(t: String) {
        linkText = t
        linkPreview = null
        linkErr = ""
    }

    /** 「下一步」：inspect_link（带 reveal）只解析不连接；要口令就显示口令框，解析成功弹确认框，确认后进向导 */
    fun inspectLink() {
        if (busy) return
        val pass = if (linkPassVisible) linkPass else ""
        when (val p = SyncModel.inspectLinkSteps(linkText, pass)) {
            is Plan.Invalid -> linkErr = p.reason
            is Plan.Run -> {
                linkErr = ""
                run(p.steps, refresh = false, note = SyncModel.BUSY_INSPECT) { r ->
                    if (flow != SyncFlow.LINK_IMPORT) return@run
                    when (r) {
                        is StepsResult.Failed -> linkErr = SyncModel.importLinkFailure(r.error).first
                        is StepsResult.Ok -> when (val v = SyncModel.parseInspect(r.replies.first())) {
                            // 已存官方账号时换另一个官方账号：同步只认已保存的账号，不登录，直接说明
                            is SyncModel.LinkInspect.Ok ->
                                if (SyncModel.linkSwitchesAccount(saved, v)) linkErr = SyncModel.LINK_SWITCH_ACCOUNT else linkPreview = v
                            is SyncModel.LinkInspect.NeedPassphrase -> {
                                linkNeedPass = true
                                linkErr = v.message
                            }
                            is SyncModel.LinkInspect.Bad -> linkErr = v.message
                        }
                    }
                }
            }
        }
    }

    val linkPassVisible: Boolean get() = linkNeedPass || SyncModel.linkNeedsPassphrase(linkText)

    /** 确认存储位置后进向导：存储、密码、同步密钥按配置文本预填，之后每步照常可见可改 */
    fun importLink() {
        val p = linkPreview ?: return
        if (busy) return
        linkPreview = null
        linkErr = ""
        val start = SyncModel.linkStart(p, saved)
        openWizard()
        linkStart = start
        wizFromLink = true
        // 路由从导入页换到向导会触发 flowLeft，这一次不能清掉刚预填的内容
        linkHandoff = true
        edit = start.form
        secret = start.secret
        importKey = start.key
    }

    // ── 向导 ──

    /** 「下一步」/「确定」/「完成」：按当前步骤校验、发命令；回执到了才前进 */
    fun wizardNext() {
        if (busy) return
        when (wizStep) {
            WizStep.STORAGE -> {
                val new = edit
                val s = secret
                SyncModel.checkWizardStorage(saved, new, status.hasSecret, s)?.let {
                    wizErr = it
                    return
                }
                // 官方同步：先登录，成功后才存设置、测连接
                if (new.kind == SyncModel.BackendKind.OFFICIAL) {
                    wizSent = new to null
                    clearSecrets(keepKey = wizFromLink)
                    go(SyncModel.nextStep(WizStep.STORAGE, false, "official", false), WizStep.STORAGE, "")
                    if (wizFromLink) loginExpect = linkStart?.expectAccount
                    startLogin("app")
                    return
                }
                // wizardTestSteps 里 set_secret 紧跟在写设置之后
                val secretStep = if (s.isNotEmpty()) 1 else null
                val steps = SyncModel.wizardTestSteps(new, s)
                wizSent = new to secretStep
                clearSecrets(keepKey = wizFromLink)
                wizTestOk = false
                wizTestText = ""
                go(WizStep.TEST, WizStep.STORAGE, "")
                runWizardTest(steps)
            }
            WizStep.TEST -> if (wizTestOk) afterConnected(WizStep.TEST, wizJoined, wizNeedsIdentity, "")
            // 选好内容：存进设置，再去内容步之后的地方（存储设置已在测试连接那步存下）
            WizStep.CONTENT -> {
                val form = (wizSent?.first ?: saved).copy(enabled = true, content = wizContent)
                run(listOf(Step.SetSettings(form.toSettingsJson())), note = SyncModel.BUSY_CONTENT) { r ->
                    if (flow != SyncFlow.WIZARD) return@run
                    when (r) {
                        is StepsResult.Ok -> wizContentThen?.let { wizContentThen = null; go(it, WizStep.CONTENT, "") }
                        is StepsResult.Failed -> wizErr = SyncModel.keyErrorText("保存同步内容", r.error)
                    }
                }
            }
            // 登录成功后自动往下走
            WizStep.LOGIN -> {}
            WizStep.KEY -> when {
                // 已生成同步密钥：勾了「我已保存」才完成
                newKey.isNotEmpty() -> if (keyAck) go(WizStep.DONE, WizStep.KEY, "init")
                else -> when (val p = SyncModel.wizardKeySteps(wizRemoteInit, importKey, ownKey = SyncModel.useOwnKey(wizOwnKey, wizFromLink, importKey))) {
                    is Plan.Invalid -> wizErr = p.reason
                    is Plan.Run -> {
                        wizErr = ""
                        if (wizRemoteInit) runWizardImport(p.steps) else runWizardCreate(p.steps)
                    }
                }
            }
            WizStep.IDENTITY -> confirmIdentity()
            WizStep.DONE -> closeFlow()
        }
    }

    /** 连接测试（或官方登录）通过之后：已加入或远端为空去内容步，否则去同步密钥步；重新登录不问内容 */
    private fun afterConnected(from: WizStep, joined: Boolean, needs: Boolean, mode: String) {
        val next = SyncModel.nextStep(from, joined, if (wizRemoteInit) "" else "empty", needs)
        val identityOrDone = if (needs) WizStep.IDENTITY else WizStep.DONE
        when {
            next == WizStep.CONTENT && mode == "relogin" -> go(identityOrDone, from, mode)
            next == WizStep.CONTENT -> enterContent(if (joined) identityOrDone else WizStep.KEY, from, mode, first = true)
            else -> go(next, from, mode)
        }
    }

    /** 进内容步：开关取当前配置；[then] 是选完后去的步骤；[first] 表示内容步排在同步密钥之前 */
    private fun enterContent(then: WizStep, from: WizStep, mode: String, first: Boolean) {
        wizContentFirst = first
        wizContentThen = then
        wizContent = saved.content
        go(WizStep.CONTENT, from, mode)
        // 已加入同步库、还没选内容时统计一次云端，选择才有依据
        if (!first) refreshUsage()
    }

    /** 第 2 步「重试」：密码已存上，只重发设置与测试 */
    fun retryTest() {
        val (form, _) = wizSent ?: return
        wizSent = form to null
        wizErr = ""
        wizCanRetry = false
        runWizardTest(SyncModel.wizardTestSteps(form, ""))
    }

    /** 「上一步」：同步密钥已生成就回不去了 */
    fun wizardBack() {
        if (newKey.isNotEmpty()) return
        SyncModel.backStep(wizStep)?.let {
            if (wizStep == WizStep.LOGIN) {
                cancelLogin()
                loginExpect = null
                reloginKeepOff = false
            }
            if (wizFromLink) {
                // 回到存储步：配置文本里的密码与密钥仍在，可再改
                linkStart?.let { st ->
                    if (secret.isEmpty()) secret = st.secret
                    if (importKey.isEmpty()) importKey = st.key
                }
            } else {
                importKey = ""
            }
            go(it, wizStep, "")
        }
    }

    private fun go(step: WizStep, from: WizStep, mode: String) {
        wizErr = ""
        message = null
        if (step == WizStep.DONE) wizDone = SyncModel.doneText(from, mode)
        wizStep = step
        if (step == WizStep.IDENTITY) {
            resetIdentity()
            loadIdentity()
        }
    }

    private fun runWizardTest(steps: List<Step>) {
        run(steps, note = SyncModel.BUSY_CONNECT) { r ->
            if (flow != SyncFlow.WIZARD) return@run
            when (r) {
                is StepsResult.Ok -> {
                    // 最后一步是读状态，倒数第二步是测试连接
                    val reply = r.replies[r.replies.size - 2]
                    val st = SyncModel.parseStatus(r.replies.last())
                    status = st
                    wizRemoteInit = JSONObject(reply).optBoolean("remote_initialized")
                    wizJoined = JSONObject(reply).optBoolean("joined")
                    wizNeedsIdentity = st.needsIdentity
                    wizTestText = SyncModel.connectionText(reply)
                    wizErr = ""
                    wizCanRetry = false
                    wizTestOk = true
                }
                is StepsResult.Failed -> {
                    wizTestOk = false
                    wizCanRetry = SyncModel.canRetryTest(wizSent?.second, r.at)
                    wizErr = SyncModel.keyErrorText("测试连接", r.error)
                }
            }
        }
    }

    private fun runWizardCreate(steps: List<Step>) {
        run(steps, yieldsKey = true, note = SyncModel.BUSY_CREATE) { r ->
            if (flow != SyncFlow.WIZARD) return@run
            when (r) {
                // 库已建好但没拿到密钥：直接完成，可在「安全」里查看
                is StepsResult.Ok -> SyncModel.keyFromReply(r.replies.first())?.let { showNewKey(it) }
                    ?: go(WizStep.DONE, WizStep.KEY, "init")
                is StepsResult.Failed -> createFailed(r.error)
            }
        }
    }

    private fun runWizardImport(steps: List<Step>) {
        run(steps, note = SyncModel.BUSY_JOIN) { r ->
            if (flow != SyncFlow.WIZARD) return@run
            when (r) {
                is StepsResult.Ok -> {
                    val st = SyncModel.parseStatus(r.replies.last())
                    status = st
                    clearSecrets()
                    enterContent(WizStep.IDENTITY, WizStep.KEY, "import", first = false)
                }
                is StepsResult.Failed -> if (SyncModel.REMOTE_EMPTY in r.error) {
                    // 远端其实是空的：改成生成形态
                    keyForm(join = false, why = r.error)
                } else {
                    wizErr = SyncModel.keyErrorText("加入同步库", r.error)
                }
            }
        }
    }

    /**
     * 建库时报远端已有同步库：可能是上次建库其实成功了而回执丢了。先测一次连接看本机密钥能不能解开它，
     * 能就取回同步密钥补给用户确认保存，不能就只能粘贴加入。
     */
    private fun createFailed(e: String) {
        if (SyncModel.REMOTE_TAKEN !in e) {
            wizErr = SyncModel.keyErrorText("生成同步密钥", e)
            return
        }
        run(listOf(Step.Command("test_connection")), yieldsKey = true) { r ->
            if (flow != SyncFlow.WIZARD) return@run
            val joined = r is StepsResult.Ok && runCatching { JSONObject(r.replies.first()).optBoolean("joined") }.getOrDefault(false)
            if (r is StepsResult.Failed) {
                wizErr = SyncModel.keyErrorText("测试连接", r.error)
            } else if (!joined) {
                keyForm(join = true, why = SyncModel.REMOTE_TAKEN_MSG)
            } else {
                run(listOf(Step.Command("export_key")), yieldsKey = true) { x ->
                    if (flow != SyncFlow.WIZARD) return@run
                    val key = (x as? StepsResult.Ok)?.let { SyncModel.keyFromReply(it.replies.first()) }
                    if (key != null) showNewKey(key) else keyForm(join = true, why = SyncModel.REMOTE_TAKEN_MSG)
                }
            }
        }
    }

    /** 切到粘贴（[join]）或生成形态，并说明原因；粘贴框清空 */
    private fun keyForm(join: Boolean, why: String) {
        if (!(wizFromLink && !join)) importKey = ""
        wizRemoteInit = join
        wizErr = why
    }

    /** 显示刚生成（或取回）的同步密钥，等用户勾选已保存 */
    private fun showNewKey(key: String) {
        keyAck = false
        newKey = key
        wizErr = ""
    }

    // ── 官方同步登录 ──

    private fun resetLogin() {
        loginPhase = LoginPhase.IDLE
        OAuthCallback.gate.disarm(gateOwner)
        loginMethod = ""
        loginUrl = ""
        loginCode = ""
        loginUri = ""
        loginErr = ""
        loginHint = ""
        loginExpect = null
        loginAccount = null
        reloginKeepOff = false
    }

    /** `login_start` 在途或等授权 */
    val loginWaiting: Boolean get() = loginPhase == LoginPhase.STARTING || loginPhase == LoginPhase.WAITING

    /** 登录告一段落：之后来的回跳不再转交 */
    private fun settleLogin(phase: LoginPhase) {
        loginPhase = phase
        if (phase != LoginPhase.STARTING && phase != LoginPhase.WAITING) OAuthCallback.gate.disarm(gateOwner)
    }

    /** 开始登录（`app` / `device`），期望账号取 [loginExpect] */
    fun startLogin(method: String) {
        if (busy) return
        loginMethod = method
        loginUrl = ""
        loginCode = ""
        loginUri = ""
        loginErr = ""
        loginHint = ""
        loginAccount = null
        loginPhase = LoginPhase.STARTING
        // 换成验证码时，之前等的回跳作废（核心已取消那次登录）
        OAuthCallback.gate.disarm(gateOwner)
        run(SyncModel.loginStartSteps(loginExpect, method), refresh = false) { r ->
            // 回执前已取消（上一步、离开）或界面已作废：收回，免得核心白等；不开浏览器、不等回跳
            if (disposed || loginPhase != LoginPhase.STARTING || loginMethod != method) {
                if (r is StepsResult.Ok) sendLoginCancel()
                return@run
            }
            when (r) {
                is StepsResult.Ok -> loginStarted(r.replies.first())
                is StepsResult.Failed -> {
                    loginErr = SyncModel.keyErrorText("登录", r.error)
                    settleLogin(LoginPhase.FAILED)
                }
            }
        }
    }

    /** `login_start` 的回执：回跳方式打开授权页，验证码方式显示码 */
    private fun loginStarted(reply: String) {
        loginEpoch++
        loginPhase = LoginPhase.WAITING
        val o = runCatching { JSONObject(reply) }.getOrDefault(JSONObject())
        loginId = o.optLong("id")
        o.optString("user_code").takeIf { it.isNotEmpty() }?.let {
            loginCode = it
            loginUri = o.optString("verification_uri")
        }
        val url = o.optString("url")
        if (loginMethod == "app") OAuthCallback.gate.arm(gateOwner)
        if (url.isNotEmpty()) {
            loginUrl = url
            reopenAuthPage()
        }
    }

    /** 打开（或「重新打开」）授权页；打不开时提示改用验证码 */
    fun reopenAuthPage() {
        if (loginUrl.isEmpty()) return
        openAuthPage(hostContext ?: context, loginUrl)?.let { loginErr = SyncModel.browserOpenFailed(it) }
    }

    fun copyLoginCode() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("login-code", loginCode))
        showMessage("已复制验证码")
    }

    /** 「重试」：已登录成功、只是存设置或测连接失败就重做那一步，否则重新登录 */
    fun retryLogin() {
        if (loginAccount != null) {
            bindLogin()
            return
        }
        startLogin(loginMethod.ifEmpty { "app" })
    }

    /** 存储卡「重新登录」：向导直接开在登录步，要求登录当前账号；总开关关着就保持关闭 */
    fun openRelogin() {
        if (busy) return
        openWizard()
        loginExpect = saved.officialAccountId.trim().ifEmpty { null }
        reloginKeepOff = !saved.enabled
        wizSent = saved to null
        go(WizStep.LOGIN, WizStep.STORAGE, "")
        startLogin("app")
    }

    /** 取消进行中的登录（上一步、离开子页）；绑定在途不取消，否则令牌会被吊销。已登录但绑定失败的也取消，没用上的令牌随之吊销 */
    private fun cancelLogin() {
        val unused = loginPhase == LoginPhase.FAILED && loginAccount != null
        if (loginWaiting || unused) sendLoginCancel()
        settleLogin(LoginPhase.IDLE)
    }

    /** 发 `login_cancel`：不占 busy、不等结果；界面作废时协程作用域可能已取消，用独立线程 */
    private fun sendLoginCancel() {
        Thread({ runCatching { handle()?.command("login_cancel", "{}") } }, "wind-login-cancel").start()
    }

    /** 状态里的登录进度：只看本流程发起、回执已到的这次登录 */
    private fun onLoginStatus(l: SyncModel.Login?) {
        if (l == null || flow != SyncFlow.WIZARD) return
        if (loginPhase == LoginPhase.WAITING && l.id == loginId && l.state == "waiting" && l.method == loginMethod && l.userCode.isNotEmpty()) {
            loginCode = l.userCode
            loginUri = l.verificationUri
        }
        when (val e = SyncModel.loginEvent(loginPhase, loginMethod, l, busy, loginId, System.currentTimeMillis() / 1000)) {
            is SyncModel.LoginEvent.Ok -> {
                loginAccount = e.accountId to e.account
                bindLogin()
            }
            is SyncModel.LoginEvent.Failed -> {
                loginErr = e.error
                loginHint = SyncModel.loginErrorHint(saved, e.error, wizFromLink)
                settleLogin(LoginPhase.FAILED)
            }
            SyncModel.LoginEvent.Expired -> {
                sendLoginCancel()
                loginErr = SyncModel.LOGIN_TIMED_OUT
                loginHint = ""
                settleLogin(LoginPhase.FAILED)
            }
            SyncModel.LoginEvent.None -> {}
        }
    }

    /** 登录成功之后：向导存设置（切到这个账号）并测试连接，之后同测试连接通过 */
    private fun bindLogin() {
        val (id, account) = loginAccount ?: return
        loginErr = ""
        loginHint = ""
        settleLogin(LoginPhase.BINDING)
        val keepOff = reloginKeepOff
        val relogin = loginExpect != null && !wizFromLink
        val form = wizSent?.first ?: saved
        // 总开关关着时只写回设置；run 结束后的兜底刷新会重读设置与状态
        run(SyncModel.bindSteps(form, id, account, keepEnabled = keepOff), note = SyncModel.BUSY_CONNECT) { r ->
            if (flow != SyncFlow.WIZARD || loginPhase != LoginPhase.BINDING) return@run
            when (r) {
                is StepsResult.Ok -> {
                    settleLogin(LoginPhase.IDLE)
                    if (keepOff) {
                        go(WizStep.DONE, WizStep.LOGIN, "relogin_off")
                    } else {
                        val reply = r.replies[r.replies.size - 2]
                        val st = SyncModel.parseStatus(r.replies.last())
                        status = st
                        wizRemoteInit = JSONObject(reply).optBoolean("remote_initialized")
                        wizJoined = JSONObject(reply).optBoolean("joined")
                        wizNeedsIdentity = st.needsIdentity
                        afterConnected(WizStep.LOGIN, wizJoined, st.needsIdentity, if (relogin) "relogin" else "")
                    }
                }
                is StepsResult.Failed -> {
                    loginErr = SyncModel.keyErrorText("测试连接", r.error)
                    settleLogin(LoginPhase.FAILED)
                }
            }
        }
    }

    // ── 本机身份 ──

    private fun resetIdentity() {
        idView = IdentityView()
        idLoaded = false
        idMode = 0
        idDevPick = 0
        idGroupPick = 0
        idErr = ""
    }

    fun loadIdentity() {
        idLoaded = false
        idErr = ""
        run(listOf(Step.Command("list_devices")), refresh = false) { r ->
            if (flow != SyncFlow.WIZARD && flow != SyncFlow.IDENTITY) return@run
            when (r) {
                is StepsResult.Ok -> {
                    val devs = SyncModel.parseDevices(r.replies.first())
                    val my = status.device
                    val (opts, default) = SyncModel.identityOptions(my, devs, status.sameIdDefault)
                    val v = SyncModel.identityView(opts, default, my, devs, LocalDate.now())
                    idMode = v.defaultMode
                    idDevPick = v.defaultSub
                    idGroupPick = v.defaultSub
                    idView = v
                    idErr = ""
                    idLoaded = true
                }
                is StepsResult.Failed -> idErr = SyncModel.keyErrorText("读取设备列表", r.error)
            }
        }
    }

    fun confirmIdentity() {
        if (busy || !idLoaded) return
        val pick = SyncModel.identityPick(idView, idMode, idDevPick, idGroupPick)
        if (pick == null) {
            idErr = "请选择一项"
            return
        }
        idErr = ""
        run(SyncModel.identityCommands(pick), note = SyncModel.BUSY_IDENTITY) { r ->
            if (flow != SyncFlow.WIZARD && flow != SyncFlow.IDENTITY) return@run
            when (r) {
                is StepsResult.Ok -> if (flow == SyncFlow.WIZARD) {
                    go(WizStep.DONE, WizStep.IDENTITY, "")
                } else {
                    nav.up()
                    toast("已确认本机身份，同步会在后台开始")
                }
                is StepsResult.Failed -> idErr = SyncModel.keyErrorText("确认身份", r.error)
            }
        }
    }
}
