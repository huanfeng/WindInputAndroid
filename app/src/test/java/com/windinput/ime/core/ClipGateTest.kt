package com.windinput.ime.core

import com.windinput.ime.core.ClipGate.Effect
import com.windinput.ime.core.ClipGate.Net
import com.windinput.ime.core.ClipGate.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 局域网剪贴板引擎的启停判定：键盘收起延迟停、熄屏与销毁立即停、只在 Wi-Fi / 以太网上跑 */
class ClipGateTest {

    private val delay = ClipGate.STOP_DELAY_MS

    private fun lanGate() = ClipGate().also { it.onNetwork(Net.LAN) }

    /** 弹出即起引擎并挂上监听 */
    @Test
    fun shownStartsEngine() {
        val g = lanGate()
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
        assertTrue(g.running)
    }

    /** 收起后延迟内再弹出：撤掉延迟停止，沿用在跑的引擎（不重建） */
    @Test
    fun reshowWithinDelayReusesEngine() {
        val g = lanGate()
        g.onShown()
        assertEquals(listOf(Effect.ScheduleStop(delay)), g.onHidden())
        assertTrue(g.running)
        assertEquals(listOf(Effect.CancelStop), g.onShown())
        // 撤掉之后旧的到点回调（已排进队列的）不算数
        assertEquals(emptyList<Effect>(), g.onStopTimer())
        assertTrue(g.running)
    }

