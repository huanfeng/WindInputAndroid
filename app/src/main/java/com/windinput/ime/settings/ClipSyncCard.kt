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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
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

/** 配对页开着时读附近设备与窗口状态的间隔 */
private const val PAIR_POLL_MS = 1000L

/**
 * 「设备互联」组（设备互联 / 同步剪贴板 / 文件互传三张卡）的界面状态：总开关（首次打开先看说明）、两个子开关、自动写入、
 * 设备配对页（查找附近设备、输码加入）与添加设备页（发码）、换密钥确认。语义同电脑版（wind-setting `pages/sync/clip.rs`），
 * 纯逻辑在 [ClipSyncModel]。
 *
 * 配对相关的子页开着时持有 Wi-Fi 组播锁（[SyncHub.holdMulticast]），离开即放；配对码只在页里，离开即清，不进日志与提示。
 * 起停跟着路由走（[onFlow]），离开同步页、设置页销毁由 [dispose] 收尾。
 */
internal class ClipUi(private val ui: SyncUiState, private val context: Context, private val scope: CoroutineScope) {
    var introOpen by mutableStateOf(false)
    var hostOpen by mutableStateOf(false)
    var hostCode by mutableStateOf("")
    var hostLeft by mutableStateOf("")
    var hostNote by mutableStateOf("")
    /** 发码窗口没开成或已结束的原因（添加设备页里显示） */
    var hostErr by mutableStateOf("")
    /** 设备配对页正在查找附近设备 */
    var searching by mutableStateOf(false)
    /** 进配对页时没有局域网 */
    var noLan by mutableStateOf(false)
    /** 正开着配对窗口的设备号 */
    var pairing by mutableStateOf<List<String>>(emptyList())
    /** 输码框开着（对 [joinDev]） */
    var codeOpen by mutableStateOf(false)
    /** 点选的设备号（列表怎么重排都认它） */
    var joinDev by mutableStateOf("")
    var joinCode by mutableStateOf("")
    var joinErr by mutableStateOf("")
    var replaceOpen by mutableStateOf(false)
    /** 图片上限对话框开着 */
    var imageEditing by mutableStateOf(false)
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

    // ── 更多选项（即时生效） ──

    fun setNotify(n: SyncModel.ClipNotify) {
        if (ui.busy) return
        saveOption(ClipSyncModel.notifyChange(ui.saved.clip, n) ?: return)
    }

    /** 图片上限对话框「确定」：不是数字或没变只关框 */
    fun saveImageMax(input: String) {
        imageEditing = false
        if (ui.busy) return
        saveOption(ClipSyncModel.imageMaxChange(ui.saved.clip, input) ?: return)
    }

    private fun saveOption(c: SyncModel.Clip) {
        ui.runSteps(ClipSyncModel.optionSteps(ui.saved, c)) { _, e ->
            if (e == null) ui.clipSaved(c) else ui.say(SyncModel.failureText("保存设备互联设置", e).first, true)
        }
    }

    // ── 路由 ──

    /** 同步页内的子页切换（设置页经 [SyncHolder.onRoute] 报来）：配对页查找、添加设备页发码 */
    fun onFlow(old: SyncFlow?, new: SyncFlow?) {
        val a = ClipSyncModel.pairActs(old, new)
        // 先开窗再停查找：组播锁不在两者之间放掉又拿
        if (a.openHost) openHost()
        if (a.closeHost) closeHost()
        if (a.search) startSearch() else stopSearch()
    }

    // ── 轮询（只在配对页开着时） ──

    private fun ensurePoll() {
        if (poll?.isActive == true) return
        poll = scope.launch {
            while (isActive && (hostOpen || searching)) {
                val ep = epoch
                ui.quietCommand("clip_peers") { r, _ -> if (r != null) onPeers(ep, ClipSyncModel.parsePeers(r)) }
                delay(PAIR_POLL_MS)
            }
        }
    }

    private fun onPeers(ep: Int, p: ClipSyncModel.Peers) {
        if (searching) {
            pairing = p.pairing
            trackJoinDevice()
        }
        if (ep == epoch) p.window?.let(::applyHostWindow)
    }

    private fun holdLock() = SyncHub.holdMulticast(context, "pair", true)

    private fun releaseLockIfIdle() {
        if (!hostOpen && !searching) SyncHub.holdMulticast(context, "pair", false)
    }

    // ── 添加设备（发码端） ──

