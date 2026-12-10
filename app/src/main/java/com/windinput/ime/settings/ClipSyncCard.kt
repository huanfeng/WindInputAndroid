package com.windinput.ime.settings

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.windinput.ime.core.NotifyGate
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.windinput.ime.core.SyncHub
import com.windinput.ime.settings.ClipSyncModel.JoinPlan
import com.windinput.ime.settings.ClipSyncModel.SwitchAct
import com.windinput.ime.settings.ClipSyncModel.WinState
import com.windinput.ime.settings.SyncModel.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.ReceiveOpen
import com.windinput.ime.core.UserConfig
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 配对框开着时读附近设备与窗口状态的间隔 */
private const val PAIR_POLL_MS = 1000L

/**
 * 「设备互联」组（设备互联 / 同步剪贴板 / 文件互传三张卡）的界面状态：总开关（首次打开先看说明）、两个子开关、自动写入、添加设备（发码）、加入设备（输码）、
 * 换密钥确认。语义同电脑版（wind-setting `pages/sync/clip.rs`），纯逻辑在 [ClipSyncModel]。
 *
 * 配对框开着时持有 Wi-Fi 组播锁（[SyncHub.holdMulticast]），关框即放；配对码只在框里，关框即清，不进日志与提示。
 */
internal class ClipUi(private val ui: SyncUiState, private val context: Context, private val scope: CoroutineScope) {
    var introOpen by mutableStateOf(false)
    var hostOpen by mutableStateOf(false)
    var hostCode by mutableStateOf("")
    var hostLeft by mutableStateOf("")
    var hostNote by mutableStateOf("")
    var joinOpen by mutableStateOf(false)
    /** 正开着配对窗口的设备号 */
    var pairing by mutableStateOf<List<String>>(emptyList())
    /** 选中的设备号（列表怎么重排都认它） */
    var joinDev by mutableStateOf("")
    var joinCode by mutableStateOf("")
    var joinErr by mutableStateOf("")
    var replaceOpen by mutableStateOf(false)
    var advancedOpen by mutableStateOf(false)
    /** 更多选项框里的单张上限（MB）与接收提示草稿，保存时才写 */
    var imageMbDraft by mutableStateOf("")
    var notifyDraft by mutableStateOf(SyncModel.ClipNotify.FULL)
    /** 收到文件后「点通知打开」的方式；null = 还没读到（主线程不读配置文件，读到前这一行不显示） */
    var receiveOpen by mutableStateOf<String?>(null)
        private set
    private var bad = ClipSyncModel.Bad()
    /** 每次新码回来 +1：旧轮询带回的上一个窗口的收尾状态不算数 */
    private var epoch = 0
    private var poll: Job? = null

    /** 在 IO 线程读配置里的接收打开方式，页面首次读取前调用 */
    suspend fun loadReceiveOpen() {
        receiveOpen = withContext(Dispatchers.IO) { ReceiveOpen.normalize(userConfig().getString(ReceiveOpen.KEY, "")) }
    }

    fun chooseReceiveOpen(mode: String) {
        receiveOpen = mode
        scope.launch(Dispatchers.IO) { userConfig().put(ReceiveOpen.KEY, mode) }
    }

    private fun userConfig() = UserConfig((context.applicationContext as WindInputApp).dataDirs.keyboardConfigFile)

    /** 设备显示名：名册里有（开着文件同步）用名册的名字，否则设备号 */
    fun title(dev: String): String = ui.devices.firstOrNull { it.id == dev && it.name.isNotBlank() }?.name ?: dev

    // ── 开关 ──

    fun setSwitch(on: Boolean) {
        val saved = ui.saved
        when (ClipSyncModel.switchRequest(saved, on)) {
            SwitchAct.CONFIRM -> introOpen = true
            SwitchAct.SEND -> {
                if (ui.busy) return
                val c = saved.clip.copy(enabled = false)
                ui.runSteps(ClipSyncModel.optionSteps(saved, c)) { _, e ->
                    if (e == null) ui.clipSaved(c) else ui.say(SyncModel.failureText("关闭设备互联", e).first, true)
                }
            }
            SwitchAct.NOTHING -> {}
        }
    }

