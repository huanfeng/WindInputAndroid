package com.windinput.ime.settings

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.windinput.ime.settings.SyncKeyModel.Fail
import com.windinput.ime.settings.SyncKeyModel.SpecifyPlan
import com.windinput.ime.settings.SyncModel.Step
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「同步密钥」子页的更换状态：输入框、错误、等「离开互联圈」确认的密钥。
 * 密钥的显示 / 复制沿用「查看」页（[SyncUiState.exportedKey]），这里只管更换。
 */
internal class KeyUi(private val ui: SyncUiState, private val context: Context) {
    var input by mutableStateOf("")
    var err by mutableStateOf("")
    /** 等「离开互联圈」确认的密钥；非空时弹确认框 */
    var leaveKey by mutableStateOf("")

    fun dispose() {
        input = ""
        leaveKey = ""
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

/** 「服务器」卡里的同步密钥条目：一行，按钮进「查看与更换」页 */
@Composable
internal fun SyncKeyEntry(ui: SyncUiState) {
    val st = ui.status
    InfoRow(SyncKeyModel.TITLE, SyncKeyModel.entryDesc(st.keyState)) {
        MiniButton(SyncKeyModel.VIEW_BTN, enabled = !ui.busy) { ui.openKeyView() }
    }
}

/** 没配存储时（只用设备互联）单独放一张卡；满足 [SyncKeyModel.visible] 才出现 */
@Composable
internal fun SyncKeyStandalone(ui: SyncUiState) {
    val st = ui.status
    if (!SyncKeyModel.visible(st.enabled, ui.saved.clip.enabled, st.keyState)) return
    Card(modifier = Modifier.fillMaxWidth()) { SyncKeyEntry(ui) }
}

/** 「同步密钥」子页：查看（显示 / 隐藏、复制）与更换 */
@Composable
internal fun KeyViewFlow(ui: SyncUiState) {
    val k = ui.key
    val st = ui.status
    val a = SyncKeyModel.actions(st.keyState)
    Card(modifier = Modifier.fillMaxWidth()) {
        Body {
            Muted(SyncKeyModel.PAGE_HINT)
            if (st.keyState == SyncModel.KeyState.NONE) {
                Muted(SyncKeyModel.NONE_DESC)
            } else {
                Muted(SyncKeyModel.summaryLine(st.keyState, st.circle))
                if (ui.exportedKey.isEmpty()) Muted("正在读取…") else MaskedKeyBox(ui, ui.exportedKey)
                Text(text = SyncKeyModel.SAVE_WARN, color = MiuixTheme.colorScheme.error)
            }
        }
    }
    SectionTitle(SyncKeyModel.CHANGE_TITLE)
    Card(modifier = Modifier.fillMaxWidth()) {
        Body {
            Muted(SyncKeyModel.DIALOG_HINT)
            if (a.specifyViaReset) Muted(SyncKeyModel.LOCKED_NOTE)
            KeyInput(k.input) {
                k.input = it
                k.err = ""
            }
            ErrorLine(k.err)
        }
    }
    Buttons {
        if (st.keyState == SyncModel.KeyState.NONE) {
            Btn(SyncKeyModel.GENERATE, Modifier.weight(1f), enabled = !ui.busy) { k.generate() }
        }
        Btn(
            if (a.specifyViaReset) SyncKeyModel.LOCKED_GO else SyncKeyModel.CHANGE_BTN,
            Modifier.weight(1f),
            enabled = !ui.busy && k.input.isNotBlank(),
        ) { k.submit() }
    }
    BusyNote(ui)
    MessageLine(ui)
    if (k.leaveKey.isNotEmpty()) {
        ConfirmDialog(
            title = SyncKeyModel.LEAVE_CIRCLE_TITLE,
            text = SyncKeyModel.LEAVE_CIRCLE_TEXT,
            confirmText = "更换",
            onConfirm = { k.confirmLeave() },
            onDismiss = { k.leaveKey = "" },
        )
    }
}
