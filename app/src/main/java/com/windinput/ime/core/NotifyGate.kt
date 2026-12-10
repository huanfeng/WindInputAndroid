package com.windinput.ime.core

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * 「收到文件」通知能不能发：判定是纯函数（[allowed]），读系统状态的薄层是 [canNotify]。
 * 不能发时调用方静默降级（Toast / 键盘提示），设置页的文件互传卡据此显示「通知已关闭」与「去开启」。
 */
object NotifyGate {

    /** Android 13 起发通知要运行时授权 */
    const val ASK_SDK = Build.VERSION_CODES.TIRAMISU

    /**
     * @param appEnabled 应用的通知总开关
     * @param permissionGranted 13+ 的 POST_NOTIFICATIONS 是否已授权（13 以下恒视为已授权）
     * @param channelImportance 渠道当前重要性；渠道还没建（null）按可用算，建出来才有用户设置
     */
    fun allowed(sdk: Int, appEnabled: Boolean, permissionGranted: Boolean, channelImportance: Int? = null): Boolean {
        if (!appEnabled) return false
        if (sdk >= ASK_SDK && !permissionGranted) return false
        return channelImportance == null || channelImportance != NotificationManager.IMPORTANCE_NONE
    }

    /** 开启文件互传时要不要弹授权框：13+ 且还没授权 */
    fun shouldAskPermission(sdk: Int, permissionGranted: Boolean): Boolean = sdk >= ASK_SDK && !permissionGranted

    fun permissionGranted(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < ASK_SDK ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** 当前能不能发 [channel] 渠道的通知 */
    fun canNotify(ctx: Context, channel: String): Boolean {
        val nm = NotificationManagerCompat.from(ctx)
        return allowed(
            Build.VERSION.SDK_INT,
            nm.areNotificationsEnabled(),
            permissionGranted(ctx),
            nm.getNotificationChannel(channel)?.importance,
        )
    }
}