    /** 进添加设备页、或页内「重新生成」：开配对窗口；只有移动数据时连不上，说清楚不开 */
    fun openHost() {
        if (hostOpen) return
        hostCode = ""
        hostNote = ""
        if (ui.busy) {
            hostErr = "有操作正在进行，请稍后再试"
            return
        }
        if (!SyncHub.lanAvailable(context)) {
            hostErr = ClipSyncModel.NO_LAN_PAIR
            return
        }
        hostErr = ""
        hostLeft = "正在生成配对码…"
        hostOpen = true
        holdLock()
        // 不随页面作用域取消：等回执期间离开页面，回执到了照样能把窗口关掉
        ui.detachedCommand("pair_open") { r, e ->
            val v = r?.let { runCatching { JSONObject(it) }.getOrNull() }
            val code = v?.optString("code").orEmpty()
            if (e == null && code.isNotEmpty()) {
                if (!hostOpen) {
                    // 等回执期间用户已离开了页面：窗口还开着，收掉
                    ui.detachedCommand("pair_close")
                    return@detachedCommand
                }
                epoch++
                hostCode = code
                hostLeft = ClipSyncModel.countdown(v?.optLong("expires_in", 300) ?: 300)
                hostNote = ""
                ensurePoll()
            } else if (hostOpen) {
                hostOpen = false
                releaseLockIfIdle()
                hostErr = SyncModel.failureText("打开配对窗口", e ?: "没有返回配对码").first
            }
        }
    }

    /** 窗口状态落到添加设备页：还开着就更新倒计时与剩余次数；配对成功回上一页，作废、过期留在页里说明 */
    private fun applyHostWindow(w: ClipSyncModel.Window) {
        if (!hostOpen || hostCode.isEmpty()) return
        if (w.state == WinState.OPEN) {
            hostLeft = ClipSyncModel.countdown(w.expiresIn)
            hostNote = ClipSyncModel.attemptsNote(w.attemptsLeft)
            return
        }
        hostOpen = false
        hostCode = ""
        hostNote = ""
        releaseLockIfIdle()
        val text = ClipSyncModel.endToast(w.state)
        if (w.state == WinState.PAIRED) {
            if (ui.flow == SyncFlow.PAIR_HOST) ui.closeFlow()
            text?.let { ui.say(it) }
        } else {
            hostErr = text ?: ClipSyncModel.HOST_CLOSED
        }
    }

    /** 离开添加设备页：关窗口，码不留 */
    private fun closeHost() {
        val wasOpen = hostCode.isNotEmpty()
        hostOpen = false
        hostCode = ""
        hostNote = ""
        hostErr = ""
        releaseLockIfIdle()
        if (wasOpen) ui.detachedCommand("pair_close")
    }

    // ── 附近的设备（输码端） ──

    private fun startSearch() {
        if (searching) return
        pairing = emptyList()
        // 本机不能加入别人时（C 态）页里只有一行说明，不用查找
        if (!ClipSyncModel.canJoin(ui.status.keyState)) return
        noLan = !SyncHub.lanAvailable(context)
        if (noLan) return
        searching = true
        holdLock()
        ensurePoll()
    }

    private fun stopSearch() {
        noLan = false
        closeCode()
        bad = ClipSyncModel.Bad()
        if (!searching) return
        searching = false
        releaseLockIfIdle()
    }

    /** 点了附近的某台设备：弹输码框 */
    fun pick(dev: String) {
        if (!ClipSyncModel.canJoin(ui.status.keyState)) return
        joinDev = dev
        joinCode = ""
        joinErr = ""
        codeOpen = true
    }

    fun closeCode() {
        codeOpen = false
        replaceOpen = false
        joinCode = ""
        joinErr = ""
    }

