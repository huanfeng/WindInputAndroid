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
            ACTION_ACCEPT -> if (id != null) {
                TransferNotify.cancelPending(app, id)
                SyncHub.transferAccept(id, done)
            } else done(null)
            ACTION_REJECT -> if (id != null) {
                TransferNotify.cancelPending(app, id)
                SyncHub.transferReject(id, done)
            } else done(null)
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
