package com.windinput.ime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 分享文件的临时拷贝：残留判定、空间判定 */
class TransferTempTest {

    @Test
    fun staleAndSpace() {
        assertFalse(TransferTemp.isStale(0, TransferTemp.STALE_MS))
        assertTrue(TransferTemp.isStale(0, TransferTemp.STALE_MS + 1))
        assertTrue(TransferTemp.enoughSpace(TransferTemp.SPACE_MARGIN + 10, 10))
        assertFalse(TransferTemp.enoughSpace(TransferTemp.SPACE_MARGIN + 9, 10))
        // 大小未知按 0
        assertTrue(TransferTemp.enoughSpace(TransferTemp.SPACE_MARGIN, -1))
    }

    /** 只删残留，正在拷的（刚动过）留着；目录不存在不出错 */
    @Test
    fun cleanStaleOnlyRemovesOld() {
        val dir = Files.createTempDirectory("transfer-tmp").toFile()
        try {
            val now = System.currentTimeMillis()
            val old = File(dir, "send-1.tmp").apply { writeText("x"); setLastModified(now - TransferTemp.STALE_MS - 60_000) }
            val live = File(dir, "send-2.tmp").apply { writeText("y") }
            assertEquals(1, TransferTemp.cleanStale(dir, now))
            assertFalse(old.exists())
            assertTrue(live.exists())
            assertEquals(0, TransferTemp.cleanStale(File(dir, "none"), now))
        } finally {
            dir.deleteRecursively()
        }
    }
}
