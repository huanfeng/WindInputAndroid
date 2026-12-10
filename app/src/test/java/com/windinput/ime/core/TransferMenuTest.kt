package com.windinput.ime.core

import android.os.Build
import com.windinput.ime.core.TransferBoard.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 接收页：清空记录的判定与逐条操作的可用性 */
class TransferMenuTest {

    private fun board(): TransferBoard = TransferBoard().apply {
        onPending("p", "书房", "p.zip", 1, 9_000_000, false, 0)
        onSent("s", "s.txt", 1, "书房", 0)
        onState("d", State.DONE, "", "d.png", 5, "书房", false, 0)
        onState("f", State.FAILED, "断了", "f.png", 5, "书房", false, 0)
        onState("o", State.DONE, "", "o.png", 5, "书房", true, 0)
    }

    @Test
    fun clearDisabledWithoutEnded() {
        val b = TransferBoard()
        b.onPending("p", "书房", "p.zip", 1, 9_000_000, false, 0)
        assertFalse(TransferMenu.canClear(b.items()))
        assertFalse(TransferMenu.canClear(emptyList()))
        assertTrue(TransferMenu.canClear(board().items()))
    }

    /** 清空只清已结束的；进行中与待确认的保留 */
    @Test
    fun clearEndedKeepsLive() {
        val b = board()
        assertEquals(3, b.clearEnded())
        assertEquals(setOf("p", "s"), b.items().map { it.id }.toSet())
        assertFalse(b.hasEnded())
        assertEquals(0, b.clearEnded())
    }

    @Test
    fun openOnlyForReceivedDone() {
        val b = board()
        assertTrue(TransferMenu.canOpenFolder(b.get("d")!!))
        assertFalse(TransferMenu.canOpenFolder(b.get("f")!!))
        assertFalse(TransferMenu.canOpenFolder(b.get("o")!!))
        assertFalse(TransferMenu.canOpenFolder(b.get("p")!!))
    }

    @Test
    fun openFileNeedsUri() {
        val b = board()
        assertFalse(TransferMenu.canOpenFile(b.get("d")!!))
        assertTrue(b.setOpen("d", "content://x/1", "image/png"))
        assertTrue(TransferMenu.canOpenFile(b.get("d")!!))
        // 之后的迟到状态不抹掉 URI
        b.onState("d", State.CANCELLED, "", "d.png", 5, "书房", false, 1)
        assertEquals("content://x/1", b.get("d")!!.openUri)
    }

    @Test
    fun folderOnlyPlanHasNoFileStep() {
        val steps = ReceiveOpen.plan(ReceiveOpen.MODE_FILE, Build.VERSION_CODES.R, hasFile = false)
        assertFalse(ReceiveOpen.Step.FILE_VIEW in steps)
        assertEquals(ReceiveOpen.Step.DIR_VIEW, steps.first())
        assertFalse(ReceiveOpen.Step.FILE_VIEW in ReceiveOpen.plan(ReceiveOpen.MODE_DIR, Build.VERSION_CODES.R, hasFile = false))
    }
}