    /** 延迟到点还没弹出：真停，撤掉监听 */
    @Test
    fun hiddenPastDelayStops() {
        val g = lanGate()
        g.onShown()
        g.onHidden()
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onStopTimer())
        assertFalse(g.running)
        // 再弹出重新起
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
    }

    /** 连续收起只排一次延迟停止 */
    @Test
    fun repeatedHideSchedulesOnce() {
        val g = lanGate()
        g.onShown()
        g.onHidden()
        assertEquals(emptyList<Effect>(), g.onHidden())
    }

    /** 熄屏立即停（不等延迟），键盘还显示着时监听留着，亮屏即重起 */
    @Test
    fun screenOffStopsImmediately() {
        val g = lanGate()
        g.onShown()
        assertEquals(listOf(Effect.Stop), g.onScreen(false))
        assertFalse(g.running)
        assertTrue(g.watching)
        assertEquals(listOf(Effect.Start), g.onScreen(true))
    }

    /** 收起后的延迟期间熄屏：撤掉延迟、立即停、撤掉监听 */
    @Test
    fun screenOffDuringDelayStopsNow() {
        val g = lanGate()
        g.onShown()
        g.onHidden()
        assertEquals(listOf(Effect.CancelStop, Effect.Stop, Effect.Watch(false)), g.onScreen(false))
        // 键盘没显示，亮屏也不起
        assertEquals(emptyList<Effect>(), g.onScreen(true))
    }

    /** 输入法服务销毁：不论是否在延迟期，立即停 */
    @Test
    fun destroyStopsImmediately() {
        val g = lanGate()
        g.onShown()
        g.onHidden()
        assertEquals(listOf(Effect.CancelStop, Effect.Stop, Effect.Watch(false)), g.onDestroy())
        val h = lanGate()
        h.onShown()
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), h.onDestroy())
        // 判定对象随进程常驻：新的输入法服务实例弹出键盘照常起
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), h.onShown())
    }

    /** 只有移动数据：键盘弹出也不起（只挂监听），连上 Wi-Fi 才起；断回移动数据立即停 */
    @Test
    fun startsOnlyOnLan() {
        val g = ClipGate()
        g.onNetwork(Net.NO_LAN)
        assertEquals(listOf(Effect.Watch(true)), g.onShown())
        assertFalse(g.running)
        assertEquals(listOf(Effect.Start), g.onNetwork(Net.LAN))
        assertEquals(listOf(Effect.Stop), g.onNetwork(Net.NO_LAN))
        assertFalse(g.running)
    }

    /** 查不了网络时不拦 */
    @Test
    fun unknownNetworkIsAllowed() {
        val g = ClipGate()
        g.onNetwork(Net.UNKNOWN)
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
    }

    @Test
    fun netOfTransports() {
        assertEquals(Net.LAN, ClipGate.netOf(listOf(setOf(Transport.WIFI))))
        assertEquals(Net.LAN, ClipGate.netOf(listOf(setOf(Transport.ETHERNET))))
        // VPN 叠在 Wi-Fi 上：Wi-Fi 那个网络照样在
        assertEquals(Net.LAN, ClipGate.netOf(listOf(setOf(Transport.VPN), setOf(Transport.WIFI))))
        assertEquals(Net.LAN, ClipGate.netOf(listOf(setOf(Transport.CELLULAR), setOf(Transport.WIFI))))
        assertEquals(Net.NO_LAN, ClipGate.netOf(listOf(setOf(Transport.CELLULAR))))
        assertEquals(Net.NO_LAN, ClipGate.netOf(listOf(setOf(Transport.VPN, Transport.CELLULAR))))
        assertEquals(Net.NO_LAN, ClipGate.netOf(emptyList()))
        assertEquals(Net.UNKNOWN, ClipGate.netOf(null))
    }

    /** 收起延迟期内熄屏（监听随之撤掉、收不到亮屏广播），之后直接弹键盘：键盘在显示屏幕必然亮着，照常起 */
    @Test
    fun showAfterScreenOffWithoutScreenOnEventStarts() {
        val g = lanGate()
        g.onShown()
        g.onHidden()
        g.onScreen(false)
        assertFalse(g.watching)
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
    }

    /** 键盘显示中熄屏、锁屏又收起了键盘（监听撤掉），亮屏后再弹出：照常起 */
    @Test
    fun lockWhileShownThenShowAgainStarts() {
        val g = lanGate()
        g.onShown()
        g.onScreen(false)
        g.onHidden()
        assertFalse(g.watching)
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
    }

    /** 熄屏后服务销毁，新实例弹键盘：不卡在熄屏状态 */
    @Test
    fun destroyAfterScreenOffDoesNotStick() {
        val g = lanGate()
        g.onShown()
        g.onScreen(false)
        g.onDestroy()
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onShown())
    }

    private fun lo(name: String, up: Boolean = true, v4: Boolean = true) = ClipGate.Iface(name, up, v4)

    /** 手机自己开热点 / USB 共享：网络列表里只有蜂窝，但热点网卡带私网 IPv4，算局域网 */
    @Test
    fun hotspotCountsAsLan() {
        val cell = listOf(setOf(Transport.CELLULAR))
        for (n in listOf("ap0", "swlan0", "wlan1", "rndis0", "usb0", "eth0")) {
            assertEquals(n, Net.LAN, ClipGate.netOf(cell, listOf(lo("rmnet_data0"), lo(n))))
        }
        assertEquals(Net.NO_LAN, ClipGate.netOf(cell, listOf(lo("rmnet_data0"))))
        assertEquals(Net.NO_LAN, ClipGate.netOf(cell, listOf(lo("ap0", v4 = false))))
        assertEquals(Net.NO_LAN, ClipGate.netOf(cell, listOf(lo("ap0", up = false))))
        // 移动数据、VPN、Wi-Fi 直连不算
        for (n in listOf("rmnet0", "tun0", "p2p-wlan0-0", "ccmni0")) {
            assertEquals(n, Net.NO_LAN, ClipGate.netOf(cell, listOf(lo(n))))
        }
        // 查不了网络列表时照旧不拦
        assertEquals(Net.UNKNOWN, ClipGate.netOf(null, emptyList()))
    }

    @Test
    fun privateV4Ranges() {
        fun b(vararg x: Int) = ByteArray(4) { x[it].toByte() }
        assertTrue(ClipGate.isPrivateV4(b(192, 168, 43, 1)))
        assertTrue(ClipGate.isPrivateV4(b(10, 0, 0, 2)))
        assertTrue(ClipGate.isPrivateV4(b(172, 16, 0, 1)))
        assertTrue(ClipGate.isPrivateV4(b(172, 31, 255, 1)))
        assertFalse(ClipGate.isPrivateV4(b(172, 32, 0, 1)))
        assertFalse(ClipGate.isPrivateV4(b(100, 64, 0, 1)))
        assertFalse(ClipGate.isPrivateV4(b(8, 8, 8, 8)))
        assertFalse(ClipGate.isPrivateV4(ByteArray(16)))
    }

    /** 弹出时屏幕并未交互（锁屏界面等）：不白起一次再停，只挂监听；亮屏后再起 */
    @Test
    fun shownWhileNotInteractiveDoesNotStart() {
        val g = lanGate()
        assertEquals(listOf(Effect.Watch(true)), g.onShown(interactive = false))
        assertFalse(g.running)
        assertEquals(listOf(Effect.Start), g.onScreen(true))
    }

    // ── 「发送到」分享会话 ──

    private var now = 0L
    private fun shareGate() = ClipGate(clock = { now }).also { it.onNetwork(Net.LAN) }
    private val lease = ClipGate.SHARE_LEASE_MS
    private val poll = ClipGate.SHARE_POLL_MS
    private val tail = ClipGate.SHARE_TAIL_MS
    private val ended = listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false))

    private fun seqOf(e: List<Effect>) = (e.last() as Effect.ScheduleDrain).seq

    /** 键盘没显示也能拉起引擎，并排租期 */
    @Test
    fun shareStartRunsWithoutKeyboard() {
        val g = shareGate()
        assertEquals(
            listOf(Effect.ScheduleLease(lease), Effect.Start, Effect.Watch(true)),
            g.onShareStart(),
        )
        assertTrue(g.running)
    }

    /** 键盘没显示时分享结束立即停，没有 15 秒去抖 */
    @Test
    fun shareEndStopsImmediately() {
        val g = shareGate()
        g.onShareStart()
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onShareEnd(),
        )
        assertFalse(g.running)
    }

    /** 与键盘叠加：分享结束时键盘还显示，引擎继续跑 */
    @Test
    fun shareEndKeepsEngineWhenKeyboardShown() {
        val g = shareGate()
        g.onShown()
        g.onShareStart()
        assertEquals(listOf(Effect.CancelLease), g.onShareEnd())
        assertTrue(g.running)
    }

    /** 分享期间键盘收起：不排延迟停止，分享结束才停 */
    @Test
    fun hideDuringShareDoesNotSchedule() {
        val g = shareGate()
        g.onShown()
        g.onShareStart()
        assertEquals(emptyList<Effect>(), g.onHidden())
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onShareEnd())
    }

    /** 熄屏立即停；亮屏回来分享仍在就重起 */
    @Test
    fun screenOffStopsShare() {
        val g = shareGate()
        g.onShareStart()
        assertEquals(listOf(Effect.Stop), g.onScreen(false))
        assertEquals(listOf(Effect.Start), g.onScreen(true))
    }

    /** 无局域网：不起，原因是 NoLan */
    @Test
    fun shareNoLanDoesNotStart() {
        val g = ClipGate(clock = { now }).also { it.onNetwork(Net.NO_LAN) }
        assertEquals(listOf(Effect.ScheduleLease(lease), Effect.Watch(true)), g.onShareStart())
        assertFalse(g.running)
        assertEquals(ClipGate.ShareReason.NoLan, g.shareReason(true, true))
    }

    /** 租期到点强制结束；中途续租后旧到点不算数 */
    @Test
    fun leaseExpiryForcesEnd() {
        val g = shareGate()
        g.onShareStart()
        now = lease - 1
        assertEquals(listOf(Effect.ScheduleLease(1)), g.onShareLeaseTimer())
        assertTrue(g.running)
        now = lease
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onShareLeaseTimer())
        assertFalse(g.shareSession)
    }

    @Test
    fun renewalExtendsLease() {
        val g = shareGate()
        g.onShareStart()
        now = lease - 10
        assertEquals(listOf(Effect.ScheduleLease(lease)), g.onShareStart())
        now = lease + 5
        assertEquals(listOf(Effect.ScheduleLease(lease - 15)), g.onShareLeaseTimer())
        assertTrue(g.running)
    }

    /** 同一会话不得并发再发 */
    @Test
    fun noConcurrentSend() {
        val g = shareGate()
        assertNull(g.tryBeginSend()) // 没有会话
        g.onShareStart()
        val t = g.tryBeginSend()
        assertNotNull(t)
        assertTrue(g.sending)
        assertNull(g.tryBeginSend())
        g.onSendDone(t!!, true)
        assertFalse(g.sending)
        assertNotNull(g.tryBeginSend())
    }

    /** 空列表原因的优先级 */
    @Test
    fun shareReasons() {
        val g = shareGate()
        g.onShareStart()
        assertEquals(ClipGate.ShareReason.SyncClipDisabled, g.shareReason(false, false))
        assertEquals(ClipGate.ShareReason.NoKey, g.shareReason(true, false))
        assertEquals(ClipGate.ShareReason.Ok, g.shareReason(true, true))
        g.onScreen(false)
        assertEquals(ClipGate.ShareReason.NotRunning, g.shareReason(true, true))
    }

    /** 服务销毁只收键盘一路，分享会话（属于 Activity）不动 */
    @Test
    fun destroyKeepsShare() {
        val g = shareGate()
        g.onShown()
        g.onShareStart()
        g.onDestroy()
        assertTrue(g.shareSession)
        assertTrue(g.running)
        assertEquals(ClipGate.Wants(kb = false, share = true), g.wants())
    }

    /** 服务销毁时没有分享会话：照旧立即停 */
    @Test
    fun destroyWithoutShareStops() {
        val g = shareGate()
        g.onShown()
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onDestroy())
    }

    /** 同步剪贴板已关：连分享会话一起收，销毁时在途发送作废 */
    @Test
    fun disabledEndsShareAndInvalidatesSend() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onDisabled(),
        )
        assertFalse(g.shareSession)
        assertFalse(g.sending)
        assertEquals(emptyList<Effect>(), g.onSendDone(t, true))
    }

    // ── 3b：审查修复 ──

    /** 旧会话的发送完成不影响新会话 */
    @Test
    fun staleSendDoesNotAffectNewSession() {
        val g = shareGate()
        g.onShareStart()
        val old = g.tryBeginSend()!!
        g.onDisabled() // 会话结束，sending 随之重置
        assertFalse(g.sending)
        g.onShareStart()
        val fresh = g.tryBeginSend()!!
        assertEquals(emptyList<Effect>(), g.onSendDone(old, true))
        assertTrue(g.sending)
        assertTrue(g.shareSession)
        assertTrue(old != fresh)
    }

    /** 租期早到（被续租过）：补排剩余时间 */
    @Test
    fun earlyLeaseTimerReschedulesRemainder() {
        val g = shareGate()
        g.onShareStart()
        now = 100_000
        g.onShareStart()
        now = lease // 旧定时器到点，新租期还剩 100 秒
        assertEquals(listOf(Effect.ScheduleLease(100_000)), g.onShareLeaseTimer())
        assertTrue(g.running)
    }

    /** kb / share 两路各自的期望 */
    @Test
    fun wantsKeyboardAndShareOverlap() {
        val g = shareGate()
        assertEquals(ClipGate.Wants(false, false), g.wants())
        g.onShown()
        assertEquals(ClipGate.Wants(true, false), g.wants())
        g.onShareStart()
        assertEquals(ClipGate.Wants(true, true), g.wants())
        g.onShareEnd()
        assertEquals(ClipGate.Wants(true, false), g.wants())
        g.onShareStart()
        g.onHidden() // 分享在，不排延迟停止
        assertEquals(ClipGate.Wants(false, true), g.wants())
        g.onShareEnd()
        assertEquals(ClipGate.Wants(false, false), g.wants())
    }

    /** 键盘收起排着延迟停止时，分享并存：到点后只剩分享 */
    @Test
    fun stopPendingFiresWithShare() {
        val g = shareGate()
        g.onShown()
        g.onHidden()
        assertEquals(ClipGate.Wants(true, false), g.wants())
        g.onShareStart() // 撤掉延迟停止
        assertEquals(emptyList<Effect>(), g.onStopTimer())
        assertEquals(ClipGate.Wants(false, true), g.wants())
    }

    /** 引擎没在跑（熄屏）：两路都不要 */
    @Test
    fun wantsNothingWhenNotRunning() {
        val g = shareGate()
        g.onShown()
        g.onShareStart()
        g.onScreen(false)
        assertEquals(ClipGate.Wants(false, false), g.wants())
    }

    /** 核心一侧对齐的空操作判定：两路都关且组播锁还持有时不能早退 */
    @Test
    fun reconcileNoopKeepsMulticastRelease() {
        assertTrue(ClipGate.reconcileNoop(ClipGate.Wants(true, false), coreKb = true, coreShare = false, multicastHeld = true))
        assertFalse(ClipGate.reconcileNoop(ClipGate.Wants(false, false), coreKb = false, coreShare = false, multicastHeld = true))
        assertTrue(ClipGate.reconcileNoop(ClipGate.Wants(false, false), coreKb = false, coreShare = false, multicastHeld = false))
        assertFalse(ClipGate.reconcileNoop(ClipGate.Wants(false, true), coreKb = false, coreShare = false, multicastHeld = false))
    }

    // ── FW：多图连发 ──

    /** 租期在发送中到点：不收，发送完成时才收 */
    @Test
    fun leaseExpiresDuringSend() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        now = lease
        assertEquals(emptyList<Effect>(), g.onShareLeaseTimer())
        assertTrue(g.running)
        now = lease + 1_000
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onSendDone(t, true),
        )
    }

    /** 开始发送顺带续租：租期从此刻重算 */
    @Test
    fun beginSendRenewsLease() {
        val g = shareGate()
        g.onShareStart()
        now = lease - 1_000
        g.tryBeginSend()
        now = lease
        assertEquals(listOf(Effect.ScheduleLease(lease - 1_000)), g.onShareLeaseTimer())
        assertTrue(g.running)
    }

    /** 同步剪贴板已关：键盘与分享一起收，两路期望都为空 */
    @Test
    fun disabledClearsBothWants() {
        val g = shareGate()
        g.onShown()
        g.onShareStart()
        g.onDisabled()
        assertEquals(ClipGate.Wants(false, false), g.wants())
        assertFalse(g.shareSession)
        assertFalse(g.shown)
    }

    // ── 发送后的收尾：对方取完（在途归零）再留 2 秒，最长到租期 ──

    /** 会话里从没成功过：失败立即结束（文字图片一样） */
    @Test
    fun failureWithoutSuccessEndsImmediately() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        assertEquals(ended, g.onSendDone(t, false))
    }

    /** 文本成功、对方还没取完：一直保活，页面关闭也不收 */
    @Test
    fun textSuccessWithPendingStaysAlive() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        var e = g.onSendDone(t, true)
        assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e)
        assertEquals(emptyList<Effect>(), g.onShareEnd())
        for (i in 1..60) {
            now = i * poll
            e = g.onShareDrainTimer(seqOf(e), 1)
            assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e)
        }
        assertTrue(g.running)
        assertTrue(g.shareSession)
    }

    /** 在途归零后满 2 秒才收；中途又有在途则重新计 */
    @Test
    fun zeroPendingEndsAfterTail() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        var e = g.onSendDone(t, true)
        g.onShareEnd()
        now = 1_000
        e = g.onShareDrainTimer(seqOf(e), 0) // 从此刻起为 0
        now = 2_000
        e = g.onShareDrainTimer(seqOf(e), 1) // 又在途：清零
        now = 3_000
        e = g.onShareDrainTimer(seqOf(e), 0)
        now = 3_000 + tail - 1
        e = g.onShareDrainTimer(seqOf(e), 0)
        assertTrue(g.running)
        now = 3_000 + tail
        assertEquals(ended, g.onShareDrainTimer(seqOf(e), 0))
        assertFalse(g.shareSession)
    }

    /** 一直有在途：到租期上限强制收（轮询或租期定时器先到都一样） */
    @Test
    fun leaseCapForcesEndWhilePending() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        val e = g.onSendDone(t, true)
        now = lease
        assertEquals(ended, g.onShareDrainTimer(seqOf(e), 3))

        val g2 = shareGate()
        now = 0
        g2.onShareStart()
        val t2 = g2.tryBeginSend()!!
        g2.onSendDone(t2, true)
        now = lease
        assertEquals(
            listOf(Effect.CancelLease, Effect.CancelDrain, Effect.Stop, Effect.Watch(false)),
            g2.onShareLeaseTimer(),
        )
    }

    /** 多张连发：每张成功都重新计，收尾中途开始的发送期间不收 */
    @Test
    fun eachSuccessRestartsDrain() {
        val g = shareGate()
        g.onShareStart()
        var e = g.onSendDone(g.tryBeginSend()!!, true)
        now = 1_000
        e = g.onShareDrainTimer(seqOf(e), 0)
        now = 2_000
        e = g.onShareDrainTimer(seqOf(e), 0)
        val s = seqOf(e)
        now = 2_500
        val t = g.tryBeginSend()!! // 收尾轮询还排着
        now = 3_000
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(s, 0)) // 发送中不收
        now = 3_500
        e = g.onSendDone(t, true)
        assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e)
        now = 4_500
        e = g.onShareDrainTimer(seqOf(e), 0)
        now = 4_500 + tail - 1
        e = g.onShareDrainTimer(seqOf(e), 0)
        assertTrue(g.running)
        now = 4_500 + tail
        assertEquals(ended, g.onShareDrainTimer(seqOf(e), 0))
    }

    /** 收尾轮询还没到点就又发成功一张：撤掉旧的再排 */
    @Test
    fun successWhileDrainPendingReschedules() {
        val g = shareGate()
        g.onShareStart()
        val first = g.onSendDone(g.tryBeginSend()!!, true)
        val e = g.onSendDone(g.tryBeginSend()!!, true)
        assertEquals(listOf(Effect.CancelDrain, Effect.ScheduleDrain(poll, seqOf(e))), e)
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(seqOf(first), 0)) // 旧序号不算数
    }

    /** 成功过之后某张失败：前面的可能还在取，收尾而不是立即结束 */
    @Test
    fun failureAfterSuccessDrains() {
        val g = shareGate()
        g.onShareStart()
        g.onSendDone(g.tryBeginSend()!!, true)
        val e = g.onSendDone(g.tryBeginSend()!!, false)
        assertEquals(listOf(Effect.CancelDrain, Effect.ScheduleDrain(poll, seqOf(e))), e)
        assertTrue(g.running)
    }

    /** 重进页面撤掉收尾；再离开重新收尾，迟到的旧轮询结果不算数 */
    @Test
    fun reenterCancelsDrainAndLeaveRestartsIt() {
        val g = shareGate()
        g.onShareStart()
        val old = g.onSendDone(g.tryBeginSend()!!, true)
        assertEquals(listOf(Effect.ScheduleLease(lease), Effect.CancelDrain), g.onShareStart())
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(seqOf(old), 0))
        val e = g.onShareEnd()
        assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e)
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(seqOf(old), 0))
        assertTrue(g.running)
    }

    /** 发送中页面关闭：成功进入收尾，失败（之前没成功过）立即结束 */
    @Test
    fun endDuringSendingWaitsForResult() {
        for (ok in listOf(true, false)) {
            val g = shareGate()
            g.onShareStart()
            val t = g.tryBeginSend()!!
            assertEquals(emptyList<Effect>(), g.onShareEnd())
            val e = g.onSendDone(t, ok)
            if (ok) assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e) else assertEquals(ended, e)
        }
    }

    /** 收尾结束后下一张被拒（页面要重新 start） */
    @Test
    fun drainEndRejectsNextSend() {
        val g = shareGate()
        g.onShareStart()
        var e = g.onSendDone(g.tryBeginSend()!!, true)
        now = 1_000
        e = g.onShareDrainTimer(seqOf(e), 0)
        now = 1_000 + tail
        assertEquals(ended, g.onShareDrainTimer(seqOf(e), 0))
        assertNull(g.tryBeginSend())
    }

    /** 在途份数查不出（null）：当作仍有在途，不收；租期到了照样强制收 */
    @Test
    fun unknownPendingKeepsAliveUntilLease() {
        val g = shareGate()
        g.onShareStart()
        var e = g.onSendDone(g.tryBeginSend()!!, true)
        g.onShareEnd()
        for (i in 1..10) {
            now = i * poll
            e = g.onShareDrainTimer(seqOf(e), null)
            assertEquals(listOf(Effect.ScheduleDrain(poll, seqOf(e))), e)
        }
        // 归零之前的「未知」不算归零：之后归零仍要再等满收尾
        now = 11 * poll
        e = g.onShareDrainTimer(seqOf(e), 0)
        now = 11 * poll + tail - 1
        e = g.onShareDrainTimer(seqOf(e), null)
        now = 11 * poll + tail
        e = g.onShareDrainTimer(seqOf(e), 0)
        assertTrue(g.running)
        now = lease
        assertEquals(ended, g.onShareDrainTimer(seqOf(e), null))
        assertFalse(g.shareSession)
    }

    /** 收尾期间同步剪贴板被关：立即收，并撤掉收尾轮询 */
    @Test
    fun disabledDuringDrainEndsImmediately() {
        val g = shareGate()
        g.onShareStart()
        val e = g.onSendDone(g.tryBeginSend()!!, true)
        g.onShareEnd()
        assertEquals(
            listOf(Effect.CancelLease, Effect.CancelDrain, Effect.Stop, Effect.Watch(false)),
            g.onDisabled(),
        )
        assertFalse(g.shareSession)
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(seqOf(e), 0))
    }

    /** 收尾期间租期定时器先到（在途一直不归零）：强制收，迟到的轮询结果不再起作用 */
    @Test
    fun leaseTimerFirstDuringDrainForcesEnd() {
        val g = shareGate()
        g.onShareStart()
        var e = g.onSendDone(g.tryBeginSend()!!, true)
        g.onShareEnd()
        now = poll
        e = g.onShareDrainTimer(seqOf(e), 2)
        now = lease
        assertEquals(
            listOf(Effect.CancelLease, Effect.CancelDrain, Effect.Stop, Effect.Watch(false)),
            g.onShareLeaseTimer(),
        )
        assertEquals(emptyList<Effect>(), g.onShareDrainTimer(seqOf(e), 2))
        assertFalse(g.running)
    }

    // ── 互传文件（开关 any-file）：接收页与传输保活 ──

    /** 有传输没结束：键盘收起不排延迟停止、熄屏也不停，交给核心的是分享那一路；都结束了立即停 */
    @Test
    fun transferHoldKeepsEngineThroughHideAndScreenOff() {
        val g = lanGate()
        g.onShown()
        assertEquals(emptyList<Effect>(), g.onTransferHold(true))
        assertEquals(ClipGate.Wants(kb = true, share = true), g.wants())
        assertEquals(emptyList<Effect>(), g.onHidden())
        assertEquals(emptyList<Effect>(), g.onScreen(false))
        assertTrue(g.running)
        assertEquals(ClipGate.Wants(kb = false, share = true), g.wants())
        // 重复报同一状态什么也不做
        assertEquals(emptyList<Effect>(), g.onTransferHold(true))
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onTransferHold(false))
        assertFalse(g.running)
    }

    /** 键盘没显示时来了待确认（核心在分享会话里报来）：保活拉起；没有局域网时不起 */
    @Test
    fun transferHoldStartsEngineButNotWithoutLan() {
        val g = lanGate()
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onTransferHold(true))
        g.onNetwork(Net.NO_LAN)
        assertFalse(g.running)
        assertTrue(g.watching)
        assertEquals(listOf(Effect.Start), g.onNetwork(Net.LAN))
    }

    /** 分享页发出的文件还在传：页面关了、租期到了会话收掉，引擎仍由传输保活；传完才停 */
    @Test
    fun outgoingTransferOutlivesShareLease() {
        val g = shareGate()
        g.onShareStart()
        val token = g.tryBeginSend()!!
        g.onSendDone(token, ok = true)
        g.onTransferHold(true)
        g.onShareEnd()
        now += lease
        // 租期到：会话结束（撤租期、撤收尾），引擎不停
        val e = g.onShareLeaseTimer()
        assertFalse(e.contains(Effect.Stop))
        assertFalse(g.shareSession)
        assertTrue(g.running)
        assertEquals(ClipGate.Wants(kb = false, share = true), g.wants())
        // 传输结束（完成或取消）：立即停
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onTransferHold(false))
    }

    /** 接收页开着：同分享页，要亮屏；关掉没有别的理由就立即停 */
    @Test
    fun transferPageRunsEngineWhileOpen() {
        val g = lanGate()
        assertEquals(listOf(Effect.Start, Effect.Watch(true)), g.onTransferPage(true))
        assertEquals(ClipGate.Wants(kb = false, share = true), g.wants())
        assertEquals(listOf(Effect.Stop), g.onScreen(false))
        assertEquals(listOf(Effect.Start), g.onScreen(true))
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onTransferPage(false))
        // 页面开着时键盘收起不排延迟停止
        g.onShown()
        g.onTransferPage(true)
        assertEquals(emptyList<Effect>(), g.onHidden())
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onTransferPage(false))
    }

    /** 同步剪贴板关了：接收页与保活一起收，不会因为它们又起引擎 */
    @Test
    fun disabledClearsTransferPageAndHold() {
        val g = lanGate()
        g.onTransferPage(true)
        g.onTransferHold(true)
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onDisabled())
        assertFalse(g.transferPage)
        assertFalse(g.transferHold)
        assertFalse(g.running)
        assertEquals(ClipGate.Wants(kb = false, share = false), g.wants())
    }
}
