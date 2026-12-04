package com.windinput.ime.panels

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPanelTileTest {
    @Test
    fun `引擎状态未到时不摆简繁格`() {
        assertFalse(QuickPanelWindow.s2tTileVisible(null))
    }

    @Test
    fun `简繁关着不摆`() {
        assertFalse(QuickPanelWindow.s2tTileVisible(false))
    }

    @Test
    fun `简繁开着才摆`() {
        assertTrue(QuickPanelWindow.s2tTileVisible(true))
    }
}
