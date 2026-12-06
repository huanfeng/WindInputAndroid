package com.windinput.ime.core

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * 互传进行期间的前台服务（类型 dataSync，开关 any-file）：只在有传输进行时存在（何时起停由 [TransferPolicy.foreground]
 * 判、[SyncHub] 调），通知显示合计进度与「取消」。它本身不做事，只让进程在键盘收起、熄屏时不被回收。
 */
class TransferService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, TransferNotify.FOREGROUND_ID, TransferNotify.progress(this, SyncHub.board), type)
        } catch (e: Exception) {
            // 不让起前台（后台启动受限、超了每日时长）：传输照常，只是没有保活
            Log.w(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        // 起的途中传输已结束：立刻收
        if (SyncHub.board.activeCount() == 0) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SyncHub.onForegroundStopped()
        super.onDestroy()
    }

    /** Android 15 起 dataSync 每天有时长上限：到了就收，传输本身不受影响 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground time limit reached")
        stopSelf()
    }

    companion object {
        private const val TAG = "TransferService"

        /** 起前台服务；被系统拒绝（后台启动受限等）返回 false */
        fun start(ctx: Context): Boolean = try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, TransferService::class.java))
            true
        } catch (e: Exception) {
            Log.w(TAG, "start foreground service failed", e)
            false
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, TransferService::class.java)) }
        }
    }
}
