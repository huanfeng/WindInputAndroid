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
    private val grace = ClipGate.SHARE_GRACE_MS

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

    /** 文本发送成功、失败都立即结束 */
    @Test
    fun textDoneAndFailureEndImmediately() {
        for (ok in listOf(true, false)) {
            val g = shareGate()
            g.onShareStart()
            val t = g.tryBeginSend()!!
            assertEquals(
                listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
                g.onSendDone(t, image = false, ok = ok),
            )
        }
    }

    /** 图片失败立即结束 */
    @Test
    fun imageFailureEndsImmediately() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onSendDone(t, true, false))
    }

    /** 图片成功后留 20 秒宽限；期间页面关闭不理会，到点才停 */
    @Test
    fun imageSuccessGraceThenEnd() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        assertEquals(listOf(Effect.ScheduleGrace(grace)), g.onSendDone(t, true, true))
        assertEquals(emptyList<Effect>(), g.onShareEnd())
        assertTrue(g.running)
        now = grace
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onShareGraceTimer())
        assertFalse(g.running)
    }

    /** 宽限期内新的 start 取消延迟结束 */
    @Test
    fun startDuringGraceCancelsIt() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        g.onSendDone(t, true, true)
        assertEquals(listOf(Effect.ScheduleLease(lease), Effect.CancelGrace), g.onShareStart())
        assertEquals(emptyList<Effect>(), g.onShareGraceTimer())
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
        g.onSendDone(t!!, true, true)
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
        assertEquals(emptyList<Effect>(), g.onSendDone(t, true, true))
    }

    // ── 3b：审查修复 ──

    /** 发送中页面关闭：会话保留，图片成功走宽限 */
    @Test
    fun endDuringSendingImageGetsGrace() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        assertEquals(emptyList<Effect>(), g.onShareEnd())
        assertTrue(g.running)
        assertEquals(listOf(Effect.ScheduleGrace(grace)), g.onSendDone(t, true, true))
        assertTrue(g.running)
    }

    /** 发送中页面关闭：文本成功、失败立即结束 */
    @Test
    fun endDuringSendingTextEnds() {
        for (ok in listOf(true, false)) {
            val g = shareGate()
            g.onShareStart()
            val t = g.tryBeginSend()!!
            g.onShareEnd()
            assertEquals(
                listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
                g.onSendDone(t, false, ok),
            )
        }
    }

    /** 宽限被重进取消后再离开：仍按原截止，不重新给 20 秒也不立即停 */
    @Test
    fun graceDeadlineSurvivesReenter() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        g.onSendDone(t, true, true) // 截止 = 20s
        now = 5_000
        g.onShareStart() // 重进，取消待结束
        now = 8_000
        assertEquals(listOf(Effect.ScheduleGrace(grace - 8_000)), g.onShareEnd())
        assertTrue(g.running)
        now = grace
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onShareGraceTimer(),
        )
    }

    /** 宽限已过再离开：立即结束 */
    @Test
    fun graceDeadlinePassedEndsImmediately() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        g.onSendDone(t, true, true)
        g.onShareStart()
        now = grace + 1
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onShareEnd(),
        )
    }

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
        assertEquals(emptyList<Effect>(), g.onSendDone(old, false, true))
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

    /** 宽限期内租期到点：强制结束并撤掉宽限定时器 */
    @Test
    fun leaseExpiryDuringGraceCancelsGrace() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        g.onSendDone(t, true, true)
        now = lease
        assertEquals(
            listOf(Effect.CancelLease, Effect.CancelGrace, Effect.Stop, Effect.Watch(false)),
            g.onShareLeaseTimer(),
        )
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

    /** 连发 5 张，每张间隔 8 秒、总长超过 20 秒：会话一直在，旧宽限定时器到点只会顺延 */
    @Test
    fun multiImageSessionSurvivesFirstGrace() {
        val g = shareGate()
        g.onShareStart()
        var pendingTimerAt = Long.MAX_VALUE
        for (i in 0 until 5) {
            now = i * 8_000L
            if (now >= pendingTimerAt) {
                // 旧定时器到点（真实环境里会被后一次排程顶掉，这里照样放它走一遍）
                val e = g.onShareGraceTimer()
                assertTrue(e.none { it == Effect.Stop })
                pendingTimerAt = Long.MAX_VALUE
            }
            val t = g.tryBeginSend()!!
            now += 4_000
            val e = g.onSendDone(t, true, true)
            assertEquals(listOf(Effect.ScheduleGrace(grace)), e)
            pendingTimerAt = now + grace
            assertTrue(g.running)
        }
        // 最后一张之后 20 秒才收
        now = 4 * 8_000L + 4_000 + grace
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onShareGraceTimer(),
        )
    }

    /** 宽限在两张之间到点：会话收掉，下一张 tryBeginSend 被拒（页面要重新 start） */
    @Test
    fun graceExpiresBetweenImages() {
        val g = shareGate()
        g.onShareStart()
        val t = g.tryBeginSend()!!
        g.onSendDone(t, true, true)
        now = grace
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onShareGraceTimer(),
        )
        assertNull(g.tryBeginSend())
    }

    /** 宽限在某张发送中途到点：先不收，交给 onSendDone；图片成功重排宽限 */
    @Test
    fun graceExpiresDuringSendImageOk() {
        val g = shareGate()
        g.onShareStart()
        val t1 = g.tryBeginSend()!!
        g.onSendDone(t1, true, true)
        now = 15_000
        val t2 = g.tryBeginSend()!!
        now = grace
        assertEquals(emptyList<Effect>(), g.onShareGraceTimer())
        assertTrue(g.running)
        now = grace + 3_000
        assertEquals(listOf(Effect.ScheduleGrace(grace)), g.onSendDone(t2, true, true))
        assertTrue(g.running)
    }

    /** 宽限在发送中途到点，随后这张失败：立即结束 */
    @Test
    fun graceExpiresDuringSendThenFails() {
        val g = shareGate()
        g.onShareStart()
        val t1 = g.tryBeginSend()!!
        g.onSendDone(t1, true, true)
        now = 15_000
        val t2 = g.tryBeginSend()!!
        now = grace
        g.onShareGraceTimer()
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onSendDone(t2, true, false),
        )
    }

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
            g.onSendDone(t, true, true),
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
}
