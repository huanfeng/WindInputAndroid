package com.windinput.ime.core

import com.windinput.ime.core.ClipGate.Effect
import com.windinput.ime.core.ClipGate.Net
import com.windinput.ime.core.ClipGate.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertEquals(emptyList<Effect>(), g.onShareLeaseTimer())
        assertTrue(g.running)
        now = lease
        assertEquals(listOf(Effect.Stop, Effect.Watch(false)), g.onShareLeaseTimer())
        assertFalse(g.shareSession)
    }

    @Test
    fun renewalExtendsLease() {
        val g = shareGate()
        g.onShareStart()
        now = lease - 10
        assertEquals(listOf(Effect.ScheduleLease(lease)), g.onShareStart())
        now = lease + 5
        assertEquals(emptyList<Effect>(), g.onShareLeaseTimer())
        assertTrue(g.running)
    }

    /** 文本发送成功、失败都立即结束 */
    @Test
    fun textDoneAndFailureEndImmediately() {
        for (ok in listOf(true, false)) {
            val g = shareGate()
            g.onShareStart()
            assertTrue(g.tryBeginSend())
            assertEquals(
                listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
                g.onSendDone(image = false, ok = ok),
            )
        }
    }

    /** 图片失败立即结束 */
    @Test
    fun imageFailureEndsImmediately() {
        val g = shareGate()
        g.onShareStart()
        g.tryBeginSend()
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onSendDone(true, false))
    }

    /** 图片成功后留 20 秒宽限；期间页面关闭不理会，到点才停 */
    @Test
    fun imageSuccessGraceThenEnd() {
        val g = shareGate()
        g.onShareStart()
        g.tryBeginSend()
        assertEquals(listOf(Effect.ScheduleGrace(grace)), g.onSendDone(true, true))
        assertEquals(emptyList<Effect>(), g.onShareEnd())
        assertTrue(g.running)
        assertEquals(listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)), g.onShareGraceTimer())
        assertFalse(g.running)
    }

    /** 宽限期内新的 start 取消延迟结束 */
    @Test
    fun startDuringGraceCancelsIt() {
        val g = shareGate()
        g.onShareStart()
        g.tryBeginSend()
        g.onSendDone(true, true)
        assertEquals(listOf(Effect.ScheduleLease(lease), Effect.CancelGrace), g.onShareStart())
        assertEquals(emptyList<Effect>(), g.onShareGraceTimer())
        assertTrue(g.running)
    }

    /** 同一会话不得并发再发 */
    @Test
    fun noConcurrentSend() {
        val g = shareGate()
        assertFalse(g.tryBeginSend()) // 没有会话
        g.onShareStart()
        assertTrue(g.tryBeginSend())
        assertTrue(g.sending)
        assertFalse(g.tryBeginSend())
        g.onSendDone(true, true)
        assertFalse(g.sending)
        assertTrue(g.tryBeginSend())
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

    /** 服务销毁连分享会话一起收掉 */
    @Test
    fun destroyEndsShare() {
        val g = shareGate()
        g.onShareStart()
        assertEquals(
            listOf(Effect.CancelLease, Effect.Stop, Effect.Watch(false)),
            g.onDestroy(),
        )
        assertFalse(g.shareSession)
    }
}
