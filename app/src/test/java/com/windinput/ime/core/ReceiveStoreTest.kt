package com.windinput.ime.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 互传转存的纯逻辑：相对路径、MIME、私有目录核对、同名去重。真机 MediaStore 写入不在此测。 */
class ReceiveStoreTest {

    @Test
    fun relativePathIsDownloadSubfolder() {
        assertEquals("Download/清风接收", ReceiveStore.RELATIVE_PATH)
    }

    @Test
    fun mimeFromExtension() {
        assertEquals("image/jpeg", ReceiveStore.mimeFor("图片-1.jpg", ReceiveStore.KIND_IMAGE))
        assertEquals("image/jpeg", ReceiveStore.mimeFor("a.JPEG", ReceiveStore.KIND_IMAGE))
        assertEquals("image/png", ReceiveStore.mimeFor("a.png", ReceiveStore.KIND_IMAGE))
        assertEquals("image/webp", ReceiveStore.mimeFor("a.webp", ReceiveStore.KIND_IMAGE))
        assertEquals("image/gif", ReceiveStore.mimeFor("a.gif", ReceiveStore.KIND_IMAGE))
        assertEquals("image/bmp", ReceiveStore.mimeFor("a.bmp", ReceiveStore.KIND_IMAGE))
        assertEquals("image/heic", ReceiveStore.mimeFor("a.heic", ReceiveStore.KIND_IMAGE))
        assertEquals("application/octet-stream", ReceiveStore.mimeFor("a", ReceiveStore.KIND_FILE))
        assertEquals("application/octet-stream", ReceiveStore.mimeFor("a.exe", ReceiveStore.KIND_FILE))
    }

    @Test
    fun textKindIsAlwaysPlainText() {
        assertEquals("text/plain", ReceiveStore.mimeFor("文本-1.txt", ReceiveStore.KIND_TEXT))
        assertEquals("text/plain", ReceiveStore.mimeFor("x.png", ReceiveStore.KIND_TEXT))
    }

    @Test
    fun onlyFilesDirectlyInReceiveDirArePublished() {
        val root = Files.createTempDirectory("recv").toFile()
        try {
            val dir = File(root, "transfer").apply { mkdirs() }
            assertTrue(ReceiveStore.isInside(dir, File(dir, "a.png")))
            assertFalse(ReceiveStore.isInside(dir, File(dir, "../a.png")))
            assertFalse(ReceiveStore.isInside(dir, File(dir, "sub/a.png")))
            assertFalse(ReceiveStore.isInside(dir, File(root, "a.png")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun uniqueFileAddsNumberBeforeExtension() {
        val dir = Files.createTempDirectory("legacy").toFile()
        try {
            assertEquals("a.png", ReceiveStore.uniqueFile(dir, "a.png").name)
            File(dir, "a.png").writeText("x")
            assertEquals("a (2).png", ReceiveStore.uniqueFile(dir, "a.png").name)
            File(dir, "a (2).png").writeText("x")
            assertEquals("a (3).png", ReceiveStore.uniqueFile(dir, "a.png").name)
            File(dir, "noext").writeText("x")
            assertEquals("noext (2)", ReceiveStore.uniqueFile(dir, "noext").name)
            File(dir, ".hidden").writeText("x")
            assertEquals(".hidden (2)", ReceiveStore.uniqueFile(dir, ".hidden").name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleRulesByAge() {
        val now = 100 * 24 * 3600_000L
        assertFalse(ReceiveStore.isStale("a.png", now - ReceiveStore.STALE_MS, now))
        assertTrue(ReceiveStore.isStale("a.png", now - ReceiveStore.STALE_MS - 1, now))
        // 正在写的 .part 不动；10 分钟没动过的算中断残留
        assertFalse(ReceiveStore.isStale("a.png.part", now - ReceiveStore.STALE_PART_MS, now))
        assertTrue(ReceiveStore.isStale("a.png.part", now - ReceiveStore.STALE_PART_MS - 1, now))
        // 核心的临时后缀是 .qfpart
        assertFalse(ReceiveStore.isStale("a.zip.qfpart", now - ReceiveStore.STALE_PART_MS, now))
        assertTrue(ReceiveStore.isStale("a.zip.qfpart", now - ReceiveStore.STALE_PART_MS - 1, now))
    }

    @Test
    fun cleanStaleRemovesOnlyExpired() {
        val dir = Files.createTempDirectory("stale").toFile()
        try {
            val now = System.currentTimeMillis()
            fun file(name: String, ageMs: Long) = File(dir, name).apply {
                writeText("x")
                setLastModified(now - ageMs)
            }
            val old = file("old.png", ReceiveStore.STALE_MS + 60_000)
            val fresh = file("fresh.png", 60_000)
            val writing = file("b.jpg.part", 60_000)
            val abandoned = file("c.jpg.part", ReceiveStore.STALE_PART_MS + 60_000)
            assertEquals(2, ReceiveStore.cleanStale(dir, now))
            assertFalse(old.exists())
            assertFalse(abandoned.exists())
            assertTrue(fresh.exists())
            assertTrue(writing.exists())
            // 目录不存在也不出错
            assertEquals(0, ReceiveStore.cleanStale(File(dir, "missing"), now))
        } finally {
            dir.deleteRecursively()
        }
    }
}