    fun cancelIntro() {
        introOpen = false
    }

    fun confirmIntro() {
        introOpen = false
        if (ui.busy) {
            ui.say("有操作正在进行，请稍后再打开", true)
            return
        }
        val saved = ui.saved
        val c = saved.clip.copy(enabled = true)
        ui.runSteps(ClipSyncModel.enableSteps(saved, ui.status.hasKey)) { _, e ->
            if (e == null) {
                ui.clipSaved(c)
                ui.say("已打开设备互联")
            } else {
                ui.say(SyncModel.failureText("开启设备互联", e).first, true)
                // 设置可能已写下而密钥没生成：收回，不再另报一条
                ui.runSteps(ClipSyncModel.optionSteps(saved, saved.clip)) { _, _ -> }
            }
        }
    }

    fun setAutoWrite(on: Boolean) {
        val saved = ui.saved
        if (ui.busy || saved.clip.autoWrite == on) return
        saveOption(saved.clip.copy(autoWrite = on))
    }

    fun setImages(on: Boolean) {
        val saved = ui.saved
        if (ui.busy || saved.clip.images == on) return
        saveOption(saved.clip.copy(images = on))
    }

    /** 同步剪贴板子开关（`clip.text`）：即点即存，忙或没变不写 */
    fun setText(on: Boolean) {
        saveOption(ClipSyncModel.textToggle(ui.saved.clip, ui.busy, on) ?: return)
    }

    /** 文件互传子开关（`clip.files`）：即点即存，忙或没变不写 */
    fun setFiles(on: Boolean) {
        saveOption(ClipSyncModel.filesToggle(ui.saved.clip, ui.busy, on) ?: return)
    }

    // ── 更多选项 ──

    fun openAdvanced() {
        imageMbDraft = ui.saved.clip.imageMaxMb.toString()
        notifyDraft = ui.saved.clip.notify
        advancedOpen = true
    }

    fun closeAdvanced() {
        advancedOpen = false
    }

    /** 没改（或不是数字）只关框；忙时提示稍后、框留着 */
    fun saveAdvanced() {
        val c = ClipSyncModel.advancedClip(ui.saved.clip, imageMbDraft, notifyDraft)
        if (c == null) {
            advancedOpen = false
            return
        }
        if (ui.busy) {
            ui.say("有操作正在进行，请稍后再保存", true)
            return
        }
        advancedOpen = false
        saveOption(c)
    }

    private fun saveOption(c: SyncModel.Clip) {
        ui.runSteps(ClipSyncModel.optionSteps(ui.saved, c)) { _, e ->
            if (e == null) ui.clipSaved(c) else ui.say(SyncModel.failureText("保存设备互联设置", e).first, true)
        }
    }

    // ── 轮询（只在配对框开着时） ──

    private fun ensurePoll() {
        if (poll?.isActive == true) return
        poll = scope.launch {
            while (isActive && (hostOpen || joinOpen)) {
                val ep = epoch
                ui.quietCommand("clip_peers") { r, _ -> if (r != null) onPeers(ep, ClipSyncModel.parsePeers(r)) }
                delay(PAIR_POLL_MS)
            }
        }
    }

    private fun onPeers(ep: Int, p: ClipSyncModel.Peers) {
        pairing = p.pairing
        trackJoinDevice()
        if (ep == epoch) p.window?.let(::applyHostWindow)
    }

    private fun holdLock() = SyncHub.holdMulticast(context, "pair", true)

    private fun releaseLockIfIdle() {
        if (!hostOpen && !joinOpen) SyncHub.holdMulticast(context, "pair", false)
    }

    // ── 添加设备（发码端） ──

    /** 只有移动数据时配对连不上：先说清楚，不开框 */
    private fun lanOrSay(): Boolean {
        if (SyncHub.lanAvailable(context)) return true
        ui.say(ClipSyncModel.NO_LAN_PAIR, true)
        return false
    }

