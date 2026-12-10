package com.windinput.ime.core

import com.windinput.ime.core.TransferPolicy.FgCmd
import org.junit.Assert.assertEquals
import org.junit.Test

/** 前台服务的起停与互传文案的纯判定 */
class TransferPolicyTest {

    private fun tracker() = TransferPolicy.FgTracker()

    /** 有要保活的就起、起着就刷新；没了只发「重评估」（从不直接停）；待确认的不算（demand 只含进行中与转存） */
    @Test
    fun trackerStartsRefreshesAndReevaluates() {
        val t = tracker()
        assertEquals(FgCmd.NONE, t.onDemand(0))
        assertEquals(FgCmd.START, t.onDemand(1))
        assertEquals(FgCmd.REFRESH, t.onDemand(2))
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
        assertEquals(FgCmd.NONE, t.onDemand(0))
    }

    /** START 紧接 STOP：第二步只是重评估，服务先 startForeground 再按此刻没有要保活的自己停；再来又起 */
    @Test
    fun startImmediatelyFollowedByStop() {
        val t = tracker()
        assertEquals(FgCmd.START, t.onDemand(1))
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
        // 服务处理两条命令：每条都先 startForeground，此刻 demand 为 0 → 自己停
        val step = TransferPolicy.serviceStep(true, 0)
        assertEquals(TransferPolicy.Svc.STOP_SELF, step)
        t.onServiceStep(step)
        t.onServiceStopped()
        assertEquals(FgCmd.START, t.onDemand(1))
    }

    /** 收完（Done）后紧接着转存（publishing++）：服务正在停，需求 1 必须重新 START，不能当成还在前台只 REFRESH */
    @Test
    fun doneThenPublishingWhileServiceStopping() {
        val t = tracker()
        assertEquals(FgCmd.START, t.onDemand(1))
        t.onServiceStep(TransferPolicy.serviceStep(true, 1))
        // 传输 Done：需求 0 → 重评估；服务此刻看需求 0 → 自己停（不把 requested 置回）
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
        t.onServiceStep(TransferPolicy.serviceStep(true, 0))
        // 紧接着开始转存：需求 1，服务销毁回调还没到
        assertEquals(FgCmd.START, t.onDemand(1))
        t.onServiceStopped()
        // 新命令到了服务：仍有转存 → 留着
        t.onServiceStep(TransferPolicy.serviceStep(true, 1))
        assertEquals(FgCmd.REFRESH, t.onDemand(1))
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
    }

    /** 重评估发不出去：requested 复位（宿主另撤通知），之后再有需求重新 START */
    @Test
    fun reevaluateFailureResets() {
        val t = tracker()
        t.onDemand(1)
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
        t.onReevaluateFailed()
        assertEquals(false, t.requested)
        assertEquals(FgCmd.START, t.onDemand(1))
    }

    /** 重复 START：已发过就只刷新，不再 startForegroundService */
    @Test
    fun repeatedStartOnlyRefreshes() {
        val t = tracker()
        assertEquals(FgCmd.START, t.onDemand(1))
        assertEquals(FgCmd.REFRESH, t.onDemand(1))
        // 服务报前台后仍是刷新
        t.onServiceForeground()
        assertEquals(FgCmd.REFRESH, t.onDemand(3))
    }

    /** 服务没起（没发过起）时要停：什么都不做 */
    @Test
    fun stopWhileNotForegroundDoesNothing() {
        val t = tracker()
        assertEquals(FgCmd.NONE, t.onDemand(0))
        assertEquals(false, t.requested)
    }

    /** 重评估发出后、服务停之前又有传输：服务看此刻有要保活的就留着，并报前台，之后照常刷新、再停时再重评估 */
    @Test
    fun reevaluateRacesWithNewTransfer() {
        val t = tracker()
        t.onDemand(1)
        t.onDemand(0)
        assertEquals(FgCmd.START, t.onDemand(1))
        assertEquals(TransferPolicy.Svc.KEEP, TransferPolicy.serviceStep(true, 1))
        t.onServiceStep(TransferPolicy.Svc.KEEP)
        // 旧实例迟到的销毁回调之后，新命令的 startForeground 又报前台
        t.onServiceStopped()
        t.onServiceStep(TransferPolicy.Svc.KEEP)
        assertEquals(FgCmd.REEVALUATE, t.onDemand(0))
    }

    /** startForeground 失败：降级为不保活、不停服务；这一轮不再起，传完复位 */
    @Test
    fun startForegroundFailureDegrades() {
        assertEquals(TransferPolicy.Svc.DEGRADE, TransferPolicy.serviceStep(false, 1))
        assertEquals(TransferPolicy.Svc.DEGRADE, TransferPolicy.serviceStep(false, 0))
        val t = tracker()
        t.onDemand(1)
        t.onServiceStep(TransferPolicy.Svc.DEGRADE)
        assertEquals(FgCmd.NONE, t.onDemand(1))
        assertEquals(FgCmd.NONE, t.onDemand(0))
        assertEquals(FgCmd.START, t.onDemand(1))
        // startForegroundService 本身被拒同样
        t.onStartRefused()
        assertEquals(FgCmd.NONE, t.onDemand(2))
    }

    /** 通知上点了接受 / 拒绝：成功撤；失败且仍待确认留着写原因；失败但已不在待确认（过期）撤 */
    @Test
    fun notificationAfterOp() {
        assertEquals(TransferPolicy.NotifAfterOp.CANCEL, TransferPolicy.afterNotificationOp(failed = false, stillAwaiting = true))
        assertEquals(TransferPolicy.NotifAfterOp.KEEP_WITH_REASON, TransferPolicy.afterNotificationOp(failed = true, stillAwaiting = true))
        assertEquals(TransferPolicy.NotifAfterOp.CANCEL, TransferPolicy.afterNotificationOp(failed = true, stillAwaiting = false))
    }

    /** 同核心 transfer_size_text */
    @Test
    fun sizeText() {
        assertEquals("0 B", TransferPolicy.sizeText(0))
        assertEquals("1023 B", TransferPolicy.sizeText(1023))
        assertEquals("2 KB", TransferPolicy.sizeText(2048))
        assertEquals("1.5 MB", TransferPolicy.sizeText(3L shl 19))
        assertEquals("2.00 GB", TransferPolicy.sizeText(2L shl 30))
    }

    @Test
    fun percentAndCountdown() {
        assertEquals(0, TransferPolicy.percent(5, 0))
        assertEquals(50, TransferPolicy.percent(50, 100))
        assertEquals(100, TransferPolicy.percent(200, 100))
        assertEquals(0, TransferPolicy.percent(-1, 100))
        // 2 GiB 不溢出
        assertEquals(50, TransferPolicy.percent(1L shl 30, 2L shl 30))
        assertEquals(2L, TransferPolicy.secondsLeft(2000, 500))
        assertEquals(1L, TransferPolicy.secondsLeft(1001, 1000))
        assertEquals(0L, TransferPolicy.secondsLeft(1000, 1000))
        assertEquals(0L, TransferPolicy.secondsLeft(1000, 5000))
    }
}
