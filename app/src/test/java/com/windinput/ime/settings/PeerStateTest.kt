package com.windinput.ime.settings

import com.windinput.ime.R
import com.windinput.ime.settings.PeerState.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.wind_android.ShareResult

class PeerStateTest {
    @Test
    fun stateAndUsable() {
        assertEquals(State.OK, PeerState.of(files = true, compat = true))
        assertEquals(State.NO_FILES, PeerState.of(files = false, compat = true))
        assertEquals(State.NEED_UPGRADE, PeerState.of(files = false, compat = false))
        assertEquals("不兼容优先于没开文件互传", State.NEED_UPGRADE, PeerState.of(files = true, compat = false))
        assertTrue(PeerState.usable(files = true, compat = true))
        assertFalse("files=false 不可选", PeerState.usable(files = false, compat = true))
        assertFalse("compat=false 不可选", PeerState.usable(files = true, compat = false))
    }

    @Test
    fun noteAndAllUnusableHint() {
        assertNull(PeerState.noteRes(State.OK))
        assertEquals(R.string.share_peer_no_files, PeerState.noteRes(State.NO_FILES))
        assertEquals(R.string.share_peer_upgrade, PeerState.noteRes(State.NEED_UPGRADE))
        assertNull(PeerState.allUnusableHintRes(emptyList()))
        assertNull(PeerState.allUnusableHintRes(listOf(State.NO_FILES, State.OK)))
        assertEquals(R.string.share_all_no_files, PeerState.allUnusableHintRes(listOf(State.NO_FILES)))
        assertEquals(R.string.share_all_no_files, PeerState.allUnusableHintRes(listOf(State.NEED_UPGRADE, State.NO_FILES)))
        assertEquals(R.string.share_all_need_upgrade, PeerState.allUnusableHintRes(listOf(State.NEED_UPGRADE, State.NEED_UPGRADE)))
    }

    @Test
    fun everyShareResultMapsToItsOwnText() {
        val all = listOf(
            ShareResult.Ok, ShareResult.NoPeer, ShareResult.Offline, ShareResult.TooLarge(1u), ShareResult.TooLong(1u),
            ShareResult.Disabled, ShareResult.FilesOff, ShareResult.PeerNoFiles, ShareResult.PeerIncompatible,
            ShareResult.NotRunning, ShareResult.Empty, ShareResult.Failed,
        )
        val ids = all.map { PeerState.resultRes(it) }
        assertEquals(0, ids[0])
        assertEquals("除 Ok 外每个值各有自己的文案", all.size - 1, ids.drop(1).toSet().size)
        assertEquals(R.string.share_err_files_off, PeerState.resultRes(ShareResult.FilesOff))
        assertEquals(R.string.share_err_disabled, PeerState.resultRes(ShareResult.Disabled))
        assertEquals(R.string.share_err_peer_no_files, PeerState.resultRes(ShareResult.PeerNoFiles))
        assertEquals(R.string.share_err_peer_incompatible, PeerState.resultRes(ShareResult.PeerIncompatible))
    }
}
