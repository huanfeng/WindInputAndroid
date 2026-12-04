package com.windinput.ime.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.windinput.ime.core.UserConfig

/**
 * 更新检查的偏好与「打开设置时自动检查」。
 *
 * 照电脑版设置程序：自动检查 + 更新通道（正式版 / 测试版）。与电脑版不同的一点：手机上默认**不**自动联网
 * （「只在用户点了才联网」是隐私页的承诺），用户在关于页自己打开「打开设置时自动检查更新」就是明示同意。
 * 打开后也只在打开设置页时查，且 24 小时内最多一次；失败也记时间，免得没网时每次打开都等超时。
 */
internal object UpdateAuto {
    const val AUTO_KEY = "ui.android.update_auto_check"
    const val CHANNEL_KEY = "ui.android.update_channel"
    const val LAST_CHECK_KEY = "ui.android.update_last_check"

    const val CHANNEL_STABLE = "stable"
    const val CHANNEL_BETA = "beta"
    val CHANNEL_LABELS = listOf("正式版", "测试版")

    private const val MIN_INTERVAL_SECS = 24 * 60 * 60L

    /** 自动检查发现的新版本（关于页与首页摘要读它）；null = 没发现 / 没查过 */
    var found by mutableStateOf<UpdateCheck.Latest?>(null)

    /** 通道：没选过时，装的本来就是测试构建（版本号带 -）默认走测试版，否则正式版 */
    fun channel(config: UserConfig, versionName: String): String =
        config.getString(CHANNEL_KEY, if ('-' in versionName) CHANNEL_BETA else CHANNEL_STABLE)
            .takeIf { it == CHANNEL_BETA } ?: CHANNEL_STABLE

    fun includeBeta(config: UserConfig, versionName: String) = channel(config, versionName) == CHANNEL_BETA

    /** 是否到了该自动检查的时候：开了、距上次满 24 小时；时钟回拨（now < last）也放行，免得永远卡死 */
    fun due(auto: Boolean, lastCheckSecs: Long, nowSecs: Long): Boolean =
        auto && (nowSecs - lastCheckSecs >= MIN_INTERVAL_SECS || nowSecs < lastCheckSecs)

    /** 阻塞调用，放在 IO 线程。到点才查；查完（成败都）记时间，发现新版本写进 [found] */
    fun runIfDue(config: UserConfig, versionName: String, nowSecs: Long = System.currentTimeMillis() / 1000) {
        val last = (config.readAll()[LAST_CHECK_KEY] as? Long) ?: 0L
        if (!due(config.getBoolean(AUTO_KEY, false), last, nowSecs)) return
        config.put(LAST_CHECK_KEY, nowSecs)
        found = (UpdateCheck.check(versionName, includeBeta(config, versionName)) as? UpdateCheck.Result.Available)?.latest
    }
}
