package com.windinput.ime.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.windinput.ime.settings.SyncKeyModel.Fail
import com.windinput.ime.settings.SyncKeyModel.SpecifyPlan
import com.windinput.ime.settings.SyncModel.Step
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「同步密钥」子页的更换状态：对话框里的输入、错误、等「离开互联圈」确认的密钥。
 * 密钥的显示 / 复制沿用「查看」页（[SyncUiState.exportedKey]），这里只管更换。
 */
internal class KeyUi(private val ui: SyncUiState, private val context: Context) {
    var input by mutableStateOf("")
    var err by mutableStateOf("")
    /** 等「离开互联圈」确认的密钥；非空时弹确认框 */
    var leaveKey by mutableStateOf("")
    /** 「使用其他密钥」对话框开着 */
    var editing by mutableStateOf(false)

    fun dispose() {
        input = ""
        leaveKey = ""
        editing = false
    }

    /** 打开粘贴密钥的对话框 */
    fun open() {
        input = ""
        err = ""
        leaveKey = ""
        editing = true
    }

    /** 生成（只有没密钥时）：本机随机生成，不碰存储 */
    fun generate() {
        if (ui.busy) return
        ui.runSteps(listOf(Step.Command("create_key_local"))) { _, e ->
            if (e != null) ui.say(SyncModel.failureText("生成同步密钥", e).first, true) else ui.reloadKey()
        }
    }

    fun reset() {
        input = ""
        err = ""
        leaveKey = ""
        editing = false
    }

    fun submit() {
        when (val p = SyncKeyModel.planSpecify(ui.status.keyState, input)) {
            is SpecifyPlan.Invalid -> err = p.reason
            // 已锁定：不直调 set_key，带着密钥去重置远端
            is SpecifyPlan.ToReset -> {
                reset()
                ui.openReset(p.key)
            }
            is SpecifyPlan.AskLeave -> {
                err = ""
                leaveKey = p.key
            }
            is SpecifyPlan.Send -> send(p.key, p.confirm)
        }
    }

    fun confirmLeave() {
        val k = leaveKey
        leaveKey = ""
        send(k, confirm = true)
    }

    private fun send(key: String, confirm: Boolean) {
        if (ui.busy) return
        ui.runSteps(listOf(Step.Command("set_key", SyncKeyModel.setKeyArgs(key, confirm)))) { replies, e ->
            if (e == null) {
                reset()
                ui.say(SyncKeyModel.setResultText(replies?.firstOrNull()))
                ui.reloadKey()
                return@runSteps
            }
            when (SyncKeyModel.classify(e)) {
                // 状态已变：本机其实在圈里，补问一次
                Fail.NEED_CONFIRM -> leaveKey = key
                // 状态已变：本机已锁定，转去重置远端
                Fail.LOCKED -> {
                    reset()
                    ui.openReset(key)
                }
                Fail.WEAK, Fail.FORMAT, Fail.OTHER -> err = SyncKeyModel.failText(e)
            }
        }
    }
}

/** 「服务器」卡里的同步密钥条目：整行进「查看与更换」页 */
@Composable
internal fun SyncKeyEntry(ui: SyncUiState) {
    NavRow(SyncKeyModel.TITLE, SyncKeyModel.entryDesc(ui.status.keyState)) { if (!ui.busy) ui.openKeyView() }
}

/** 没配存储时（只用设备互联）单独放一张卡；满足 [SyncKeyModel.visible] 才出现 */
@Composable
internal fun SyncKeyStandalone(ui: SyncUiState) {
    val st = ui.status
    if (!SyncKeyModel.visible(st.enabled, ui.saved.clip.enabled, st.keyState)) return
    Card(modifier = Modifier.fillMaxWidth()) { SyncKeyEntry(ui) }
}

