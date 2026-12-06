package com.windinput.ime.core

import com.windinput.ime.core.TransferPolicy.Fg
import org.junit.Assert.assertEquals
import org.junit.Test

/** 前台服务的起停与互传文案的纯判定 */
class TransferPolicyTest {

    /** 只在有传输进行时存在：有进行中的起 / 刷新，没有了停；待确认的不算 */
    @Test
    fun foregroundLifecycle() {
        assertEquals(Fg.START, TransferPolicy.foreground(active = 1, running = false))
        assertEquals(Fg.UPDATE, TransferPolicy.foreground(active = 2, running = true))
        assertEquals(Fg.STOP, TransferPolicy.foreground(active = 0, running = true))
        assertEquals(Fg.NONE, TransferPolicy.foreground(active = 0, running = false))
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
