package com.windinput.ime.core

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT as DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED as ENABLED
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferFeatureTest {

    @Test
    fun clipSyncOff_hidesAllShareEntries() {
        assertEquals(DEFAULT to DEFAULT, TransferFeature.shareEntryStates(clipEnabled = false, anyFile = false))
        assertEquals(DEFAULT to DEFAULT, TransferFeature.shareEntryStates(clipEnabled = false, anyFile = true))
    }

    @Test
    fun clipSyncOn_enablesExactlyOneShareEntry() {
        assertEquals(ENABLED to DEFAULT, TransferFeature.shareEntryStates(clipEnabled = true, anyFile = false))
        assertEquals(DEFAULT to ENABLED, TransferFeature.shareEntryStates(clipEnabled = true, anyFile = true))
    }
}