/** 「同步密钥」子页：本机密钥（显示 / 隐藏、复制、圈号）与更换 */
@Composable
internal fun KeyViewFlow(ui: SyncUiState) {
    val k = ui.key
    val st = ui.status
    FlowPage(intro = SyncKeyModel.PAGE_HINT, info = SyncKeyModel.INFO, infoTitle = SyncKeyModel.TITLE) {
        if (st.keyState != SyncModel.KeyState.NONE) {
            SectionTitle(SyncKeyModel.OWN_TITLE)
            Card(modifier = Modifier.fillMaxWidth()) {
                KeyRow(ui.exportedKey)
                BasicComponent(
                    title = SyncKeyModel.COPY_ROW,
                    enabled = ui.exportedKey.isNotEmpty(),
                    onClick = { ui.copyKey(ui.exportedKey) },
                )
                if (st.circle.isNotEmpty()) {
                    BasicComponent(
                        title = SyncKeyModel.CIRCLE_ROW,
                        endActions = { Text(text = st.circle, color = MiuixTheme.colorScheme.onSurfaceVariantActions) },
                    )
                }
            }
            Text(
                text = SyncKeyModel.SAVE_NOTE,
                modifier = Modifier.padding(horizontal = 16.dp),
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        SectionTitle(SyncKeyModel.CHANGE_TITLE)
        Card(modifier = Modifier.fillMaxWidth()) {
            for (row in SyncKeyModel.changeRows(st.keyState)) {
                when (row) {
                    SyncKeyModel.ChangeRow.GENERATE -> BasicComponent(
                        title = SyncKeyModel.GENERATE_ROW,
                        summary = SyncKeyModel.GENERATE_DESC,
                        enabled = !ui.busy,
                        onClick = { k.generate() },
                    )
                    SyncKeyModel.ChangeRow.SPECIFY -> BasicComponent(
                        title = if (st.keyState == SyncModel.KeyState.NONE) SyncKeyModel.USE_EXISTING else SyncKeyModel.USE_OTHER,
                        enabled = !ui.busy,
                        onClick = { k.open() },
                    )
                    SyncKeyModel.ChangeRow.RESET -> NavRow(SyncKeyModel.RESET_ROW, SyncKeyModel.RESET_ROW_DESC) {
                        if (!ui.busy) ui.openReset()
                    }
                }
            }
        }
        BusyNote(ui)
        MessageLine(ui)
    }
    if (k.editing && k.leaveKey.isEmpty()) {
        SpecifyDialog(ui, if (st.keyState == SyncModel.KeyState.NONE) SyncKeyModel.USE_EXISTING else SyncKeyModel.USE_OTHER)
    }
    if (k.leaveKey.isNotEmpty()) {
        ConfirmDialog(
            title = SyncKeyModel.LEAVE_CIRCLE_TITLE,
            text = SyncKeyModel.LEAVE_CIRCLE_TEXT,
            confirmText = SyncKeyModel.CHANGE_BTN,
            danger = true,
            onConfirm = { k.confirmLeave() },
            onDismiss = { k.leaveKey = "" },
        )
    }
}

/** 「同步密钥」一行：副标题是打码的密钥，行尾眼睛切换；显示时为等宽、4 位一组的完整密钥 */
@Composable
internal fun KeyRow(key: String) {
    var shown by remember(key) { mutableStateOf(false) }
    BasicComponent(
        endActions = {
            if (key.isNotEmpty()) {
                IconButton(onClick = { shown = !shown }) {
                    Icon(
                        imageVector = if (shown) MiuixIcons.Hide else MiuixIcons.Show,
                        contentDescription = if (shown) "隐藏同步密钥" else "显示同步密钥",
                        tint = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    )
                }
            }
        },
    ) {
        Text(
            text = SyncKeyModel.TITLE,
            style = MiuixTheme.textStyles.headline1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = when {
                key.isEmpty() -> SyncKeyModel.LOADING
                shown -> SyncKeyModel.grouped(key)
                else -> SyncKeyModel.mask(key)
            },
            style = MiuixTheme.textStyles.body2,
            fontFamily = if (shown && key.isNotEmpty()) FontFamily.Monospace else null,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 粘贴另一把密钥：校验错误显示在框内，确定即更换（在互通圈里先问一次） */
@Composable
private fun SpecifyDialog(ui: SyncUiState, title: String) {
    val k = ui.key
    Dialog(onDismissRequest = { k.reset() }) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title.removeSuffix("…"), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(SyncKeyModel.DIALOG_HINT, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                KeyInput(k.input) {
                    k.input = it
                    k.err = ""
                }
                ErrorLine(k.err)
                DialogButtons {
                    TextButton(text = "取消", onClick = { k.reset() })
                    TextButton(
                        text = SyncKeyModel.CHANGE_BTN,
                        enabled = !ui.busy && k.input.isNotBlank(),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = { k.submit() },
                    )
                }
            }
        }
    }
}
