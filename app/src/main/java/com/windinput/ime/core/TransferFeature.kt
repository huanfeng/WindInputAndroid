package com.windinput.ime.core

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.windinput.ime.BuildConfig

/**
 * 互传任意文件的开发期开关（gradle 属性 `anyFile` → [BuildConfig.ANY_FILE]，默认关；核心另用 `ANY_FILE=1 scripts/build-rust.sh`）。
 *
 * 清单里收任意文件的分享入口（activity-alias）默认禁用，开关开时在这里启用；开关关时复位成清单默认（禁用），
 * 免得装过开发包后再装正式包时入口还开着（组件启用状态跨升级保留）。接收页、前台服务、通知按钮另由清单占位符整体禁用。
 */
object TransferFeature {

    /** 收任意文件的分享入口（清单里的 activity-alias） */
    const val SHARE_ANY_ALIAS = "com.windinput.ime.settings.ShareAnyFileAlias"

    /** 入口该处的启用状态：开关开为启用，关为清单默认（禁用） */
    fun aliasState(anyFile: Boolean): Int =
        if (anyFile) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

    /** 按开关对齐入口（跨进程调用，后台线程） */
    fun applyComponents(ctx: Context) {
        try {
            val pm = ctx.packageManager
            val cn = ComponentName(ctx.packageName, SHARE_ANY_ALIAS)
            val want = aliasState(BuildConfig.ANY_FILE)
            if (pm.getComponentEnabledSetting(cn) != want) {
                pm.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
            }
        } catch (e: Exception) {
            Log.w("TransferFeature", "share alias state failed", e)
        }
    }
}
