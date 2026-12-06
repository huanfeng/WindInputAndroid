package com.windinput.ime.core

/**
 * 互传的纯判定（不碰 Android，JVM 单测直接测）：前台服务该起该停、文案里的大小与剩余时间。
 */
object TransferPolicy {

    /** 前台服务要做的事 */
    enum class Fg { START, UPDATE, STOP, NONE }

    /**
     * 前台服务只在有传输进行（任一方向）时存在：有进行中的且服务没起 → 起；起着 → 刷新进度；
     * 没有进行中的且服务起着 → 停。待确认的不算（不占前台服务，只发通知）。
     */
    fun foreground(active: Int, running: Boolean): Fg = when {
        active > 0 && !running -> Fg.START
        active > 0 -> Fg.UPDATE
        running -> Fg.STOP
        else -> Fg.NONE
    }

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
