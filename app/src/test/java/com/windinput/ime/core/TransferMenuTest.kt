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

    /** 分组：待本机确认的、进行中的（含等对方接收）、已结束的；空组不出 */
    @Test
    fun groupsByState() {
        val g = TransferMenu.groups(board().items())
        assertEquals(listOf(TransferMenu.Group.AWAITING, TransferMenu.Group.LIVE, TransferMenu.Group.RECENT), g.map { it.first })
        assertEquals(listOf("p"), g[0].second.map { it.id })
        assertEquals(listOf("s"), g[1].second.map { it.id })
        assertEquals(setOf("d", "f", "o"), g[2].second.map { it.id }.toSet())
        assertTrue(TransferMenu.groups(emptyList()).isEmpty())
        val onlyEnded = TransferBoard().apply { onState("d", State.DONE, "", "d.png", 5, "书房", false, 0) }
        assertEquals(listOf(TransferMenu.Group.RECENT), TransferMenu.groups(onlyEnded.items()).map { it.first })
    }

    @Test
    fun subtitlePerState() {
        val b = board()
        val label: (State) -> String = { it.name }
        assertEquals("来自 书房 · 1 B · 9000 秒后过期", TransferMenu.subtitle(b.get("p")!!, 0, "书房", label))
        assertEquals("发给 书房 · 1 B · 等待对方接收", TransferMenu.subtitle(b.get("s")!!, 0, "书房", label))
        assertEquals("来自 书房 · 5 B · DONE", TransferMenu.subtitle(b.get("d")!!, 0, "书房", label))
        assertEquals("来自 书房 · 5 B · FAILED：断了", TransferMenu.subtitle(b.get("f")!!, 0, "书房", label))
        assertEquals("发给 书房 · 5 B · DONE", TransferMenu.subtitle(b.get("o")!!, 0, "书房", label))
        b.onProgress("s", 2048, 4096, 0)
        assertEquals("发给 书房 · 4 KB · 50%", TransferMenu.subtitle(b.get("s")!!, 0, "书房", label))
    }

    /** 已结束的才有菜单；打开文件要有 URI，所在文件夹只给收到的；复制文件名都有 */
    @Test
    fun endedActions() {
        val b = board()
        assertTrue(TransferMenu.actions(b.get("p")!!).isEmpty())
        assertTrue(TransferMenu.actions(b.get("s")!!).isEmpty())
        assertEquals(listOf(TransferMenu.Action.OPEN_FOLDER, TransferMenu.Action.COPY_NAME), TransferMenu.actions(b.get("d")!!))
        b.setOpen("d", "content://x/1", "image/png")
        assertEquals(listOf(TransferMenu.Action.OPEN_FILE, TransferMenu.Action.OPEN_FOLDER, TransferMenu.Action.COPY_NAME), TransferMenu.actions(b.get("d")!!))
        assertEquals(listOf(TransferMenu.Action.COPY_NAME), TransferMenu.actions(b.get("f")!!))
        assertEquals(listOf(TransferMenu.Action.COPY_NAME), TransferMenu.actions(b.get("o")!!))
    }

    @Test
    fun kindByExtension() {
        assertEquals(TransferMenu.Kind.IMAGE, TransferMenu.kindOf("a.JPG"))
        assertEquals(TransferMenu.Kind.AUDIO, TransferMenu.kindOf("a.b.mp3"))
        assertEquals(TransferMenu.Kind.VIDEO, TransferMenu.kindOf("clip.mp4"))
        assertEquals(TransferMenu.Kind.DOC, TransferMenu.kindOf("报告.pdf"))
        assertEquals(TransferMenu.Kind.OTHER, TransferMenu.kindOf("setup.exe"))
        assertEquals(TransferMenu.Kind.OTHER, TransferMenu.kindOf("README"))
        assertEquals(TransferMenu.Kind.OTHER, TransferMenu.kindOf("archive."))
    }
}