    fun openHost() {
        if (ui.busy) {
            ui.say("有操作正在进行，请稍后再试", true)
            return
        }
        if (!lanOrSay()) return
        hostCode = ""
        hostLeft = "正在生成配对码…"
        hostNote = ""
        hostOpen = true
        holdLock()
        // 不随页面作用域取消：等回执期间离开页面，回执到了照样能把窗口关掉
        ui.detachedCommand("pair_open") { r, e ->
            val v = r?.let { runCatching { JSONObject(it) }.getOrNull() }
            val code = v?.optString("code").orEmpty()
            if (e == null && code.isNotEmpty()) {
                if (!hostOpen) {
                    // 等回执期间用户已取消或离开了页面：窗口还开着，收掉
                    ui.detachedCommand("pair_close")
                    return@detachedCommand
                }
                epoch++
                hostCode = code
                hostLeft = ClipSyncModel.countdown(v?.optLong("expires_in", 300) ?: 300)
                hostNote = ""
                ensurePoll()
            } else {
                hostOpen = false
                releaseLockIfIdle()
                ui.say(SyncModel.failureText("打开配对窗口", e ?: "没有返回配对码").first, true)
            }
        }
    }

    /** 窗口状态落到发码框：还开着就更新倒计时与剩余次数，结束了就自己关 */
    private fun applyHostWindow(w: ClipSyncModel.Window) {
        if (!hostOpen || hostCode.isEmpty()) return
        if (w.state == WinState.OPEN) {
            hostLeft = ClipSyncModel.countdown(w.expiresIn)
            hostNote = ClipSyncModel.attemptsNote(w.attemptsLeft)
            return
        }
        hostOpen = false
        hostCode = ""
        releaseLockIfIdle()
        ClipSyncModel.endToast(w.state)?.let { ui.say(it, error = w.state != WinState.PAIRED) }
    }

    /** 「取消」：关窗口，码不留 */
    fun closeHost() {
        val wasOpen = hostCode.isNotEmpty()
        hostOpen = false
        hostCode = ""
        releaseLockIfIdle()
        if (wasOpen) ui.detachedCommand("pair_close")
    }

    // ── 加入设备（输码端） ──

    fun openJoin() {
        if (!lanOrSay()) return
        joinCode = ""
        joinErr = ""
        bad = ClipSyncModel.Bad()
        joinDev = ""
        trackJoinDevice()
        joinOpen = true
        holdLock()
        ensurePoll()
    }

    fun closeJoin() {
        joinOpen = false
        replaceOpen = false
        joinCode = ""
        joinErr = ""
        bad = ClipSyncModel.Bad()
        releaseLockIfIdle()
    }

    fun pick(dev: String) {
        joinDev = dev
    }

    /** 每轮列表更新后：没选过就默认第一项；错过码的设备从列表消失 = 对方窗口已关 */
    private fun trackJoinDevice() {
        if (joinDev.isEmpty()) pairing.firstOrNull()?.let { joinDev = it }
        if (ClipSyncModel.vanished(bad, pairing)) {
            bad = ClipSyncModel.Bad()
            if (joinOpen) joinErr = ClipSyncModel.CLOSED_TEXT
        }
    }

    /** 选中且仍在列表里的设备；已消失为 null（码不能发给别的设备） */
    private fun joinPeer(): String? = joinDev.takeIf { it.isNotEmpty() && it in pairing }

    fun requestJoin() {
        val peer = joinPeer()
        if (peer == null && joinDev.isNotEmpty()) {
            joinErr = ClipSyncModel.CLOSED_TEXT
            return
        }
        when (val plan = ClipSyncModel.joinPlan(ui.status.keyState, peer, joinCode)) {
            is JoinPlan.Reject -> joinErr = plan.why
            JoinPlan.Confirm -> {
                joinErr = ""
                replaceOpen = true
            }
            JoinPlan.Send -> sendJoin()
        }
    }

    fun confirmReplace() {
        replaceOpen = false
        sendJoin()
    }