    /** 每轮列表更新后：错过码的设备从列表消失 = 对方窗口已关 */
    private fun trackJoinDevice() {
        if (ClipSyncModel.vanished(bad, pairing)) {
            bad = ClipSyncModel.Bad()
            if (codeOpen) joinErr = ClipSyncModel.CLOSED_TEXT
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
                closeCode()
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

    /** 离开同步页或设置页销毁：停止查找、关掉发码窗口，放组播锁 */
    fun dispose() {
        introOpen = false
        imageEditing = false
        closeHost()
        stopSearch()
    }
}

// ───────────────────────────── 界面 ─────────────────────────────

/**
 * 设备互联组：「设备互联」卡常显，「同步剪贴板」「文件互传」两张卡只在总开关开着时出现。
 * 不需要存储，未配置同步时也显示。配对、更多选项、互传记录都是子页（[SyncFlow]）。
 */
@Composable
internal fun ClipSyncCard(ui: SyncUiState) {
    HubCard(ui)
    if (ui.saved.clip.enabled) {
        TextCard(ui)
        if (com.windinput.ime.BuildConfig.ANY_FILE) FilesCard(ui)
    }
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
            WithTitleInfo(ClipSyncModel.PAIR, ClipSyncModel.pairInfo(state)) {
                NavRow(ClipSyncModel.PAIR, ClipSyncModel.pairDesc(state)) { ui.openSub(SyncFlow.PAIR) }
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
            NavRow(SyncFlow.CLIP_OPTIONS.title, ClipSyncModel.ADVANCED_DESC) { ui.openSub(SyncFlow.CLIP_OPTIONS) }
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
    LifecycleEvents(ctx) { if (it == Lifecycle.Event.ON_RESUME) tick++ }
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
        if (clip.files) {
            // 通知被关时整行去系统通知设置
            if (!notifyOk) {
                NavRow(ClipSyncModel.FILES_NOTIFY_OFF, ClipSyncModel.FILES_NOTIFY_OFF_DESC, highlight = true) {
                    openNotificationSettings(ctx)
                }
            }
            c.receiveOpen?.let { openMode ->
                WithTitleInfo(ClipSyncModel.RECEIVE_OPEN, ClipSyncModel.RECEIVE_OPEN_INFO) {
                    top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
                        items = ReceiveOpen.LABELS,
                        selectedIndex = if (openMode == ReceiveOpen.MODE_FILE) 1 else 0,
                        title = ClipSyncModel.RECEIVE_OPEN,
                        onSelectedIndexChange = { i ->
                            c.chooseReceiveOpen(if (i == 1) ReceiveOpen.MODE_FILE else ReceiveOpen.MODE_DIR)
                        },
                    )
                }
            }
            NavRow(SyncFlow.TRANSFER.title, ClipSyncModel.TRANSFER_DESC) { ui.openSub(SyncFlow.TRANSFER) }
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

/** 宿主 Activity 的生命周期事件交给 [onEvent]（加观察者时会补发到当前状态为止的事件） */
@Composable
internal fun LifecycleEvents(ctx: Context, onEvent: (Lifecycle.Event) -> Unit) {
    var c = ctx
    while (c is ContextWrapper && c !is LifecycleOwner) c = c.baseContext
    val owner = c as? LifecycleOwner ?: return
    val latest by rememberUpdatedState(onEvent)
    DisposableEffect(owner) {
        val ob = LifecycleEventObserver { _, e -> latest(e) }
        owner.lifecycle.addObserver(ob)
        onDispose { owner.lifecycle.removeObserver(ob) }
    }
}

// ───────────────────────────── 子页 ─────────────────────────────

/** 「更多选项」子页：收到时提示（下拉）、单张图片上限（点开输入），都即时生效 */
@Composable
internal fun ClipOptionsFlow(ui: SyncUiState) {
    val c = ui.clip
    val clip = ui.saved.clip
    val notifies = SyncModel.ClipNotify.entries
    Card(modifier = Modifier.fillMaxWidth()) {
        top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
            items = notifies.map { it.label },
            selectedIndex = notifies.indexOf(clip.notify),
            title = ClipSyncModel.NOTIFY,
            summary = ClipSyncModel.NOTIFY_DESC,
            enabled = !ui.busy,
            onSelectedIndexChange = { i -> c.setNotify(notifies[i]) },
        )
        WithTitleInfo(ClipSyncModel.IMAGE_MAX, ClipSyncModel.IMAGE_MAX_HINT) {
            ValueRow(ClipSyncModel.IMAGE_MAX, "${clip.imageMaxMb} MB", enabled = !ui.busy) { c.imageEditing = true }
        }
    }
    MessageLine(ui)
    if (c.imageEditing) ImageMaxDialog(ui, c)
}

/** 单张图片上限：样式同同步间隔对话框，一个数字框 + 范围 */
@Composable
private fun ImageMaxDialog(ui: SyncUiState, c: ClipUi) {
    var text by remember { mutableStateOf(ui.saved.clip.imageMaxMb.toString()) }
    val dismiss = { c.imageEditing = false }
    Dialog(onDismissRequest = dismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text(ClipSyncModel.IMAGE_MAX, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(12.dp))
                TextField(
                    value = text,
                    onValueChange = { v -> text = v.filter { it in '0'..'9' }.take(2) },
                    label = "MB（1–${SyncModel.CLIP_IMAGE_MAX_MB}）",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = dismiss)
                    TextButton(text = "确定", enabled = !ui.busy, onClick = { c.saveImageMax(text) })
                }
            }
        }
    }
}

