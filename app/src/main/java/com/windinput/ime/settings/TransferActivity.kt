package com.windinput.ime.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.windinput.ime.BuildConfig
import com.windinput.ime.R
import com.windinput.ime.core.ClipGate
import com.windinput.ime.core.ReceiveOpen
import com.windinput.ime.core.SyncHub
import com.windinput.ime.core.TransferBoard
import com.windinput.ime.core.TransferMenu
import com.windinput.ime.core.TransferPolicy
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.File
import top.yukonga.miuix.kmp.icon.extended.Folder
import top.yukonga.miuix.kmp.icon.extended.Image
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Music
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 互传文件的接收页（开关 any-file）：待确认的（接受 / 拒绝，可执行类加警示）、进行中的（进度、取消）、最近结束的。
 *
 * 从通知、键盘进来时是底部弹层；设置里的「互传记录」子页（[TransferFlow]）用同一份内容。
 * 开着期间（前台）持有一路引擎会话，关掉即释放；列表在 [SyncHub.board]，主线程读。
 */
class TransferActivity : ComponentActivity() {

    private var version by mutableIntStateOf(0)
    private val observer: () -> Unit = { version++ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.ANY_FILE) {
            finish()
            return
        }
        window.decorView.filterTouchesWhenObscured = true
        val theme = ThemeController(ColorSchemeMode.System)
        setContent {
            MiuixTheme(controller = theme) {
                TransferScreen(version, onClose = { finish() })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!BuildConfig.ANY_FILE) return
        SyncHub.observeTransfers(observer)
        SyncHub.transferPageOpen(this)
        version++
    }

    override fun onStop() {
        if (BuildConfig.ANY_FILE) {
            SyncHub.unobserveTransfers(observer)
            SyncHub.transferPageClosed()
        }
        super.onStop()
    }

    companion object {
        /** 从通知点进来时那份传输的 id（目前只作记号，列表本就按新到旧） */
        const val EXTRA_ID = "transfer_id"
    }
}

