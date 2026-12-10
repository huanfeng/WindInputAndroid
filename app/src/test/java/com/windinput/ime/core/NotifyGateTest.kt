package com.windinput.ime.core

import android.app.NotificationManager
import com.windinput.ime.settings.ClipSyncModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifyGateTest {

    private val t = 33
    private val old = 30

    @Test
    fun grantedAndEnabled_allowed() {
        assertTrue(NotifyGate.allowed(t, appEnabled = true, permissionGranted = true))
    }

    @Test
    fun noPermissionOn13Plus_notAllowed() {
        assertFalse(NotifyGate.allowed(t, appEnabled = true, permissionGranted = false))
    }

    @Test
    fun noPermissionBelow13_stillAllowed() {
        assertTrue(NotifyGate.allowed(old, appEnabled = true, permissionGranted = false))
    }

    @Test
    fun appNotificationsOff_notAllowed() {
        assertFalse(NotifyGate.allowed(old, appEnabled = false, permissionGranted = true))
    }

    @Test
    fun channelBlocked_notAllowed() {
        assertFalse(NotifyGate.allowed(t, true, true, NotificationManager.IMPORTANCE_NONE))
        assertTrue(NotifyGate.allowed(t, true, true, NotificationManager.IMPORTANCE_DEFAULT))
        assertTrue(NotifyGate.allowed(t, true, true, null))
    }

    @Test
    fun askPermissionOnlyOn13PlusWhenMissing() {
        assertTrue(NotifyGate.shouldAskPermission(t, false))
        assertFalse(NotifyGate.shouldAskPermission(t, true))
        assertFalse(NotifyGate.shouldAskPermission(old, false))
    }

    @Test
    fun filesInfoKeepsBackgroundAdviceInInfoNotSummary() {
        assertTrue("后台" in ClipSyncModel.FILES_INFO)
        assertEquals(false, "后台" in ClipSyncModel.FILES_DESC)
        assertTrue(ClipSyncModel.FILES_DESC.length <= 20)
        assertTrue(ClipSyncModel.FILES_NOTIFY_OFF.length <= 20)
    }
}
