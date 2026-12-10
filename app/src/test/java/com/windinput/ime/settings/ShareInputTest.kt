package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「发送到」分享入口的纯判定：MIME、文本长度、多图、原样发还是转码、解码缩放。 */
class ShareInputTest {

    @Test
    fun mimeKinds() {
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("image/jpeg"))
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("IMAGE/PNG"))
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("image/*"))
        assertEquals(ShareInput.Kind.TEXT, ShareInput.kindOf("text/plain"))
        assertEquals(ShareInput.Kind.TEXT, ShareInput.kindOf("text/plain; charset=utf-8"))
        assertEquals(ShareInput.Kind.OTHER, ShareInput.kindOf("application/pdf"))
        assertEquals(ShareInput.Kind.OTHER, ShareInput.kindOf(null))
    }

    @Test
    fun textPlan() {
        assertEquals(ShareInput.Plan.Text("你好"), ShareInput.plan("text/plain", "你好", emptyList()))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("text/plain", "  \n", emptyList()))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("text/plain", null, emptyList()))
    }

    @Test
    fun textTooLongCountsUtf8Bytes() {
        val ok = "a".repeat(ShareInput.MAX_TEXT_BYTES)
        assertEquals(ShareInput.Plan.Text(ok), ShareInput.plan("text/plain", ok, emptyList()))
        assertEquals(
            ShareInput.Plan.Reject(ShareInput.Reject.TEXT_TOO_LONG),
            ShareInput.plan("text/plain", ok + "a", emptyList()),
        )
        // 汉字 3 字节：6000 个汉字 18000 字节超限，字符数却没超
        val han = "中".repeat(6000)
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.TEXT_TOO_LONG), ShareInput.plan("text/plain", han, emptyList()))
    }

    @Test
    fun imagePlanSingleAndMultiple() {
        assertEquals(ShareInput.Plan.Images(1), ShareInput.plan("image/jpeg", null, listOf("image/jpeg")))
        assertEquals(ShareInput.Plan.Images(3), ShareInput.plan("image/*", null, listOf("image/png", "image/webp", null)))
    }

    @Test
    fun imagePlanRejectsNonImageStreams() {
        assertEquals(
            ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED),
            ShareInput.plan("image/*", null, listOf("image/png", "application/pdf")),
        )
    }

    @Test
    fun imagePlanWithoutStreamIsEmpty() {
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("image/png", null, emptyList()))
    }

    @Test
    fun imageIntentWithTextFallsBackToStreamOnly() {
        // 图片分享常附带 EXTRA_TEXT（标题、链接），以图片为准
        assertEquals(ShareInput.Plan.Images(1), ShareInput.plan("image/png", "标题", listOf("image/png")))
    }

    @Test
    fun otherMimeIsUnsupported() {
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED), ShareInput.plan("video/mp4", null, listOf("video/mp4")))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED), ShareInput.plan(null, null, emptyList()))
    }

    @Test
    fun textWithStreamPrefersText() {
        assertEquals(ShareInput.Plan.Text("x"), ShareInput.plan("text/plain", "x", listOf("text/plain")))
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun sniffImageMagic() {
        assertEquals("image/png", ShareInput.sniffImageMime(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)))
        assertEquals("image/jpeg", ShareInput.sniffImageMime(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/gif", ShareInput.sniffImageMime("GIF89a..".toByteArray()))
        assertEquals("image/gif", ShareInput.sniffImageMime("GIF87a".toByteArray()))
        assertEquals("image/webp", ShareInput.sniffImageMime("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals("image/bmp", ShareInput.sniffImageMime("BM\u0000\u0000".toByteArray()))
        // HEIC（ftypheic）不认：要转 PNG
        assertNull(ShareInput.sniffImageMime(bytes(0, 0, 0, 0x18) + "ftypheic".toByteArray()))
        // RIFF 但不是 WEBP（如 WAV）
        assertNull(ShareInput.sniffImageMime("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray()))
        assertNull(ShareInput.sniffImageMime(bytes(0xFF, 0xD8)))
        assertNull(ShareInput.sniffImageMime(ByteArray(0)))
    }

    @Test
    fun jpegPassesThroughHeicConverts() {
        val max = 10L
        val jpeg = ShareInput.sniffImageMime(bytes(0xFF, 0xD8, 0xFF, 0xE1))
        assertEquals(ShareInput.ImageStep.PASS, ShareInput.imageStep(jpeg, size = 10, maxBytes = max))
        val heic = ShareInput.sniffImageMime(bytes(0, 0, 0, 0x18) + "ftypheic".toByteArray())
        assertEquals(ShareInput.ImageStep.CONVERT, ShareInput.imageStep(heic, size = 5, maxBytes = max))
    }

    @Test
    fun imageDecisionRespectsSizeLimit() {
        val max = 10L
        assertEquals(ShareInput.ImageStep.PASS, ShareInput.imageStep("image/png", size = 10, maxBytes = max))
        assertEquals(ShareInput.ImageStep.TOO_LARGE, ShareInput.imageStep("image/jpeg", size = 11, maxBytes = max))
        // 要转码的源文件已经超限：转出来的 PNG 只会更大，直接拒绝
        assertEquals(ShareInput.ImageStep.TOO_LARGE, ShareInput.imageStep(null, size = 11, maxBytes = max))
        // 大小未知
        assertEquals(ShareInput.ImageStep.CONVERT, ShareInput.imageStep(null, size = -1, maxBytes = max))
    }

    @Test
    fun sampleSizeKeepsPixelsUnderBudget() {
        assertEquals(1, ShareInput.sampleSize(1000, 1000))
        assertEquals(1, ShareInput.sampleSize(4000, 3000))
        // 12 MP 以内不缩，超过按 2 的幂缩
        assertEquals(2, ShareInput.sampleSize(8000, 6000))
        assertEquals(4, ShareInput.sampleSize(16000, 12000))
        assertNull(ShareInput.sampleSize(0, 100))
        assertNull(ShareInput.sampleSize(-1, -1))
        // 声明尺寸大到离谱：不解
        assertNull(ShareInput.sampleSize(200_000, 200_000))
    }

    private val pkg = "com.windinput.ime"

    @Test
    fun ownAuthorityDetection() {
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider", pkg))
        // 大小写、用户号前缀、userinfo 伪装、端口、结尾点都归一
        assertTrue(ShareInput.isOwnAuthority("COM.WindInput.IME.FileProvider", pkg))
        assertTrue(ShareInput.isOwnAuthority("10@com.windinput.ime.fileprovider", pkg))
        assertTrue(ShareInput.isOwnAuthority("evil@com.windinput.ime.fileprovider", pkg))
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider:80", pkg))
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider.", pkg))
        assertTrue(ShareInput.isOwnAuthority(" com.windinput.ime.fileprovider ", pkg))
    }

    @Test
    fun foreignAuthorityIsNotOwn() {
        assertFalse(ShareInput.isOwnAuthority("media", pkg))
        assertFalse(ShareInput.isOwnAuthority(null, pkg))
        assertFalse(ShareInput.isOwnAuthority("", pkg))
        // userinfo 里写自家名字，真正的 authority 是 @ 后面的
        assertFalse(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider@evil.example", pkg))
        // 另一个应用（包名以本包名为前缀）
        assertFalse(ShareInput.isOwnAuthority("com.windinput.ime.dev.fileprovider", pkg))
    }

    @Test
    fun screenKeepsOnlyContentStreams() {
        val s = ShareInput.screen(
            listOf(
                ShareInput.StreamRef("content", "media"),
                ShareInput.StreamRef("file", null),
                ShareInput.StreamRef("http", "example.com"),
                ShareInput.StreamRef(null, null),
                ShareInput.StreamRef("CONTENT", "docs"),
            ),
            pkg,
        )
        assertNull(s.reject)
        assertEquals(listOf(0, 4), s.keep)
    }

    @Test
    fun screenRejectsOwnProviderWholesale() {
        val s = ShareInput.screen(
            listOf(ShareInput.StreamRef("content", "media"), ShareInput.StreamRef("content", "com.windinput.ime.fileprovider")),
            pkg,
        )
        assertEquals(ShareInput.Reject.UNSUPPORTED, s.reject)
    }

    @Test
    fun screenCapsStreamCount() {
        val ok = List(ShareInput.MAX_IMAGES) { ShareInput.StreamRef("content", "media") }
        assertNull(ShareInput.screen(ok, pkg).reject)
        val over = ok + ShareInput.StreamRef("content", "media")
        assertEquals(ShareInput.Reject.TOO_MANY, ShareInput.screen(over, pkg).reject)
        assertTrue(ShareInput.screen(over, pkg).keep.isEmpty())
    }

    @Test
    fun planRejectsTooManyImages() {
        val mimes = List(ShareInput.MAX_IMAGES + 1) { "image/png" }
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.TOO_MANY), ShareInput.plan("image/*", null, mimes))
        assertEquals(ShareInput.Plan.Images(ShareInput.MAX_IMAGES), ShareInput.plan("image/*", null, mimes.dropLast(1)))
    }

    /** 取分享内容时任何一步抛异常（坏包裹、类型不符）都当没有可分享内容 */
    @Test
    fun readExtrasSwallowsBadParcel() {
        val (t, s) = ShareInput.readExtras<String>({ throw ClassCastException() }, { listOf("a") })
        assertNull(t)
        assertTrue(s.isEmpty())
        val (t2, s2) = ShareInput.readExtras<String>({ "hi" }, { throw IllegalStateException("bad parcel") })
        assertNull(t2)
        assertTrue(s2.isEmpty())
        val (t3, s3) = ShareInput.readExtras({ "hi" }, { listOf("a") })
        assertEquals("hi", t3)
        assertEquals(listOf("a"), s3)
    }

    /** 原样直通也要在像素预算内，超了走转码缩小 */
    @Test
    fun passThroughRespectsPixelBudget() {
        assertTrue(ShareInput.passThrough(4000, 3000)) // 恰 1200 万
        assertFalse(ShareInput.passThrough(4001, 3000))
        assertFalse(ShareInput.passThrough(30000, 30000))
        assertFalse(ShareInput.passThrough(0, 100))
    }

    /** 发送被拒后等会话与引擎就绪：就绪即重发，没就绪等到上限才放弃 */
    @Test
    fun retryDecisionWaitsThenGivesUp() {
        assertEquals(ShareInput.Retry.SEND, ShareInput.retryDecision(0, true))
        assertEquals(ShareInput.Retry.WAIT, ShareInput.retryDecision(0, false))
        assertEquals(ShareInput.Retry.WAIT, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS - 1, false))
        assertEquals(ShareInput.Retry.GIVE_UP, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS, false))
        // 恰在上限时就绪：仍发
        assertEquals(ShareInput.Retry.SEND, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS, true))
    }

    // ── 任意文件（开关 any-file） ──

    /** 开关开：有流且不全是图片按文件发；全是图片仍走图片；纯文字仍走文字；超过 20 个整体拒绝 */
    @Test
    fun anyFilePlan() {
        assertEquals(ShareInput.Plan.Files(1), ShareInput.plan("application/pdf", null, listOf("application/pdf"), anyFile = true))
        assertEquals(ShareInput.Plan.Files(2), ShareInput.plan("*/*", null, listOf("image/png", "application/zip"), anyFile = true))
        // 文件管理器分享 .txt：类型 text/plain 但带流，按文件发
        assertEquals(ShareInput.Plan.Files(1), ShareInput.plan("text/plain", null, listOf("text/plain"), anyFile = true))
        // 类型取不到的流也按文件
        assertEquals(ShareInput.Plan.Files(1), ShareInput.plan(null, null, listOf(null), anyFile = true))
        assertEquals(ShareInput.Plan.Images(2), ShareInput.plan("image/*", null, listOf("image/png", null), anyFile = true))
        assertEquals(ShareInput.Plan.Text("你好"), ShareInput.plan("text/plain", "你好", emptyList(), anyFile = true))
        assertEquals(
            ShareInput.Plan.Reject(ShareInput.Reject.TOO_MANY),
            ShareInput.plan("*/*", null, List(ShareInput.MAX_IMAGES + 1) { "application/zip" }, anyFile = true),
        )
        assertEquals(ShareInput.Plan.Files(ShareInput.MAX_IMAGES), ShareInput.plan("*/*", null, List(ShareInput.MAX_IMAGES) { null }, anyFile = true))
    }

    /** 开关关：同第一步，非图片的流整体拒绝 */
    @Test
    fun anyFileOffKeepsStepOneRules() {
        val unsupported = ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED)
        assertEquals(unsupported, ShareInput.plan("application/pdf", null, listOf("application/pdf")))
        assertEquals(unsupported, ShareInput.plan("image/*", null, listOf("image/png", "application/zip")))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("text/plain", null, listOf("text/plain")))
    }

    /** 任意文件同样只收 content://、拒绝自家 provider */
    @Test
    fun anyFileStreamsScreenedLikeImages() {
        val pkg = "com.windinput.ime"
        val s = ShareInput.screen(
            listOf(ShareInput.StreamRef("content", "com.android.providers.downloads"), ShareInput.StreamRef("file", null)),
            pkg,
        )
        assertEquals(listOf(0), s.keep)
        assertEquals(
            ShareInput.Reject.UNSUPPORTED,
            ShareInput.screen(listOf(ShareInput.StreamRef("content", "x@COM.WINDINPUT.IME.FILEPROVIDER:1")), pkg).reject,
        )
    }

    @Test
    fun fileNameFallsBack() {
        assertEquals("报告.pdf", ShareInput.fileName("  报告.pdf ", "123"))
        assertEquals("doc.pdf", ShareInput.fileName("", "files/doc.pdf"))
        assertEquals("doc.pdf", ShareInput.fileName(null, "doc.pdf"))
        assertEquals("file", ShareInput.fileName(" ", null))
        assertEquals("file", ShareInput.fileName(null, "a/"))
    }

    /** 普通文件以描述符长度为准（SIZE 列可能不准）；管道只能信 SIZE 列 */
    @Test
    fun fileSizeResolution() {
        assertEquals(10L, ShareInput.fileSize(column = 99, fstat = 10, regular = true))
        assertEquals(99L, ShareInput.fileSize(column = 99, fstat = 0, regular = false))
        assertEquals(10L, ShareInput.fileSize(column = null, fstat = 10, regular = true))
        assertEquals(-1L, ShareInput.fileSize(column = null, fstat = 0, regular = false))
        assertEquals(-1L, ShareInput.fileSize(column = -5, fstat = null, regular = false))
    }

    @Test
    fun fileStepDecides() {
        val max = ShareInput.maxFileBytes(10)
        assertEquals(10L shl 20, max)
        assertEquals(ShareInput.FileStep.DIRECT, ShareInput.fileStep(true, max, max))
        assertEquals(ShareInput.FileStep.TOO_LARGE, ShareInput.fileStep(true, max + 1, max))
        assertEquals(ShareInput.FileStep.COPY, ShareInput.fileStep(false, -1, max))
        assertEquals(ShareInput.FileStep.TOO_LARGE, ShareInput.fileStep(false, max + 1, max))
        // 设置上限封顶 2 GiB，下限 1 MB
        assertEquals(ShareInput.MAX_FILE_BYTES, ShareInput.maxFileBytes(4096))
        assertEquals(1L shl 20, ShareInput.maxFileBytes(0))
    }

    @Test
    fun copyCappedStopsAtLimitAndOnCancel() {
        val data = ByteArray(1000) { it.toByte() }
        val out = java.io.ByteArrayOutputStream()
        assertEquals(ShareInput.Copied.Ok(1000), ShareInput.copyCapped(data.inputStream(), out, 1000))
        assertTrue(out.toByteArray().contentEquals(data))
        assertEquals(ShareInput.Copied.TooLarge, ShareInput.copyCapped(data.inputStream(), java.io.ByteArrayOutputStream(), 999))
        assertEquals(ShareInput.Copied.Ok(0), ShareInput.copyCapped(ByteArray(0).inputStream(), java.io.ByteArrayOutputStream(), 0))
        var reads = 0
        val slow = object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reads++
                return 1
            }
        }
        assertEquals(ShareInput.Copied.Cancelled, ShareInput.copyCapped(slow, java.io.ByteArrayOutputStream(), 100) { reads >= 3 })
        assertEquals(3, reads)
    }
}
