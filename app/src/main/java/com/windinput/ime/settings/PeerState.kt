package com.windinput.ime.settings

import androidx.annotation.StringRes
import com.windinput.ime.R
import uniffi.wind_android.ShareResult

/** 同圈设备能不能用来「发送到」、旁注什么；以及发送结果对应的提示。纯函数，便于单测。 */
object PeerState {
    enum class State { OK, NO_FILES, NEED_UPGRADE }

    /** 版本不兼容优先于没开文件互传（不兼容时对方的 files 本就为 false） */
    fun of(files: Boolean, compat: Boolean): State = when {
        !compat -> State.NEED_UPGRADE
        !files -> State.NO_FILES
        else -> State.OK
    }

    fun usable(files: Boolean, compat: Boolean): Boolean = of(files, compat) == State.OK

    /** 设备名旁的短标注；可用时为 null */
    @StringRes
    fun noteRes(s: State): Int? = when (s) {
        State.OK -> null
        State.NO_FILES -> R.string.share_peer_no_files
        State.NEED_UPGRADE -> R.string.share_peer_upgrade
    }

    /** 在线设备全都不可用时的一句说明；有可用的、或没有设备时为 null（没有设备另有原因提示） */
    @StringRes
    fun allUnusableHintRes(states: List<State>): Int? = when {
        states.isEmpty() || State.OK in states -> null
        states.all { it == State.NEED_UPGRADE } -> R.string.share_all_need_upgrade
        else -> R.string.share_all_no_files
    }

    /** 发送结果对应的提示文案资源；[ShareResult.Ok] 无提示，返回 0。带数字的（过大、过长）由调用方填参数 */
    @StringRes
    fun resultRes(r: ShareResult): Int = when (r) {
        is ShareResult.Ok -> 0
        is ShareResult.NoPeer -> R.string.share_err_no_peer
        is ShareResult.Offline -> R.string.share_err_offline
        is ShareResult.TooLarge -> R.string.share_reject_image_too_large
        is ShareResult.TooLong -> R.string.share_reject_text_too_long
        is ShareResult.Disabled -> R.string.share_err_disabled
        is ShareResult.FilesOff -> R.string.share_err_files_off
        is ShareResult.PeerNoFiles -> R.string.share_err_peer_no_files
        is ShareResult.PeerIncompatible -> R.string.share_err_peer_incompatible
        is ShareResult.NotRunning -> R.string.share_err_not_running
        is ShareResult.Empty -> R.string.share_reject_empty
        is ShareResult.Failed -> R.string.share_err_failed
    }
}
