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
 * 互传进行期间的前台服务（类型 dataSync，开关 any-file）：只在有传输进行或正在转存时存在。宿主只发「起 / 重评估」
 * （[TransferPolicy.FgTracker]），停由服务自己在 startForeground 之后决定（[TransferPolicy.serviceStep]）。
 * 通知显示合计进度与「取消」。它本身不做事，只让进程在键盘收起、熄屏时不被回收。
 */
class TransferService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 不论是起还是重评估，都先 startForeground：startForegroundService 之后不调它就停会让进程被判崩
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        val ok = try {
            ServiceCompat.startForeground(this, TransferNotify.FOREGROUND_ID, SyncHub.foregroundNotification(this), type)
            true
        } catch (e: Exception) {
            // 不让起前台（后台启动受限、超了每日时长）：降级为不保活，传输照常；这里不再停服务
            Log.w(TAG, "startForeground failed", e)
            false
        }
        when (TransferPolicy.serviceStep(ok, SyncHub.foregroundDemand())) {
            TransferPolicy.Svc.KEEP -> SyncHub.onServiceForeground()
            TransferPolicy.Svc.STOP_SELF -> {
                SyncHub.onServiceForeground()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                // 只在这是最新一次命令时才停：之后又来的「起」不会被这次停掉
                stopSelf(startId)
            }
            TransferPolicy.Svc.DEGRADE -> SyncHub.onServiceDegraded()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SyncHub.onServiceStopped()
        super.onDestroy()
    }

    /** Android 15 起 dataSync 每天有时长上限：到了就收（这时已在前台，停是安全的），传输本身不受影响 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground time limit reached")
        SyncHub.onServiceDegraded()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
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

        /** 请服务自己重评估去留（同样经 startForegroundService，服务先 startForeground 再决定） */
        fun reevaluate(ctx: Context): Boolean = start(ctx)
    }
}
