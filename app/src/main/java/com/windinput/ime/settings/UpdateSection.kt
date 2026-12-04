package com.windinput.ime.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.UserConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference

/** 「检查更新」行的状态：null = 还没点过（此前不联网） */
private sealed interface UpdateState {
    data object Checking : UpdateState
    data class Done(val result: UpdateCheck.Result) : UpdateState
}

/** 关于 → 检查更新：手动检查、打开设置时自动检查、更新通道（同电脑版） */
@Composable
internal fun UpdateSection(versionName: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var update by remember {
        mutableStateOf<UpdateState?>(UpdateAuto.found?.let { UpdateState.Done(UpdateCheck.Result.Available(it)) })
    }
    val config = remember(context) { UserConfig((context.applicationContext as WindInputApp).dataDirs.keyboardConfigFile) }
    var autoCheck by remember { mutableStateOf(config.getBoolean(UpdateAuto.AUTO_KEY, false)) }
    var channel by remember { mutableStateOf(UpdateAuto.channel(config, versionName)) }
    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(
            "检查更新",
            when (val u = update) {
                null -> "查询官网上的最新版本"
                UpdateState.Checking -> "正在检查…"
                is UpdateState.Done -> when (val r = u.result) {
                    is UpdateCheck.Result.UpToDate -> "已是最新版本（${r.latest}）"
                    is UpdateCheck.Result.Available ->
                        "发现新版本 ${r.latest.version}" + (if (r.latest.isBeta) "（测试版）" else "") +
                            (if (r.latest.size > 0) "（${r.latest.size / 1048576} MB）" else "") + "，点击下载"
                    is UpdateCheck.Result.Failed -> "检查失败：${r.reason}"
                }
            },
            icon = SettingsIcons.website,
        ) {
            val done = (update as? UpdateState.Done)?.result
            if (done is UpdateCheck.Result.Available) {
                Diagnostics.openUrl(context, done.latest.apkUrl)
                return@NavRow
            }
            if (update == UpdateState.Checking) return@NavRow
            update = UpdateState.Checking
            scope.launch {
                val r = withContext(Dispatchers.IO) { UpdateCheck.check(versionName, channel == UpdateAuto.CHANNEL_BETA) }
                update = UpdateState.Done(r)
            }
        }
        WithTitleInfo(
            "自动检查更新",
            "打开设置页时联网查一次官网，24 小时内最多一次，发现新版本在首页提示。默认关闭；没打开时只有点「检查更新」才联网。",
        ) {
            SwitchPreference(
                checked = autoCheck,
                onCheckedChange = {
                    autoCheck = it
                    config.put(UpdateAuto.AUTO_KEY, it)
                },
                title = "自动检查更新",
            )
        }
        WithTitleInfo(
            "更新通道",
            "测试版先于正式版发布，可能不稳定。从测试版改回正式版不会降级，要等下一个正式版。",
        ) {
            WindowDropdownPreference(
                items = UpdateAuto.CHANNEL_LABELS,
                selectedIndex = if (channel == UpdateAuto.CHANNEL_BETA) 1 else 0,
                title = "更新通道",
                onSelectedIndexChange = { i ->
                    channel = if (i == 1) UpdateAuto.CHANNEL_BETA else UpdateAuto.CHANNEL_STABLE
                    config.put(UpdateAuto.CHANNEL_KEY, channel)
                    update = null
                    UpdateAuto.found = null
                },
            )
        }
    }
}