    private fun sendJoin() {
        val peer = joinPeer() ?: return
        if (ui.busy) {
            joinErr = "有操作正在进行，请稍后再试"
            return
        }
        joinErr = ""
        ui.runSteps(listOf(ClipSyncModel.joinStep(peer, joinCode))) { r, e ->
            replaceOpen = false
            if (e == null) {
                closeJoin()
                ui.say(ClipSyncModel.joinedText(r?.lastOrNull()))
            } else {
                // 错码要重输，作废的码没有用：码都清掉
                joinCode = ""
                val (text, b) = ClipSyncModel.afterJoinFailure(e, peer, bad)
                bad = b
                joinErr = text
            }
        }
    }

    /** 离开同步页：关掉两个配对框（发码端的窗口一并关闭） */
    fun dispose() {
        introOpen = false
        advancedOpen = false
        closeHost()
        closeJoin()
    }
}

// ───────────────────────────── 界面 ─────────────────────────────

/**
 * 设备互联组：「设备互联」卡常显，「同步剪贴板」「文件互传」两张卡只在总开关开着时出现。
 * 不需要存储，未配置同步时也显示。三张卡的弹窗在 [ClipDialogs]。
 */
@Composable
internal fun ClipSyncCard(ui: SyncUiState) {
    HubCard(ui)
    if (ui.saved.clip.enabled) {
        TextCard(ui)
        if (com.windinput.ime.BuildConfig.ANY_FILE) FilesCard(ui)
    }
    ClipDialogs(ui)
}

