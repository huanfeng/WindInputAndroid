package com.windinput.ime.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同步来的图片在剪贴板历史里的纯逻辑，以及读图 / 插图的判定。 */
class ClipImagesTest {

    private val MAX = ClipImages.maxBytes(50)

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
        assertEquals(ClipImages.Read.SKIP, ClipImages.readDecision(false, listOf("image/png"), 10, MAX))
        assertEquals(ClipImages.Read.SKIP, ClipImages.readDecision(true, listOf("text/plain"), 10, MAX))
        assertEquals(ClipImages.Read.PNG, ClipImages.readDecision(true, listOf("image/png"), 10, MAX))
        assertEquals(ClipImages.Read.CONVERT, ClipImages.readDecision(true, listOf("image/jpeg"), 10, MAX))
        assertEquals(ClipImages.Read.TOO_LARGE, ClipImages.readDecision(true, listOf("image/png"), MAX + 1L, MAX))
        // 大小未知（-1）先读，读时再按上限截
        assertEquals(ClipImages.Read.PNG, ClipImages.readDecision(true, listOf("image/png"), -1, MAX))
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
        assertEquals("仅同一局域网内；单张上限在「高级选项」里设", com.windinput.ime.settings.ClipSyncModel.IMAGES_DESC)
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
        assertEquals(ClipImages.READ_FAILED, ClipImages.readNotice(ClipImages.ImageRead.Failed, 2))
        assertEquals("图片超过 2 MB，未同步", ClipImages.readNotice(ClipImages.ImageRead.TooLarge, 2))
        val big = ByteArray(2 * 1024 * 1024 + 1)
        assertEquals(ClipImages.tooLarge(2), ClipImages.readNotice(ClipImages.ImageRead.Ok(big), 2))
        assertNull("上限随设置", ClipImages.readNotice(ClipImages.ImageRead.Ok(big), 3))
        assertNull(ClipImages.readNotice(ClipImages.ImageRead.Ok(byteArrayOf(1)), 2))
    }

    /** 取图要几十秒：点选时记下的输入框与完成时的不同（换了应用 / 输入框），不能插进去 */
    @Test
    fun commitOnlyIntoTheEditorTappedFrom() {
        val tapped = ClipImages.EditorToken(session = 3, pkg = "com.chat", fieldId = 7)
        assertTrue(ClipImages.sameEditor(tapped, ClipImages.EditorToken(3, "com.chat", 7)))
        assertFalse("换了应用", ClipImages.sameEditor(tapped, ClipImages.EditorToken(4, "com.other", 2)))
        assertFalse("同应用换了输入框", ClipImages.sameEditor(tapped, ClipImages.EditorToken(3, "com.chat", 8)))
        assertFalse("切走又切回来也算换过", ClipImages.sameEditor(tapped, ClipImages.EditorToken(5, "com.chat", 7)))
        assertFalse("没记下就不插", ClipImages.sameEditor(null, ClipImages.EditorToken(3, "com.chat", 7)))
        assertFalse("键盘已收起", ClipImages.sameEditor(tapped, null))
    }

    /** 缩略图先只读尺寸：过大拒绝，偏大按 2 的幂缩到 1024 内 */
    @Test
    fun thumbnailDecodeIsBounded() {
        assertEquals(1, ClipImages.thumbSampleSize(160, 90))
        assertEquals(1, ClipImages.thumbSampleSize(1024, 1024))
        assertEquals(2, ClipImages.thumbSampleSize(2048, 100))
        assertEquals(4, ClipImages.thumbSampleSize(100, 4096))
        assertNull("太大直接不解", ClipImages.thumbSampleSize(4097, 10))
        assertNull(ClipImages.thumbSampleSize(0, 10))
        assertNull(ClipImages.thumbSampleSize(-1, -1))
    }

    // ---- 读本机剪贴板图片：按已知大小预分配、不超过上限、OOM 不崩 ----

    private fun bytes(n: Int) = ByteArray(n) { (it % 251).toByte() }

    @Test
    fun readAllExactKnownSizeReturnsSameBytes() {
        val b = bytes(300_000)
        val r = ClipImages.readAll(java.io.ByteArrayInputStream(b), b.size.toLong(), 1_000_000)
        assertTrue((r as ClipImages.ImageRead.Ok).png.contentEquals(b))
    }

    @Test
    fun readAllUnknownOrWrongSizeStillReadsEverything() {
        val b = bytes(200_000)
        for (declared in listOf(-1L, 10L, 500_000L)) {
            val r = ClipImages.readAll(java.io.ByteArrayInputStream(b), declared, 1_000_000)
            assertTrue("declared=$declared", (r as ClipImages.ImageRead.Ok).png.contentEquals(b))
        }
    }

    @Test
    fun readAllStopsAtTheLimit() {
        val b = bytes(200_001)
        assertEquals(ClipImages.ImageRead.TooLarge, ClipImages.readAll(java.io.ByteArrayInputStream(b), -1, 200_000))
        // 已知大小超限：不读
        val never = object : java.io.InputStream() {
            override fun read(): Int = throw AssertionError("不该读")
        }
        assertEquals(ClipImages.ImageRead.TooLarge, ClipImages.readAll(never, 300_000, 200_000))
    }

    @Test
    fun readAllTurnsOutOfMemoryIntoANotice() {
        val oom = object : java.io.InputStream() {
            override fun read(): Int = throw OutOfMemoryError()
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw OutOfMemoryError()
        }
        val r = ClipImages.readAll(oom, -1, 200_000)
        assertEquals(ClipImages.ImageRead.TooBig, r)
        assertEquals(ClipImages.OUT_OF_MEMORY, ClipImages.readNotice(r, 50))
    }

    @Test
    fun phoneCapsImageLimitAt50Mb() {
        assertEquals(50, com.windinput.ime.settings.SyncModel.CLIP_IMAGE_MAX_MB)
        assertEquals(50, com.windinput.ime.settings.SyncModel.clampImageMb(200))
        assertEquals(1, com.windinput.ime.settings.SyncModel.clampImageMb(0))
        assertTrue(com.windinput.ime.settings.ClipSyncModel.IMAGE_MAX_HINT.contains("手机端最多 50 MB"))
    }
}
