package com.windinput.ime.core

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.windinput.ime.R
import com.windinput.ime.settings.TransferActivity

/**
 * 互传文件的通知（开关 any-file）：待确认（带「接受 / 拒绝」）与前台服务的进度（带「取消」）。
 * 按钮经 [TransferActionReceiver]（不导出）回到 [SyncHub]；点通知本身打开接收页 [TransferActivity]。
 */
object TransferNotify {

    /** 与「已收到」同一个渠道（ReceiveStore） */
    private const val CHANNEL = "transfer"
    /** 前台服务的进度：低重要性，不响不弹 */
    const val PROGRESS_CHANNEL = "transfer_progress"
    /** 前台服务通知的固定号 */
    const val FOREGROUND_ID = 0x7f0a11

    fun canNotify(ctx: Context): Boolean {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.transfer_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, ctx.getString(R.string.transfer_progress_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    /** 点开接收页（`id` 为要前置的那份，可空） */
    fun openPage(ctx: Context, id: String?): PendingIntent {
        val i = Intent(ctx, TransferActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (id != null) i.putExtra(TransferActivity.EXTRA_ID, id)
        return PendingIntent.getActivity(ctx, (id ?: "").hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(ctx: Context, action: String, id: String?): PendingIntent {
        val i = Intent(ctx, TransferActionReceiver::class.java).setAction(action)
        if (id != null) i.putExtra(TransferActionReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            ctx,
            "$action/$id".hashCode(),
            i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** 待确认的通知；通知不可用（被关、13+ 没授权）返回 false，调用方改用别的提示 */
    fun pending(ctx: Context, item: TransferBoard.Item, note: String? = null): Boolean {
        if (!canNotify(ctx)) return false
        channels(ctx)
        val text = buildString {
            append(ctx.getString(R.string.transfer_pending_text, item.name, TransferPolicy.sizeText(item.size)))
            if (item.risky) append(ctx.getString(R.string.transfer_pending_risky))
            // 上次点按钮没成（已有大文件在收、暂时查不了磁盘等）：说明原因，待确认仍在
            if (note != null) append('\n').append(ctx.getString(R.string.transfer_op_failed, note))
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.transfer_pending_title, item.peer.ifBlank { ctx.getString(R.string.transfer_peer_unknown) }))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openPage(ctx, item.id))
            .addAction(0, ctx.getString(R.string.transfer_accept), action(ctx, TransferActionReceiver.ACTION_ACCEPT, item.id))
            .addAction(0, ctx.getString(R.string.transfer_reject), action(ctx, TransferActionReceiver.ACTION_REJECT, item.id))
            .setAutoCancel(true)
            // 带原因重发是更新，不再响
            .setOnlyAlertOnce(note != null)
            .apply { if (item.expiresAtMs > 0) setTimeoutAfter((item.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(1)) }
            .build()
        return try {
            NotificationManagerCompat.from(ctx).notify(TransferPolicy.pendingNotificationId(item.id), n)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    fun cancelPending(ctx: Context, id: String) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(TransferPolicy.pendingNotificationId(id)) }
    }

    /** 前台服务的通知：进行中的份数、合计进度与「取消」；只剩转存时显示「正在存到下载目录」 */
    fun progress(ctx: Context, board: TransferBoard, saving: Int = 0): Notification {
        channels(ctx)
        val active = board.items().filter { it.state == TransferBoard.State.ACTIVE }
        val (done, total) = board.activeProgress()
        val pct = TransferPolicy.percent(done, total)
        val text = when {
            active.isEmpty() && saving > 0 -> ctx.getString(R.string.transfer_fg_saving)
            active.size == 1 -> ctx.getString(R.string.transfer_fg_text_one, active[0].name, pct)
            else -> ctx.getString(R.string.transfer_fg_text_many, active.size, pct)
        }
        return NotificationCompat.Builder(ctx, PROGRESS_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.transfer_fg_title))
            .setContentText(text)
            .setProgress(100, pct, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPage(ctx, null))
            .addAction(0, ctx.getString(R.string.transfer_cancel), action(ctx, TransferActionReceiver.ACTION_CANCEL_ALL, null))
            .build()
    }

    /** 撤掉前台服务的通知（重评估发不出去时） */
    fun cancelForeground(ctx: Context) {
        runCatching { NotificationManagerCompat.from(ctx).cancel(FOREGROUND_ID) }
    }

    /** 前台服务起着时刷新它的通知 */
    fun refreshProgress(ctx: Context, board: TransferBoard, saving: Int) {
        if (!canNotify(ctx)) return
        runCatching { NotificationManagerCompat.from(ctx).notify(FOREGROUND_ID, progress(ctx, board, saving)) }
    }
}
