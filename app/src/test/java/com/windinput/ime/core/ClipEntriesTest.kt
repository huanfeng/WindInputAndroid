package com.windinput.ime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipEntriesTest {

    @Test
    fun syncedItemIsAddedOnceById() {
        val c = ClipEntries()
        assertTrue(c.addFromSync("账号", "desk", "desk-1-0001", 1))
        assertTrue(c.addFromSync("密码", "desk", "desk-2-0002", 2))
        assertFalse("同 id 再到不重复收", c.addFromSync("账号", "desk", "desk-1-0001", 3))
        assertEquals(listOf("密码", "账号"), c.list().map { it.text })
        assertEquals(1L, c.list().last().time)
    }

    @Test
    fun syncedItemCarriesSourceDevice() {
        val c = ClipEntries()
        c.addFromSync("t", "我的电脑", "a-1-0001", 1)
        assertEquals("我的电脑", c.list().single().from)
        c.add("本机", 2)
        assertNull(c.list().first().from)
    }

    @Test
    fun syncedItemsStayInMemoryUntilPinned() {
        val c = ClipEntries()
        c.add("本机", 1)
        c.addFromSync("同步", "desk", "d-1-0001", 2)
        assertEquals(listOf("本机"), c.persistable().map { it.text })
        c.setPinned("同步", true)
        assertEquals(setOf("本机", "同步"), c.persistable().map { it.text }.toSet())
    }

    @Test
    fun syncedTextAlreadyCopiedLocallyKeepsBeingPersisted() {
        val c = ClipEntries()
        c.add("同一段", 1)
        c.addFromSync("同一段", "desk", "d-1-0001", 2)
        val e = c.list().single()
        assertEquals("desk", e.from)
        assertEquals(2L, e.time)
        assertEquals(listOf("同一段"), c.persistable().map { it.text })
    }

    @Test
    fun seenIdsAreBounded() {
        val c = ClipEntries(maxUnpinned = 10, maxSyncIds = 2)
        c.addFromSync("1", "d", "id1", 1)
        c.addFromSync("2", "d", "id2", 2)
        c.addFromSync("3", "d", "id3", 3)
        assertTrue("最早的 id 已被挤出，可再收", c.addFromSync("1", "d", "id1", 4))
        assertFalse(c.addFromSync("3", "d", "id3", 5))
    }

    @Test
    fun capAppliesToSyncedItemsToo() {
        val c = ClipEntries(maxUnpinned = 2)
        c.add("a", 1)
        c.addFromSync("b", "d", "i1", 2)
        c.addFromSync("c", "d", "i2", 3)
        assertEquals(listOf("c", "b"), c.list().map { it.text })
    }

    @Test
    fun sensitiveFlagIsReadRegardlessOfType() {
        assertTrue(ClipEntries.isSensitive { if (it == ClipEntries.EXTRA_IS_SENSITIVE) true else null })
        assertTrue(ClipEntries.isSensitive { if (it == ClipEntries.EXTRA_IS_SENSITIVE) "true" else null })
        assertFalse(ClipEntries.isSensitive { if (it == ClipEntries.EXTRA_IS_SENSITIVE) false else null })
        assertFalse(ClipEntries.isSensitive { null })
    }

    /** 自动写入：同步写进系统剪贴板、监听随即报回的那一次，只留内存，不进历史文件 */
    @Test
    fun textWrittenBySyncStaysInMemory() {
        val c = ClipEntries()
        c.expectSyncWrite("收到的密码")
        c.add("收到的密码", 1)
        assertEquals(listOf("收到的密码"), c.list().map { it.text })
        assertTrue("不落盘", c.persistable().isEmpty())
        // 同步条目随后才到：标上来源，仍只在内存
        assertTrue(c.addFromSync("收到的密码", "desk", "d-1-0001", 2))
        assertEquals("desk", c.list().single().from)
        assertTrue(c.persistable().isEmpty())
        // 只抵一次：之后本机再复制别的照常落盘
        c.add("本机的", 3)
        assertEquals(listOf("本机的"), c.persistable().map { it.text })
    }

    @Test
    fun syncWriteExpectationIsConsumedOnce() {
        val c = ClipEntries()
        c.expectSyncWrite("x")
        assertTrue(c.consumeSyncWrite("x"))
        assertFalse(c.consumeSyncWrite("x"))
        assertFalse(c.consumeSyncWrite("y"))
    }

    /** 关掉同步剪贴板：同步来的（未置顶）条目清掉，本机与置顶的留着 */
    @Test
    fun clearSyncKeepsLocalAndPinned() {
        val c = ClipEntries()
        c.add("本机", 1)
        c.addFromSync("同步一", "desk", "d-1", 2)
        c.addFromSync("同步二", "desk", "d-2", 3)
        c.setPinned("同步二", true)
        c.addImageFromSync("img-1", "desk", 10, byteArrayOf(1), 4)
        assertTrue(c.clearSync())
        assertEquals(setOf("本机", "同步二"), c.list().map { it.text }.toSet())
        assertFalse("没有可清的", c.clearSync())
    }

    /** 只有 text/ 类型的剪贴板才当文字发出去（content:// 之类的地址串不发） */
    @Test
    fun onlyTextMimeIsSent() {
        assertTrue(ClipEntries.isText(listOf("text/plain")))
        assertTrue(ClipEntries.isText(listOf("text/html", "text/plain")))
        assertFalse(ClipEntries.isText(listOf("application/pdf")))
        assertFalse(ClipEntries.isText(listOf("text/uri-list")))
        assertFalse(ClipEntries.isText(emptyList()))
    }
}
