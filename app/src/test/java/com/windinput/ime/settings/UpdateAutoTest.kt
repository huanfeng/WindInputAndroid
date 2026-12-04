package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateAutoTest {
    private val day = 24 * 60 * 60L

    @Test fun offNeverDue() {
        assertFalse(UpdateAuto.due(false, 0, 10 * day))
    }

    @Test fun dueOnlyAfterADay() {
        assertFalse(UpdateAuto.due(true, 100, 100 + day - 1))
        assertTrue(UpdateAuto.due(true, 100, 100 + day))
        assertTrue(UpdateAuto.due(true, 0, 5 * day))
    }

    @Test fun clockWentBackwardsStillDue() {
        assertTrue(UpdateAuto.due(true, 1_000_000, 500))
    }

    @Test fun labelsMatchChannels() {
        assertEquals(2, UpdateAuto.CHANNEL_LABELS.size)
    }
}
