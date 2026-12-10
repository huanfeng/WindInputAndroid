package com.windinput.ime.settings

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.windinput.ime.BuildConfig
import com.windinput.ime.R
import com.windinput.ime.core.ClipGate
import com.windinput.ime.core.ReceiveOpen
import com.windinput.ime.core.SyncHub
import com.windinput.ime.core.TransferBoard
import com.windinput.ime.core.TransferMenu
import com.windinput.ime.core.TransferPolicy
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 互传文件的接收页（开关 any-file）：待确认的（接受 / 拒绝，可执行类加警示）、进行中的（进度、取消）、最近结束的。
 *
 * 通知权限被拒时这是唯一能确认的地方（同步设置里有入口，键盘开着时收到待确认也会直接打开）。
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

@Composable
private fun TransferScreen(version: Int, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var busy by remember { mutableStateOf(setOf<String>()) }
    var hint by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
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
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClose() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Card(
            Modifier
                .navigationBarsPadding()
                .padding(12.dp)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.transfer_page_title), style = MiuixTheme.textStyles.title4)
                if (hint.isNotEmpty()) Text(hint, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                if (items.isEmpty()) {
                    Text(stringResource(R.string.transfer_page_empty))
                } else {
                    Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items.forEach { item ->
                            TransferRow(item, now, item.id in busy, op)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        TransferMenu.OPEN_FOLDER,
                        onClick = { ReceiveOpen.openFolder(ctx) },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        TransferMenu.CLEAR,
                        enabled = TransferMenu.canClear(items),
                        onClick = { confirmClear = true },
                        modifier = Modifier.weight(1f),
                    )
                }
                TextButton(stringResource(R.string.share_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            title = TransferMenu.CLEAR_TITLE,
            text = TransferMenu.CLEAR_TEXT,
            confirmText = TransferMenu.CLEAR,
            onConfirm = {
                confirmClear = false
                SyncHub.clearEndedTransfers()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

@Composable
private fun TransferRow(
    item: TransferBoard.Item,
    now: Long,
    busy: Boolean,
    op: (String, ((String?) -> Unit) -> Unit) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${item.name}（${TransferPolicy.sizeText(item.size)}）")
        val peer = item.peer.ifBlank { stringResource(R.string.transfer_peer_unknown) }
        Text(
            if (item.outgoing) stringResource(R.string.transfer_to, peer) else stringResource(R.string.transfer_from, peer),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        when {
            item.awaitingUser -> {
                if (item.risky) Text(stringResource(R.string.transfer_risky_warning), color = MiuixTheme.colorScheme.error)
                Text(
                    stringResource(R.string.transfer_expires_in, TransferPolicy.secondsLeft(item.expiresAtMs, now)),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        stringResource(R.string.transfer_reject),
                        enabled = !busy,
                        onClick = { op(item.id) { done -> SyncHub.transferReject(item.id, done) } },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        stringResource(R.string.transfer_accept),
                        enabled = !busy,
                        onClick = { op(item.id) { done -> SyncHub.transferAccept(item.id, done) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item.state.live -> {
                if (item.state == TransferBoard.State.ACTIVE) {
                    val pct = TransferPolicy.percent(item.done, item.size)
                    LinearProgressIndicator(Modifier.fillMaxWidth(), progress = pct / 100f)
                    Text("$pct%", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    Text(stringResource(R.string.transfer_waiting_peer), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                TextButton(
                    stringResource(R.string.transfer_cancel),
                    enabled = !busy,
                    onClick = { op(item.id) { done -> SyncHub.transferCancel(item.id, done) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> {
                Text(
                    stateText(ctx, item),
                    color = if (item.state == TransferBoard.State.DONE) MiuixTheme.colorScheme.onSurfaceVariantSummary
                    else MiuixTheme.colorScheme.error,
                )
                if (TransferMenu.canOpenFolder(item)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            TransferMenu.OPEN_ITEM_FOLDER,
                            onClick = { ReceiveOpen.openFolder(ctx) },
                            modifier = Modifier.weight(1f),
                        )
                        if (TransferMenu.canOpenFile(item)) {
                            TextButton(
                                TransferMenu.OPEN_FILE,
                                onClick = { ReceiveOpen.openFile(ctx, android.net.Uri.parse(item.openUri), item.openMime.ifBlank { "*/*" }) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun stateText(ctx: Context, item: TransferBoard.Item): String {
    val s = ctx.getString(
        when (item.state) {
            TransferBoard.State.PENDING -> R.string.transfer_state_pending
            TransferBoard.State.ACTIVE -> R.string.transfer_state_active
            TransferBoard.State.DONE -> R.string.transfer_state_done
            TransferBoard.State.REJECTED -> R.string.transfer_state_rejected
            TransferBoard.State.CANCELLED -> R.string.transfer_state_cancelled
            TransferBoard.State.FAILED -> R.string.transfer_state_failed
        },
    )
    return if (item.reason.isBlank()) s else "$s：${item.reason}"
}

/** 引擎起不来的原因；正常或正在起为空 */
private fun reasonText(ctx: Context, r: ClipGate.ShareReason): String = when (r) {
    ClipGate.ShareReason.NoLan -> ctx.getString(R.string.share_reason_no_lan)
    ClipGate.ShareReason.SyncClipDisabled -> ctx.getString(R.string.share_reason_clip_disabled)
    ClipGate.ShareReason.NoKey -> ctx.getString(R.string.share_reason_no_key)
    ClipGate.ShareReason.NotRunning, ClipGate.ShareReason.Ok -> ""
}
