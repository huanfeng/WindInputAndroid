package com.windinput.ime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同步来的图片在剪贴板历史里的纯逻辑，以及读图 / 插图的判定。 */
class ClipImagesTest {

    private val thumb = byteArrayOf(0x89.toByte(), 'P'.code.toByte())

    @Test
    fun imageOfferIsListedOnceAndNeverPersisted() {
        val c = ClipEntries()
        c.add("本机", 1)
        assertTrue(c.addImageFromSync("desk-1-0001", "书房", 2048, thumb, 2))
        assertFalse("同 id 不重复收", c.addImageFromSync("desk-1-0001", "书房", 2048, thumb, 3))
        val img = c.list().first()
        assertEquals("desk-1-0001", img.syncId)
        assertEquals(2048, img.imageSize)
        assertEquals("书房", img.from)
        assertEquals(listOf("本机"), c.persistable().map { it.text })
    }

    @Test
    fun imageEntriesAreRemovedByIdAndCannotBePinned() {
        val c = ClipEntries()
        c.addImageFromSync("a", "书房", 10, thumb, 1)
        c.addImageFromSync("b", "书房", 10, thumb, 2)
        assertFalse("图片不能置顶（原图不在本机）", c.setPinned("", true))
        assertTrue(c.removeSync("a"))
        assertEquals(listOf("b"), c.list().map { it.syncId })
        assertFalse(c.removeSync("a"))
    }

    @Test
    fun imagesCountTowardsTheCap() {
        val c = ClipEntries(maxUnpinned = 2)
        c.addImageFromSync("a", "x", 1, thumb, 1)
        c.add("t", 2)
        c.addImageFromSync("b", "x", 1, thumb, 3)
        assertEquals(listOf("b", null), c.list().map { it.syncId })
    }

    @Test
    fun labelNamesDeviceAndSize() {
        assertEquals("[图片] 来自 书房（1.5 MB）", ClipImages.label("书房", 1_572_864))
        assertEquals("[图片] 来自 其他设备（2 KB）", ClipImages.label("", 2048))
        assertEquals("[图片] 来自 手机（300 B）", ClipImages.label("手机", 300))
    }

    @Test
    fun readDecisionNeedsImagesSwitchAndImageMime() {
        assertEquals(ClipImages.Read.SKIP, ClipImages.readDecision(false, listOf("image/png"), 10))
        assertEquals(ClipImages.Read.SKIP, ClipImages.readDecision(true, listOf("text/plain"), 10))
        assertEquals(ClipImages.Read.PNG, ClipImages.readDecision(true, listOf("image/png"), 10))
        assertEquals(ClipImages.Read.CONVERT, ClipImages.readDecision(true, listOf("image/jpeg"), 10))
        assertEquals(ClipImages.Read.TOO_LARGE, ClipImages.readDecision(true, listOf("image/png"), ClipImages.MAX_BYTES + 1L))
        // 大小未知（-1）先读，读时再按上限截
        assertEquals(ClipImages.Read.PNG, ClipImages.readDecision(true, listOf("image/png"), -1))
    }

    @Test
    fun commitContentOnlyWhenEditorAcceptsPng() {
        assertTrue(ClipImages.editorAcceptsPng(arrayOf("image/*")))
        assertTrue(ClipImages.editorAcceptsPng(arrayOf("image/gif", "image/png")))
        assertTrue(ClipImages.editorAcceptsPng(arrayOf("*/*")))
        assertFalse(ClipImages.editorAcceptsPng(arrayOf("image/gif")))
        assertFalse(ClipImages.editorAcceptsPng(emptyArray()))
        assertFalse(ClipImages.editorAcceptsPng(null))
    }

    @Test
    fun textEntryHasNoImage() {
        val c = ClipEntries()
        c.add("t", 1)
        assertNull(c.list().single().imageSize)
    }

    @Test
    fun settingsSwitchTextMatchesDesktop() {
        assertEquals("仅同一局域网内，单张不超过 10 MB", com.windinput.ime.settings.ClipSyncModel.IMAGES_DESC)
    }

    // ---- 取回的明文图片在 cacheDir 里的留存（至多 1 张、至多 2 分钟） ----

    @Test
    fun cachedImageExpiresAfterTwoMinutes() {
        val now = 1_000_000L
        val files = listOf("young" to now - ClipImages.MAX_KEEP_MS + 1, "old" to now - ClipImages.MAX_KEEP_MS)
        assertEquals(listOf("old"), ClipImages.expiredImages(files, now, ClipImages.KEEP_IMAGES))
    }

    @Test
    fun atMostOneCachedImageIsKept() {
        val now = 1_000_000L
        val files = listOf("a" to now - 3, "c" to now - 1, "b" to now - 2)
        assertEquals(listOf("b", "a"), ClipImages.expiredImages(files, now, ClipImages.KEEP_IMAGES))
    }

    @Test
    fun startupStopAndNextFetchClearEveryCachedImage() {
        val now = 1_000_000L
        val files = listOf("a" to now, "b" to now - 1)
        // 进程启动、键盘收起、下一次取图前都按「一张不留」清
        assertEquals(setOf("a", "b"), ClipImages.expiredImages(files, now, 0).toSet())
    }

    // ---- 读本机剪贴板图片失败与超限分开提示 ----

    @Test
    fun readFailureIsNotReportedAsTooLarge() {
        assertEquals(ClipImages.READ_FAILED, ClipImages.readNotice(ClipImages.ImageRead.Failed))
        assertEquals(ClipImages.TOO_LARGE, ClipImages.readNotice(ClipImages.ImageRead.TooLarge))
        val big = ByteArray(ClipImages.MAX_BYTES + 1)
        assertEquals(ClipImages.TOO_LARGE, ClipImages.readNotice(ClipImages.ImageRead.Ok(big)))
        assertNull(ClipImages.readNotice(ClipImages.ImageRead.Ok(byteArrayOf(1))))
    }
}
