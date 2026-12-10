package com.windinput.ime.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.windinput.ime.R
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 系统分享菜单「发送到（清风）」：把分享来的图片 / 文字经局域网发给选定的一台设备。
 * 开关 any-file 打开时另有一个入口（activity-alias，默认禁用，由 [com.windinput.ime.core.TransferFeature] 启用）收任意文件。
 *
 * 透明壳 + 底部卡片。流程与状态在 [ShareModel]（转屏不重建、不重复发送）；
 * 引擎会话与页面前台成对：onStart 起、onStop 停，onDestroy 兜底再停一次（幂等）。
 */
class ShareToActivity : ComponentActivity() {

    private lateinit var model: ShareModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 被别的窗口盖住时不响应点按，防点击劫持乱选设备
        window.decorView.filterTouchesWhenObscured = true
        model = ViewModelProvider(this)[ShareModel::class.java]
        model.init(intent)
        // 返回键：准备中（读取 / 转码）先取消再关；已交给引擎的发送取消不了，页面关了仍会收尾
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                model.cancelPrepare()
                finish()
            }
        })
        val theme = ThemeController(ColorSchemeMode.System)
        setContent {
            MiuixTheme(controller = theme) {
                ShareScreen(model, onClose = { finish() })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onShown()
    }

    override fun onStop() {
        model.onHidden()
        super.onStop()
    }

    override fun onDestroy() {
        // 只在前台期间起过会话时才收（幂等）
        if (isFinishing) model.onHidden()
        super.onDestroy()
    }
}

@Composable
private fun ShareScreen(model: ShareModel, onClose: () -> Unit) {
    val ui = model.ui
    val sending = ui.phase == ShareModel.Phase.SENDING || ui.phase == ShareModel.Phase.LOADING
    val cancel = { if (ui.cancellable) model.cancelPrepare(); onClose() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = !sending) { onClose() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Card(
            Modifier
                .navigationBarsPadding()
                .padding(12.dp)
                .fillMaxWidth()
                // 吃掉卡片上的点按，免得落到下面的遮罩上关掉页面
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.share_title), style = MiuixTheme.textStyles.title4)
                when (ui.phase) {
                    ShareModel.Phase.PICK -> PickBody(model, onClose)
                    ShareModel.Phase.LOADING, ShareModel.Phase.SENDING -> {
                        Text(ui.message)
                        LinearProgressIndicator(Modifier.fillMaxWidth(), progress = ui.progress)
                        if (ui.transferId != null) {
                            // 文件已交给核心：取消即取消这次传输（对方随之得知），页面留着看结局
                            TextButton(stringResource(R.string.share_cancel_send), onClick = { model.cancelTransfer() }, modifier = Modifier.fillMaxWidth())
                        } else if (ui.cancellable) {
                            TextButton(stringResource(R.string.share_cancel), onClick = cancel, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    ShareModel.Phase.FAILED -> {
                        Text(ui.message, color = MiuixTheme.colorScheme.error)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(stringResource(R.string.share_cancel), onClick = onClose, modifier = Modifier.weight(1f))
                            TextButton(stringResource(R.string.share_retry), onClick = { model.retry() }, modifier = Modifier.weight(1f))
                        }
                    }
                    ShareModel.Phase.SENT -> {
                        Text(ui.message)
                        TextButton(stringResource(R.string.share_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
                        LaunchedEffect(Unit) {
                            delay(ui.autoCloseMs)
                            onClose()
                        }
                    }
                    ShareModel.Phase.REJECTED -> {
                        Text(ui.message, color = MiuixTheme.colorScheme.error)
                        TextButton(stringResource(R.string.share_close), onClick = onClose, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun PickBody(model: ShareModel, onClose: () -> Unit) {
    val ui = model.ui
    Text(ui.message, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    if (ui.peers.isEmpty()) {
        Text(ui.emptyHint.ifEmpty { stringResource(R.string.share_searching) })
    } else {
        if (ui.emptyHint.isNotEmpty()) Text(ui.emptyHint)
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            ui.peers.forEach { p ->
                val state = PeerState.of(p.files, p.compat)
                if (state == PeerState.State.OK) {
                    BasicComponent(title = p.name, onClick = { model.onPeerClick(p) })
                } else {
                    // 不可用：置灰、不可点，旁注原因
                    BasicComponent(
                        title = p.name,
                        summary = PeerState.noteRes(state)?.let { stringResource(it) },
                        modifier = Modifier.alpha(0.4f),
                    )
                }
            }
        }
    }
    TextButton(stringResource(R.string.share_cancel), onClick = onClose, modifier = Modifier.fillMaxWidth())
}