@Composable
private fun HubCard(ui: SyncUiState) {
    val c = ui.clip
    val clip = ui.saved.clip
    SectionTitle(ClipSyncModel.HUB_TITLE)
    Card(modifier = Modifier.fillMaxWidth()) {
        WithTitleInfo(ClipSyncModel.HUB_TITLE, ClipSyncModel.HUB_INFO) {
            SwitchPreference(
                checked = clip.enabled,
                enabled = !ui.busy,
                onCheckedChange = { c.setSwitch(it) },
                title = ClipSyncModel.HUB_TITLE,
                summary = ClipSyncModel.HUB_DESC,
            )
        }
        if (clip.enabled) {
            val circle = ClipSyncModel.circleLabel(ui.status.circle)
            // 圈号放在行尾，不给单行的状态加第二行
            BasicComponent(
                title = "状态",
                summary = ClipSyncModel.statusLine(true),
                endActions = {
                    if (circle.isNotEmpty()) {
                        Text(
                            text = circle,
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                },
            )
            val state = ui.status.keyState
            val buttons = ClipSyncModel.pairButtons(state)
            WithTitleInfo(ClipSyncModel.PAIR, ClipSyncModel.pairInfo(state)) {
                InfoRow(ClipSyncModel.PAIR, ClipSyncModel.pairDesc(state)) {
                    MiniButton("添加设备…", enabled = !ui.busy && buttons.add) { c.openHost() }
                    MiniButton("加入设备…", enabled = !ui.busy && buttons.join) { c.openJoin() }
                }
            }
        }
    }
}

@Composable
private fun TextCard(ui: SyncUiState) {
    val c = ui.clip
    val clip = ui.saved.clip
    SectionTitle(ClipSyncModel.TEXT_TITLE)
    Card(modifier = Modifier.fillMaxWidth()) {
        SwitchPreference(
            checked = clip.text,
            enabled = !ui.busy,
            onCheckedChange = { c.setText(it) },
            title = ClipSyncModel.TEXT_TITLE,
            summary = ClipSyncModel.TEXT_DESC,
        )
        if (clip.text) {
            WithTitleInfo(ClipSyncModel.AUTO_WRITE, ClipSyncModel.AUTO_WRITE_INFO) {
                SwitchPreference(
                    checked = clip.autoWrite,
                    enabled = !ui.busy,
                    onCheckedChange = { c.setAutoWrite(it) },
                    title = ClipSyncModel.AUTO_WRITE,
                    summary = ClipSyncModel.AUTO_WRITE_DESC,
                )
            }
            WithTitleInfo(ClipSyncModel.IMAGES, ClipSyncModel.IMAGES_INFO) {
                SwitchPreference(
                    checked = clip.images,
                    enabled = !ui.busy,
                    onCheckedChange = { c.setImages(it) },
                    title = ClipSyncModel.IMAGES,
                    summary = ClipSyncModel.IMAGES_DESC,
                )
            }
            InfoRow(ClipSyncModel.ADVANCED, ClipSyncModel.ADVANCED_DESC) {
                MiniButton(ClipSyncModel.ADVANCED_BUTTON, enabled = !ui.busy) { c.openAdvanced() }
            }
        }
    }
}

/** 文件互传卡：开发期开关 any-file 关时整张不出现（调用处判断） */
@Composable
private fun FilesCard(ui: SyncUiState) {
    val c = ui.clip
    val clip = ui.saved.clip
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 回到前台时重读通知状态（用户可能刚在系统设置里改过）
    var tick by remember { mutableIntStateOf(0) }
    ResumeEffect(ctx) { tick++ }
    val notifyOk = remember(tick, clip.files) { NotifyGate.canNotify(ctx, "transfer") }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    SectionTitle(ClipSyncModel.FILES_TITLE)
    Card(modifier = Modifier.fillMaxWidth()) {
        WithTitleInfo(ClipSyncModel.FILES_TITLE, ClipSyncModel.FILES_INFO) {
            SwitchPreference(
                checked = clip.files,
                enabled = !ui.busy,
                onCheckedChange = {
                    c.setFiles(it)
                    // 13+ 收文件的通知要运行时授权；输入法服务弹不了框，在这里申请
                    if (it && NotifyGate.shouldAskPermission(Build.VERSION.SDK_INT, NotifyGate.permissionGranted(ctx))) {
                        askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                title = ClipSyncModel.FILES_TITLE,
                summary = ClipSyncModel.FILES_DESC,
            )
        }
        // 接收页：通知权限被拒时在这里确认
        if (clip.files) {
            if (!notifyOk) {
                BasicComponent(
                    title = ClipSyncModel.FILES_NOTIFY_OFF,
                    endActions = {
                        MiniButton(ClipSyncModel.FILES_NOTIFY_OPEN) { openNotificationSettings(ctx) }
                    },
                )
            }
            c.receiveOpen?.let { openMode ->
                WithTitleInfo(ClipSyncModel.RECEIVE_OPEN, ClipSyncModel.RECEIVE_OPEN_INFO) {
                    top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
                        items = com.windinput.ime.core.ReceiveOpen.LABELS,
                        selectedIndex = if (openMode == com.windinput.ime.core.ReceiveOpen.MODE_FILE) 1 else 0,
                        title = ClipSyncModel.RECEIVE_OPEN,
                        onSelectedIndexChange = { i ->
                            c.chooseReceiveOpen(if (i == 1) com.windinput.ime.core.ReceiveOpen.MODE_FILE else com.windinput.ime.core.ReceiveOpen.MODE_DIR)
                        },
                    )
                }
            }
            BasicComponent(
                title = androidx.compose.ui.res.stringResource(com.windinput.ime.R.string.transfer_page_entry),
                summary = androidx.compose.ui.res.stringResource(com.windinput.ime.R.string.transfer_page_entry_summary),
                onClick = {
                    runCatching { ctx.startActivity(android.content.Intent(ctx, TransferActivity::class.java)) }
                },
            )
        }
    }
}

/** 打开本应用的系统通知设置 */
private fun openNotificationSettings(ctx: Context) {
    val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(i) }
}

/** 宿主 Activity 每次回到前台时调用 [onResume] */
@Composable
private fun ResumeEffect(ctx: Context, onResume: () -> Unit) {
    var c = ctx
    while (c is ContextWrapper && c !is LifecycleOwner) c = c.baseContext
    val owner = c as? LifecycleOwner ?: return
    val latest by rememberUpdatedState(onResume)
    DisposableEffect(owner) {
        val ob = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) latest() }
        owner.lifecycle.addObserver(ob)
        onDispose { owner.lifecycle.removeObserver(ob) }
    }
}

