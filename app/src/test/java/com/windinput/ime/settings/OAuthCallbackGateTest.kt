package com.windinput.ime.settings

import com.windinput.ime.settings.OAuthCallbackGate.Delivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthCallbackGateTest {

    @Test
    fun liveSessionGetsCallbackOnce() {
        val g = OAuthCallbackGate()
        assertFalse(g.register(1))
        g.arm(1)
        assertEquals(Delivery.DELIVER, g.take())
        // 重复投递：第二次不转交
        assertEquals(Delivery.IGNORE, g.take())
    }

    @Test
    fun nothingPendingIgnored() {
        val g = OAuthCallbackGate()
        g.register(1)
        assertEquals(Delivery.IGNORE, g.take())
        g.arm(1)
        g.disarm(1)
        assertEquals(Delivery.IGNORE, g.take())
    }

    @Test
    fun sessionGoneIsInterruptedAndNextOwnerClearsIt() {
        val g = OAuthCallbackGate()
        g.register(1)
        g.arm(1)
        // 设置页被回收或重建：旧界面状态注销，回跳不转交
        g.unregister(1)
        assertEquals(Delivery.INTERRUPTED, g.take())
        // 新界面状态发现遗留会话：清掉（调用方发 login_cancel 并提示）
        assertTrue(g.register(2))
        assertEquals(Delivery.IGNORE, g.take())
        assertFalse(g.register(3))
    }

    @Test
    fun rebuiltWithoutUnregisterStillStale() {
        val g = OAuthCallbackGate()
        g.register(1)
        g.arm(1)
        assertTrue(g.register(2))
        assertEquals(Delivery.IGNORE, g.take())
    }

    @Test
    fun othersCannotDisarmOrUnregister() {
        val g = OAuthCallbackGate()
        g.register(1)
        g.arm(1)
        g.disarm(2)
        g.unregister(2)
        assertEquals(Delivery.DELIVER, g.take())
    }

    /** 回跳路径合格才问门禁（之后都回到设置页，含 IGNORE）；路径不对什么也不做 */
    @Test
    fun callbackDeliveryOnlyForValidPath() {
        var asked = 0
        val take = {
            asked++
            Delivery.IGNORE
        }
        assertEquals(Delivery.IGNORE, callbackDelivery("com.windinput.ime:/oauth/callback?code=c&state=s", take))
        assertEquals(1, asked)
        assertEquals(null, callbackDelivery("com.windinput.ime:/other", take))
        assertEquals(null, callbackDelivery(null, take))
        assertEquals(1, asked)
    }
}