/**
 * 「设备配对」子页（参照系统蓝牙的「配对新设备」）：「添加设备」进发码页；「附近的设备」列出正开着配对窗口的设备，
 * 点一台输码加入。进页即查找、离开即停（[ClipUi.onFlow]）。
 */
@Composable
internal fun PairFlow(ui: SyncUiState) {
    val c = ui.clip
    val state = ui.status.keyState
    // 顶部一行说明，ⓘ 里讲怎么配
    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = ClipSyncModel.PAIR_LEAD,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        InfoButton(ClipSyncModel.PAIR, ClipSyncModel.PAIR_LEAD_INFO)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(SyncFlow.PAIR_HOST.title, ClipSyncModel.ADD_DEVICE_DESC) { ui.openSub(SyncFlow.PAIR_HOST) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(ClipSyncModel.NEARBY)
        if (c.searching) CircularProgressIndicator(size = 14.dp, strokeWidth = 2.dp)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        when (ClipSyncModel.nearbyView(state, c.noLan, c.pairing.size)) {
            ClipSyncModel.NearbyView.LOCKED -> WithTitleInfo(ClipSyncModel.JOIN_LOCKED_TITLE, ClipSyncModel.pairInfo(state)) {
                BasicComponent(title = ClipSyncModel.JOIN_LOCKED_TITLE, summary = ClipSyncModel.JOIN_LOCKED_SHORT)
            }
            ClipSyncModel.NearbyView.NO_LAN -> Body { Muted(ClipSyncModel.NO_LAN_PAIR) }
            ClipSyncModel.NearbyView.EMPTY -> Body { Muted(ClipSyncModel.NEARBY_EMPTY) }
            ClipSyncModel.NearbyView.LIST -> for (dev in c.pairing) {
                val t = c.title(dev)
                BasicComponent(
                    title = t,
                    summary = if (t == dev) null else "设备号 $dev",
                    enabled = !ui.busy,
                    onClick = { c.pick(dev) },
                )
            }
        }
    }
    MessageLine(ui)
    if (c.codeOpen) JoinCodeDialog(ui, c)
    if (c.replaceOpen) {
        ConfirmDialog(
            title = "离开当前互通圈",
            text = ClipSyncModel.REPLACE_WARN,
            confirmText = "加入",
            danger = true,
            onConfirm = { c.confirmReplace() },
            onDismiss = { c.replaceOpen = false },
        )
    }
}

@Composable
private fun CodeBox(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** 「添加设备」子页：进页即开配对窗口、离开即关（[ClipUi.onFlow]），不另设「取消」 */
@Composable
internal fun PairHostFlow(ui: SyncUiState) {
    val c = ui.clip
    val retry = if (c.hostOpen) null else PageAction(ClipSyncModel.HOST_RETRY, enabled = !ui.busy) { c.openHost() }
    FlowPage(primary = retry) { PairHostBody(c) }
}

@Composable
private fun PairHostBody(c: ClipUi) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Body {
            Muted(ClipSyncModel.HOST_HINT)
            if (c.hostOpen) {
                CodeBox {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = ClipSyncModel.spaced(c.hostCode),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 4.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Muted(if (':' in c.hostLeft) "剩余 ${c.hostLeft}" else c.hostLeft)
                    }
                }
                ErrorLine(c.hostNote)
            } else {
                ErrorLine(c.hostErr.ifEmpty { ClipSyncModel.HOST_CLOSED })
            }
            Muted(ClipSyncModel.HOST_NO_CREDENTIALS)
        }
    }
}

/** 点了附近的某台设备：只输 6 位码 */
@Composable
private fun JoinCodeDialog(ui: SyncUiState, c: ClipUi) {
    Dialog(onDismissRequest = { c.closeCode() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) {
                Text("加入「${c.title(c.joinDev)}」", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Muted("输入对方显示的 6 位数字")
                Spacer(Modifier.height(12.dp))
                CodeBox {
                    BasicTextField(
                        value = c.joinCode,
                        onValueChange = { v -> c.joinCode = v.filter { it in '0'..'9' }.take(6) },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 6.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.NumberPassword),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (c.joinCode.isEmpty()) {
                                    Text(
                                        "000000",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 36.sp,
                                        letterSpacing = 6.sp,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.35f),
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
                if (c.joinErr.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    ErrorLine(c.joinErr)
                }
                Spacer(Modifier.height(16.dp))
                DialogButtons {
                    TextButton(text = "取消", onClick = { c.closeCode() })
                    TextButton(text = "加入", enabled = !ui.busy && ClipSyncModel.codeOk(c.joinCode), onClick = { c.requestJoin() })
                }
            }
        }
    }
}
