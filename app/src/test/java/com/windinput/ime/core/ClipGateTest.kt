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
}