@Composable
private fun ClipDialogs(ui: SyncUiState) {
    val c = ui.clip
    if (c.introOpen) {
        ConfirmDialog(
            title = ClipSyncModel.HUB_TITLE,
            text = ClipSyncModel.INTRO,
            confirmText = ClipSyncModel.INTRO_CONFIRM,
            onConfirm = { c.confirmIntro() },
            onDismiss = { c.cancelIntro() },
        )
    }
    if (c.advancedOpen) AdvancedDialog(ui, c)
    if (c.hostOpen) HostDialog(c)
    if (c.joinOpen) JoinDialog(ui, c)
    if (c.replaceOpen) {
        ConfirmDialog(
            title = "离开当前互通圈",
            text = ClipSyncModel.REPLACE_WARN,
            confirmText = "加入",
            onConfirm = { c.confirmReplace() },
            onDismiss = { c.replaceOpen = false },
        )
    }
}

@Composable
private fun AdvancedDialog(ui: SyncUiState, c: ClipUi) {
    Dialog(onDismissRequest = { c.closeAdvanced() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text(ClipSyncModel.ADVANCED_TITLE, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Text(ClipSyncModel.NOTIFY, fontWeight = FontWeight.Medium)
                Muted(ClipSyncModel.NOTIFY_DESC)
                for (n in SyncModel.ClipNotify.entries) {
                    Choice(n.label, null, n == c.notifyDraft) { c.notifyDraft = n }
                }
                Spacer(Modifier.height(12.dp))
                TextField(
                    value = c.imageMbDraft,
                    onValueChange = { v -> c.imageMbDraft = v.filter { it in '0'..'9' }.take(2) },
                    label = "${ClipSyncModel.IMAGE_MAX}（1–${SyncModel.CLIP_IMAGE_MAX_MB} MB）",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(8.dp))
                Muted(ClipSyncModel.IMAGE_MAX_HINT)
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = { c.closeAdvanced() })
                    TextButton(text = "保存", enabled = !ui.busy, onClick = { c.saveAdvanced() })
                }
            }
        }
    }
}

@Composable
private fun HostDialog(c: ClipUi) {
    Dialog(onDismissRequest = { c.closeHost() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text("添加设备", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                Muted(ClipSyncModel.HOST_HINT)
                Spacer(Modifier.height(4.dp))
                Muted(ClipSyncModel.HOST_NO_CREDENTIALS)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = ClipSyncModel.spaced(c.hostCode),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(8.dp))
                Muted(if (':' in c.hostLeft) "剩余有效时间 ${c.hostLeft}" else c.hostLeft)
                if (c.hostNote.isNotEmpty()) ErrorLine(c.hostNote)
                Spacer(Modifier.height(16.dp))
                DialogButtons { TextButton(text = "取消", onClick = { c.closeHost() }) }
            }
        }
    }
}

@Composable
private fun JoinDialog(ui: SyncUiState, c: ClipUi) {
    Dialog(onDismissRequest = { c.closeJoin() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text("加入设备", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                if (c.pairing.isEmpty()) {
                    Muted("正在查找开着「添加设备」窗口的设备…请确认两台设备在同一局域网。")
                } else {
                    Muted("选择要加入的设备：")
                    for (dev in c.pairing) {
                        val t = c.title(dev)
                        Choice(t, if (t == dev) null else "设备号 $dev", dev == c.joinDev) { c.pick(dev) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = c.joinCode,
                    onValueChange = { v -> c.joinCode = v.filter { it in '0'..'9' }.take(6) },
                    label = "6 位配对码",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.NumberPassword),
                )
                Spacer(Modifier.height(8.dp))
                ErrorLine(c.joinErr)
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = { c.closeJoin() })
                    TextButton(text = "加入", enabled = !ui.busy, onClick = { c.requestJoin() })
                }
            }
        }
    }
}
