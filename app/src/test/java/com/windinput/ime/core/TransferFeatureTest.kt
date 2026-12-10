package com.windinput.ime.core

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT as DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED as ENABLED
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferFeatureTest {

    /** 分享入口的判据：总开关与文件互传都开 */
    @Test
    fun shareCriterionIsEnabledAndFiles() {
        fun active(c: com.windinput.ime.settings.SyncModel.Clip) = c.enabled && c.files
        assertEquals(true, active(com.windinput.ime.settings.SyncModel.Clip(enabled = true, files = true)))
        assertEquals(false, active(com.windinput.ime.settings.SyncModel.Clip(enabled = true, files = false)))
        assertEquals(false, active(com.windinput.ime.settings.SyncModel.Clip(enabled = false, files = true)))
    }

    @Test
    fun filesInactive_hidesAllShareEntries() {
        assertEquals(DEFAULT to DEFAULT, TransferFeature.shareEntryStates(filesActive = false, anyFile = false))
        assertEquals(DEFAULT to DEFAULT, TransferFeature.shareEntryStates(filesActive = false, anyFile = true))
    }

    @Test
    fun filesActive_enablesExactlyOneShareEntry() {
        assertEquals(ENABLED to DEFAULT, TransferFeature.shareEntryStates(filesActive = true, anyFile = false))
        assertEquals(DEFAULT to ENABLED, TransferFeature.shareEntryStates(filesActive = true, anyFile = true))
    }
}
