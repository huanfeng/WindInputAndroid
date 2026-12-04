package com.windinput.ime.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text

/**
 * 「诊断信息」的唯一入口：弹出对话框，按内容范围分两类——
 * - 诊断包：版本、机型、设置数值、最近日志与崩溃记录，**不含输入内容**；
 * - 完整日志：调试级别的完整日志，**含输入内容**。日志级别不够时先引导开启并重启输入法。
 */
@Composable
internal fun DiagnosticsDialog(versionName: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = context.applicationContext as WindInputApp
    var busy by remember { mutableStateOf(false) }
    var confirmFull by remember { mutableStateOf(false) }
    var needVerbose by remember { mutableStateOf(false) }

    fun export(full: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val zip = withContext(Dispatchers.IO) {
                runCatching { if (full) Diagnostics.buildFullZip(context, versionName) else Diagnostics.buildZip(context, versionName) }.getOrNull()
            }
            busy = false
            if (zip != null) Diagnostics.shareZip(context, zip)
            onDismiss()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.padding(horizontal = 20.dp).fillMaxWidth()) {
            Column(Modifier.padding(vertical = 20.dp)) {
                Text("诊断信息", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
                Spacer(Modifier.height(8.dp))
                BasicComponent(
                    title = "诊断包",
                    summary = if (busy) "正在收集…" else "版本、机型与日志，不含输入内容",
                    onClick = { export(false) },
                )
                BasicComponent(
                    title = "完整日志",
                    summary = "含输入内容，仅发给信任的人",
                    onClick = {
                        val level = LogLevel.read(app.dataDirs.engineConfigFile, java.io.File(context.filesDir, "data"))
                        if (LogLevel.verbose(level)) confirmFull = true else needVerbose = true
                    },
                )
            }
        }
    }
    if (confirmFull) {
        ConfirmDialog(
            title = "导出完整日志",
            text = "日志里有你输入的文字，只发给信任的人。导出后建议把日志级别改回「警告」。",
            confirmText = "导出",
            onDismiss = { confirmFull = false },
            onConfirm = { confirmFull = false; export(true) },
        )
    }
    if (needVerbose) {
        ConfirmDialog(
            title = "先开启调试日志",
            text = "当前日志级别不会记录输入内容。开启后需重启输入法（设置页会随之关闭），复现问题后再来导出。",
            confirmText = "开启并重启",
            onDismiss = { needVerbose = false },
            onConfirm = {
                needVerbose = false
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Diagnostics.enableVerboseLog(context) }
                    if (ok) android.os.Process.killProcess(android.os.Process.myPid())
                    else android.widget.Toast.makeText(context, "开启失败，请在 高级 → 调试 里手动调整", android.widget.Toast.LENGTH_LONG).show()
                }
            },
        )
    }
}