/** 从通知、键盘进来的底部弹层：内容同设置里的「互传记录」子页（[TransferContent]） */
@Composable
private fun TransferScreen(version: Int, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClose() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 弹层底色同设置页，里面的卡片与设置子页一模一样
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(12.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surface)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.transfer_page_title),
                modifier = Modifier.padding(horizontal = 4.dp),
                style = MiuixTheme.textStyles.title4,
            )
            TransferContent(version, listMaxHeight = 420.dp)
            TextButton(stringResource(R.string.share_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * 设置里的「互传记录」子页：与 [TransferActivity] 一样，宿主在前台期间持有接收页会话、监听列表变化，
 * 退到后台或离开子页即释放。
 */
@Composable
internal fun TransferFlow() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val observer: () -> Unit = remember { { version++ } }
    val held = remember { booleanArrayOf(false) }
    fun release() {
        if (!held[0]) return
        held[0] = false
        SyncHub.unobserveTransfers(observer)
        SyncHub.transferPageClosed()
    }
    LifecycleEvents(ctx) { e ->
        when (e) {
            Lifecycle.Event.ON_START -> if (!held[0]) {
                held[0] = true
                SyncHub.observeTransfers(observer)
                SyncHub.transferPageOpen(ctx)
                version++
            }
            Lifecycle.Event.ON_STOP -> release()
            else -> {}
        }
    }
    DisposableEffect(Unit) { onDispose { release() } }
    FlowPage { TransferContent(version) }
}

/**
 * 互传记录的内容：顶部「打开接收文件夹」（引擎没起时附一行原因）、按「待接收 / 传输中 / 最近」分组的列表、
 * 页底「清空记录…」。[listMaxHeight] 非空时整块在这个高度内单独滚动（弹层用），子页里随页面滚动。
 */
@Composable
internal fun TransferContent(version: Int, listMaxHeight: Dp? = null) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    var hint by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<TransferBoard.Item?>(null) }
    // 倒计时每秒走一次；每 5 秒看一次引擎为什么没起
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            now = System.currentTimeMillis()
            if (tick++ % 5 == 0) SyncHub.shareStatus(ctx) { r -> hint = reasonText(ctx, r) }
            delay(1000)
        }
    }
    @Suppress("UNUSED_EXPRESSION")
    version
    val items = SyncHub.board.items()
    val op: (String, ((String?) -> Unit) -> Unit) -> Unit = { id, run ->
        busy = busy + id
        run { err ->
            busy = busy - id
            if (err != null) Toast.makeText(ctx, ctx.getString(R.string.transfer_op_failed, err), Toast.LENGTH_LONG).show()
        }
    }
    val scroll = if (listMaxHeight != null) Modifier.heightIn(max = listMaxHeight).verticalScroll(rememberScrollState()) else Modifier
    Column(scroll, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            if (hint.isNotEmpty()) {
                BasicComponent(
                    summary = hint,
                    startAction = { RowIconTint(MiuixIcons.Info, MiuixTheme.colorScheme.onSurfaceVariantSummary) },
                )
            }
            NavRow(TransferMenu.OPEN_FOLDER, null, icon = MiuixIcons.Folder) { ReceiveOpen.openFolder(ctx) }
        }
        if (items.isEmpty()) {
            Text(
                TransferMenu.EMPTY,
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        for ((group, list) in TransferMenu.groups(items)) {
            Column {
                SectionTitle(group.title)
                Card(Modifier.fillMaxWidth()) {
                    list.forEach { item ->
                        TransferRow(item, now, item.id in busy, op) { menuFor = item }
                    }
                }
            }
        }
        if (TransferMenu.canClear(items)) {
            Card(Modifier.fillMaxWidth()) {
                DangerRow(TransferMenu.CLEAR_ROW, null) { confirmClear = true }
            }
        }
    }
    menuFor?.let { item ->
        ActionListDialog(
            title = item.name,
            items = TransferMenu.actions(item).map { a -> a.label to { runAction(ctx, item, a) } },
            onDismiss = { menuFor = null },
        )
    }
    if (confirmClear) {
        ConfirmDialog(
            title = TransferMenu.CLEAR_TITLE,
            text = TransferMenu.CLEAR_TEXT,
            confirmText = TransferMenu.CLEAR,
            danger = true,
            onConfirm = {
                confirmClear = false
                SyncHub.clearEndedTransfers()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/**
 * 一条记录：文件类型图标、文件名、「来自 / 发给 X · 大小 · 状态」。
 * 待接收的在下面一排「拒绝」「接受」；传输中的下面一条进度、行尾「取消」；已结束的点整行出操作菜单。
 */
@Composable
private fun TransferRow(
    item: TransferBoard.Item,
    now: Long,
    busy: Boolean,
    op: (String, ((String?) -> Unit) -> Unit) -> Unit,
    onMenu: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val peer = item.peer.ifBlank { stringResource(R.string.transfer_peer_unknown) }
    val ended = !item.state.live
    val failed = ended && item.state != TransferBoard.State.DONE
    BasicComponent(
        title = item.name,
        summary = TransferMenu.subtitle(item, now, peer) { stateLabel(ctx, it) },
        summaryColor = if (failed) {
            BasicComponentDefaults.summaryColor(color = MiuixTheme.colorScheme.error)
        } else {
            BasicComponentDefaults.summaryColor()
        },
        startAction = { RowIconTint(fileIcon(item.name), MiuixTheme.colorScheme.onBackground) },
        endActions = {
            if (item.state.live && !item.awaitingUser) {
                MiniButton(stringResource(R.string.transfer_cancel), enabled = !busy) {
                    op(item.id) { done -> SyncHub.transferCancel(item.id, done) }
                }
            }
        },
        bottomAction = when {
            item.awaitingUser -> {
                {
                    Column(Modifier.fillMaxWidth().padding(start = ROW_TEXT_INSET, top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (item.risky) {
                            Text(
                                stringResource(R.string.transfer_risky_warning),
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.error,
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            MiniButton(stringResource(R.string.transfer_reject), enabled = !busy) {
                                op(item.id) { done -> SyncHub.transferReject(item.id, done) }
                            }
                            MiniButton(stringResource(R.string.transfer_accept), enabled = !busy, primary = true) {
                                op(item.id) { done -> SyncHub.transferAccept(item.id, done) }
                            }
                        }
                    }
                }
            }
            item.state == TransferBoard.State.ACTIVE -> {
                {
                    LinearProgressIndicator(
                        progress = TransferPolicy.percent(item.done, item.size) / 100f,
                        modifier = Modifier.fillMaxWidth().padding(start = ROW_TEXT_INSET, top = 8.dp),
                    )
                }
            }
            else -> null
        },
        onClick = if (ended && TransferMenu.actions(item).isNotEmpty()) onMenu else null,
    )
}

/** 行下方的进度、警示与按钮与文字对齐：行首图标 24dp + 间距 14dp */
private val ROW_TEXT_INSET = 38.dp

@Composable
private fun RowIconTint(icon: ImageVector, tint: Color) {
    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.padding(end = 14.dp).size(24.dp), tint = tint)
}

private fun fileIcon(name: String): ImageVector = when (TransferMenu.kindOf(name)) {
    TransferMenu.Kind.IMAGE -> MiuixIcons.Image
    TransferMenu.Kind.AUDIO -> MiuixIcons.Music
    TransferMenu.Kind.VIDEO -> MiuixIcons.Play
    TransferMenu.Kind.DOC -> MiuixIcons.Notes
    TransferMenu.Kind.OTHER -> MiuixIcons.File
}

private fun runAction(ctx: Context, item: TransferBoard.Item, a: TransferMenu.Action) {
    when (a) {
        TransferMenu.Action.OPEN_FILE ->
            ReceiveOpen.openFile(ctx, android.net.Uri.parse(item.openUri), item.openMime.ifBlank { "*/*" })
        TransferMenu.Action.OPEN_FOLDER -> ReceiveOpen.openFolder(ctx)
        TransferMenu.Action.COPY_NAME -> {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("file-name", item.name))
            Toast.makeText(ctx, TransferMenu.NAME_COPIED, Toast.LENGTH_SHORT).show()
        }
    }
}

private fun stateLabel(ctx: Context, state: TransferBoard.State): String = ctx.getString(
    when (state) {
        TransferBoard.State.PENDING -> R.string.transfer_state_pending
        TransferBoard.State.ACTIVE -> R.string.transfer_state_active
        TransferBoard.State.DONE -> R.string.transfer_state_done
        TransferBoard.State.REJECTED -> R.string.transfer_state_rejected
        TransferBoard.State.CANCELLED -> R.string.transfer_state_cancelled
        TransferBoard.State.FAILED -> R.string.transfer_state_failed
    },
)

/** 引擎起不来的原因；正常或正在起为空 */
private fun reasonText(ctx: Context, r: ClipGate.ShareReason): String = when (r) {
    ClipGate.ShareReason.NoLan -> ctx.getString(R.string.share_reason_no_lan)
    ClipGate.ShareReason.SyncClipDisabled -> ctx.getString(R.string.share_reason_clip_disabled)
    ClipGate.ShareReason.NoKey -> ctx.getString(R.string.share_reason_no_key)
    ClipGate.ShareReason.NotRunning, ClipGate.ShareReason.Ok -> ""
}
