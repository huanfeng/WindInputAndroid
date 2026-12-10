package com.windinput.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchSelectKeysTest {
    @Test
    fun off_and_unknown_bind_nothing() {
        assertEquals("", TouchSelectKeys.bindings(TouchSelectKeys.OFF))
        assertEquals("", TouchSelectKeys.bindings(null))
        assertEquals("", TouchSelectKeys.bindings("nonsense"))
    }

    @Test
    fun presets_map_to_key_action_pairs() {
        assertEquals(",=select:2", TouchSelectKeys.bindings("comma"))
        assertEquals(".=select:2", TouchSelectKeys.bindings("period"))
        assertEquals(",=select:2 .=select:3", TouchSelectKeys.bindings("comma_period"))
    }
}
