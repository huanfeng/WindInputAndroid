package com.windinput.ime.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.windinput.ime.BuildConfig
import com.windinput.ime.R

/**
 * 互传通知上的按钮（不导出，只收本应用 PendingIntent）：接受 / 拒绝待确认的、取消全部进行中的。
 * 操作要拨对端，交给 [SyncHub] 的后台队列，`goAsync` 撑到有结果。
 */
class TransferActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.ANY_FILE) return
        val app = context.applicationContext
        val id = intent.getStringExtra(EXTRA_ID)
        val pending = goAsync()
        val done: (String?) -> Unit = { err ->
            if (err != null) Toast.makeText(app, app.getString(R.string.transfer_op_failed, err), Toast.LENGTH_LONG).show()
            pending.finish()
        }
        when (intent.action) {
            ACTION_ACCEPT, ACTION_REJECT -> {
                if (id == null) return done(null)
                val op = if (intent.action == ACTION_ACCEPT) SyncHub::transferAccept else SyncHub::transferReject
                // 成功才撤通知；失败（已有大文件在收、暂时查不了磁盘等）待确认还在，就把原因写进通知留着
                op(id) { err ->
                    when (TransferPolicy.afterNotificationOp(err != null, SyncHub.board.get(id)?.awaitingUser == true)) {
                        TransferPolicy.NotifAfterOp.CANCEL -> TransferNotify.cancelPending(app, id)
                        TransferPolicy.NotifAfterOp.KEEP_WITH_REASON -> {
                            SyncHub.board.get(id)?.let { TransferNotify.pending(app, it, err) }
                        }
                    }
                    done(err)
                }
            }
            ACTION_CANCEL_ALL -> SyncHub.transferCancelAll(done)
            else -> done(null)
        }
    }

    companion object {
        const val ACTION_ACCEPT = "com.windinput.ime.transfer.ACCEPT"
        const val ACTION_REJECT = "com.windinput.ime.transfer.REJECT"
        const val ACTION_CANCEL_ALL = "com.windinput.ime.transfer.CANCEL_ALL"
        const val EXTRA_ID = "id"
    }
}
