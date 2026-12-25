package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** 「清空按键习惯」那一行的说明：没学过、学了一些、数到模型上限三种说法。 */
class TouchHabitSummaryTest {
    @Test
    fun wording() {
        assertEquals("还没有记下按键落点", touchHabitSummary(0))
        assertEquals("已记下 37 次按键的落点", touchHabitSummary(37))
        assertEquals("已记下最近 400 次按键的落点", touchHabitSummary(400))
    }
}
