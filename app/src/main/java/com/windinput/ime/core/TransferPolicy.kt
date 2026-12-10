package com.windinput.ime.core

/**
 * 互传的纯判定（不碰 Android，JVM 单测直接测）：前台服务该起该停、文案里的大小与剩余时间。
 */
object TransferPolicy {

    /** 宿主对前台服务发的命令：起（startForegroundService）、刷新通知、请它自己重评估（同样经 startForegroundService） */
    enum class FgCmd { START, REFRESH, REEVALUATE, NONE }

    /**
     * 宿主一侧的前台服务状态（主线程）。宿主**从不直接 stopService**：刚 startForegroundService、服务还没来得及
     * startForeground 就被停，输入法进程会被系统判崩。要停时只发「重评估」，服务先 startForeground 再看还有没有
     * 进行中的（[serviceStep]）决定是否 stopSelf。`demand` = 进行中的传输 + 正在转存的份数；待确认的不算。
     */
    class FgTracker {
        /** 发过起服务的命令、服务还没报停 */
        var requested = false
            private set
        /** 这一轮系统不让起（或到了时长上限）：传完之前不再试 */
        var refused = false
            private set

        fun onDemand(demand: Int): FgCmd {
            if (demand == 0) refused = false
            return when {
                demand > 0 && refused -> FgCmd.NONE
                demand > 0 && !requested -> {
                    requested = true
                    FgCmd.START
                }
                demand > 0 -> FgCmd.REFRESH
                requested -> {
                    requested = false
                    FgCmd.REEVALUATE
                }
                else -> FgCmd.NONE
            }
        }

        /** startForegroundService 本身被拒（后台启动受限等） */
        fun onStartRefused() {
            requested = false
            refused = true
        }

        /** 服务已在前台且留着（[serviceStep] 为 KEEP） */
        fun onServiceForeground() {
            requested = true
        }

        /**
         * 服务处理完一条命令（[serviceStep] 的结果）。STOP_SELF 不动 requested：宿主发重评估时已置为 false，
         * 停服途中又有要保活的（比如收完紧接着转存）必须重新 START，不能当成还在前台只 REFRESH。
         */
        fun onServiceStep(step: Svc) {
            when (step) {
                Svc.KEEP -> onServiceForeground()
                Svc.STOP_SELF -> {}
                Svc.DEGRADE -> onServiceDegraded()
            }
        }

        /** 重评估的命令没发出去（startForegroundService 被拒）：服务可能还挂着前台通知，宿主撤掉它；requested 已复位 */
        fun onReevaluateFailed() {
            requested = false
        }

        /** 服务里 startForeground 失败或到了时长上限：降级为不保活，这一轮不再试 */
        fun onServiceDegraded() {
            requested = false
            refused = true
        }

        /** 服务销毁了 */
        fun onServiceStopped() {
            requested = false
        }
    }

    /** 服务收到命令后的处理 */
    enum class Svc { KEEP, STOP_SELF, DEGRADE }

    /** 服务一侧：总是先 startForeground（`foregroundOk` 为其结果），再按此刻还有没有要保活的定去留；失败只降级、不停 */
    fun serviceStep(foregroundOk: Boolean, demand: Int): Svc = when {
        !foregroundOk -> Svc.DEGRADE
        demand > 0 -> Svc.KEEP
        else -> Svc.STOP_SELF
    }

    /** 通知上点了接受 / 拒绝之后通知怎么办 */
    enum class NotifAfterOp { CANCEL, KEEP_WITH_REASON }

    /** 成功、或失败但那份已不在待确认（过期、已处理）→ 撤；失败且仍待确认 → 留着并写上原因 */
    fun afterNotificationOp(failed: Boolean, stillAwaiting: Boolean): NotifAfterOp =
        if (failed && stillAwaiting) NotifAfterOp.KEEP_WITH_REASON else NotifAfterOp.CANCEL

    /** 文件大小（与核心 `transfer_size_text` 一致）：B / KB 整数 / MB 一位 / GB 两位 */
    fun sizeText(n: Long): String {
        val k = 1024.0
        val b = n.toDouble()
        return when {
            b < k -> "$n B"
            b < k * k -> String.format(java.util.Locale.ROOT, "%.0f KB", b / k)
            b < k * k * k -> String.format(java.util.Locale.ROOT, "%.1f MB", b / k / k)
            else -> String.format(java.util.Locale.ROOT, "%.2f GB", b / k / k / k)
        }
    }

    /** 进度百分比 0..100；总数未知为 0 */
    fun percent(done: Long, total: Long): Int =
        if (total <= 0) 0 else ((done.coerceIn(0, total) * 100) / total).toInt()

    /** 待确认还剩多少整秒（向上取整，过了为 0） */
    fun secondsLeft(expiresAtMs: Long, now: Long): Long =
        if (expiresAtMs <= now) 0 else (expiresAtMs - now + 999) / 1000

    /** 通知 id：同一份传输的待确认通知与「已收到」通知用不同的号，前台服务另有固定号 */
    fun pendingNotificationId(id: String): Int = id.hashCode() xor 0x5f3759df
}
