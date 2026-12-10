package com.windinput.ime.core

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.windinput.ime.BuildConfig

/**
 * 互传任意文件的开发期开关（gradle 属性 `anyFile` → [BuildConfig.ANY_FILE]，默认关；核心另用 `ANY_FILE=1 scripts/build-rust.sh`）。
 *
 * 清单里收任意文件的分享入口（activity-alias）默认禁用，开关开且「设备互联」「文件互传」都开着时在这里启用；否则复位成清单默认（禁用），
 * 免得装过开发包后再装正式包时入口还开着（组件启用状态跨升级保留）。接收页、前台服务、通知按钮另由清单占位符整体禁用。
 */
object TransferFeature {

    /** 收任意文件的分享入口（清单里的 activity-alias） */
    const val SHARE_ANY_ALIAS = "com.windinput.ime.settings.ShareAnyFileAlias"

    /** 分享菜单「发送到（清风）」（图片 / 文字）入口（清单里的 activity-alias，默认禁用） */
    const val SHARE_IMAGE_TEXT_ALIAS = "com.windinput.ime.settings.ShareImageTextAlias"

    /** 入口该处的启用状态：开关开为启用，关为清单默认（禁用） */
    fun aliasState(anyFile: Boolean): Int =
        if (anyFile) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

    /**
     * 分享入口的目标状态（图片文字入口，任意文件入口）。文件互传没在工作（总开关或「文件互传」关）时分享菜单里不出现清风；
     * 开着时二者互斥：任意文件入口收任意类型、已覆盖图片与文字，启用它就停用另一个，免得同一张图出现两个菜单项。
     */
    fun shareEntryStates(filesActive: Boolean, anyFile: Boolean): Pair<Int, Int> {
        val on = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        return when {
            !filesActive -> off to off
            anyFile -> off to on
            else -> on to off
        }
    }

    /** 按文件互传是否在工作（总开关 && files）与开发期开关对齐分享入口（跨进程调用，后台线程；状态没变不写） */
    fun applyComponents(ctx: Context, filesActive: Boolean) {
        try {
            val pm = ctx.packageManager
            val (imageText, any) = shareEntryStates(filesActive, BuildConfig.ANY_FILE)
            for ((name, want) in listOf(SHARE_IMAGE_TEXT_ALIAS to imageText, SHARE_ANY_ALIAS to any)) {
                val cn = ComponentName(ctx.packageName, name)
                if (pm.getComponentEnabledSetting(cn) != want) {
                    pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
                }
            }
        } catch (e: Exception) {
            Log.w("TransferFeature", "share entry state failed", e)
        }
    }
}
